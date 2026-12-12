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

        // Goz acikligi orani (EAR / kisinin acik goz seviyesi). Test verisi: acik ~1, asagi bakis ~0.55-0.7
        // (iki goz esit inmeyebilir), gulumseme ~0.8, tam kirpilan goz ~0.15-0.3, yarim kirpma ~0.6 (sayilmaz)
        const val R_CLOSED = 0.38f   // iki goz da bunun altinda: kapali
        const val R_WINK = 0.55f     // kirpilan goz bunun altinda
        const val R_OPEN = 0.74f     // iki goz acik sayilmasi icin
        const val R_OTHER = 0.55f    // kirparken diger goz en az bu kadar acik (kirpan diger gozu de kisar)
        const val R_REL = 0.72f      // kirpilan / acik goz orani bunun altinda
        const val R_DIFF = 0.22f     // ve aradaki fark en az bu kadar
        const val YAW_EAR = 1.1f     // bas donunce kameraya yakin gozun EAR'i buyur: telafi katsayisi
        const val TAP_MIN = 150L; const val TAP_MAX = 700L; const val BACK_MAX = 1200L
        const val EDGE_HOLD = 1200L; const val EDGE_REPEAT = 900L

        const val INTRO_MS = 3000L; const val PT_MS = 1700L; const val PT_SKIP = 650L
        const val RESULT_MS = 2200L; const val CENTER_MS = 1600L; const val CENTER_SKIP = 600L
        // Merkez + 4 kenar ortasi + tekrar merkez. (Kose noktalari denendi: kose bakisinda ozellikler zayif/tutarsiz,
        // y eksenini bozuyordu. Koselere kenar bolgesi + esneme ile ulasiliyor.)
        val PTS = arrayOf(
            floatArrayOf(0.5f, 0.5f), floatArrayOf(0.5f, 0.05f), floatArrayOf(0.95f, 0.5f),
            floatArrayOf(0.5f, 0.95f), floatArrayOf(0.05f, 0.5f), floatArrayOf(0.5f, 0.5f),
        )
        // Kenar bolgesi: tahmin 0.04'ten kucuk / 0.96'dan buyukse tam kenar (koseye ulasmak kolay olsun)
        const val EDGE_IN = 0.04f
        // Sakkad (bakis sicramasi): pencere disina tutarli olarak en az bu kadar sure bakilirsa yeni noktaya atla.
        // Kare sayisi degil sure: FPS artinca tek-iki karelik gurultu sicramasi imleci kacirmasin.
        const val SAC_MS = 30L
        const val CORNER_W = 0.5
        fun isCorner(pt: Int) = false
        // Bakis ozellikleri (eksen basina ayri model):
        //  X: iris x (goz koselerine gore), MediaPipe bakis x (eyeLookIn/Out), bas x
        //  Y: iris y, MediaPipe bakis y (eyeLookUp/Down), goz kapagi acikligi (asagi bakinca iner), bas y
        const val HEAD_GX = 3.6f; const val HEAD_GY = 5.0f
        val FLOOR_X = floatArrayOf(0.02f, 0.08f, 0.05f)
        val FLOOR_Y = floatArrayOf(0.012f, 0.06f, 0.05f, 0.05f)
        const val SWEEP = 6; const val SWEEP_MS = 3500L
        // Sabitleme: bakis bir noktada dururken imlec titremez (son ~0.45 sn ortalamasi);
        // SACCADE'den uzaga 2 kare ust uste bakilirsa imlec aninda oraya atlar
        const val FIX_MS = 600L; const val SACCADE = 0.11f  // sabitleme penceresi zamana bagli: FPS artinca titreme artmasin
        const val NRAW = 12
        fun tgt(pt: Int): FloatArray = if (pt >= SWEEP) PTS[0] else PTS[pt]
        const val RECENTER_HOLD = 2000L
        const val SEL_BOTH = 0; const val SEL_A = 1; const val SEL_B = 2
    }

    // ------------------------------------------------------------ model
    /** Tek eksen: standartlastirilmis ozellikler -> ekran orani (ridge, dogrusal). */
    class Axis(val mean: FloatArray, val std: FloatArray, val w: DoubleArray) {
        fun predict(f: FloatArray): Float {
            var v = w[0]
            for (i in f.indices) v += w[i + 1] * ((f[i] - mean[i]) / std[i])
            return v.toFloat()
        }
        fun encode() = mean.joinToString(",") + "/" + std.joinToString(",") + "/" + w.joinToString(",")
    }

    class Model(val ax: Axis, val ay: Axis, var post: FloatArray = floatArrayOf(0f, 1f, 0f, 1f)) {
        fun predictRaw(fx: FloatArray, fy: FloatArray) = floatArrayOf(ax.predict(fx), ay.predict(fy))
        fun predict(fx: FloatArray, fy: FloatArray): FloatArray {
            val r = predictRaw(fx, fy)
            return floatArrayOf(post[0] + post[1] * r[0], post[2] + post[3] * r[1])
        }
        fun encode() = ax.encode() + "|" + ay.encode() + "|" + post.joinToString(",")
    }

    private fun decodeAxis(s: String): Axis {
        val p = s.split("/")
        return Axis(p[0].split(",").map { it.toFloat() }.toFloatArray(), p[1].split(",").map { it.toFloat() }.toFloatArray(),
            p[2].split(",").map { it.toDouble() }.toDoubleArray())
    }

    private fun decode(s: String): Model? = try {
        val p = s.split("|")
        val m = Model(decodeAxis(p[0]), decodeAxis(p[1]), p[2].split(",").map { it.toFloat() }.toFloatArray())
        if (m.ax.mean.size == 3 && m.ay.mean.size == 4 && m.post.size == 4) m else null
    } catch (e: Exception) { null }

    private fun ridge(rows: List<DoubleArray>, v: List<Double>, wts: List<Double>, lambda: Double): DoubleArray? {
        val n = rows[0].size
        val m = Array(n) { DoubleArray(n + 1) }
        for (k in rows.indices) {
            val r = rows[k]; val wk = wts[k]
            for (a in 0 until n) { for (b in 0 until n) m[a][b] += wk * r[a] * r[b]; m[a][n] += wk * r[a] * v[k] }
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

    /** samples: [nokta, a_ix, a_iy, b_ix, b_iy, hx, hy, ra, rb, a_bx, a_by, b_bx, b_by] */
    private fun fX(s: FloatArray, sel: Int): FloatArray = when (sel) {
        SEL_A -> floatArrayOf(s[1], s[9], s[5])
        SEL_B -> floatArrayOf(s[3], s[11], s[5])
        else -> floatArrayOf((s[1] + s[3]) / 2, (s[9] + s[11]) / 2, s[5])
    }
    private fun fY(s: FloatArray, sel: Int): FloatArray = when (sel) {
        SEL_A -> floatArrayOf(s[2], s[10], s[7], s[6])
        SEL_B -> floatArrayOf(s[4], s[12], s[8], s[6])
        else -> floatArrayOf((s[2] + s[4]) / 2, (s[10] + s[12]) / 2, (s[7] + s[8]) / 2, s[6])
    }

    /** Bir noktanin orneklerinin ozellik bazinda medyani (tek bir satir; gurultu ve kacamak bakislar elenir). */
    private fun median(rows: List<FloatArray>): FloatArray {
        val n = rows[0].size
        return FloatArray(n) { i -> rows.map { it[i] }.sorted()[rows.size / 2] }
    }

    /** Kalibrasyon satirlari: her nokta icin medyan satir (agirlik 1) + bas cevirme ornekleri (toplam agirlik ~2 nokta). */
    private class CalRow(val s: FloatArray, val tx: Float, val ty: Float, val w: Double, val pt: Int)

    private fun calRows(samples: List<FloatArray>, skip: Set<Int>): List<CalRow> {
        val rows = ArrayList<CalRow>()
        for (pt in PTS.indices) {
            if (pt in skip) continue
            val s = samples.filter { it[0].toInt() == pt }
            if (s.size < 4) continue
            rows += CalRow(median(s), PTS[pt][0], PTS[pt][1], if (isCorner(pt)) CORNER_W else 1.0, pt)
        }
        val sw = samples.filter { it[0].toInt() == SWEEP }
        if (sw.size >= 6) {
            // bas cevrilirken merkeze bakmaya devam: modele bas hareketini telafi etmeyi ogretir
            val k = max(1, sw.size / 8)
            val pick = sw.filterIndexed { i, _ -> i % k == 0 }
            for (r in pick) rows += CalRow(r, PTS[0][0], PTS[0][1], 2.0 / pick.size, SWEEP)
        }
        return rows
    }

    private fun fitAxis(rows: List<CalRow>, sel: Int, isX: Boolean): Axis? {
        if (rows.count { it.pt != SWEEP } < 4) return null
        val f = rows.map { if (isX) fX(it.s, sel) else fY(it.s, sel) }
        val floor = if (isX) FLOOR_X else FLOOR_Y
        val n = floor.size
        val pts = f.indices.filter { rows[it].pt != SWEEP }
        val mean = FloatArray(n) { i -> pts.map { f[it][i] }.average().toFloat() }
        val std = FloatArray(n) { i -> max(floor[i], sqrt(pts.map { (f[it][i] - mean[i]) * (f[it][i] - mean[i]) }.average()).toFloat()) }
        val phi = f.map { r -> DoubleArray(n + 1) { if (it == 0) 1.0 else ((r[it - 1] - mean[it - 1]) / std[it - 1]).toDouble() } }
        val w = ridge(phi, rows.map { (if (isX) it.tx else it.ty).toDouble() }, rows.map { it.w }, 0.15) ?: return null
        return Axis(mean, std, w)
    }

    private fun fit(rows: List<CalRow>, sel: Int): Model? {
        val ax = fitAxis(rows, sel, true) ?: return null
        val ay = fitAxis(rows, sel, false) ?: return null
        return Model(ax, ay)
    }

    private fun ptErr(m: Model, r: CalRow, sel: Int): Float {
        val p = m.predict(fX(r.s, sel), fY(r.s, sel)); return hypot(p[0] - r.tx, p[1] - r.ty)
    }

    /**
     * Kalite: noktalarin tahmin hatasi + her noktada bakisin ne kadar oynadigi (gurultu / dikkat).
     * (Az nokta oldugu icin nokta-disarida-birak anlamsiz: kenar noktasi atilinca eksen tasinamaz.)
     */
    private fun calError(m: Model, rows: List<CalRow>): Float {
        val pr = rows.filter { it.pt != SWEEP && !isCorner(it.pt) }
        if (pr.size < 4) return 9f
        var fitErr = 0f; for (r in pr) fitErr += ptErr(m, r, SEL_BOTH); fitErr /= pr.size
        var spread = 0f; var n = 0
        for (pt in PTS.indices) {
            if (isCorner(pt)) continue
            val s = samples.filter { it[0].toInt() == pt }; if (s.size < 4) continue
            val p = s.map { m.predict(fX(it, SEL_BOTH), fY(it, SEL_BOTH)) }
            val mx = p.map { it[0] }.sorted()[p.size / 2]; val my = p.map { it[1] }.sorted()[p.size / 2]
            spread += p.map { hypot(it[0] - mx, it[1] - my) }.sorted()[p.size / 2]; n++
        }
        return fitErr + if (n > 0) spread / n else 0f
    }

    // ------------------------------------------------------------ durum
    private val raw = Array(NRAW) { OneEuro(1.5f, 0.6f) }
    var lastCalErr = 9f; private set
    var lastCalSkip = 0; private set
    // Sabitleme (fiksasyon) filtresi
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
    private var lastOpenT = 0L
    private var settleUntil = 0L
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
        val haveModel = models.all { it != null }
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
        resetFix()
        histA.clear(); histB.clear()
    }

    /** Bas modu (varsayilan): imlec bas donusunu izler, kirpmalar gozden. Saf bakis ayarda (deneysel). */
    private fun headMode() = settings.eyeCursor != "gaze"
    private var n0x = 0f; private var n0y = 0f
    private val hfx = OneEuro(1.0f, 6f); private val hfy = OneEuro(1.0f, 6f)

    // Sadece dis bantta esnet (orta bolge aynen kalir, titreme artmaz): [EDGE_IN, 0.12] -> [0, 0.12]
    private fun edge(v: Float): Float = when {
        v < 0.12f -> ((v - EDGE_IN) / (0.12f - EDGE_IN) * 0.12f).coerceAtLeast(0f)
        v > 0.88f -> (1f - (1f - v - EDGE_IN) / (0.12f - EDGE_IN) * 0.12f).coerceAtMost(1f)
        else -> v
    }

    private fun predict(feat: FloatArray, sel: Int): FloatArray? {
        if (headMode()) {
            val g = settings.eyeHeadGain
            val x = 0.5f + (feat[5] - n0x) * HEAD_GX * g
            val y = 0.5f + (feat[6] - n0y) * HEAD_GY * g
            rawY = y
            return floatArrayOf(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f))
        }
        val m = models[sel] ?: return null
        val p0 = m.predict(fX(feat, sel), fY(feat, sel))
        val p = floatArrayOf(0.5f + (p0[0] - 0.5f) * settings.eyeHGain, 0.5f + (p0[1] - 0.5f) * settings.eyeVGain)
        rawY = p[1] + biasY
        return floatArrayOf(edge(p[0] + biasX), edge(p[1] + biasY))
    }

    /**
     * Fiksasyon kilidi: imlec bakilan yere kilitlenir ve orada DURUR (gercek kamerada tahmin yavasca dalgalanir,
     * ortalamayi takip etmek imleci surekli oynatir). Son 250 ms'nin medyani kilitten esik kadar uzaklasip
     * orada kalirsa (sakkad) kilit yeni noktaya atlar. Esik ve bekleme suresi olculen gurultuyle buyur.
     */
    private val recent = ArrayDeque<FloatArray>(); private val recentT = ArrayDeque<Long>()
    private var lockX = -1f; private var lockY = -1f; private var lockT0 = 0L; private var lockN = 0
    private var pendT0 = 0L; private var lastFixT = 0L
    /** Ortalama ornek sapmasi (ogrenilen gurultu). */
    private var noise = 0.03f
    private fun sacThr() = (noise * 3f).coerceIn(SACCADE, 0.3f)
    /** Gurultu artinca sicramayi onaylamak icin daha uzun bekle (temiz goruntude 30 ms, cok gurultulude 200 ms). */
    private fun sacMs() = (SAC_MS + ((noise - 0.02f) * 4000f).toLong()).coerceIn(SAC_MS, 200L)

    private fun resetFix() { recent.clear(); recentT.clear(); lockX = -1f; pendT0 = 0L; noise = 0.03f }

    private fun medOf(fromT: Long): FloatArray {
        val xs = ArrayList<Float>(); val ys = ArrayList<Float>()
        for (i in recent.indices) if (recentT[i] >= fromT) { xs += recent[i][0]; ys += recent[i][1] }
        xs.sort(); ys.sort()
        return floatArrayOf(xs[xs.size / 2], ys[ys.size / 2])
    }

    private fun relock(x: Float, y: Float, t: Long) { lockX = x; lockY = y; lockT0 = t; lockN = 1; pendT0 = 0L }

    private fun fixation(p: FloatArray, t: Long): FloatArray {
        val gap = t - lastFixT > 150; lastFixT = t
        recent.addLast(p); recentT.addLast(t)
        while (recent.size > 2 && t - recentT.first() > 250) { recent.removeFirst(); recentT.removeFirst() }
        if (lockX < 0f) { relock(p[0], p[1], t); return floatArrayOf(lockX, lockY) }
        val dRaw = hypot(p[0] - lockX, p[1] - lockY)
        if (pendT0 == 0L) noise += (min(dRaw, 0.3f) - noise) * 0.03f
        val thr = sacThr()
        // Cok buyuk sicrama ya da kare boslugu sonrasi uzak bakis: hemen gec (gurultu bu kadar sicramaz)
        if (dRaw > max(0.25f, thr * 2.5f) || (gap && dRaw > thr)) {
            recent.clear(); recentT.clear(); recent.addLast(p); recentT.addLast(t)
            relock(p[0], p[1], t); return floatArrayOf(lockX, lockY)
        }
        val c = medOf(0L)
        if (hypot(c[0] - lockX, c[1] - lockY) > thr) {
            if (pendT0 == 0L) pendT0 = t
            if (t - pendT0 >= sacMs()) {
                val q = medOf(pendT0)
                while (recentT.isNotEmpty() && recentT.first() < pendT0) { recent.removeFirst(); recentT.removeFirst() }
                relock(q[0], q[1], t)
            }
            return floatArrayOf(lockX, lockY)
        }
        pendT0 = 0L
        // Yeni kilidin ilk FIX_MS'i: goz yerine oturuyor, kilit orneklerin ortalamasina iner; sonra cok yavas duzeltme
        if (t - lockT0 < FIX_MS) {
            lockN++; val a = max(1f / lockN, 0.12f)  // rampa (goz yerine otururken) takip edilsin
            lockX += (p[0] - lockX) * a; lockY += (p[1] - lockY) * a
        } else {
            lockX += (c[0] - lockX) * 0.02f; lockY += (c[1] - lockY) * 0.02f
        }
        return floatArrayOf(lockX, lockY)
    }

    /** Nokta tahminlerini hedeflere oturt: hedef = a + b * tahmin (her eksen), b 1..2.5 (ridge ortaya ceker) */
    private fun stretch(m: Model, rows: List<CalRow>, sel: Int) {
        val pr = rows.filter { it.pt != SWEEP }
        if (pr.size < 5) return
        val p = pr.map { m.predictRaw(fX(it.s, sel), fY(it.s, sel)) }
        fun fit1(pp: List<Float>, t: List<Float>): FloatArray {
            val mp = pp.average().toFloat(); val mt = t.average().toFloat()
            var sxy = 0f; var sxx = 0f
            for (i in pp.indices) { sxy += (pp[i] - mp) * (t[i] - mt); sxx += (pp[i] - mp) * (pp[i] - mp) }
            val b = if (sxx < 1e-6f) 1f else (sxy / sxx).coerceIn(1f, 2.5f)
            return floatArrayOf(mt - b * mp, b)
        }
        val a = fit1(p.map { it[0] }, pr.map { it.tx }); val b = fit1(p.map { it[1] }, pr.map { it.ty })
        m.post = floatArrayOf(a[0], a[1], b[0], b[1])
    }

    private fun finishPoints(): Boolean {
        // Saglam kalibrasyon: kotu bakilan (dikkat dagilan) bir noktayi at; merkezler asla
        val skip = HashSet<Int>()
        repeat(1) {
            val rows = calRows(samples, skip)
            val m = fit(rows, SEL_BOTH) ?: return@repeat
            stretch(m, rows, SEL_BOTH)
            val errs = rows.filter { it.pt != SWEEP && it.pt != 0 && it.pt != PTS.size - 1 }.map { it.pt to ptErr(m, it, SEL_BOTH) }
            if (errs.size < 4) return@repeat
            val med = errs.map { it.second }.sorted()[errs.size / 2]
            val worst = errs.maxByOrNull { it.second }!!
            if (worst.second > max(0.15f, 2.5f * med)) skip += worst.first
        }
        val rows = calRows(samples, skip)
        val m = Array(3) { fit(rows, it) }
        for (k in 0 until 3) m[k]?.let { stretch(it, rows, k) }
        val err = m[SEL_BOTH]?.let { calError(it, rows) } ?: 9f
        val ok = m.all { it != null } && err < 0.15f
        if (m.all { it != null } && (ok || attempt >= 1)) {
            models = m; biasX = 0f; biasY = 0f
            settings.eyeCal = m.joinToString(";") { it!!.encode() }
            settings.eyeCalNeeded = false
        }
        lastCalErr = err; lastCalSkip = skip.size
        val pct = (err * 100).toInt()
        val q = when { err < 0.06f -> "Mükemmel"; err < 0.09f -> "Çok iyi"; err < 0.12f -> "İyi"; err < 0.18f -> "Orta"; else -> "Zayıf" }
        resultOk = ok || (attempt >= 1 && models.all { it != null })
        resultText = if (err >= 9f) "Göz yeterince görülmedi" else "Kalite: $q (hata %$pct)"
        return ok
    }

    private fun calib(title: String, text: String, x: Float = 0.5f, y: Float = 0.5f, p: Float = 0f, overall: Float = 0f, target: Boolean = false) =
        EngineState(true, x, y, mode = if (target) "calib" else "calibmsg", progress = p, text = text, title = title, overall = overall)

    /** f: aynalanmis yuz noktalari (0..1) ya da null. */
    /**
     * bs: MediaPipe bakis blendshape'leri [inR, outR, upR, downR, inL, outL, upL, downL] (MediaPipe adlandirmasi;
     * aynali karede "Right" = goruntunun solundaki goz = A, "Left" = B) ya da null.
     */
    fun update(f: List<FloatArray>?, bs: FloatArray?, t: Long, out: MutableList<Act>): EngineState {
        val st = step(f, bs, t, out)
        val sw = settings.eyeSwap
        val r = ((if (sw) a else b) * 100).toInt(); val l = ((if (sw) b else a) * 100).toInt()
        val dbg = if (f == null) "yuz yok" else "sag %$r sol %$l " + if (headMode()) "bas" else "goz"
        return st.copy(debug = dbg)
    }

    private fun step(f: List<FloatArray>?, bs: FloatArray?, t: Long, out: MutableList<Act>): EngineState {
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
        // MediaPipe bakis yonu (goz-kafa icinde): x = kisinin soluna dogru +, y = asagi +
        val b8 = bs ?: FloatArray(8)
        val bxA = b8[0] - b8[1]; val byA = b8[3] - b8[2]
        val bxB = b8[5] - b8[4]; val byB = b8[7] - b8[6]
        val rv = floatArrayOf(ga[0], ga[1], gb[0], gb[1], hx, hy, ra, rb, bxA, byA, bxB, byB)
        val sm = FloatArray(NRAW) { raw[it].filter(rv[it], t) }
        val feat = FloatArray(NRAW + 1) { if (it == 0) 0f else sm[it - 1] }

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
                            if (m != null) centerPred += m.predict(fX(feat, SEL_BOTH), fY(feat, SEL_BOTH))
                        }
                        return calib("Hizli merkezleme", "Ortadaki noktaya bak\n(Tam kalibrasyon: uygulamada 'Goz kalibrasyonu yap')",
                            p = phaseT.toFloat() / CENTER_MS, target = true)
                    }
                }
            }
            if (phase != "ready") return calib("Goz kalibrasyonu", "", p = 0f)
        }

        // ---- Goz durumu ----
        // Asagi bakarken kapaklar iner ve gozler asimetrik kisilir: yanlis kirpma (tik/imlec geri ziplamasi) olmasin diye
        // ekranin alt kisminda kirpma icin daha belirgin fark iste
        val low = cy > 0.65f
        val wRel = if (low) 0.6f else R_REL; val wDiff = if (low) R_DIFF + 0.1f else R_DIFF
        val st = when {
            closedNow -> "both"
            // Tek goz kirparken diger goz de biraz kisilir: mutlak degil oran onemli
            rR < R_WINK && rL > R_OTHER && rR < wRel * rL && rL - rR > wDiff -> "winkR"
            rL < R_WINK && rR > R_OTHER && rL < wRel * rR && rR - rL > wDiff -> "winkL"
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
        // Tek goz kapanmaya baslarken (kirpma oncesi) kapak/bakis ozellikleri bozulur: imleci dondur ki tik dogru yere gitsin
        val asym = min(rR, rL) < 0.9f * max(rR, rL)
        // Goz kirpma / kapama bitince ozellikler (yumusatma gecikmesi) birkac kare kayar: imleci kisa sure dondur
        if (st != "open" && st != "mid") settleUntil = t + 300
        val settling = t < settleUntil && !headMode() && !dragging
        if (sel >= 0 && !settling && !(asym && !dragging && !headMode())) predict(feat, sel)?.let { p ->
            val hm = headMode()
            val q = if (hm) floatArrayOf(hfx.filter(p[0], t), hfy.filter(p[1], t)) else fixation(p, t)
            val nx = q[0]; val ny = q[1]
            // Olu bolge gurultuyle buyur: imlec bakilan yerde durur, sadece gercek kayma ile hareket eder
            val dz = if (hm) 0.003f else settings.eyeDeadzone  // kilit zaten sabit tutuyor
            if (hypot(nx - cx, ny - cy) > dz) { cx = nx; cy = ny }
            if (bothOpen) { hist.addLast(TPoint(cx, cy, t)); while (hist.size > 20) hist.removeFirst() }
        }
        // Tik/surukle noktasi: gozler son kez rahat acikken bakilan yer (kapanma basladiktan sonraki kayma sayilmaz)
        val stable = hist.lastOrNull { it.t <= lastOpenT - 120 } ?: hist.firstOrNull() ?: TPoint(cx, cy, t)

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

        if (st == "open" && !asym && eyeState == "open") lastOpenT = t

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

        // Kirpma en az 100 ms surmeden imleci tik noktasina cekme (tek kare yanlis kirpma imleci ziplatmasin)
        if ((eyeState == "winkR" || eyeState == "winkL") && held < 100 && !dragging) return EngineState(true, cx, cy, mode = "move")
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
