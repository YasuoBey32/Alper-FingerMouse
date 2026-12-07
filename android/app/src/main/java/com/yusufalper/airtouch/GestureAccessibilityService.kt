package com.yusufalper.airtouch

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Point
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import kotlin.math.max
import kotlin.math.min

/** Hareketleri gercek dokunmaya ceviren servis. Ekran icerigini okumaz. */
class GestureAccessibilityService : AccessibilityService(), AirBus.Sink {

    companion object { @Volatile var instance: GestureAccessibilityService? = null }

    private lateinit var wm: WindowManager
    private lateinit var settings: Settings
    private var overlay: CursorOverlay? = null

    override fun onServiceConnected() {
        instance = this
        settings = Settings(this)
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        AirBus.sink = this
        AirBus.statusListener?.invoke()
        if (AirBus.running) showOverlay()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onDestroy() {
        hideOverlay()
        if (AirBus.sink === this) AirBus.sink = null
        instance = null
        AirBus.statusListener?.invoke()
        super.onDestroy()
    }

    private fun showOverlay() {
        if (overlay != null) return
        val v = CursorOverlay(this, settings)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        if (Build.VERSION.SDK_INT >= 28)
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        wm.addView(v, lp)
        overlay = v
    }

    private fun hideOverlay() {
        overlay?.let { runCatching { wm.removeView(it) } }
        overlay = null
    }

    /** Katlanabilir ekran / donme icin her seferinde guncel boyut. */
    private fun screen(): Point {
        val o = overlay
        if (o != null && o.width > 0) return Point(o.width, o.height)
        return if (Build.VERSION.SDK_INT >= 30) {
            val b = wm.currentWindowMetrics.bounds; Point(b.width(), b.height())
        } else {
            val p = Point(); @Suppress("DEPRECATION") wm.defaultDisplay.getRealSize(p); p
        }
    }

    override fun onRunning(running: Boolean) { if (running) showOverlay() else hideOverlay() }

    override fun onState(s: EngineState, hand: Hand?) {
        val o = overlay ?: return
        o.state = s; o.hand = hand
        o.invalidate()
    }

    override fun onActions(a: List<Act>) {
        for (act in a) when (act) {
            is Act.Tap -> tap(act.x, act.y)
            is Act.Stroke -> stroke(act.pts)
            is Act.Swipe -> { swipe(act); if (act.dy == 0f) buzz(15) }
            is Act.Global -> { performGlobalAction(act.action); buzz(25) }
            is Act.Screenshot -> {
                if (Build.VERSION.SDK_INT >= 28) performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
                buzz(40)
            }
            is Act.PauseToggled -> {
                buzz(60)
                overlay?.apply {
                    toast = if (state.paused) "Duraklatildi" else "Devam"
                    toastUntil = System.currentTimeMillis() + 1200
                    invalidate()
                }
            }
        }
    }

    private fun px(x: Float, y: Float): Pair<Float, Float> {
        val s = screen()
        return Pair(min(s.x - 1f, max(0f, x * s.x)), min(s.y - 1f, max(0f, y * s.y)))
    }

    private fun dispatch(path: Path, durationMs: Long) {
        val d = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, max(1L, min(durationMs, GestureDescription.getMaxGestureDuration() - 1))))
            .build()
        dispatchGesture(d, null, null)
    }

    private fun tap(x: Float, y: Float) {
        val (px, py) = px(x, y)
        dispatch(Path().apply { moveTo(px, py) }, 40)
        buzz(12)
    }

    /** Surukle: kaydedilen yolu ayni zamanlamayla oynat (basta beklemek = uzun bas + surukle). */
    private fun stroke(pts: List<TPoint>) {
        if (pts.isEmpty()) return
        val path = Path()
        val (sx, sy) = px(pts[0].x, pts[0].y)
        path.moveTo(sx, sy)
        var moved = false
        for (i in 1 until pts.size) {
            val (x, y) = px(pts[i].x, pts[i].y)
            path.lineTo(x, y); moved = moved || (x != sx || y != sy)
        }
        if (!moved) path.lineTo(sx + 0.5f, sy) // hareketsiz uzun basma
        val dur = pts.last().t - pts.first().t
        dispatch(path, max(60L, dur))
        buzz(20)
    }

    private fun swipe(s: Act.Swipe) {
        val (x0, y0) = px(s.x - s.dx / 2, s.y - s.dy / 2)
        val (x1, y1) = px(s.x + s.dx / 2, s.y + s.dy / 2)
        dispatch(Path().apply { moveTo(x0, y0); lineTo(x1, y1) }, s.ms)
    }

    private fun buzz(ms: Long) {
        if (!settings.haptics) return
        val v = getSystemService(Vibrator::class.java) ?: return
        if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createOneShot(ms, 80))
    }
}
