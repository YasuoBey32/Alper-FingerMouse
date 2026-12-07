package com.yusufalper.airtouch

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/** MediaPipe el eklemleri (aynalanmis, 0..1). */
object Lm {
    const val WRIST = 0; const val THUMB_TIP = 4
    const val INDEX_MCP = 5; const val INDEX_PIP = 6; const val INDEX_TIP = 8
    const val MIDDLE_MCP = 9; const val MIDDLE_PIP = 10; const val MIDDLE_TIP = 12
    const val RING_PIP = 14; const val RING_TIP = 16
    const val PINKY_MCP = 17; const val PINKY_PIP = 18; const val PINKY_TIP = 20
}

typealias Hand = List<FloatArray> // 21 x [x, y]

enum class Pose { NONE, POINT, PEACE, THREE, OPEN, FIST, THUMBS_UP, THUMB_SIDE, PINKY, ROCK, OTHER }

object HandMath {
    fun d(h: Hand, a: Int, b: Int) = hypot(h[a][0] - h[b][0], h[a][1] - h[b][1])
    fun palm(h: Hand) = max(0.03f, d(h, Lm.INDEX_MCP, Lm.PINKY_MCP))
    fun pinch(h: Hand, tip: Int) = d(h, Lm.THUMB_TIP, tip) / palm(h)
    fun up(h: Hand, tip: Int, pip: Int) = d(h, Lm.WRIST, tip) > d(h, Lm.WRIST, pip) * 1.12f

    fun pose(h: Hand): Pose {
        val i = up(h, Lm.INDEX_TIP, Lm.INDEX_PIP)
        val m = up(h, Lm.MIDDLE_TIP, Lm.MIDDLE_PIP)
        val r = up(h, Lm.RING_TIP, Lm.RING_PIP)
        val p = up(h, Lm.PINKY_TIP, Lm.PINKY_PIP)
        return when {
            i && m && r && p -> Pose.OPEN
            i && m && r && !p -> Pose.THREE
            i && m && !r && !p -> Pose.PEACE
            i && !m && !r && p -> Pose.ROCK
            i && !m && !r && !p -> Pose.POINT
            !i && !m && !r && p -> Pose.PINKY
            !i && !m && !r && !p -> {
                // Basparmak acik mi, hangi yone bakiyor? (2 = basparmak kok eklemi)
                val vx = h[Lm.THUMB_TIP][0] - h[2][0]; val vy = h[Lm.THUMB_TIP][1] - h[2][1]
                val ext = d(h, Lm.THUMB_TIP, Lm.INDEX_MCP) > 0.75f * palm(h)
                when {
                    ext && vy < 0 && -vy > abs(vx) -> Pose.THUMBS_UP
                    ext && abs(vx) > abs(vy) * 1.2f -> Pose.THUMB_SIDE
                    else -> Pose.FIST
                }
            }
            else -> Pose.OTHER
        }
    }
}

/** Gurultu filtresi: yavasta sabit, hizlida gecikmesiz (One Euro). */
class OneEuro(private val minCutoff: Float, private val beta: Float, private val dCutoff: Float = 1f) {
    private var x = Float.NaN; private var dx = 0f; private var tPrev = 0L
    private fun alpha(cutoff: Float, dt: Float): Float {
        val tau = 1f / (2f * PI.toFloat() * cutoff); return 1f / (1f + tau / dt)
    }
    fun reset() { x = Float.NaN }
    fun filter(v: Float, tMs: Long): Float {
        if (x.isNaN()) { x = v; tPrev = tMs; return v }
        val dt = max(1e-3f, (tMs - tPrev) / 1000f); tPrev = tMs
        val d = (v - x) / dt
        dx += alpha(dCutoff, dt) * (d - dx)
        val cutoff = minCutoff + beta * abs(dx)
        x += alpha(cutoff, dt) * (v - x)
        return x
    }
}

class Hysteresis(private val enter: Float, private val exit: Float) {
    var on = false; private set
    fun update(v: Float): Boolean { if (on && v > exit) on = false else if (!on && v < enter) on = true; return on }
    fun reset() { on = false }
}

data class TPoint(val x: Float, val y: Float, val t: Long)

sealed class Act {
    data class Tap(val x: Float, val y: Float) : Act()
    data class Stroke(val pts: List<TPoint>) : Act()             // surukle / uzun bas + surukle
    data class Swipe(val x: Float, val y: Float, val dx: Float, val dy: Float, val ms: Long = 180) : Act() // kaydirma
    data class Global(val action: Int) : Act()
    object Screenshot : Act()
    object PauseToggled : Act()
}

data class EngineState(
    val hand: Boolean = false,
    val x: Float = 0.5f, val y: Float = 0.5f,
    val pose: Pose = Pose.NONE,
    val mode: String = "idle",
    val progress: Float = 0f,   // basili tutma hareketleri icin 0..1
    val paused: Boolean = false,
)

/** Kaynaktan bagimsiz hareket makinesi. Koordinatlar ekranin 0..1 araligi. */
class GestureEngine(private val settings: Settings) {
    companion object {
        const val TAP_MAX_MS = 280L
        const val HOLD_MS = 700L
        const val PAUSE_HOLD_MS = 1000L
        const val COOLDOWN_MS = 900L
        // AccessibilityService.GLOBAL_ACTION_* degerleri
        const val BACK = 1; const val HOME = 2; const val RECENTS = 3; const val NOTIFICATIONS = 4
    }

    private val fx = OneEuro(1.2f, 8f)
    private val fy = OneEuro(1.2f, 8f)
    private val left = Hysteresis(0.28f, 0.42f)
    private val right = Hysteresis(0.28f, 0.42f)
    private var cx = 0.5f; private var cy = 0.5f
    private var pinchStart = -1L
    private val stroke = ArrayList<TPoint>()
    private var rightFired = false
    private var holdPose = Pose.NONE; private var holdStart = 0L; private var lastGlobal = 0L
    private var scrollRefX = Float.NaN; private var scrollRefY = Float.NaN
    private var paused = false
    private var lostSince = -1L
    // Avuc savurma (sayfa degistir) icin avuc merkezi gecmisi
    private val palmHist = ArrayDeque<TPoint>()
    private var lastFlick = 0L
    private var holdAnchorX = 0f; private var holdAnchorY = 0f

    /** Acik avucla hizli saga/sola savurma -> o yone sayfa. Bulanik karelerde poz kayabilir, o yuzden gecmis poza bakmaz. */
    private fun flick(h: Hand, pose: Pose, t: Long, out: MutableList<Act>): Boolean {
        val cx = (h[Lm.WRIST][0] + h[Lm.MIDDLE_MCP][0]) / 2f
        val cy = (h[Lm.WRIST][1] + h[Lm.MIDDLE_MCP][1]) / 2f
        if (pose == Pose.OPEN || palmHist.isNotEmpty()) palmHist.addLast(TPoint(cx, cy, t))
        while (palmHist.isNotEmpty() && t - palmHist.first().t > 380) palmHist.removeFirst()
        if (palmHist.size < 2 || t - lastFlick < 650) return false
        val a = palmHist.first(); val b = palmHist.last()
        val dx = b.x - a.x; val dy = b.y - a.y
        if (abs(dx) > 0.18f * settings.flickSens && abs(dx) > 1.8f * abs(dy)) {
            lastFlick = t; palmHist.clear(); holdPose = Pose.NONE
            val dir = (if (dx > 0) 1f else -1f) * (if (settings.flickInvert) -1f else 1f)
            out += Act.Swipe(0.5f, 0.5f, 0.7f * dir, 0f, 140)
            return true
        }
        return false
    }

    fun isPaused() = paused
    fun setPaused(p: Boolean) { paused = p; resetHand() }

    private fun resetHand() {
        left.reset(); right.reset(); pinchStart = -1; stroke.clear(); palmHist.clear()
        holdPose = Pose.NONE; scrollRefX = Float.NaN; scrollRefY = Float.NaN
    }

    private fun map(v: Float): Float {
        val m = settings.margin
        return ((v - m) / (1f - 2f * m)).coerceIn(0f, 1f)
    }

    fun update(h: Hand?, t: Long, out: MutableList<Act>): EngineState {
        if (h == null) {
            if (lostSince < 0) lostSince = t
            // El kisa sure kaybolursa (bulanik kare) hemen birakma
            if (t - lostSince > 250) {
                if (pinchStart >= 0 && stroke.size > 1) out += Act.Stroke(stroke.toList())
                resetHand(); fx.reset(); fy.reset()
            }
            return EngineState(false, cx, cy, Pose.NONE, if (paused) "paused" else "idle", 0f, paused)
        }
        lostSince = -1
        val pose = HandMath.pose(h)
        val flicked = !paused && pinchStart < 0 && flick(h, pose, t, out)
        if (flicked) return EngineState(true, cx, cy, pose, "flick", 0f, false)

        // ---- Basili tutma hareketleri (duraklat her zaman calisir) ----
        val holdable = pose == Pose.THUMBS_UP || (!paused && pose in setOf(Pose.OPEN, Pose.PEACE, Pose.THREE, Pose.PINKY, Pose.ROCK, Pose.THUMB_SIDE))
        var progress = 0f
        if (holdable && pinchStart < 0) {
            val ax = h[Lm.MIDDLE_MCP][0]; val ay = h[Lm.MIDDLE_MCP][1]
            // Tutma hareketi icin el sabit olmali; hareket ederse sayac bastan
            if (holdPose != pose || hypot(ax - holdAnchorX, ay - holdAnchorY) > 0.05f) {
                holdPose = pose; holdStart = t; holdAnchorX = ax; holdAnchorY = ay
            }
            val need = if (pose == Pose.THUMBS_UP) PAUSE_HOLD_MS else HOLD_MS
            progress = ((t - holdStart).toFloat() / need).coerceIn(0f, 1f)
            if (progress >= 1f && t - lastGlobal > COOLDOWN_MS) {
                lastGlobal = t; holdStart = t + 100_000 // bir kez tetikle
                when (pose) {
                    Pose.THUMBS_UP -> { paused = !paused; out += Act.PauseToggled; resetHand() }
                    Pose.OPEN, Pose.PEACE -> out += Act.Global(BACK)
                    Pose.THREE -> out += Act.Global(HOME)
                    Pose.PINKY -> out += Act.Global(RECENTS)
                    Pose.ROCK -> out += Act.Global(NOTIFICATIONS)
                    Pose.THUMB_SIDE -> out += Act.Screenshot
                    else -> {}
                }
                progress = 0f
            }
        } else holdPose = Pose.NONE

        if (paused) return EngineState(true, cx, cy, pose, "paused", progress, true)

        // ---- Imlec: isaret parmagi kok eklemi (pinch sirasinda zipla(ma)z) ----
        val a = h[Lm.INDEX_MCP]
        val tx = fx.filter(map(a[0]), t)
        val ty = fy.filter(map(a[1]), t)
        val pinchL = left.update(HandMath.pinch(h, Lm.INDEX_TIP))
        val pinchR = right.update(HandMath.pinch(h, Lm.MIDDLE_TIP)) && !pinchL

        // Pinch basinda ilk ~100ms imleci dondur (tik kaymasin)
        val freeze = pinchStart >= 0 && t - pinchStart < 100
        if (!freeze && (pose == Pose.POINT || pinchL || pose == Pose.OTHER)) { cx = tx; cy = ty }

        // Bas + orta artik bos (ekran goruntusu yan basparmaga tasindi)
        if (!pinchR) rightFired = false

        // ---- Bas + isaret: dokun / uzun bas / surukle ----
        if (pinchL) {
            if (pinchStart < 0) { pinchStart = t; stroke.clear() }
            stroke += TPoint(cx, cy, t)
            val dur = t - pinchStart
            val mode = if (dur < TAP_MAX_MS) "pinch" else "drag"
            return EngineState(true, cx, cy, pose, mode, (dur / 600f).coerceIn(0f, 1f), false)
        }
        if (pinchStart >= 0) {
            val dur = t - pinchStart
            val moved = stroke.isNotEmpty() && hypot(stroke.last().x - stroke.first().x, stroke.last().y - stroke.first().y) > 0.02f
            if (dur < TAP_MAX_MS && !moved) out += Act.Tap(stroke.first().x, stroke.first().y)
            else { stroke += TPoint(cx, cy, t); out += Act.Stroke(stroke.toList()) }
            pinchStart = -1; stroke.clear()
            return EngineState(true, cx, cy, pose, "tap", 0f, false)
        }

        // ---- V isareti: kaydir (dikey ve yatay) ----
        if (pose == Pose.PEACE) {
            val mx = h[Lm.MIDDLE_MCP][0]; val my = h[Lm.MIDDLE_MCP][1]
            if (scrollRefX.isNaN()) { scrollRefX = mx; scrollRefY = my }
            val dx = mx - scrollRefX; val dy = my - scrollRefY
            val th = 0.06f / settings.scrollSpeed
            if (abs(dy) > th || abs(dx) > th) {
                if (abs(dy) >= abs(dx)) out += Act.Swipe(0.5f, 0.5f, 0f, if (dy > 0) 0.35f else -0.35f)
                else out += Act.Swipe(0.5f, 0.5f, if (dx > 0) 0.5f else -0.5f, 0f)
                scrollRefX = mx; scrollRefY = my
                holdPose = Pose.NONE; progress = 0f // kaydirirken geri tetiklenmesin
            }
            return EngineState(true, cx, cy, pose, "scroll", progress, false)
        }
        scrollRefX = Float.NaN; scrollRefY = Float.NaN

        val mode = when (pose) { Pose.POINT -> "move"; Pose.FIST -> "idle"; else -> if (progress > 0) "hold" else "idle" }
        return EngineState(true, cx, cy, pose, mode, progress, false)
    }

}
