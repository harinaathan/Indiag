package com.indiag.admin

import android.graphics.Bitmap
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.opengl.Matrix
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * The drive in 3D: map tiles on the ground flowing past, the recorded track on them, and a car
 * seen from a chase camera slightly above, behind and to the right. World axes: x east, y up,
 * z south, metres, origin at the first location fix of the session.
 *
 * Roll (right side down positive) and pitch (nose up positive) are already in the car's axes
 * (see Orientation); ROLL_SIGN and PITCH_SIGN exist only to flip them if the model's axes disagree.
 */
class Scene(private val tiles: TileSource) : GLSurfaceView.Renderer {
    class Pose(
        val east: Double, val north: Double, val headingDeg: Double?,
        val rollDeg: Double, val pitchDeg: Double, val heave: Double, val speedMps: Double,
    )

    @Volatile var pose = Pose(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0)
    /** Latitude and longitude of the world origin; without it there are no map tiles. */
    @Volatile var origin: Pair<Double, Double>? = null
    /** Ribbons of the recorded tracks, as east/north pairs, by chunk. */
    private val tracks = java.util.concurrent.ConcurrentHashMap<Int, FloatArray>()
    @Volatile private var tracksChanged = true
    var zoom = 17

    fun clearTracks() { tracks.clear(); tracksChanged = true }

    fun setTrack(chunk: Int, east: DoubleArray, north: DoubleArray) {
        tracks[chunk] = ribbon(east, north, 1.6)
        tracksChanged = true
    }

    // ---- GL state --------------------------------------------------------------------------------
    private var color = 0
    private var textured = 0
    private val textures = HashMap<TileSource.Key, Int>()
    private var width = 1
    private var height = 1
    private val proj = FloatArray(16)
    private val view = FloatArray(16)
    private val vp = FloatArray(16)
    private val model = FloatArray(16)
    private val mvp = FloatArray(16)
    private val mv = FloatArray(16)
    private val tmp = FloatArray(16)
    private lateinit var carMeshes: List<Part>
    private lateinit var wheel: Mesh
    private var trackMesh: Mesh? = null
    private lateinit var plane: Mesh

    // Smoothed state, so a 20 Hz stream looks continuous at the screen's rate.
    private var ex = 0.0; private var en = 0.0; private var eh = 0.0
    private var eRoll = 0.0; private var ePitch = 0.0; private var eHeave = 0.0
    private var spin = 0.0
    private var last = 0L
    private var started = false

    private class Mesh(val data: FloatBuffer, val count: Int, val stride: Int)
    private class Part(val mesh: Mesh, val rgba: FloatArray, val at: FloatArray? = null)

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(SKY[0], SKY[1], SKY[2], 1f)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        color = program(COLOR_V, COLOR_F)
        textured = program(TEX_V, TEX_F)
        textures.clear()
        tiles.reset()     // every texture went with the old context; the disk cache refills them
        carMeshes = buildCar()
        wheel = cylinder(0.33f, 0.28f, 16)
        plane = quad(-3000f, -3000f, 3000f, 3000f)
        tracksChanged = true
        started = false
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        width = w; height = h
        GLES20.glViewport(0, 0, w, h)
        Matrix.perspectiveM(proj, 0, 55f, w.toFloat() / h, 0.5f, 1500f)
    }

    override fun onDrawFrame(gl: GL10?) {
        val now = System.nanoTime()
        val dt = if (last == 0L) 0.016 else ((now - last) / 1e9).coerceAtMost(0.1)
        last = now
        follow(dt)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)

        val h = Math.toRadians(eh)
        val fx = sin(h).toFloat(); val fz = -cos(h).toFloat()      // forward
        val rx = cos(h).toFloat(); val rz = sin(h).toFloat()       // right
        val px = ex.toFloat(); val pz = (-en).toFloat()
        // Behind 11 m, right 4 m, up 4.5 m; looking a little ahead of the car.
        Matrix.setLookAtM(view, 0,
            px - fx * 11f + rx * 4f, 4.5f, pz - fz * 11f + rz * 4f,
            px + fx * 7f, 0.8f, pz + fz * 7f,
            0f, 1f, 0f)
        Matrix.multiplyMM(vp, 0, proj, 0, view, 0)

        drawGround()
        drawTrack()
        drawCar(px, pz)
    }

    /** Eases the drawn state toward the latest pose. */
    private fun follow(dt: Double) {
        val p = pose
        val a = 1 - Math.exp(-dt * 10)
        if (!started) {
            ex = p.east; en = p.north; eh = p.headingDeg ?: 0.0; started = true
        }
        // A jump of more than 50 m is a seek, not driving: do not slide across the map.
        if (abs(p.east - ex) + abs(p.north - en) > 50) { ex = p.east; en = p.north }
        ex += (p.east - ex) * a; en += (p.north - en) * a
        p.headingDeg?.let { eh += wrap(it - eh) * (1 - Math.exp(-dt * 6)) }
        eRoll += (p.rollDeg - eRoll) * a; ePitch += (p.pitchDeg - ePitch) * a; eHeave += (p.heave - eHeave) * a
        spin += p.speedMps * dt / WHEEL_RADIUS
    }

    private fun wrap(d: Double): Double { var x = d % 360; if (x > 180) x -= 360; if (x < -180) x += 360; return x }

    // ---- ground ----------------------------------------------------------------------------------

    private fun drawGround() {
        GLES20.glUseProgram(color)
        identity()
        setColorUniforms(floatArrayOf(0.80f, 0.79f, 0.75f, 1f), 1f)
        draw(plane, color)
        val o = origin ?: return
        val lat = o.first + en / 110_540.0
        val lon = o.second + ex / (111_320.0 * cos(o.first * PI / 180))
        val cx = TileSource.tileX(lon, zoom); val cy = TileSource.tileY(lat, zoom)
        for ((key, bitmap) in tiles.arrived()) upload(key, bitmap)
        GLES20.glUseProgram(textured)
        for (dy in -2..2) for (dx in -2..2) {
            val key = TileSource.Key(zoom, cx + dx, cy + dy)
            val id = textures[key]
            if (id == null) { tiles.request(key); continue }
            tileQuad(key, o, id)
        }
        // Drop textures that are far behind.
        val far = textures.keys.filter { abs(it.x - cx) > 3 || abs(it.y - cy) > 3 || it.z != zoom }
        for (k in far) { GLES20.glDeleteTextures(1, intArrayOf(textures.remove(k)!!), 0); tiles.forget(k) }
    }

    private fun upload(key: TileSource.Key, bitmap: Bitmap) {
        val id = IntArray(1)
        GLES20.glGenTextures(1, id, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id[0])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR_MIPMAP_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
        GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D)
        bitmap.recycle()
        textures[key]?.let { GLES20.glDeleteTextures(1, intArrayOf(it), 0) }
        textures[key] = id[0]
    }

    private fun toWorld(lat: Double, lon: Double, o: Pair<Double, Double>) =
        floatArrayOf(((lon - o.second) * 111_320.0 * cos(o.first * PI / 180)).toFloat(), 0f, (-(lat - o.first) * 110_540.0).toFloat())

    private fun tileQuad(key: TileSource.Key, o: Pair<Double, Double>, texture: Int) {
        val nw = toWorld(TileSource.lat(key.y, key.z), TileSource.lon(key.x, key.z), o)
        val se = toWorld(TileSource.lat(key.y + 1, key.z), TileSource.lon(key.x + 1, key.z), o)
        val v = floatArrayOf(
            nw[0], 0f, nw[2], 0f, 0f,
            se[0], 0f, nw[2], 1f, 0f,
            nw[0], 0f, se[2], 0f, 1f,
            se[0], 0f, nw[2], 1f, 0f,
            se[0], 0f, se[2], 1f, 1f,
            nw[0], 0f, se[2], 0f, 1f)
        val buffer = floats(v)
        identity()
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(textured, "uMVP"), 1, false, mvp, 0)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(textured, "uMV"), 1, false, mv, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(textured, "uTex"), 0)
        val pos = GLES20.glGetAttribLocation(textured, "aPos"); val uv = GLES20.glGetAttribLocation(textured, "aUV")
        buffer.position(0); GLES20.glVertexAttribPointer(pos, 3, GLES20.GL_FLOAT, false, 20, buffer); GLES20.glEnableVertexAttribArray(pos)
        buffer.position(3); GLES20.glVertexAttribPointer(uv, 2, GLES20.GL_FLOAT, false, 20, buffer); GLES20.glEnableVertexAttribArray(uv)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 6)
    }

    private fun drawTrack() {
        if (tracksChanged) {
            tracksChanged = false
            val all = tracks.values.toList()
            val total = all.sumOf { it.size }
            trackMesh = if (total == 0) null else {
                val out = FloatArray(total)
                var at = 0
                for (t in all) { System.arraycopy(t, 0, out, at, t.size); at += t.size }
                Mesh(floats(out), total / 6, 24)
            }
        }
        val mesh = trackMesh ?: return
        GLES20.glUseProgram(color)
        identity()
        setColorUniforms(floatArrayOf(0.12f, 0.40f, 0.85f, 0.85f), 1f)
        draw(mesh, color)
    }

    // ---- car -------------------------------------------------------------------------------------

    private fun drawCar(px: Float, pz: Float) {
        GLES20.glUseProgram(color)
        Matrix.setIdentityM(model, 0)
        Matrix.translateM(model, 0, px, eHeave.toFloat(), pz)
        Matrix.rotateM(model, 0, (-eh).toFloat(), 0f, 1f, 0f)
        Matrix.rotateM(model, 0, (ePitch * PITCH_SIGN).toFloat(), 1f, 0f, 0f)
        Matrix.rotateM(model, 0, (-eRoll * ROLL_SIGN).toFloat(), 0f, 0f, 1f)
        for (part in carMeshes) { setMatrices(model); setColorUniforms(part.rgba, 1f); draw(part.mesh, color) }
        for ((x, z) in listOf(-0.93f to -1.35f, 0.93f to -1.35f, -0.93f to 1.35f, 0.93f to 1.35f)) {
            System.arraycopy(model, 0, tmp, 0, 16)
            Matrix.translateM(tmp, 0, x, WHEEL_RADIUS.toFloat(), z)
            Matrix.rotateM(tmp, 0, (Math.toDegrees(spin) % 360).toFloat(), 1f, 0f, 0f)
            setMatrices(tmp)
            setColorUniforms(floatArrayOf(0.08f, 0.08f, 0.09f, 1f), 1f)
            draw(wheel, color)
        }
    }

    private fun buildCar(): List<Part> {
        val paint = floatArrayOf(0.80f, 0.12f, 0.10f, 1f)
        return listOf(
            Part(box(-0.9f, 0.32f, -2.1f, 0.9f, 0.82f, 2.1f), paint),                     // body
            Part(box(-0.78f, 0.82f, -0.6f, 0.78f, 1.30f, 1.5f), floatArrayOf(0.10f, 0.14f, 0.18f, 1f)),   // glass
            Part(box(-0.74f, 1.30f, -0.5f, 0.74f, 1.38f, 1.4f), paint),                    // roof
            Part(box(-0.82f, 0.82f, -2.1f, 0.82f, 0.88f, -0.6f), paint),                   // bonnet
            Part(box(-0.74f, 0.55f, -2.12f, -0.4f, 0.70f, -2.09f), floatArrayOf(1f, 0.97f, 0.8f, 1f)),   // headlights
            Part(box(0.4f, 0.55f, -2.12f, 0.74f, 0.70f, -2.09f), floatArrayOf(1f, 0.97f, 0.8f, 1f)),
            Part(box(-0.78f, 0.60f, 2.09f, -0.4f, 0.72f, 2.12f), floatArrayOf(0.9f, 0.05f, 0.05f, 1f)),  // tail lights
            Part(box(0.4f, 0.60f, 2.09f, 0.78f, 0.72f, 2.12f), floatArrayOf(0.9f, 0.05f, 0.05f, 1f)),
        )
    }

    // ---- drawing helpers -------------------------------------------------------------------------

    private fun identity() { Matrix.setIdentityM(model, 0); setMatrices(model) }

    private fun setMatrices(m: FloatArray) {
        Matrix.multiplyMM(mv, 0, view, 0, m, 0)
        Matrix.multiplyMM(mvp, 0, proj, 0, mv, 0)
    }

    private fun setColorUniforms(rgba: FloatArray, light: Float) {
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(color, "uMVP"), 1, false, mvp, 0)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(color, "uMV"), 1, false, mv, 0)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(color, "uModel"), 1, false, model, 0)
        GLES20.glUniform4fv(GLES20.glGetUniformLocation(color, "uColor"), 1, rgba, 0)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(color, "uLight"), light)
    }

    private fun draw(mesh: Mesh, program: Int) {
        val pos = GLES20.glGetAttribLocation(program, "aPos"); val normal = GLES20.glGetAttribLocation(program, "aNormal")
        mesh.data.position(0)
        GLES20.glVertexAttribPointer(pos, 3, GLES20.GL_FLOAT, false, mesh.stride, mesh.data); GLES20.glEnableVertexAttribArray(pos)
        mesh.data.position(3)
        GLES20.glVertexAttribPointer(normal, 3, GLES20.GL_FLOAT, false, mesh.stride, mesh.data); GLES20.glEnableVertexAttribArray(normal)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, mesh.count)
    }

    private fun floats(v: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(v.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(v); position(0) }

    /** Position and normal per vertex: 6 floats. */
    private fun mesh(v: List<Float>) = Mesh(floats(v.toFloatArray()), v.size / 6, 24)

    private fun quad(x0: Float, z0: Float, x1: Float, z1: Float): Mesh {
        val p = listOf(x0 to z0, x1 to z0, x0 to z1, x1 to z0, x1 to z1, x0 to z1)
        return mesh(p.flatMap { listOf(it.first, -0.03f, it.second, 0f, 1f, 0f) })
    }

    private fun box(x0: Float, y0: Float, z0: Float, x1: Float, y1: Float, z1: Float): Mesh {
        val v = ArrayList<Float>()
        fun face(n: FloatArray, a: FloatArray, b: FloatArray, c: FloatArray, d: FloatArray) {
            for (p in listOf(a, b, c, a, c, d)) { v += p.toList(); v += n.toList() }
        }
        face(floatArrayOf(0f, 1f, 0f), floatArrayOf(x0, y1, z1), floatArrayOf(x1, y1, z1), floatArrayOf(x1, y1, z0), floatArrayOf(x0, y1, z0))
        face(floatArrayOf(0f, -1f, 0f), floatArrayOf(x0, y0, z0), floatArrayOf(x1, y0, z0), floatArrayOf(x1, y0, z1), floatArrayOf(x0, y0, z1))
        face(floatArrayOf(0f, 0f, 1f), floatArrayOf(x0, y0, z1), floatArrayOf(x1, y0, z1), floatArrayOf(x1, y1, z1), floatArrayOf(x0, y1, z1))
        face(floatArrayOf(0f, 0f, -1f), floatArrayOf(x1, y0, z0), floatArrayOf(x0, y0, z0), floatArrayOf(x0, y1, z0), floatArrayOf(x1, y1, z0))
        face(floatArrayOf(1f, 0f, 0f), floatArrayOf(x1, y0, z1), floatArrayOf(x1, y0, z0), floatArrayOf(x1, y1, z0), floatArrayOf(x1, y1, z1))
        face(floatArrayOf(-1f, 0f, 0f), floatArrayOf(x0, y0, z0), floatArrayOf(x0, y0, z1), floatArrayOf(x0, y1, z1), floatArrayOf(x0, y1, z0))
        return mesh(v)
    }

    /** A wheel: axis along x, centred on the origin, with a lighter hub on each side so spin is visible. */
    private fun cylinder(radius: Float, halfWidth: Float, sides: Int): Mesh {
        val v = ArrayList<Float>()
        for (i in 0 until sides) {
            val a0 = (2 * PI * i / sides).toFloat(); val a1 = (2 * PI * (i + 1) / sides).toFloat()
            val y0 = sin(a0) * radius; val z0 = cos(a0) * radius; val y1 = sin(a1) * radius; val z1 = cos(a1) * radius
            val n0 = floatArrayOf(0f, sin(a0), cos(a0)); val n1 = floatArrayOf(0f, sin(a1), cos(a1))
            fun vert(x: Float, y: Float, z: Float, n: FloatArray) { v += listOf(x, y, z); v += n.toList() }
            vert(-halfWidth, y0, z0, n0); vert(halfWidth, y0, z0, n0); vert(halfWidth, y1, z1, n1)
            vert(-halfWidth, y0, z0, n0); vert(halfWidth, y1, z1, n1); vert(-halfWidth, y1, z1, n1)
            for (s in listOf(-1f, 1f)) {   // side discs: a fan, shaded by rotation so the wheel visibly turns
                val n = floatArrayOf(s, 0f, 0f)
                if (i % 2 == 0) { vert(s * halfWidth, 0f, 0f, n); vert(s * halfWidth, y0, z0, n); vert(s * halfWidth, y1, z1, n) }
                else { vert(s * halfWidth, 0f, 0f, n); vert(s * halfWidth, y1, z1, n); vert(s * halfWidth, y0, z0, n) }
            }
        }
        return mesh(v)
    }

    /** A flat strip [width] m wide along the track, as triangles with an upward normal. */
    private fun ribbon(east: DoubleArray, north: DoubleArray, width: Double): FloatArray {
        // Thin the points to about one per 2 m.
        val xs = ArrayList<Double>(); val zs = ArrayList<Double>()
        for (i in east.indices) if (xs.isEmpty() || Math.hypot(east[i] - xs.last(), -north[i] - zs.last()) > 2.0) { xs += east[i]; zs += -north[i] }
        val out = ArrayList<Float>()
        for (i in 0 until xs.size - 1) {
            val dx = xs[i + 1] - xs[i]; val dz = zs[i + 1] - zs[i]
            val len = Math.hypot(dx, dz).coerceAtLeast(1e-6)
            val nx = -dz / len * width / 2; val nz = dx / len * width / 2
            val a = doubleArrayOf(xs[i] + nx, zs[i] + nz); val b = doubleArrayOf(xs[i] - nx, zs[i] - nz)
            val c = doubleArrayOf(xs[i + 1] + nx, zs[i + 1] + nz); val d = doubleArrayOf(xs[i + 1] - nx, zs[i + 1] - nz)
            for (p in listOf(a, b, c, b, d, c)) out += listOf(p[0].toFloat(), 0.04f, p[1].toFloat(), 0f, 1f, 0f)
        }
        return out.toFloatArray()
    }

    private fun program(vertex: String, fragment: String): Int {
        fun shader(type: Int, src: String) = GLES20.glCreateShader(type).also { GLES20.glShaderSource(it, src); GLES20.glCompileShader(it) }
        return GLES20.glCreateProgram().also {
            GLES20.glAttachShader(it, shader(GLES20.GL_VERTEX_SHADER, vertex))
            GLES20.glAttachShader(it, shader(GLES20.GL_FRAGMENT_SHADER, fragment))
            GLES20.glLinkProgram(it)
        }
    }

    companion object {
        const val WHEEL_RADIUS = 0.33
        const val ROLL_SIGN = 1.0
        const val PITCH_SIGN = 1.0
        private val SKY = floatArrayOf(0.74f, 0.85f, 0.95f)
        private const val FOG = "float f = clamp((vDist - 250.0) / 700.0, 0.0, 1.0);"

        private const val COLOR_V = """
            uniform mat4 uMVP; uniform mat4 uMV; uniform mat4 uModel; uniform vec4 uColor;
            attribute vec3 aPos; attribute vec3 aNormal;
            varying vec4 vColor; varying float vDist;
            void main() {
                vec3 n = normalize((uModel * vec4(aNormal, 0.0)).xyz);
                float l = 0.40 + 0.60 * max(dot(n, normalize(vec3(0.4, 0.8, 0.35))), 0.0);
                vColor = vec4(uColor.rgb * l, uColor.a);
                vDist = length((uMV * vec4(aPos, 1.0)).xyz);
                gl_Position = uMVP * vec4(aPos, 1.0);
            }"""
        private const val COLOR_F = """
            precision mediump float; varying vec4 vColor; varying float vDist;
            void main() { $FOG gl_FragColor = vec4(mix(vColor.rgb, vec3(0.74, 0.85, 0.95), f), vColor.a); }"""
        private const val TEX_V = """
            uniform mat4 uMVP; uniform mat4 uMV; attribute vec3 aPos; attribute vec2 aUV;
            varying vec2 vUV; varying float vDist;
            void main() { vUV = aUV; vDist = length((uMV * vec4(aPos, 1.0)).xyz); gl_Position = uMVP * vec4(aPos, 1.0); }"""
        private const val TEX_F = """
            precision mediump float; uniform sampler2D uTex; varying vec2 vUV; varying float vDist;
            void main() { $FOG gl_FragColor = vec4(mix(texture2D(uTex, vUV).rgb, vec3(0.74, 0.85, 0.95), f), 1.0); }"""
    }
}
