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

enum class Pose { NONE, POINT, PEACE, THREE, OPEN, FIST, THUMBS_UP, THUMB_SIDE, PINKY, ROCK, MIDDLE, OTHER }

object HandMath {
    fun d(h: Hand, a: Int, b: Int) = hypot(h[a][0] - h[b][0], h[a][1] - h[b][1])
    fun palm(h: Hand) = max(0.03f, d(h, Lm.INDEX_MCP, Lm.PINKY_MCP))
    /** El yana donunce avuc genisligi kuculur; el boyu kuculmez. Pinch bununla olculur. */
    fun scale(h: Hand) = max(palm(h), 0.8f * d(h, Lm.WRIST, Lm.MIDDLE_MCP))
    fun pinch(h: Hand, tip: Int) = d(h, Lm.THUMB_TIP, tip) / scale(h)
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
            !i && m && !r && !p -> Pose.MIDDLE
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
    data class Stroke(val pts: List<TPoint>) : Act()             // (eski) kayitli yolu oynat
    data class DragStart(val x: Float, val y: Float) : Act()     // canli surukleme: parmak bas
    data class DragMove(val x: Float, val y: Float) : Act()
    data class DragEnd(val x: Float, val y: Float) : Act()
    data class Swipe(val x: Float, val y: Float, val dx: Float, val dy: Float, val ms: Long = 180) : Act() // kaydirma
    data class Global(val action: Int) : Act()
    object Screenshot : Act()
    object PauseToggled : Act()
    data class Haptic(val ms: Long) : Act()
    object StopApp : Act()
    /** Kullanicinin hareketlere atayabildigi ek eylemler (ses, medya, kilit, hizli ayarlar). */
    data class Command(val name: String) : Act()
}

/** Hareketlere atanabilen eylemler: anahtar -> ekranda gorunen ad. */
object PoseActions {
    val all = linkedMapOf(
        "back" to "Geri", "home" to "Ana ekran", "recents" to "Son uygulamalar",
        "notifications" to "Bildirim paneli", "quick" to "Hızlı ayarlar", "screenshot" to "Ekran görüntüsü",
        "lock" to "Ekranı kilitle", "volup" to "Sesi aç", "voldown" to "Sesi kıs", "media" to "Müzik oynat / durdur",
        "next" to "Sonraki şarkı", "stop" to "AirTouch'ı kapat", "off" to "Hiçbir şey yapma",
    )
    /** Atanabilen pozlar ve varsayilan eylemleri (basparmak yukari = duraklat, sabit). */
    val defaults = linkedMapOf(
        Pose.PEACE to "back", Pose.THREE to "home", Pose.PINKY to "recents",
        Pose.ROCK to "notifications", Pose.THUMB_SIDE to "screenshot", Pose.MIDDLE to "stop",
    )
    fun label(key: String) = all[key] ?: all.getValue("off")
}

data class EngineState(
    val hand: Boolean = false,
    val x: Float = 0.5f, val y: Float = 0.5f,
    val pose: Pose = Pose.NONE,
    val mode: String = "idle",
    val progress: Float = 0f,   // basili tutma hareketleri icin 0..1
    val paused: Boolean = false,
    val text: String = "",      // goz modu: imlec ustu yazi (bossa poz etiketi)
    val title: String = "",     // kalibrasyon ekrani basligi
    val debug: String = "",     // goz modu: kose HUD bilgisi
    val overall: Float = 0f,    // kalibrasyon toplam ilerleme
)

/** Poz titremesini suzer: ayni poz art arda N kare gorulmeden kabul edilmez. */
class PoseDebounce(private val need: Int = 4) {
    private var cand = Pose.NONE; private var count = 0
    var stable = Pose.NONE; private set
    fun update(p: Pose): Pose {
        if (p == cand) count++ else { cand = p; count = 1 }
        if (count >= need) stable = cand
        return stable
    }
    fun reset() { cand = Pose.NONE; count = 0; stable = Pose.NONE }
}

/** El motorunun okudugu ayarlar (testte sahte ayarla calisir). */
interface HandSettings {
    val margin: Float
    val scrollSpeed: Float
    val flickSens: Float
    val flickInvert: Boolean
    /** Pozun eylemi (PoseActions anahtari); varsayilan atama. */
    fun poseAction(p: Pose): String = PoseActions.defaults[p] ?: "off"
}

/** Kaynaktan bagimsiz hareket makinesi. Koordinatlar ekranin 0..1 araligi. */
class GestureEngine(private val settings: HandSettings) {
    companion object {
        const val TAP_MAX_MS = 280L
        const val HOLD_MS = 900L
        const val WARMUP_MS = 450L   // el yeni gorundu: bu surede hicbir eylem yok
        const val BACK_HOLD_MS = 1000L
        const val PAUSE_HOLD_MS = 1000L
        const val COOLDOWN_MS = 900L
        const val EDGE = 0.04f
        const val FAR_K = 4.6f       // uzak modda bolge genisligi = el boyu * FAR_K
        const val MIN_HAND = 0.022f  // bundan kucuk el (cok uzak) yok sayilir
        // AccessibilityService.GLOBAL_ACTION_* degerleri
        const val BACK = 1; const val HOME = 2; const val RECENTS = 3; const val NOTIFICATIONS = 4
        /** Atanan eylem anahtari -> Act (bos = hicbir sey). */
        fun poseAct(a: String): Act? = when (a) {
            "back" -> Act.Global(BACK)
            "home" -> Act.Global(HOME)
            "recents" -> Act.Global(RECENTS)
            "notifications" -> Act.Global(NOTIFICATIONS)
            "screenshot" -> Act.Screenshot
            "stop" -> Act.StopApp
            "off" -> null
            in PoseActions.all -> Act.Command(a)
            else -> null
        }
    }

    private val fx = OneEuro(0.7f, 5f)
    private val fy = OneEuro(0.7f, 5f)
    private val deb = PoseDebounce(5)
    private var handSince = -1L
    private var scrolledThisV = false
    private var lastScroll = 0L
    private var peaceLost = -1L
    private val left = Hysteresis(0.34f, 0.50f)
    private val right = Hysteresis(0.30f, 0.46f)
    private var cx = 0.5f; private var cy = 0.5f
    private var pinchStart = -1L
    private var dragging = false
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
    private fun flick(h: Hand, pose: Pose, raw: Pose, t: Long, out: MutableList<Act>): Boolean {
        val cx = (h[Lm.WRIST][0] + h[Lm.MIDDLE_MCP][0]) / 2f
        val cy = (h[Lm.WRIST][1] + h[Lm.MIDDLE_MCP][1]) / 2f
        if (pose == Pose.OPEN || (palmHist.isNotEmpty() && raw == Pose.OPEN)) palmHist.addLast(TPoint(cx, cy, t))
        while (palmHist.isNotEmpty() && t - palmHist.first().t > 380) palmHist.removeFirst()
        if (palmHist.size < 3 || t - lastFlick < 800) return false
        val a = palmHist.first(); val b = palmHist.last()
        val dx = b.x - a.x; val dy = b.y - a.y
        if (abs(dx) > 0.24f * settings.flickSens && abs(dx) > 2.2f * abs(dy)) {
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
        deb.reset(); scrolledThisV = false; peaceLost = -1
    }

    // ---- Imlec haritasi ----
    // Yakin el: kameranin orta bolgesi tum ekrana (eski davranis). Uzak el: kadrajda kucuk kaldigi icin
    // el boyuna gore kuculen, eli takip eden bir "touchpad" bolgesi; boylece uzaktan da tum ekran az hareketle gezilir.
    // Kenar payi: ekran kenarinin %4'u icin eli kadrajin kenarina kadar goturmek gerekmez (koseler kolay).
    private var handSize = -1f
    private var ancX = 0.5f; private var ancY = 0.44f

    private fun edge(v: Float) = ((v - EDGE) / (1f - 2f * EDGE)).coerceIn(0f, 1f)

    private fun mapXY(px: Float, py: Float): FloatArray {
        val m = settings.margin
        val wNear = 1f - 2f * m
        val top = m * 1.1f; val bottom = 1f - m * 1.8f   // ust: isaret parmagi kadrajdan tasmadan ust kenara ulasilsin
        val hNear = bottom - top
        val w = (handSize * FAR_K).coerceIn(0.2f, wNear)
        if (w >= wNear - 1e-4f) {
            ancX = 0.5f; ancY = (top + bottom) / 2
            return floatArrayOf(edge((px - m) / wNear), edge((py - top) / hNear))
        }
        val h = w * hNear / wNear
        // Bolge eli takip eder: el bolgenin disina cikarsa bolge el ile birlikte kayar (imlec kenarda kalir)
        if (px < ancX - w / 2) ancX = px + w / 2 else if (px > ancX + w / 2) ancX = px - w / 2
        if (py < ancY - h / 2) ancY = py + h / 2 else if (py > ancY + h / 2) ancY = py - h / 2
        return floatArrayOf(edge((px - (ancX - w / 2)) / w), edge((py - (ancY - h / 2)) / h))
    }

    fun update(h: Hand?, t: Long, out: MutableList<Act>): EngineState {
        if (h == null) {
            if (lostSince < 0) lostSince = t
            // El kisa sure kaybolursa (bulanik kare) hemen birakma
            if (t - lostSince > 250) {
                if (dragging) out += Act.DragEnd(cx, cy)
                dragging = false
                resetHand(); fx.reset(); fy.reset(); handSince = -1; handSize = -1f
            }
            return EngineState(false, cx, cy, Pose.NONE, if (paused) "paused" else "idle", 0f, paused)
        }
        lostSince = -1
        if (handSince < 0) handSince = t
        val raw = HandMath.pose(h)
        // El boyu (donmeye dayanikli), yumusatilmis: uzak modun bolge genisligi buna bagli
        val hs = HandMath.scale(h)
        handSize = if (handSize < 0) hs else handSize + (hs - handSize) * 0.08f
        // Cok kucuk el ya da bilek/isaret/basparmak kadrajin disinda: eylem yok (kenarda diger parmaklar tasabilir)
        val key = intArrayOf(Lm.WRIST, Lm.THUMB_TIP, Lm.INDEX_MCP, Lm.INDEX_TIP, Lm.MIDDLE_TIP)
        val inFrame = key.all { h[it][0] in -0.02f..1.02f && h[it][1] in -0.02f..1.02f } && HandMath.palm(h) > MIN_HAND
        if (t - handSince < WARMUP_MS || !inFrame) {
            deb.update(Pose.NONE); holdPose = Pose.NONE
            if (pinchStart < 0) {
                val a0 = h[Lm.INDEX_MCP]; val q0 = mapXY(a0[0], a0[1]); cx = fx.filter(q0[0], t); cy = fy.filter(q0[1], t)
                return EngineState(true, cx, cy, Pose.NONE, if (paused) "paused" else "idle", 0f, paused)
            }
        }
        val pose = deb.update(raw)
        val flicked = !paused && pinchStart < 0 && flick(h, pose, raw, t, out)
        if (flicked) return EngineState(true, cx, cy, pose, "flick", 0f, false)

        // ---- Basili tutma hareketleri (duraklat her zaman calisir) ----
        val holdable = pose == Pose.THUMBS_UP || pose == Pose.MIDDLE || (!paused && pose in setOf(Pose.PEACE, Pose.THREE, Pose.PINKY, Pose.ROCK, Pose.THUMB_SIDE))
        var progress = 0f
        if (holdable && pinchStart < 0 && !(pose == Pose.PEACE && scrolledThisV)) {
            val ax = h[Lm.MIDDLE_MCP][0]; val ay = h[Lm.MIDDLE_MCP][1]
            // Tutma hareketi icin el sabit olmali; hareket ederse sayac bastan
            if (holdPose != pose || hypot(ax - holdAnchorX, ay - holdAnchorY) > 0.035f) {
                holdPose = pose; holdStart = t; holdAnchorX = ax; holdAnchorY = ay
            }
            val need = when (pose) { Pose.THUMBS_UP -> PAUSE_HOLD_MS; Pose.PEACE -> BACK_HOLD_MS; else -> HOLD_MS }
            progress = ((t - holdStart).toFloat() / need).coerceIn(0f, 1f)
            if (progress >= 1f && t - lastGlobal > COOLDOWN_MS) {
                lastGlobal = t; holdStart = t + 100_000 // bir kez tetikle
                when (pose) {
                    Pose.THUMBS_UP -> { paused = !paused; out += Act.PauseToggled; resetHand() }
                    else -> poseAct(settings.poseAction(pose))?.let { out += it }
                }
                progress = 0f
            }
        } else holdPose = Pose.NONE

        if (paused) return EngineState(true, cx, cy, pose, "paused", progress, true)

        // ---- Imlec: isaret parmagi kok eklemi (pinch sirasinda zipla(ma)z) ----
        val a = h[Lm.INDEX_MCP]
        val q = mapXY(a[0], a[1])
        val tx = fx.filter(q[0], t)
        val ty = fy.filter(q[1], t)
        val pinchL = left.update(HandMath.pinch(h, Lm.INDEX_TIP))
        val pinchR = right.update(HandMath.pinch(h, Lm.MIDDLE_TIP)) && !pinchL

        // Pinch basinda ilk ~100ms imleci dondur (tik kaymasin)
        val freeze = pinchStart >= 0 && t - pinchStart < 100
        if (!freeze && (raw == Pose.POINT || pinchL || raw == Pose.OTHER)) { cx = tx; cy = ty }

        // Bas + orta artik bos (ekran goruntusu yan basparmaga tasindi)
        if (!pinchR) rightFired = false

        // ---- Bas + isaret: dokun / uzun bas / surukle ----
        if (pinchL) {
            if (pinchStart < 0) { pinchStart = t; stroke.clear(); dragging = false }
            stroke += TPoint(cx, cy, t)
            val dur = t - pinchStart
            val f = stroke.first()
            val moved = hypot(cx - f.x, cy - f.y) > 0.025f
            // Canli surukleme: parmak ekrana basili kalir ve elle birlikte hareket eder
            if (!dragging && (dur >= TAP_MAX_MS || moved)) {
                dragging = true; out += Act.DragStart(f.x, f.y)
            }
            if (dragging) out += Act.DragMove(cx, cy)
            val mode = if (dragging) "drag" else "pinch"
            return EngineState(true, cx, cy, pose, mode, (dur / 600f).coerceIn(0f, 1f), false)
        }
        if (pinchStart >= 0) {
            if (dragging) out += Act.DragEnd(cx, cy)
            else out += Act.Tap(stroke.first().x, stroke.first().y)
            pinchStart = -1; stroke.clear(); dragging = false
            return EngineState(true, cx, cy, pose, "tap", 0f, false)
        }

        // ---- V isareti: joystick kaydirma. Elin V'ye girdigi nokta merkez; asagi in = sayfa asagi, yukari = yukari ----
        if (pose == Pose.PEACE) {
            peaceLost = -1
            val my = h[Lm.MIDDLE_MCP][1]
            if (scrollRefY.isNaN()) { scrollRefY = my; scrolledThisV = false }
            val off = my - scrollRefY
            val dz = 0.045f
            if (abs(off) > dz) {
                val strength = ((abs(off) - dz) / 0.12f).coerceIn(0f, 1f)
                val interval = (520 - 340 * strength * settings.scrollSpeed.coerceAtMost(1.5f)).toLong().coerceAtLeast(140)
                if (t - lastScroll > interval) {
                    lastScroll = t
                    // el asagi -> icerik asagi (parmak yukari kaydirir)
                    out += Act.Swipe(0.5f, if (off > 0) 0.62f else 0.38f, 0f, if (off > 0) -0.3f else 0.3f, 200)
                }
                scrolledThisV = true; holdPose = Pose.NONE; progress = 0f
            }
            return EngineState(true, cx, cy, pose, "scroll", if (scrolledThisV) 0f else progress, false)
        }
        if (!scrollRefY.isNaN()) {
            if (peaceLost < 0) peaceLost = t
            if (t - peaceLost > 300) { scrollRefX = Float.NaN; scrollRefY = Float.NaN; scrolledThisV = false; peaceLost = -1 }
        }

        val mode = when (pose) { Pose.POINT -> "move"; Pose.FIST -> "idle"; else -> if (progress > 0) "hold" else "idle" }
        return EngineState(true, cx, cy, pose, mode, progress, false)
    }

}
