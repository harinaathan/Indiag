package com.indiag.sensor

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import java.io.File
import org.json.JSONObject
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * Stays in the foreground, idle, and records audio, motion and location into fixed-length
 * chunks while the phone is connected to the car. No UI.
 */
class CaptureService : Service(), SensorEventListener, LocationListener {
    private val lock = Any()
    private var chunk: Chunk? = null
    private var sequence = 0
    private lateinit var sessionDir: File
    private lateinit var worker: HandlerThread
    private lateinit var handler: Handler
    private var recorder: AudioRecord? = null
    private var audioThread: Thread? = null
    private var uploader: UploadLoop? = null
    private var wakeLock: PowerManager.WakeLock? = null
    @Volatile private var running = false
    private val gate = CarGate()
    private val main = Handler(Looper.getMainLooper())
    private val check = Runnable { evaluate() }
    private var ready = false
    /** The app in front, and the rule (if any) that silences the audio while it is. */
    @Volatile private var foreground: String? = null
    @Volatile private var silenceRule: String? = null
    private var appsQueryFrom = 0L
    private var usageDenied = false
    private var installed: List<Pair<String, String>> = emptyList()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val reason = intent?.getStringExtra(REASON) ?: "restart after kill"
        try {
            DeviceOwner.provision(this)
            startForeground(
                1, notification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION,
            )
            if (!ready) {
                ready = true
                connectedDevices().forEach { gate.connection(it, true, SystemClock.elapsedRealtime()) }
                uploader = UploadLoop(this).apply { start() }
                log(this, "service ready, reason=$reason owner=${DeviceOwner.isOwner(this)}")
            }
            gate.cars = Pairing.cars(this)
            intent?.getStringExtra(ADDRESS)?.let {
                gate.connection(it, intent.getBooleanExtra(UP, false), SystemClock.elapsedRealtime())
            }
            if (intent?.hasExtra(FORCE) == true) gate.forced = intent.getBooleanExtra(FORCE, false)
            evaluate()
        } catch (e: Exception) {
            log(this, "start failed, reason=$reason: $e")
            stopSelf()
        }
        return START_STICKY
    }

    /** Starts or stops capture to match the gate, and looks again while recording. */
    private fun evaluate() {
        main.removeCallbacks(check)
        val wanted = gate.shouldRecord(SystemClock.elapsedRealtime())
        try {
            if (wanted && !running) {
                startCapture()
                log(this, "capture running")
            } else if (!wanted && running) {
                stopCapture()
            }
        } catch (e: Exception) {
            log(this, "capture failed: $e")
            stopCapture()
        }
        if (running) main.postDelayed(check, 5_000)
    }

    /** Bluetooth audio devices already connected when the service starts. */
    private fun connectedDevices(): List<String> =
        getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .filter {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
            }
            .map { it.address }

    @SuppressLint("MissingPermission", "WakelockTimeout")
    private fun startCapture() {
        running = true
        sequence = 0
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "indiag:capture").apply { acquire() }
        ChunkQueue.recover(queueDir(this)).forEach { log(this, "recovered unfinished chunk $it") }
        installed = installedApps()
        sessionDir = File(queueDir(this), System.currentTimeMillis().toString())
        synchronized(lock) { chunk = newChunk() }
        worker = HandlerThread("capture").apply { start() }
        handler = Handler(worker.looper)

        val sensors = getSystemService(SensorManager::class.java)
        for (type in listOf(Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_GYROSCOPE)) {
            sensors.getDefaultSensor(type)?.let { sensors.registerListener(this, it, SENSOR_PERIOD_US, handler) }
        }
        getSystemService(LocationManager::class.java)
            .requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this, worker.looper)
        startAudio()
        handler.post(::pollApps)
        handler.postDelayed(::snapshot, AppControl.SNAPSHOT_SECONDS * 1000L)
        handler.postDelayed(::rotate, CHUNK_MS)
    }

    /** Apps with a launcher icon, for naming the packages in the foreground log. */
    private fun installedApps(): List<Pair<String, String>> = try {
        packageManager.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0,
        ).map { it.activityInfo.packageName to it.loadLabel(packageManager).toString().replace(Regex("[,\\r\\n\"]"), " ") }
            .distinctBy { it.first }.sortedBy { it.first }
    } catch (e: Exception) {
        log(this, "could not list installed apps: $e")
        emptyList()
    }

    /** Every few seconds, ask which app came to the front since last time (needs usage access). */
    private fun pollApps() {
        if (!running) return
        try {
            val now = System.currentTimeMillis()
            val events = getSystemService(UsageStatsManager::class.java)
                .queryEvents(if (appsQueryFrom == 0L) now - 10_000 else appsQueryFrom, now)
            val e = UsageEvents.Event()
            while (events.hasNextEvent()) {
                events.getNextEvent(e)
                when (e.eventType) {
                    UsageEvents.Event.ACTIVITY_RESUMED -> setForeground(e.packageName, e.timeStamp)
                    UsageEvents.Event.SCREEN_NON_INTERACTIVE -> setForeground("screen.off", e.timeStamp)
                    UsageEvents.Event.SCREEN_INTERACTIVE -> setForeground("screen.on", e.timeStamp)
                }
            }
            appsQueryFrom = now
            usageDenied = false
        } catch (e: SecurityException) {
            if (!usageDenied) log(this, "foreground app not logged: usage access not granted")
            usageDenied = true
        } catch (e: Exception) {
            log(this, "foreground app poll failed: $e")
        }
        if (running) handler.postDelayed(::pollApps, 2_000)
    }

    private fun setForeground(app: String, utcMs: Long) {
        if (app == foreground) return
        foreground = app
        val rule = AppControl.rule(app, AppControl.pausePackages(this))
        silenceRule = rule
        if (rule != null) log(this, "audio silenced by rule: $rule")
        writeAppRow(utcMs)
    }

    private fun writeAppRow(utcMs: Long) {
        val elapsed = SystemClock.elapsedRealtimeNanos() - (System.currentTimeMillis() - utcMs).coerceAtLeast(0) * 1_000_000
        synchronized(lock) {
            chunk?.row("apps", "elapsed_ns,utc_ms,package,rule", "$elapsed,$utcMs,${foreground.orEmpty()},${silenceRule.orEmpty()}")
        }
    }

    /** Development only: every few seconds a small screenshot, if switched on and the debug service is enabled. */
    private fun snapshot() {
        if (!running) return
        val take = Qa.capture
        if (AppControl.qa(this) && take != null) {
            val app = foreground.orEmpty()
            take { jpeg ->
                if (jpeg != null) synchronized(lock) {
                    chunk?.let { c ->
                        val at = c.blob("screens.bin", jpeg)
                        c.row("screens", "elapsed_ns,utc_ms,offset,length,package",
                            "${SystemClock.elapsedRealtimeNanos()},${System.currentTimeMillis()},$at,${jpeg.size},$app")
                    }
                }
            }
        }
        handler.postDelayed(::snapshot, AppControl.SNAPSHOT_SECONDS * 1000L)
    }

    @SuppressLint("MissingPermission")
    private fun startAudio() {
        val minimum = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
        )
        val unprocessed = getSystemService(AudioManager::class.java)
            .getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
        val source = if (unprocessed) MediaRecorder.AudioSource.UNPROCESSED
        else MediaRecorder.AudioSource.VOICE_RECOGNITION
        val record = AudioRecord(
            source, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minimum * 4,
        )
        check(record.state == AudioRecord.STATE_INITIALIZED) { "microphone unavailable" }
        // Android reports a blocked microphone as silence, so record whether it is silenced.
        record.registerAudioRecordingCallback(
            Executors.newSingleThreadExecutor(),
            object : AudioManager.AudioRecordingCallback() {
                override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) {
                    configs.forEach { log(this@CaptureService, "microphone silenced=${it.isClientSilenced}") }
                }
            },
        )
        record.startRecording()
        log(this, "microphone silenced=${record.activeRecordingConfiguration?.isClientSilenced}")
        recorder = record
        audioThread = thread(name = "audio") {
            val buffer = ByteArray(minimum)
            while (running) {
                val read = record.read(buffer, 0, buffer.size)
                if (read < 0) {
                    log(this, "audio read error $read")
                    break
                }
                // A rule matched the app in front: silence, same length, so audio stays in step with the rest.
                if (silenceRule != null) java.util.Arrays.fill(buffer, 0, read, 0.toByte())
                synchronized(lock) { chunk?.audio(buffer, read) }
            }
        }
    }

    private fun newChunk() = Chunk(sessionDir, sequence, SAMPLE_RATE).also {
        // Each chunk stands alone: what was in front at its start, and the names of the apps.
        foreground?.let { app -> it.row("apps", "elapsed_ns,utc_ms,package,rule", "${SystemClock.elapsedRealtimeNanos()},${System.currentTimeMillis()},$app,${silenceRule.orEmpty()}") }
        installed.forEach { (pkg, label) -> it.row("installed", "package,label", "$pkg,$label") }
        // FR-16: what recorded this chunk.
        it.meta(
            JSONObject()
                .put("model", Build.MODEL)
                .put("android", Build.VERSION.SDK_INT)
                .put("app", packageManager.getPackageInfo(packageName, 0).versionName)
                .put("sample_rate", SAMPLE_RATE)
                .put("started_utc_ms", System.currentTimeMillis())
                .put("started_elapsed_ns", SystemClock.elapsedRealtimeNanos())
                .toString(),
        )
    }

    private fun rotate() {
        synchronized(lock) {
            chunk?.close()
            sequence++
            chunk = newChunk()
        }
        ChunkQueue.prune(queueDir(this)).forEach { log(this, "queue full, dropped $it") }
        handler.postDelayed(::rotate, CHUNK_MS)
    }

    override fun onSensorChanged(event: SensorEvent) {
        val name = if (event.sensor.type == Sensor.TYPE_ACCELEROMETER) "accel" else "gyro"
        val line = "${event.timestamp},${event.values[0]},${event.values[1]},${event.values[2]}"
        synchronized(lock) { chunk?.row(name, "elapsed_ns,x,y,z", line) }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    override fun onLocationChanged(location: Location) {
        val line = "${location.elapsedRealtimeNanos},${location.time},${location.latitude}," +
            "${location.longitude},${location.speed},${location.bearing},${location.accuracy}"
        synchronized(lock) {
            chunk?.row("location", "elapsed_ns,utc_ms,lat,lon,speed_mps,bearing_deg,accuracy_m", line)
        }
    }

    private fun stopCapture() {
        if (!running) return
        running = false
        getSystemService(SensorManager::class.java).unregisterListener(this)
        getSystemService(LocationManager::class.java).removeUpdates(this)
        recorder?.stop()
        audioThread?.join(1000)
        recorder?.release()
        recorder = null
        handler.removeCallbacksAndMessages(null)
        worker.quitSafely()
        worker.join(1000)
        synchronized(lock) { chunk?.close(); chunk = null }
        wakeLock?.release()
        log(this, "capture stopped")
    }

    override fun onDestroy() {
        main.removeCallbacks(check)
        uploader?.stop()
        stopCapture()
        super.onDestroy()
    }

    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("capture", "Indiag service", NotificationManager.IMPORTANCE_LOW),
        )
        return Notification.Builder(this, "capture")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Indiag")
            .build()
    }

    companion object {
        private const val REASON = "reason"
        private const val ADDRESS = "address"
        private const val UP = "up"
        private const val FORCE = "force"
        private const val SAMPLE_RATE = 48_000
        private const val SENSOR_PERIOD_US = 2_000 // 500 Hz
        private const val CHUNK_MS = 60_000L

        fun queueDir(context: Context) = File(context.filesDir, "queue")

        fun start(context: Context, reason: String, extras: Intent.() -> Unit = {}) {
            val intent = Intent(context, CaptureService::class.java).putExtra(REASON, reason).apply(extras)
            try {
                context.startForegroundService(intent)
            } catch (e: Exception) {
                log(context, "service start refused, reason=$reason: $e")
            }
        }

        fun connection(context: Context, address: String, up: Boolean) =
            start(context, if (up) "connected" else "disconnected") {
                putExtra(ADDRESS, address)
                putExtra(UP, up)
            }

        fun force(context: Context, on: Boolean) = start(context, "adb") { putExtra(FORCE, on) }

        @Synchronized
        fun log(context: Context, message: String) {
            Log.i("Indiag", message)
            File(context.filesDir, "events.log")
                .appendText("${System.currentTimeMillis()} ${SystemClock.elapsedRealtime()} $message\n")
        }
    }
}
