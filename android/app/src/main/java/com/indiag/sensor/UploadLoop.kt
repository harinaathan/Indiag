package com.indiag.sensor

import android.content.Context
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Tries to empty the queue every half minute while the service runs. */
class UploadLoop(private val context: Context) {
    private val executor = Executors.newSingleThreadScheduledExecutor()
    private var lastError: String? = null
    private var eventsSent = 0L

    fun start() {
        executor.scheduleWithFixedDelay(::attempt, 5, 30, TimeUnit.SECONDS)
    }

    fun stop() {
        executor.shutdownNow()
    }

    private fun attempt() {
        // An exception here would end the schedule, so everything is caught.
        try {
            val server = Pairing.server(context) ?: return
            val sealer = Pairing.sealer(context)
            val sent = Uploader.drain(CaptureService.queueDir(context), server, sealer) { !executor.isShutdown }
            if (sent > 0) CaptureService.log(context, "uploaded $sent chunks")
            val events = File(context.filesDir, "events.log")
            if (events.length() != eventsSent) {
                val length = events.length()
                server.putEvents(events)
                eventsSent = length
            }
            lastError = null
        } catch (e: Exception) {
            // Being away from the server is normal; log each kind of failure once.
            val error = e.toString()
            if (error != lastError) CaptureService.log(context, "upload failed: $error")
            lastError = error
        }
    }
}
