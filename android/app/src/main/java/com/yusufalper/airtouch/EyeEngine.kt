package com.yusufalper.airtouch

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Alper AirTouch Goz Modu: nereye bakiyorsan imlec orada.
 *
 *  - Sag goz kisa kirp (0.2-0.7 sn)     -> o noktaya tikla
 *  - Sag goz uzun kapali (>= 0.7 sn)    -> surukle: sol gozle tasi, sag gozu acinca birak
 *  - Sol goz kirp (0.2-1.2 sn)          -> geri
 *  - Imleci alt/ust kenarda tut          -> kaydir
 *  - Iki gozle dogal kirpma              -> hicbir sey (sayilmaz)
 *
 * Bakis: her gozde iris merkezi (5 iris noktasi ortalamasi) goz koselerine gore + bas yonu.
 * Kalibrasyon: 9 nokta, her karede ornek, aykiri ornek ayiklama, standartlastirilmis ozelliklerle
 * ridge regresyon (dogrusal ya da ikinci derece; nokta-disarida-birak hatasina gore secilir).
 * Iki goz, yalniz sag, yalniz sol icin ayri model (goz kirparken acik gozle takip surer).
 * Kalibrasyon kaydedilir; her acilista 1 noktali hizli merkezleme yapilir.
 */
/** Goz motorunun okudugu ayarlar (testte sahte ayarla calisir). */
interface EyeSettings {
    var eyeCal: String
    var eyeCalNeeded: Boolean
    val eyeCursor: String
    val eyeHeadGain: Float
    val eyeHGain: Float
    val eyeVGain: Float
    val eyeDeadzone: Float
    val eyeEdgeScroll: Boolean
    val eyeSwap: Boolean
}

class EyeEngine(private val settings: EyeSettings) {

    companion object {
        // Face Mesh (478 nokta). Indeksler goruntudeki konuma baglidir: 33/133 her zaman goruntunun SOLundaki goz.
        // Kare aynalandigi icin (ayna gibi) goruntunun solundaki goz = kisinin SOL gozu. A = sol, B = sag.
        // (1.11 ve oncesi bunu ters kabul ediyordu: sag goz kirpinca geri, sol goz kirpinca tik oluyordu.)
        const val NOSE = 1
        const val A_OUT = 33; const val A_IN = 133
        const val B_IN = 362; const val B_OUT = 263
        val IRIS_A = intArrayOf(468, 469, 470, 471, 472)
        val IRIS_B = intArrayOf(473, 474, 475, 476, 477)

        // Goz acikligi orani (EAR / kisinin acik goz seviyesi). Test verisi: acik ~1, asagi bakis ~0.55,
        // gulumseme ~0.8, kirpilan goz < 0.65, iki goz kapali ~0.15
        const val R_CLOSED = 0.38f   // iki goz da bunun altinda: kapali
        const val R_WINK = 0.70f     // kirpilan goz bunun altinda
        const val R_OPEN = 0.74f     // iki goz acik sayilmasi icin
        const val R_OTHER = 0.55f    // kirparken diger goz en az bu kadar acik (kirpan diger gozu de kisar)
        const val R_REL = 0.8f      // kirpilan / acik goz orani bunun altinda
        const val R_DIFF = 0.18f     // ve aradaki fark en az bu kadar
        const val YAW_EAR = 1.1f     // bas donunce kameraya yakin gozun EAR'i buyur: telafi katsayisi
        const val TAP_MIN = 150L; const val TAP_MAX = 700L; const val BACK_MAX = 1200L
        const val EDGE_HOLD = 1200L; const val EDGE_REPEAT = 900L

        const val INTRO_MS = 3000L; const val PT_MS = 1700L; const val PT_SKIP = 650L
        const val RESULT_MS = 2200L; const val CENTER_MS = 1600L; const val CENTER_SKIP = 600L
        val PTS = arrayOf(
            floatArrayOf(0.5f, 0.5f), floatArrayOf(0.1f, 0.08f), floatArrayOf(0.5f, 0.08f),
            floatArrayOf(0.9f, 0.08f), floatArrayOf(0.9f, 0.5f), floatArrayOf(0.9f, 0.92f),
            floatArrayOf(0.5f, 0.92f), floatArrayOf(0.1f, 0.92f), floatArrayOf(0.1f, 0.5f),
        )
        // ozellikler: iris x, iris y, bas x, bas y, goz kapagi acikligi (asagi bakinca kapak iner)
        const val NF = 5
        const val HEAD_GX = 3.6f; const val HEAD_GY = 5.0f
        val STD_FLOOR = floatArrayOf(0.02f, 0.015f, 0.06f, 0.06f, 0.03f)
        const val SWEEP = 9; const val SWEEP_MS = 5000L
        fun tgt(pt: Int): FloatArray = if (pt >= SWEEP) PTS[0] else PTS[pt]
        const val RECENTER_HOLD = 2000L
        const val SEL_BOTH = 0; const val SEL_A = 1; const val SEL_B = 2
    }

    // ------------------------------------------------------------ model
    /** Standartlastirilmis 5 ozellik [gx, gy, hx, hy, kapak] -> ekran (x, y). */
    class Model(val mean: FloatArray, val std: FloatArray, val wx: DoubleArray, val wy: DoubleArray, val quad: Boolean,
                var post: FloatArray = floatArrayOf(0f, 1f, 0f, 1f)) {
        fun phi(f: FloatArray): DoubleArray = basis(f, mean, std, quad)
        fun predictRaw(f: FloatArray): FloatArray {
            val p = phi(f); var x = 0.0; var y = 0.0
            for (i in p.indices) { x += wx[i] * p[i]; y += wy[i] * p[i] }
            return floatArrayOf(x.toFloat(), y.toFloat())
        }
        /** post: tahminleri ekranin tamamina yayan dogrusal genisletme (regresyon ortaya cekiyordu). */
        fun predict(f: FloatArray): FloatArray {
            val r = predictRaw(f)
            return floatArrayOf(post[0] + post[1] * r[0], post[2] + post[3] * r[1])
        }
        fun encode(): String = listOf(
            mean.joinToString(","), std.joinToString(","), wx.joinToString(","), wy.joinToString(","), if (quad) "1" else "0",
            post.joinToString(",")
        ).joinToString("/")
    }

    private fun decode(s: String): Model? = try {
        val p = s.split("/")
        Model(p[0].split(",").map { it.toFloat() }.toFloatArray(), p[1].split(",").map { it.toFloat() }.toFloatArray(),
            p[2].split(",").map { it.toDouble() }.toDoubleArray(), p[3].split(",").map { it.toDouble() }.toDoubleArray(), p[4] == "1",
            p[5].split(",").map { it.toFloat() }.toFloatArray())
    } catch (e: Exception) { null }

    private fun ridge(rows: List<DoubleArray>, v: List<Double>, lambda: Double): DoubleArray? {
        val n = rows[0].size
        val m = Array(n) { DoubleArray(n + 1) }
        for (k in rows.indices) {
            val r = rows[k]
            for (a in 0 until n) { for (b in 0 until n) m[a][b] += r[a] * r[b]; m[a][n] += r[a] * v[k] }
        }
        for (a in 1 until n) m[a][a] += lambda // sabit terim cezasiz
        for (c in 0 until n) {
            var p = c; for (rr in c until n) if (abs(m[rr][c]) > abs(m[p][c])) p = rr
            if (abs(m[p][c]) < 1e-12) return null
            val tmp = m[c]; m[c] = m[p]; m[p] = tmp
            for (rr in 0 until n) if (rr != c) {
                val k = m[rr][c] / m[c][c]; for (cc in c..n) m[rr][cc] -= k * m[c][cc]
            }
        }
        return DoubleArray(n) { m[it][n] / m[it][it] }
    }

    /** samples: her satir [nokta, a_gx, a_gy, b_gx, b_gy, hx, hy] */
    private fun feats(s: FloatArray, sel: Int): FloatArray = when (sel) {
        SEL_A -> floatArrayOf(s[1], s[2], s[5], s[6], s[7])
        SEL_B -> floatArrayOf(s[3], s[4], s[5], s[6], s[8])
        else -> floatArrayOf((s[1] + s[3]) / 2, (s[2] + s[4]) / 2, s[5], s[6], (s[7] + s[8]) / 2)
    }

    private fun train(rows: List<FloatArray>, sel: Int, quad: Boolean, skipPt: Int = -1): Model? {
        val use = rows.filter { it[0].toInt() != skipPt }
        if (use.size < 12) return null
        val f = use.map { feats(it, sel) }
        val mean = FloatArray(NF) { i -> f.map { it[i] }.average().toFloat() }
        // Taban: kalibrasyonda bas neredeyse hic oynamaz; kucuk std sonradan kafa egilince imleci ucururdu
        val std = FloatArray(NF) { i -> max(STD_FLOOR[i], sqrt(f.map { (it[i] - mean[i]) * (it[i] - mean[i]) }.average()).toFloat()) }
        val phi = f.map { basis(it, mean, std, quad) }
        val lam = 0.002 * use.size
        val wx = ridge(phi, use.map { tgt(it[0].toInt())[0].toDouble() }, lam) ?: return null
        val wy = ridge(phi, use.map { tgt(it[0].toInt())[1].toDouble() }, lam) ?: return null
        return Model(mean, std, wx, wy, quad)
    }

    /** Nokta-disarida-birak ortalama hatasi (ekran orani). */
    private fun looError(rows: List<FloatArray>, quad: Boolean): Float {
        var sum = 0f; var n = 0
        for (pt in PTS.indices) {
            val test = rows.filter { it[0].toInt() == pt }; if (test.isEmpty()) continue
            val m = train(rows, SEL_BOTH, quad, pt) ?: return 9f
            val px = test.map { m.predict(feats(it, SEL_BOTH)) }
            val mx = px.map { it[0] }.sorted()[px.size / 2]; val my = px.map { it[1] }.sorted()[px.size / 2]
            sum += hypot(mx - PTS[pt][0], my - PTS[pt][1]); n++
        }
        return if (n < 7) 9f else sum / n
    }

    // ------------------------------------------------------------ durum
    private val raw = Array(8) { OneEuro(1.5f, 0.6f) }
    private val fx = OneEuro(0.35f, 3f); private val fy = OneEuro(0.35f, 3f)
    private var paused = false
    private var cx = 0.5f; private var cy = 0.5f
    private val hist = ArrayDeque<TPoint>()
    private var models: Array<Model?> = arrayOfNulls(3)
    private var biasX = 0f; private var biasY = 0f
    private var rawY = 0.5f

    // Kalibrasyon akisi
    private var phase = "intro"      // intro, points, result, center, ready
    private var phaseT = 0L; private var lastT = -1L
    private var attempt = 0
    private val samples = ArrayList<FloatArray>()
    private val centerPred = ArrayList<FloatArray>()
    private var resultText = ""; private var resultOk = true

    // Gozler
    private var refA = -1f; private var refB = -1f; private var eyeFrames = 0
    private var ra = 1f; private var rb = 1f   // goz acikligi orani (1 = kisinin normal acik gozu)
    private var a = 0f; private var b = 0f     // kapaklik 0 acik .. 1 kapali (gosterim)
    private var closedSince = -1L
    private val histA = ArrayDeque<Float>(); private val histB = ArrayDeque<Float>()
    private var eyeState = "open"; private var eyeSince = 0L; private var fired = false
    private var dragging = false
    private var edgeSince = -1L; private var edgeLast = 0L

    init { load() }

    private fun load() {
        val s = settings.eyeCal
        val parts = if (s.isEmpty()) emptyList() else s.split(";")
        models = if (parts.size == 3) Array(3) { decode(parts[it]) } else arrayOfNulls(3)
        // 1.7.0 kaydi (std tabani yok) gecersiz: yeniden kalibre et
        val haveModel = models.all { it != null && it.mean.size == NF && it.post.size == 4 }
        phase = if (headMode() || (haveModel && !settings.eyeCalNeeded)) "center" else "intro"
        phaseT = 0L; attempt = 0; samples.clear(); centerPred.clear(); biasX = 0f; biasY = 0f
    }

    fun isPaused() = paused
    fun setPaused(p: Boolean) { paused = p }
    fun recalibrate() { load() }

    private fun ear(f: List<FloatArray>, o: Int, i: Int, up: IntArray, lo: IntArray): Float {
        val w = max(1e-4f, hypot(f[o][0] - f[i][0], f[o][1] - f[i][1]))
        var v = 0f
        for (k in up.indices) v += hypot(f[up[k]][0] - f[lo[k]][0], f[up[k]][1] - f[lo[k]][1])
        return v / up.size / w
    }

    private fun irisOffset(f: List<FloatArray>, iris: IntArray, o: Int, i: Int): FloatArray {
        var ix = 0f; var iy = 0f
        for (k in iris) { ix += f[k][0]; iy += f[k][1] }
        ix /= iris.size; iy /= iris.size
        val mx = (f[o][0] + f[i][0]) / 2; val my = (f[o][1] + f[i][1]) / 2
        val w = max(0.005f, hypot(f[o][0] - f[i][0], f[o][1] - f[i][1]))
        return floatArrayOf((ix - mx) / w, (iy - my) / w)
    }

    private fun refUpd(ref: Float, e: Float) = if (e > ref) ref + (e - ref) * 0.08f else ref - (ref - e) * 0.004f

    private fun resetEyes(out: MutableList<Act>) {
        if (dragging) out += Act.DragEnd(cx, cy)
        dragging = false; eyeState = "open"; fired = false; edgeSince = -1L; closedSince = -1L
        histA.clear(); histB.clear()
    }

    /** Bas modu (varsayilan): imlec bas donusunu izler, kirpmalar gozden. Saf bakis ayarda (deneysel). */
    private fun headMode() = settings.eyeCursor != "gaze"
    private var n0x = 0f; private var n0y = 0f
    private val hfx = OneEuro(1.0f, 6f); private val hfy = OneEuro(1.0f, 6f)

    private fun predict(feat: FloatArray, sel: Int): FloatArray? {
        if (headMode()) {
            val g = settings.eyeHeadGain
            val x = 0.5f + (feat[5] - n0x) * HEAD_GX * g
            val y = 0.5f + (feat[6] - n0y) * HEAD_GY * g
            rawY = y
            return floatArrayOf(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f))
        }
        val m = models[sel] ?: return null
        val p0 = m.predict(feats(feat, sel))
        val p = floatArrayOf(0.5f + (p0[0] - 0.5f) * settings.eyeHGain, 0.5f + (p0[1] - 0.5f) * settings.eyeVGain)
        rawY = p[1] + biasY
        return floatArrayOf((p[0] + biasX).coerceIn(0f, 1f), (p[1] + biasY).coerceIn(0f, 1f))
    }

    /** Nokta medyan tahminlerini hedeflere oturt: hedef = a + b * tahmin (her eksen), b 1..2.5 */
    private fun stretch(m: Model, rows: List<FloatArray>, sel: Int) {
        val px = ArrayList<Float>(); val py = ArrayList<Float>(); val tx = ArrayList<Float>(); val ty = ArrayList<Float>()
        for (pt in PTS.indices) {
            val pr = rows.filter { it[0].toInt() == pt }.map { m.predictRaw(feats(it, sel)) }
            if (pr.size < 3) continue
            px += pr.map { it[0] }.sorted()[pr.size / 2]; py += pr.map { it[1] }.sorted()[pr.size / 2]
            tx += PTS[pt][0]; ty += PTS[pt][1]
        }
        if (px.size < 6) return
        fun fit1(p: List<Float>, t: List<Float>): FloatArray {
            val mp = p.average().toFloat(); val mt = t.average().toFloat()
            var sxy = 0f; var sxx = 0f
            for (i in p.indices) { sxy += (p[i] - mp) * (t[i] - mt); sxx += (p[i] - mp) * (p[i] - mp) }
            val b = if (sxx < 1e-6f) 1f else (sxy / sxx).coerceIn(1f, 2.5f)
            return floatArrayOf(mt - b * mp, b)
        }
        val fx1 = fit1(px, tx); val fy1 = fit1(py, ty)
        m.post = floatArrayOf(fx1[0], fx1[1], fy1[0], fy1[1])
    }

    private fun finishPoints(): Boolean {
        // Aykiri ornekleri ayikla: her noktada iki goz bakisinin medyanindan uzak olanlar
        val clean = ArrayList<FloatArray>()
        for (pt in PTS.indices) {
            val s = samples.filter { it[0].toInt() == pt }; if (s.size < 4) continue
            val g = s.map { feats(it, SEL_BOTH) }
            val mx = g.map { it[0] }.sorted()[g.size / 2]; val my = g.map { it[1] }.sorted()[g.size / 2]
            val d = g.map { hypot(it[0] - mx, it[1] - my) }
            val mad = max(1e-3f, d.sorted()[d.size / 2])
            for (k in s.indices) if (d[k] <= 3f * mad) clean += s[k]
        }
        clean += samples.filter { it[0].toInt() == SWEEP } // bas cevirme ornekleri: bas hareketini telafi etmeyi ogretir
        val eLin = looError(clean, false); val eQuad = looError(clean, true)
        val quad = eQuad < eLin * 0.9f
        val err = min(eLin, eQuad)
        val m = Array(3) { train(clean, it, quad) }
        for (k in 0 until 3) m[k]?.let { stretch(it, clean, k) }
        val ok = m.all { it != null } && err < 0.12f
        if (m.all { it != null } && (ok || attempt >= 1)) {
            models = m; biasX = 0f; biasY = 0f
            settings.eyeCal = m.joinToString(";") { it!!.encode() }
            settings.eyeCalNeeded = false
        }
        val pct = (err * 100).toInt()
        val q = when { err < 0.05f -> "Mukemmel"; err < 0.08f -> "Cok iyi"; err < 0.12f -> "Iyi"; err < 0.18f -> "Orta"; else -> "Zayif" }
        resultOk = ok || (attempt >= 1 && models.all { it != null })
        resultText = if (err >= 9f) "Goz yeterince gorulmedi" else "Kalite: $q (hata %$pct)"
        return ok
    }

    private fun calib(title: String, text: String, x: Float = 0.5f, y: Float = 0.5f, p: Float = 0f, overall: Float = 0f, target: Boolean = false) =
        EngineState(true, x, y, mode = if (target) "calib" else "calibmsg", progress = p, text = text, title = title, overall = overall)

    /** f: aynalanmis yuz noktalari (0..1) ya da null. */
    @Suppress("UNUSED_PARAMETER")
    fun update(f: List<FloatArray>?, blinkA: Float, blinkB: Float, t: Long, out: MutableList<Act>): EngineState {
        val st = step(f, t, out)
        val sw = settings.eyeSwap
        val r = ((if (sw) a else b) * 100).toInt(); val l = ((if (sw) b else a) * 100).toInt()
        val dbg = if (f == null) "yuz yok" else "sag %$r sol %$l " + if (headMode()) "bas" else "goz"
        return st.copy(debug = dbg)
    }

    private fun step(f: List<FloatArray>?, t: Long, out: MutableList<Act>): EngineState {
        if (f == null || f.size < 478) {
            resetEyes(out); lastT = -1L; raw.forEach { it.reset() }
            val calibrating = phase != "ready"
            return EngineState(false, cx, cy, mode = if (calibrating) "calibmsg" else "idle", paused = paused,
                title = if (calibrating) "Goz kalibrasyonu" else "", text = if (paused) "" else "Yuzunu kameraya goster")
        }
        val dt = if (lastT < 0) 0L else min(100L, t - lastT); lastT = t
        if (paused) return EngineState(true, cx, cy, mode = "idle", paused = true)

        // ---- Bas yonu (gaze ve bas modu icin) ----
        val iod = max(0.02f, hypot(f[A_OUT][0] - f[B_OUT][0], f[A_OUT][1] - f[B_OUT][1]))
        val hx = (f[NOSE][0] - (f[A_OUT][0] + f[B_OUT][0]) / 2) / iod
        val hy = (f[NOSE][1] - (f[A_OUT][1] + f[B_OUT][1]) / 2) / iod

        // ---- Goz acikligi: her goz kendi acik seviyesine oranla ----
        val ea0 = ear(f, A_OUT, A_IN, intArrayOf(160, 159, 158), intArrayOf(144, 145, 153))
        val eb0 = ear(f, B_OUT, B_IN, intArrayOf(387, 386, 385), intArrayOf(373, 374, 380))
        // Bas yana donunce burnun dondugu taraftaki goz kameraya yaklasir, EAR'i buyur: telafi et
        val ea = if (hx < 0f) ea0 / (1f + YAW_EAR * -hx) else ea0
        val eb = if (hx > 0f) eb0 / (1f + YAW_EAR * hx) else eb0
        eyeFrames++
        if (refA < 0) { refA = ea; refB = eb }
        if (eyeFrames < 12) { refA = max(refA, ea); refB = max(refB, eb) }
        else {
            // Acik seviyesini sadece iki goz benzerken guncelle (kirparken tek goz seviyesi bozulmasin)
            val qa = ea / refA; val qb = eb / refB
            if (min(qa, qb) / max(1e-4f, max(qa, qb)) > 0.85f && min(qa, qb) > 0.6f) { refA = refUpd(refA, ea); refB = refUpd(refB, eb) }
        }
        // Gurultu: 3 karelik medyan (tek kare sicramalarini atar) + yumusatma
        histA.addLast(ea / max(1e-4f, refA)); histB.addLast(eb / max(1e-4f, refB))
        while (histA.size > 3) histA.removeFirst(); while (histB.size > 3) histB.removeFirst()
        ra = 0.5f * ra + 0.5f * histA.sorted()[histA.size / 2]; rb = 0.5f * rb + 0.5f * histB.sorted()[histB.size / 2]
        a = (1f - ra).coerceIn(0f, 1f); b = (1f - rb).coerceIn(0f, 1f)
        val swap = settings.eyeSwap
        val rR = if (swap) ra else rb; val rL = if (swap) rb else ra   // varsayilan: B = sag goz
        val closedNow = rR < R_CLOSED && rL < R_CLOSED
        // Imlec/kalibrasyon icin goz "kullanilabilir": kirpma ya da kapali degil (asagi bakinca kapak iner, sayilir)
        val bothOpen = rR > 0.45f && rL > 0.45f && min(rR, rL) > 0.75f * max(rR, rL)

        // ---- Bakis ozellikleri ----
        val ga = irisOffset(f, IRIS_A, A_OUT, A_IN); val gb = irisOffset(f, IRIS_B, B_OUT, B_IN)
        val rv = floatArrayOf(ga[0], ga[1], gb[0], gb[1], hx, hy, ra, rb)
        val sm = FloatArray(8) { raw[it].filter(rv[it], t) }
        val feat = floatArrayOf(0f, sm[0], sm[1], sm[2], sm[3], sm[4], sm[5], sm[6], sm[7])

        // ---- Kalibrasyon akisi ----
        if (phase != "ready") {
            phaseT += dt
            when (phase) {
                "intro" -> {
                    if (phaseT >= INTRO_MS) { phase = "points"; phaseT = 0; samples.clear() }
                    else {
                        val n = 3 - (phaseT / 1000).toInt()
                        return calib("Goz kalibrasyonu", "Telefonu sabit tut, basini oynatma.\nNoktalari sadece gozunle takip et.\n$n",
                            p = phaseT.toFloat() / INTRO_MS)
                    }
                }
                "points" -> {
                    val i = (phaseT / PT_MS).toInt()
                    if (i >= PTS.size) { phase = "sweep"; phaseT = 0 }
                    else {
                        val inPt = phaseT % PT_MS
                        if (inPt > PT_SKIP && bothOpen) { val s = feat.copyOf(); s[0] = i.toFloat(); samples += s }
                        return calib("Goz kalibrasyonu", "Noktaya bak  ${i + 1}/${PTS.size}", PTS[i][0], PTS[i][1],
                            p = inPt.toFloat() / PT_MS, overall = (i + inPt.toFloat() / PT_MS) / (PTS.size + 3), target = true)
                    }
                }
                "sweep" -> {
                    if (phaseT >= SWEEP_MS) {
                        val ok = finishPoints(); attempt++
                        phase = "result"; phaseT = 0
                        out += Act.Haptic(if (ok) 30 else 80)
                    } else {
                        if (phaseT > 500 && bothOpen) { val s = feat.copyOf(); s[0] = SWEEP.toFloat(); samples += s }
                        return calib("Son adim", "Noktaya bakmaya devam et,\nbasini yavasca saga-sola, yukari-asagi cevir",
                            p = phaseT.toFloat() / SWEEP_MS, overall = (PTS.size + 3f * phaseT / SWEEP_MS) / (PTS.size + 3), target = true)
                    }
                }
                "result" -> {
                    if (phaseT >= RESULT_MS) {
                        if (resultOk) { phase = "ready"; fx.reset(); fy.reset() }
                        else { phase = "points"; phaseT = 0; samples.clear() }
                    } else return calib("Kalibrasyon bitti", resultText + if (resultOk) "" else "\nTekrar ediliyor...", p = 1f, overall = 1f)
                }
                "center" -> {
                    if (phaseT >= CENTER_MS) {
                        if (headMode() && centerPred.size >= 5) {
                            n0x = centerPred.map { it[0] }.sorted()[centerPred.size / 2]
                            n0y = centerPred.map { it[1] }.sorted()[centerPred.size / 2]
                            cx = 0.5f; cy = 0.5f; hist.clear()
                        } else if (centerPred.size >= 5) {
                            val mx = centerPred.map { it[0] }.sorted()[centerPred.size / 2]
                            val my = centerPred.map { it[1] }.sorted()[centerPred.size / 2]
                            biasX = (0.5f - mx).coerceIn(-0.35f, 0.35f); biasY = (0.5f - my).coerceIn(-0.35f, 0.35f)
                        }
                        phase = "ready"; fx.reset(); fy.reset(); out += Act.Haptic(20)
                    } else {
                        if (headMode()) {
                            if (phaseT > CENTER_SKIP) centerPred += floatArrayOf(feat[5], feat[6])
                            return calib("Merkez", "Basini rahat tut, ortadaki noktaya bak",
                                p = phaseT.toFloat() / CENTER_MS, target = true)
                        }
                        if (phaseT > CENTER_SKIP && bothOpen) {
                            val m = models[SEL_BOTH]
                            if (m != null) centerPred += m.predict(feats(feat, SEL_BOTH))
                        }
                        return calib("Hizli merkezleme", "Ortadaki noktaya bak\n(Tam kalibrasyon: uygulamada 'Goz kalibrasyonu yap')",
                            p = phaseT.toFloat() / CENTER_MS, target = true)
                    }
                }
            }
            if (phase != "ready") return calib("Goz kalibrasyonu", "", p = 0f)
        }

        // ---- Goz durumu ----
        val st = when {
            closedNow -> "both"
            // Tek goz kirparken diger goz de biraz kisilir: mutlak degil oran onemli
            rR < R_WINK && rL > R_OTHER && rR < R_REL * rL && rL - rR > R_DIFF -> "winkR"
            rL < R_WINK && rR > R_OTHER && rL < R_REL * rR && rR - rL > R_DIFF -> "winkL"
            // Kirpma surerken kapali goz biraz aralansa da durumu koru (histerezis)
            eyeState == "winkR" && rR < 0.8f && rR < 0.85f * rL && rL > R_OTHER -> "winkR"
            eyeState == "winkL" && rL < 0.8f && rL < 0.85f * rR && rR > R_OTHER -> "winkL"
            eyeState == "both" && rR < 0.6f && rL < 0.6f -> "both"
            rR > R_OPEN && rL > R_OPEN -> "open"
            else -> "mid"   // asagi bakis, gulumseme, gecis: hicbir eylem yok
        }

        // ---- Imlec: iki goz acikken iki gozle, surukleme sirasinda acik gozle ----
        val sel = when {
            headMode() -> if (st == "both") -1 else SEL_BOTH
            bothOpen -> SEL_BOTH
            dragging && st == "winkR" -> if (swap) SEL_B else SEL_A // sag kapali: sol gozle takip
            else -> -1
        }
        if (sel >= 0) predict(feat, sel)?.let { p ->
            val hm = headMode()
            val nx = if (hm) hfx.filter(p[0], t) else fx.filter(p[0], t)
            val ny = if (hm) hfy.filter(p[1], t) else fy.filter(p[1], t)
            if (hypot(nx - cx, ny - cy) > (if (hm) 0.003f else settings.eyeDeadzone)) { cx = nx; cy = ny }
            if (bothOpen) { hist.addLast(TPoint(cx, cy, t)); while (hist.size > 20) hist.removeFirst() }
        }
        val stable = hist.lastOrNull { t - it.t > 180 } ?: hist.firstOrNull() ?: TPoint(cx, cy, t)

        var held = t - eyeSince
        if (st != eyeState && !(st == "mid" && eyeState != "open")) {
            when (eyeState) {
                "winkR" -> if (dragging) { out += Act.DragEnd(cx, cy); dragging = false }
                           else if (!fired && held in TAP_MIN..TAP_MAX) out += Act.Tap(stable.x, stable.y)
                "winkL" -> if (!fired && held in TAP_MIN..BACK_MAX) out += Act.Global(GestureEngine.BACK)
            }
            fired = eyeState == "both" // iki goz kapali -> tek goze gecis (dogal kirpma sonu) sayilmaz
            eyeState = st; eyeSince = t; held = 0
        }
        // Iki goz 2 sn kesintisiz kapali: hizli merkezleme (imlec kaydiysa)
        if (!closedNow) closedSince = -1L else if (closedSince < 0) closedSince = t
        if (eyeState == "both" && !fired && closedSince >= 0 && t - closedSince >= RECENTER_HOLD) {
            fired = true; out += Act.Haptic(40)
            phase = "center"; phaseT = 0; centerPred.clear()
            return calib("Hizli merkezleme", "Ortadaki noktaya bak", target = true)
        }
        // Sag goz uzun kapali: surukle basla
        if (eyeState == "winkR" && !fired && !dragging && held >= TAP_MAX) {
            out += Act.DragStart(stable.x, stable.y); out += Act.Haptic(35)
            dragging = true; cx = stable.x; cy = stable.y
        }

        if (dragging) {
            out += Act.DragMove(cx, cy)
            return EngineState(true, cx, cy, mode = "drag", text = "Surukle (sag gozu ac: birak)")
        }

        // ---- Kenarda bekle = kaydir ----
        // Sadece bilerek kenara bakinca: tahmin ekranin cok disindaysa (takip bozuk) kaydirma yok
        val edge = when {
            !settings.eyeEdgeScroll -> 0
            cy > 0.95f && rawY < 1.08f -> 1
            cy < 0.05f && rawY > -0.08f -> -1
            else -> 0
        }
        if (edge != 0 && bothOpen) {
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
            "winkR" -> EngineState(true, stable.x, stable.y, mode = "pinch", progress = min(1f, held.toFloat() / TAP_MAX),
                text = if (fired) "" else "Tikla / tut: surukle")
            "winkL" -> EngineState(true, stable.x, stable.y, mode = "hold", text = if (fired) "" else "Geri")
            else -> EngineState(true, cx, cy, mode = "move")
        }
    }
}

/** [1, z1..z4] (+ gx^2, gy^2, gx*gy) ; z = standartlastirilmis ozellik */
fun basis(f: FloatArray, mean: FloatArray, std: FloatArray, quad: Boolean): DoubleArray {
    val z = DoubleArray(f.size) { ((f[it] - mean[it]) / std[it]).toDouble() }
    val lin = doubleArrayOf(1.0) + z
    return if (quad) lin + doubleArrayOf(z[0] * z[0], z[1] * z[1], z[0] * z[1]) else lin
}
