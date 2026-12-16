package com.yusufalper.airtouch

import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Ekran koordinatlarinda (piksel) bir hedef kutusu: dugme, simge, metin kutusu ya da izgara hucresi. */
data class SnapBox(val l: Float, val t: Float, val r: Float, val b: Float) {
    val cx get() = (l + r) / 2
    val cy get() = (t + b) / 2
    val w get() = r - l
    val h get() = b - t
    val area get() = max(0f, w) * max(0f, h)
    fun contains(x: Float, y: Float) = x >= l && x <= r && y >= t && y <= b
    /** Noktanin kutuya uzakligi (icindeyse 0). */
    fun dist(x: Float, y: Float): Float {
        val dx = max(0f, max(l - x, x - r)); val dy = max(0f, max(t - y, y - b))
        return hypot(dx, dy)
    }
    fun quad(i: Int): SnapBox {
        val mx = cx; val my = cy
        return when (i) {
            0 -> SnapBox(l, t, mx, my)
            1 -> SnapBox(mx, t, r, my)
            2 -> SnapBox(l, my, mx, b)
            else -> SnapBox(mx, my, r, b)
        }
    }
}

/** Secicinin servise soyledigi is. */
sealed class SnapOut {
    object None : SnapOut()
    /** Hedef dugmeye tikla (ACTION_CLICK, olmazsa merkezine dokun). */
    data class Click(val box: SnapBox) : SnapOut()
    /** Izgaranin son seviyesi: bu noktaya dokun. */
    data class Tap(val x: Float, val y: Float) : SnapOut()
    /** Izgara bir seviye yakinlasti. */
    object Zoom : SnapOut()
    /** Izgara basa dondu. */
    object Reset : SnapOut()
    /** Arka arkaya ikinci kirpma: yok sayildi (cift tik olmasin). */
    object Ignored : SnapOut()
}

/**
 * Goz modu "dugmeye yapis": kaba bakis noktasi (birkac cm hata) en yakin tiklanabilir ogeye baglanir.
 * Android'den bagimsiz saf sinif (birim testleri bunu dogrudan calistirir). Tum koordinatlar ekran pikseli, zaman ms.
 *
 *  - Hedef puani = kutuya uzaklik + CENTER_W * merkeze uzaklik (buyuk kutu kenari yakinsa da secilebilir,
 *    ic ice kutularda kucuk olan kazanir).
 *  - Histerezis: yeni hedef ancak acikca daha yakinsa (HYS_DP ve %20) ve bu SWITCH_MS boyunca surerse secilir.
 *  - Yakinda (MAX_DP) hedef yoksa ya da hep izgara secildiyse: 2x2 izgara. Bakis ceyregi secer, kirpma o ceyrege
 *    yakinlasir (en fazla LEVELS seviye), son seviyede ceyregin merkezine dokunulur.
 *  - Izgarada hizli ikinci kirpma, yuz kaybolmasi (AWAY_MS) ya da bolge disina uzun bakis (OUT_MS) basa dondurur.
 *  - Bekleme (dwell) acikken ayni hedefte dwellMs durmak = kirpma.
 */
class SnapSelector(var w: Float, var h: Float, private val dp: Float, var dwellMs: Long = 0L, var gridOnly: Boolean = false) {

    companion object {
        const val SWITCH_MS = 200L
        const val GRID_ENTER_MS = 300L
        const val DOUBLE_MS = 600L
        const val AWAY_MS = 800L
        const val OUT_MS = 1500L
        const val LEVELS = 3
        const val CENTER_W = 0.3f
        const val MAX_DP = 72f
        const val HYS_DP = 12f
        const val TRACK_DP = 24f
        const val MAX_AREA = 0.25f
    }

    var targets: List<SnapBox> = emptyList(); private set
    /** "target" ya da "grid". */
    var mode = "target"; private set
    var current: SnapBox? = null; private set
    var region = SnapBox(0f, 0f, w, h); private set
    var level = 1; private set
    var quad = -1; private set
    /** Bekleme ilerlemesi 0..1 (dwell kapaliysa 0). */
    var progress = 0f; private set
    /** Hedef degisimi sayaci (test: titreme olcumu). */
    var switches = 0; private set

    private val maxDist get() = MAX_DP * dp
    private val hys get() = HYS_DP * dp
    private var pendT0 = -1L
    private var farSince = -1L
    private var nearSince = -1L
    private var curT0 = 0L
    private var dwellFired = false
    private var quadPend = -1; private var quadPendT0 = -1L
    private var outSince = -1L
    private var lostSince = -1L
    private var lastWinkT = -10_000L
    private var lastClickT = -10_000L
    private var lastX = w / 2; private var lastY = h / 2

    /** Ekranda vurgulanacak kutu: hedef modunda dugme, izgarada secili ceyrek. */
    fun highlight(): SnapBox? = if (mode == "grid") (if (quad >= 0) region.quad(quad) else null) else current

    fun resize(nw: Float, nh: Float) {
        if (nw == w && nh == h) return
        w = nw; h = nh; resetGrid(); current = null
    }

    /** Yeni hedef listesi (pencere icerigi degisti). Ekrana kirpilir, cok buyuk / bos kutular atilir. */
    fun setTargets(list: List<SnapBox>) {
        val maxA = w * h * MAX_AREA
        targets = list.map { SnapBox(max(0f, it.l), max(0f, it.t), min(w, it.r), min(h, it.b)) }
            .filter { it.w >= 1f && it.h >= 1f && it.area <= maxA }.distinct()
        val c = current ?: return
        if (c in targets) return
        // Kucuk kaydirma / yeniden cizim: ayni boyutta, yakin merkezli kutuyu izlemeye devam et
        val tr = TRACK_DP * dp
        val m = targets.filter { kotlin.math.abs(it.w - c.w) < 2f * dp && kotlin.math.abs(it.h - c.h) < 2f * dp }
            .minByOrNull { hypot(it.cx - c.cx, it.cy - c.cy) }
        current = if (m != null && hypot(m.cx - c.cx, m.cy - c.cy) <= tr) m else null
        if (current == null) { pendT0 = -1L; progress = 0f }
    }

    fun score(b: SnapBox, x: Float, y: Float) = b.dist(x, y) + CENTER_W * hypot(b.cx - x, b.cy - y)

    fun best(x: Float, y: Float): SnapBox? = targets.minByOrNull { score(it, x, y) }

    /**
     * Her kare: bakis noktasi. frozen = kirpma / surukleme / kaydirma suruyor (secim degismez, bekleme ilerlemez).
     * Bekleme dolarsa Click / Zoom / Tap dondurur.
     */
    fun update(x: Float, y: Float, t: Long, frozen: Boolean = false): SnapOut {
        lostSince = -1L
        if (frozen) { curT0 = t; quadPendT0 = if (quadPend >= 0) t else -1L; progress = 0f; return SnapOut.None }
        lastX = x; lastY = y
        if (mode == "grid") return gridUpdate(x, y, t)
        val b = best(x, y)
        val near = b != null && b.dist(x, y) <= maxDist
        val cur = current
        if (gridOnly || (!near && (cur == null || cur.dist(x, y) > maxDist))) {
            if (farSince < 0) farSince = t
            if (gridOnly || t - farSince >= GRID_ENTER_MS) { enterGrid(t); return gridUpdate(x, y, t) }
        } else farSince = -1L
        if (cur == null) {
            if (near) select(b!!, t)
        } else if (b != null && b != cur && near) {
            val cs = score(cur, x, y); val bs = score(b, x, y)
            if (bs + hys < cs && bs < 0.8f * cs) {
                if (pendT0 < 0) pendT0 = t
                if (t - pendT0 >= SWITCH_MS) select(b, t)
            } else pendT0 = -1L
        } else pendT0 = -1L
        val c = current ?: run { progress = 0f; return SnapOut.None }
        if (dwellMs <= 0L || dwellFired) { progress = 0f; return SnapOut.None }
        progress = min(1f, (t - curT0).toFloat() / dwellMs)
        if (t - curT0 >= dwellMs) { dwellFired = true; progress = 0f; lastClickT = t; return SnapOut.Click(c) }
        return SnapOut.None
    }

    private fun select(b: SnapBox, t: Long) {
        if (current != null && current != b) switches++
        current = b; curT0 = t; dwellFired = false; pendT0 = -1L
    }

    private fun quadOf(x: Float, y: Float): Int = (if (x >= region.cx) 1 else 0) + (if (y >= region.cy) 2 else 0)

    private fun enterGrid(t: Long) {
        mode = "grid"; resetGrid(); current = null; pendT0 = -1L; farSince = -1L; nearSince = -1L; curT0 = t
    }

    private fun resetGrid() {
        region = SnapBox(0f, 0f, w, h); level = 1; quad = -1; quadPend = -1; quadPendT0 = -1L; outSince = -1L; progress = 0f
    }

    private fun gridUpdate(x: Float, y: Float, t: Long): SnapOut {
        // Seviye 1'de yakinda dugme belirirse hedef moduna don
        if (level == 1 && !gridOnly) {
            val b = best(x, y)
            if (b != null && b.dist(x, y) <= maxDist) {
                if (nearSince < 0) nearSince = t
                if (t - nearSince >= GRID_ENTER_MS) {
                    mode = "target"; resetGrid(); nearSince = -1L; select(b, t); return SnapOut.None
                }
            } else nearSince = -1L
        }
        // Bolgenin disina uzun bakis: basa don
        if (level > 1) {
            val mx = region.w * 0.1f; val my = region.h * 0.1f
            val inside = x >= region.l - mx && x <= region.r + mx && y >= region.t - my && y <= region.b + my
            if (!inside) {
                if (outSince < 0) outSince = t
                if (t - outSince >= OUT_MS) { resetGrid(); return SnapOut.Reset }
            } else outSince = -1L
        }
        val q = quadOf(x, y)
        if (quad < 0) { quad = q; curT0 = t; quadPend = -1; quadPendT0 = -1L }
        else if (q != quad) {
            if (q != quadPend) { quadPend = q; quadPendT0 = t }
            if (t - quadPendT0 >= SWITCH_MS) { quad = q; curT0 = t; quadPend = -1; quadPendT0 = -1L }
        } else { quadPend = -1; quadPendT0 = -1L }
        if (dwellMs <= 0L) { progress = 0f; return SnapOut.None }
        progress = min(1f, (t - curT0).toFloat() / dwellMs)
        if (t - curT0 >= dwellMs) { progress = 0f; return gridSelect(t) }
        return SnapOut.None
    }

    private fun gridSelect(t: Long): SnapOut {
        if (quad < 0) return SnapOut.None
        val cell = region.quad(quad)
        if (level < LEVELS) {
            region = cell; level++; outSince = -1L; quadPend = -1; quadPendT0 = -1L
            quad = quadOf(lastX, lastY); curT0 = t
            return SnapOut.Zoom
        }
        resetGrid(); curT0 = t; lastClickT = t
        return SnapOut.Tap(cell.cx, cell.cy)
    }

    /** Sag goz kirpma (EyeEngine Act.Tap). */
    fun wink(t: Long): SnapOut {
        val dbl = t - lastWinkT < DOUBLE_MS; lastWinkT = t
        if (mode == "grid") {
            if (dbl) {
                if (level > 1) { resetGrid(); curT0 = t; return SnapOut.Reset }
                if (t - lastClickT < DOUBLE_MS) return SnapOut.Ignored
            }
            return gridSelect(t)
        }
        val c = current ?: return SnapOut.None
        if (dbl && t - lastClickT < DOUBLE_MS) return SnapOut.Ignored
        lastClickT = t; dwellFired = true; progress = 0f
        return SnapOut.Click(c)
    }

    /** Yuz gorunmuyor: AWAY_MS sonra izgara basa doner, hedef birakilir. */
    fun faceLost(t: Long): SnapOut {
        if (lostSince < 0) { lostSince = t; return SnapOut.None }
        if (t - lostSince < AWAY_MS) return SnapOut.None
        val had = level > 1 || current != null
        resetGrid(); current = null; pendT0 = -1L; progress = 0f
        if (mode == "grid" && !gridOnly) mode = "target"
        return if (had) SnapOut.Reset else SnapOut.None
    }
}
