package com.yusufalper.airtouch

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Sadece gozle kontrol (Alper AirTouch Goz Modu).
 *
 * Imlec: bas yonu (burun ucunun goz koselerine gore yeri) + goz bebegi (iris) kaymasi.
 * Telefonun tutulusu her seferinde degistigi icin her baslangicta 5 noktali kalibrasyon yapilir
 * (ekranda cikan noktaya bak) ve sinyal -> ekran dogrusal olarak oturtulur (en kucuk kareler).
 *
 * Hareketler:
 *  - Iki gozu bilerek kirp (0.25-1.2 sn kapali)  -> imlecin oldugu yere dokun (uygulama/sekme acar)
 *  - Iki gozu 2 sn kapali tut                      -> Geri
 *  - Tek gozu kirp (0.25-1.2 sn)                   -> surukle BASLAT / BIRAK (arada bakisla tasinir)
 *  - Surukleme sirasinda iki goz kirpmak da birakir
 *  - Imleci ekranin alt/ust kenarinda 0.6 sn tut    -> asagi/yukari kaydir (tuttukca devam)
 * Dogal goz kirpma (~0.1-0.2 sn) sayilmaz.
 */
class EyeEngine(private val settings: Settings) {

    companion object {
        // Yuz agi noktalari (MediaPipe Face Mesh, 478 nokta, iris dahil)
        const val NOSE = 1
        const val EYE_A_OUT = 33; const val EYE_A_IN = 133; const val IRIS_A = 468
        const val EYE_B_IN = 362; const val EYE_B_OUT = 263; const val IRIS_B = 473

        const val CLOSED = 0.50f; const val OPEN = 0.30f; const val DIFF = 0.30f
        const val BLINK_MIN = 250L; const val BLINK_MAX = 1200L; const val BACK_HOLD = 2000L
        const val EDGE_HOLD = 600L; const val EDGE_REPEAT = 700L
        const val CAL_STEP = 1600L; const val CAL_SKIP = 600L // her noktada ilk 0.6 sn goz yerlessin
        val CAL_PTS = arrayOf(
            floatArrayOf(0.5f, 0.5f), floatArrayOf(0.12f, 0.1f), floatArrayOf(0.88f, 0.1f),
            floatArrayOf(0.88f, 0.9f), floatArrayOf(0.12f, 0.9f), floatArrayOf(0.5f, 0.5f),
        )
    }

    private val fx = OneEuro(0.5f, 1.5f); private val fy = OneEuro(0.5f, 1.5f)
    private val sxF = OneEuro(1.2f, 0.8f); private val syF = OneEuro(1.2f, 0.8f)
    private var paused = false
    private var cx = 0.5f; private var cy = 0.5f
    private val hist = ArrayDeque<TPoint>()

    // Kalibrasyon
    private var calStart = -1L
    private val calSamples = Array(CAL_PTS.size) { ArrayList<FloatArray>() }
    private var mapX = floatArrayOf(0.5f, 3f, 0f) // ekranX = a0 + a1*sx + a2*sy
    private var mapY = floatArrayOf(0.5f, 0f, 3f)
    private var calibrated = false
    private var calFails = 0

    // Goz kirpma
    private var refA = -1f; private var refB = -1f // goz acikken EAR (ust zarf, kisiye/aciya uyar)
    private var l = 0f; private var r = 0f
    private var eyeState = "open"; private var eyeSince = 0L; private var fired = false
    private var dragging = false
    private var edgeSince = -1L; private var edgeLast = 0L
    private var faceSeen = -1L

    fun isPaused() = paused
    fun setPaused(p: Boolean) { paused = p }
    fun recalibrate() { calStart = -1L; calibrated = false; calFails = 0 }

    private fun ear(f: List<FloatArray>, o: Int, i: Int, up: IntArray, lo: IntArray): Float {
        val w = max(1e-4f, hypot(f[o][0] - f[i][0], f[o][1] - f[i][1]))
        var v = 0f
        for (k in up.indices) v += hypot(f[up[k]][0] - f[lo[k]][0], f[up[k]][1] - f[lo[k]][1])
        return v / up.size / w
    }

    /** Bas+iris sinyali (ham, olceksiz). */
    private fun signal(f: List<FloatArray>): FloatArray {
        fun mid(a: Int, b: Int) = floatArrayOf((f[a][0] + f[b][0]) / 2, (f[a][1] + f[b][1]) / 2)
        val iod = max(0.02f, hypot(f[EYE_A_OUT][0] - f[EYE_B_OUT][0], f[EYE_A_OUT][1] - f[EYE_B_OUT][1]))
        val eyes = mid(EYE_A_OUT, EYE_B_OUT)
        // Bas yonu: burun ucu goz hattinin ortasina gore (yuz kaysa da degismez, donunce degisir)
        val hx = (f[NOSE][0] - eyes[0]) / iod
        val hy = (f[NOSE][1] - eyes[1]) / iod
        // Iris: her gozde goz bebegi, goz koselerinin ortasina gore
        val ca = mid(EYE_A_OUT, EYE_A_IN); val cb = mid(EYE_B_IN, EYE_B_OUT)
        val wa = max(0.005f, hypot(f[EYE_A_OUT][0] - f[EYE_A_IN][0], f[EYE_A_OUT][1] - f[EYE_A_IN][1]))
        val wb = max(0.005f, hypot(f[EYE_B_OUT][0] - f[EYE_B_IN][0], f[EYE_B_OUT][1] - f[EYE_B_IN][1]))
        val gx = ((f[IRIS_A][0] - ca[0]) / wa + (f[IRIS_B][0] - cb[0]) / wb) / 2
        val gy = ((f[IRIS_A][1] - ca[1]) / wa + (f[IRIS_B][1] - cb[1]) / wb) / 2
        val k = settings.irisWeight
        return floatArrayOf(hx + k * gx, hy + k * gy)
    }

    /** 3 bilinmeyenli en kucuk kareler: v = a0 + a1*sx + a2*sy */
    private fun fit(s: List<FloatArray>, v: List<Float>): FloatArray? {
        val m = Array(3) { DoubleArray(4) }
        for (i in s.indices) {
            val row = doubleArrayOf(1.0, s[i][0].toDouble(), s[i][1].toDouble())
            for (a in 0..2) { for (b in 0..2) m[a][b] += row[a] * row[b]; m[a][3] += row[a] * v[i] }
        }
        for (c in 0..2) { // Gauss eleme
            var p = c; for (rr in c..2) if (abs(m[rr][c]) > abs(m[p][c])) p = rr
            if (abs(m[p][c]) < 1e-9) return null
            val t = m[c]; m[c] = m[p]; m[p] = t
            for (rr in 0..2) if (rr != c) {
                val k = m[rr][c] / m[c][c]; for (cc in c..3) m[rr][cc] -= k * m[c][cc]
            }
        }
        return FloatArray(3) { (m[it][3] / m[it][it]).toFloat() }
    }

    private fun finishCalibration() {
        val s = ArrayList<FloatArray>(); val vx = ArrayList<Float>(); val vy = ArrayList<Float>()
        for (i in CAL_PTS.indices) {
            val smp = calSamples[i]; if (smp.size < 3) continue
            val med = floatArrayOf(smp.map { it[0] }.sorted()[smp.size / 2], smp.map { it[1] }.sorted()[smp.size / 2])
            s += med; vx += CAL_PTS[i][0]; vy += CAL_PTS[i][1]
        }
        val ax = if (s.size >= 4) fit(s, vx) else null
        val ay = if (s.size >= 4) fit(s, vy) else null
        // Gecerli mi? Kalibrasyon noktalari tahminle 0.15'ten yakin olmali
        var ok = ax != null && ay != null
        if (ok) for (k in s.indices) {
            val px = ax!![0] + ax[1] * s[k][0] + ax[2] * s[k][1]
            val py = ay!![0] + ay[1] * s[k][0] + ay[2] * s[k][1]
            if (hypot(px - vx[k], py - vy[k]) > 0.2f) ok = false
        }
        if (!ok) { calFails++; calStart = -1L; if (calFails < 3) return }
        if (ax != null && ay != null && (ok || calFails >= 3)) { mapX = ax; mapY = ay }
        calibrated = true
        fx.reset(); fy.reset()
    }

    private fun resetEyes(out: MutableList<Act>) {
        if (dragging) out += Act.DragEnd(cx, cy)
        dragging = false; eyeState = "open"; fired = false; edgeSince = -1L
    }

    /** f: aynalanmis yuz noktalari (0..1) ya da null; blinkA/B: 0 acik..1 kapali. */
    fun update(f: List<FloatArray>?, blinkA: Float, blinkB: Float, t: Long, out: MutableList<Act>): EngineState {
        if (f == null || f.size < 478) {
            resetEyes(out); faceSeen = -1L; sxF.reset(); syF.reset()
            return EngineState(false, cx, cy, mode = "idle", paused = paused,
                text = if (calibrated || paused) "" else "Yuzunu kameraya goster")
        }
        if (faceSeen < 0) faceSeen = t
        if (paused) return EngineState(true, cx, cy, mode = "idle", paused = true)

        // Goz kapakligi: goz kapagi acikligi (EAR) / kisinin acik goz seviyesi.
        // Telefona asagi bakinca goz zaten biraz kisilir; acik seviye buna uyar (blendshape bunu kapali saniyordu).
        val ea = ear(f, EYE_A_OUT, EYE_A_IN, intArrayOf(160, 159, 158), intArrayOf(144, 145, 153))
        val eb = ear(f, EYE_B_OUT, EYE_B_IN, intArrayOf(387, 386, 385), intArrayOf(373, 374, 380))
        if (refA < 0) { refA = ea; refB = eb }
        refA = if (ea > refA) refA + (ea - refA) * 0.3f else refA - (refA - ea) * 0.004f
        refB = if (eb > refB) refB + (eb - refB) * 0.3f else refB - (refB - eb) * 0.004f
        fun closed(e: Float, ref: Float) = ((0.85f - e / max(1e-4f, ref)) / 0.45f).coerceIn(0f, 1f)
        val la = closed(ea, refA); val rb = closed(eb, refB)
        l = 0.5f * l + 0.5f * la; r = 0.5f * r + 0.5f * rb
        val eyesOpen = l < OPEN && r < OPEN

        val raw = signal(f)
        val sx = sxF.filter(raw[0], t); val sy = syF.filter(raw[1], t)

        // ---- Kalibrasyon ----
        if (!calibrated) {
            if (t - faceSeen < 500) return EngineState(true, 0.5f, 0.5f, mode = "calib", text = "Hazirlan...")
            if (calStart < 0) { calStart = t; calSamples.forEach { it.clear() } }
            val i = ((t - calStart) / CAL_STEP).toInt()
            if (i >= CAL_PTS.size) {
                finishCalibration()
                if (!calibrated) return EngineState(true, 0.5f, 0.5f, mode = "calib", text = "Olmadi, tekrar: noktalara bak")
                out += Act.Haptic(30)
            }
            else {
                val inStep = (t - calStart) % CAL_STEP
                if (inStep > CAL_SKIP && min(l, r) < CLOSED) calSamples[i] += floatArrayOf(sx, sy)
                val p = CAL_PTS[i]
                return EngineState(true, p[0], p[1], mode = "calib", progress = inStep.toFloat() / CAL_STEP,
                    text = (if (calFails > 0) "Tekrar: " else "") + "Noktaya bak (${i + 1}/${CAL_PTS.size})")
            }
        }

        // ---- Imlec (gozler aciksa guncellenir, kirparken donar) ----
        if (eyesOpen) {
            val tx = (mapX[0] + mapX[1] * sx + mapX[2] * sy).coerceIn(0f, 1f)
            val ty = (mapY[0] + mapY[1] * sx + mapY[2] * sy).coerceIn(0f, 1f)
            val nx = fx.filter(tx, t); val ny = fy.filter(ty, t)
            // Olu bolge: bakis titremesini yut
            if (hypot(nx - cx, ny - cy) > settings.eyeDeadzone) { cx = nx; cy = ny }
            hist.addLast(TPoint(cx, cy, t)); while (hist.size > 20) hist.removeFirst()
        }
        // Kapanmaya baslamadan onceki konum (kirpma imleci kaydirmasin)
        val stable = hist.lastOrNull { t - it.t > 180 } ?: hist.firstOrNull() ?: TPoint(cx, cy, t)

        // ---- Goz durumu ----
        val st = when {
            l > CLOSED && r > CLOSED -> "both"
            l > CLOSED && r < OPEN && l - r > DIFF -> "wink"
            r > CLOSED && l < OPEN && r - l > DIFF -> "wink"
            eyesOpen -> "open"
            else -> if (eyeState == "open") "mid" else eyeState
        }
        var held = t - eyeSince
        if (st != eyeState) {
            if (st == "open" || st == "mid") {
                if (!fired && held in BLINK_MIN..BLINK_MAX) {
                    when (eyeState) {
                        "both" -> if (dragging) { out += Act.DragEnd(stable.x, stable.y); dragging = false }
                                  else out += Act.Tap(stable.x, stable.y)
                        "wink" -> if (dragging) { out += Act.DragEnd(stable.x, stable.y); dragging = false }
                                  else { out += Act.DragStart(stable.x, stable.y); dragging = true }
                    }
                }
            }
            if (!(eyeState == "both" && st == "mid") && !(eyeState == "wink" && st == "mid")) {
                fired = eyeState == "both" && st == "wink" // iki gozden tek goze gecis kirpma sayilmaz
                eyeState = st; eyeSince = t; held = 0
            }
        }
        if (eyeState == "both" && !fired && held >= BACK_HOLD) {
            if (dragging) { out += Act.DragEnd(stable.x, stable.y); dragging = false }
            out += Act.Global(GestureEngine.BACK); fired = true
        }

        if (dragging) {
            if (eyesOpen) out += Act.DragMove(cx, cy)
            return EngineState(true, cx, cy, mode = "drag", text = "Surukle (tek goz kirp: birak)")
        }

        // ---- Kenarda bekle = kaydir ----
        val edge = when { cy > 0.93f -> 1; cy < 0.07f -> -1; else -> 0 }
        if (edge != 0 && eyesOpen) {
            if (edgeSince < 0) edgeSince = t
            if (t - edgeSince > EDGE_HOLD && t - edgeLast > EDGE_REPEAT) {
                edgeLast = t
                out += Act.Swipe(0.5f, if (edge > 0) 0.62f else 0.38f, 0f, if (edge > 0) -0.3f else 0.3f, 220)
            }
            return EngineState(true, cx, cy, mode = "scroll",
                progress = min(1f, (t - edgeSince).toFloat() / EDGE_HOLD), text = if (edge > 0) "Asagi" else "Yukari")
        }
        edgeSince = -1L

        return when (eyeState) {
            "both" -> EngineState(true, stable.x, stable.y, mode = "hold",
                progress = min(1f, held.toFloat() / BACK_HOLD),
                text = if (held < BLINK_MAX) "Ac (goz ac)" else "Geri")
            "wink" -> EngineState(true, stable.x, stable.y, mode = "pinch", text = "Tut")
            else -> EngineState(true, cx, cy, mode = "move")
        }
    }
}
