package com.indiag.sensor

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

/**
 * Development only (this file is in the debug source set): lets the capture service take a screenshot
 * without a per-session prompt, to compare what the app log says with what the screen really showed.
 * It reads no screen content and ignores every event. Enable it once over ADB:
 * `adb shell settings put secure enabled_accessibility_services com.indiag.sensor/.QaService`.
 */
class QaService : AccessibilityService() {
    private val executor = Executors.newSingleThreadExecutor()

    override fun onServiceConnected() {
        Qa.capture = { done -> snapshot(done) }
    }

    override fun onDestroy() {
        Qa.capture = null
        super.onDestroy()
    }

    private fun snapshot(done: (ByteArray?) -> Unit) {
        takeScreenshot(Display.DEFAULT_DISPLAY, executor, object : TakeScreenshotCallback {
            override fun onSuccess(result: ScreenshotResult) {
                try {
                    val hardware = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                    val soft = hardware?.copy(Bitmap.Config.ARGB_8888, false)
                    result.hardwareBuffer.close()
                    if (soft == null) return done(null)
                    // Small, because there is one every five seconds and each is sealed and uploaded.
                    val width = 360
                    val scaled = Bitmap.createScaledBitmap(soft, width, soft.height * width / soft.width, true)
                    val out = ByteArrayOutputStream()
                    scaled.compress(Bitmap.CompressFormat.JPEG, 55, out)
                    done(out.toByteArray())
                } catch (e: Exception) {
                    done(null)
                }
            }

            override fun onFailure(errorCode: Int) = done(null)
        })
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit
}
