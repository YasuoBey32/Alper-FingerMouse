package com.yusufalper.airtouch

import kotlin.math.abs
import kotlin.random.Random

/** Testte kullanilan sahte ayarlar. */
class FakeEyeSettings(
    override var eyeCal: String = "",
    override var eyeCalNeeded: Boolean = true,
    override var eyeCursor: String = "head",
    override val eyeHeadGain: Float = 1f,
    override val eyeHGain: Float = 1.05f,
    override val eyeVGain: Float = 1.15f,
    override val eyeDeadzone: Float = 0.012f,
    override val eyeEdgeScroll: Boolean = false,
    override val eyeSwap: Boolean = false,
) : EyeSettings

/**
 * Goz modu senaryolari: gercek yuz fotograflarindan MediaPipe Face Landmarker ile cikarilmis 478 nokta
 * (uygulamadaki gibi aynali kare). Her karede kucuk gurultu eklenir, 30 FPS akis olarak motora verilir.
 * Isimler: X_open, X_both (iki goz kapali), X_winkL (kisinin SOL gozu kapali, aynasiz foto),
 * _m = aynali. Aynali uygulama karesinde: X_winkL = SAG goz kirpma, X_winkL_m = SOL goz kirpma.
 */
object EyeScenarios {
    class Frame(val pts: List<FloatArray>, val bs: FloatArray)

    fun load(text: String): Map<String, Frame> = text.lines().filter { it.isNotBlank() }.associate { line ->
        val halves = line.trim().split(" | ")
        val p = halves[0].split(" ")
        val v = p.drop(1).map { it.toFloat() }
        val bs = if (halves.size > 1) halves[1].split(" ").map { it.toFloat() }.toFloatArray() else FloatArray(8)
        p[0] to Frame(List(v.size / 2) { floatArrayOf(v[2 * it], v[2 * it + 1]) }, bs)
    }

    class Run(val acts: List<Act>, val last: EngineState, val xs: List<Float>, val ys: List<Float>) {
        val taps get() = acts.count { it is Act.Tap }
        val backs get() = acts.count { it is Act.Global && it.action == GestureEngine.BACK }
        val dragStarts get() = acts.count { it is Act.DragStart }
        val dragEnds get() = acts.count { it is Act.DragEnd }
        val recenters get() = acts.count { it is Act.Haptic && it.ms == 40L }
        val swipes get() = acts.count { it is Act.Swipe }
        override fun toString() = "tik=$taps geri=$backs surukle=$dragStarts/$dragEnds merkez=$recenters kaydir=$swipes x=%.2f y=%.2f".format(last.x, last.y)
    }

    /** seq: (kare adi ya da null = yuz yok, sure ms) */
    /** Ayni motoru birden cok adimda surmek icin. */
    class Driver(val eng: EyeEngine, seed: Int, val noise: Float) {
        val rnd = Random(seed); var t = 1000L
        fun go(frames: Map<String, Frame>, seq: List<Pair<String?, Int>>): Run {
            val acts = ArrayList<Act>(); var last = EngineState()
            val xs = ArrayList<Float>(); val ys = ArrayList<Float>()
            for ((name, ms) in seq) {
                val fr = name?.let { frames[it] ?: error("kare yok: $it") }
                var el = 0
                while (el < ms) {
                    val f = fr?.pts?.let { b ->
                        val sx = (rnd.nextFloat() - 0.5f) * 0.002f * noise; val sy = (rnd.nextFloat() - 0.5f) * 0.002f * noise
                        b.map { floatArrayOf(it[0] + sx + (rnd.nextFloat() - 0.5f) * 0.0025f * noise, it[1] + sy + (rnd.nextFloat() - 0.5f) * 0.0025f * noise) }
                    }
                    val bs = fr?.bs?.let { b -> FloatArray(8) { (b[it] + (rnd.nextFloat() - 0.5f) * 0.06f * noise).coerceIn(0f, 1f) } }
                    val out = ArrayList<Act>()
                    last = eng.update(f, bs, t, out)
                    acts += out; xs += last.x; ys += last.y
                    t += 33; el += 33
                }
            }
            return Run(acts, last, xs, ys)
        }
    }

    fun run(frames: Map<String, Frame>, seq: List<Pair<String?, Int>>, s: EyeSettings = FakeEyeSettings(), seed: Int = 1, noise: Float = 1f): Run =
        Driver(EyeEngine(s), seed, noise).go(frames, seq)


    /** Tum senaryolari kos; her satir "OK ..." ya da "HATA ...". */
    /** Bakis kalibrasyonu: merkez, ust, sag, alt, sol, merkez (her biri o yone bakan kare) + bas cevirme. Uygulama aynali kare gorur. */
    fun calibSeq(p: String): List<Pair<String?, Int>> {
        val img = listOf("${p}_open_m", "${p}_gazeU_m", "${p}_gazeR", "${p}_gazeD_m", "${p}_gazeR_m", "${p}_open_m")
        val seq = ArrayList<Pair<String?, Int>>()
        seq += "${p}_open_m" to 3000
        for (i in img) seq += i to 1716
        repeat(2) { seq += "${p}_yawR" to 600; seq += "${p}_open_m" to 300; seq += "${p}_yawR_m" to 600; seq += "${p}_open_m" to 300 }
        seq += "${p}_open_m" to 2600
        return seq
    }

    fun gazeAll(frames: Map<String, Frame>): List<String> {
        val res = ArrayList<String>()
        fun check(name: String, ok: Boolean, r: Any) { res += (if (ok) "OK   " else "HATA ") + "$name: $r" }
        fun f2(v: Float) = "%.2f".format(v)
        // Agir gurultu (gercek telefon kamerasi gibi): imlec durmadan oynamamali, bakisi yine takip etmeli
        for (p in listOf("A", "B")) for (seed in 11..13) {
            val tag = "agir gurultu $p/$seed"
            val set = FakeEyeSettings(eyeCursor = "gaze")
            val d = Driver(EyeEngine(set), seed, 3.5f)
            d.go(frames, calibSeq(p))
            check("$tag kalibrasyon kaydedildi", set.eyeCal.isNotEmpty(), "")
            val c = d.go(frames, listOf("${p}_open_m" to 3000))
            val cx = c.xs.takeLast(60); val cy = c.ys.takeLast(60)
            val jit = maxOf(cx.max() - cx.min(), cy.max() - cy.min())
            check("$tag sabit bakista imlec 2 sn duruyor (oynama < %4)", jit < 0.04f, "oynama %${(jit * 1000).toInt() / 10f}")
            var moves = 0; for (i in 1 until cx.size) if (abs(cx[i] - cx[i - 1]) + abs(cy[i] - cy[i - 1]) > 0.001f) moves++
            check("$tag imlec surekli kipirdamiyor (2 sn'de < 6 hareket)", moves < 6, "$moves hareket")
            val r = d.go(frames, listOf("${p}_gazeR" to 1500)).last
            check("$tag saga bakis yine calisiyor", r.x > 0.8f, "x=${f2(r.x)}")
            val dnr = d.go(frames, listOf("${p}_gazeD_m" to 1500)); val dn = dnr.last
            check("$tag asagi bakarken yanlis tik/geri yok", dnr.taps == 0 && dnr.backs == 0 && c.taps == 0, "tik ${dnr.taps + c.taps}, geri ${dnr.backs}")
            check("$tag asagi bakis yine calisiyor", dn.y > 0.7f, "y=${f2(dn.y)}")
        }
        for (p in listOf("A", "B")) for (seed in 1..4) {
            val noise = if (seed > 2) 1.6f else 1f
            val tag = "bakis $p/$seed" + if (noise > 1f) "(gurultulu)" else ""
            val set = FakeEyeSettings(eyeCursor = "gaze")
            val eng = EyeEngine(set); val d = Driver(eng, seed, noise)
            d.go(frames, calibSeq(p))
            check("$tag kalibrasyon tamam, hata < %15", set.eyeCal.isNotEmpty() && eng.lastCalErr < 0.15f, "hata %${(eng.lastCalErr * 100).toInt()}, atilan nokta ${eng.lastCalSkip}")
            val c = d.go(frames, listOf("${p}_open_m" to 2000))
            val cx = c.xs.takeLast(30); val cy = c.ys.takeLast(30)
            check("$tag ortaya bakis = ortada", abs(c.last.x - 0.5f) < 0.12f && abs(c.last.y - 0.5f) < 0.12f, "x=${f2(c.last.x)} y=${f2(c.last.y)}")
            val jit = maxOf(cx.max() - cx.min(), cy.max() - cy.min())
            check("$tag sabit bakista imlec titremiyor (1 sn oynama < %2.5)", jit < 0.025f, "oynama %${(jit * 1000).toInt() / 10f}")
            val dn = d.go(frames, listOf("${p}_gazeD_m" to 1500))
            check("$tag asagi bakis = imlec asagida", dn.last.y > 0.75f, "y=${f2(dn.last.y)}")
            val k = dn.ys.indexOfFirst { it > 0.7f }
            check("$tag asagi bakisa hizli tepki (< 0.4 sn)", k in 0..12, "${k * 33} ms")
            val up = d.go(frames, listOf("${p}_gazeU_m" to 1500))
            check("$tag yukari bakis = imlec yukarida", up.last.y < 0.25f, "y=${f2(up.last.y)}")
            val r = d.go(frames, listOf("${p}_gazeR" to 1500))
            check("$tag saga bakis = imlec sagda", r.last.x > 0.75f, "x=${f2(r.last.x)}")
            val l = d.go(frames, listOf("${p}_gazeR_m" to 1500))
            check("$tag sola bakis = imlec solda", l.last.x < 0.25f, "x=${f2(l.last.x)}")
            // Kenar bolgesi: tam saga/sola/yukari bakista imlec kenara degiyor (koseye ulasmak icin)
            val er = d.go(frames, listOf("${p}_gazeR" to 1500)).last
            check("$tag saga tam bakis = imlec sag kenarda", er.x > 0.93f, "x=${f2(er.x)}")
            val eu = d.go(frames, listOf("${p}_gazeU_m" to 1500)).last
            check("$tag yukari tam bakis = imlec ust kenarda", eu.y < 0.07f, "y=${f2(eu.y)}")
            val b0 = d.go(frames, listOf("${p}_open_m" to 1500))
            val bl = d.go(frames, listOf("${p}_both_m" to 170, "${p}_open_m" to 600))
            check("$tag dogal kirpma imleci kacirmiyor", hypot2(bl.last.x - b0.last.x, bl.last.y - b0.last.y) < 0.06f && bl.taps + bl.backs == 0, "kayma ${f2(hypot2(bl.last.x - b0.last.x, bl.last.y - b0.last.y))}")
            val tp = d.go(frames, listOf("${p}_open_m" to 800, "${p}_wkB" to 330, "${p}_open_m" to 600))
            val tap = tp.acts.filterIsInstance<Act.Tap>()
            check("$tag sag goz kirp = baktigi yere tik", tap.size == 1 && abs(tap[0].x - 0.5f) < 0.15f && abs(tap[0].y - 0.5f) < 0.15f, tap)
            // kayitli kalibrasyonla yeniden acilis: hizli merkezleme, sonra calisir
            val d2 = Driver(EyeEngine(set), seed + 10, noise)
            d2.go(frames, listOf("${p}_open_m" to 2500))
            val dn2 = d2.go(frames, listOf("${p}_gazeD_m" to 1500))
            check("$tag kayitli kalibrasyonla acilis calisir", dn2.last.y > 0.75f, "y=${f2(dn2.last.y)}")
        }
        return res
    }

    private fun hypot2(a: Float, b: Float) = kotlin.math.sqrt(a * a + b * b)

    fun runAll(frames0: Map<String, Frame>): List<String> {
        val frames = frames0
        val res0 = gazeAll(frames)
        val res = ArrayList<String>(res0)
        fun check(name: String, ok: Boolean, r: Any) { res += (if (ok) "OK   " else "HATA ") + "$name: $r" }
        for (p in listOf("A", "B")) for (seed in 1..6) {
            val noise = if (seed > 3) 1.6f else 1f   // 4-6: daha gurultulu kamera (karanlik oda)
            val open = "${p}_open_m"; val both = "${p}_both_m"
            val wR = "${p}_wkB"   // sag goz tam kapali (aynali karede B = sag goz)
            val wL = "${p}_wkA"   // sol goz tam kapali
            val warm = open to 2500
            fun r(vararg s: Pair<String?, Int>) = run(frames, s.toList(), seed = seed, noise = noise)
            val tag = "$p/$seed" + if (noise > 1f) "(gurultulu)" else ""
            r(warm, both to 170, open to 1000).let { check("$tag dogal kirpma sayilmaz", it.taps + it.backs + it.dragStarts == 0, it) }
            r(warm, both to 400, open to 1000).let { check("$tag yavas kirpma sayilmaz", it.taps + it.backs + it.dragStarts == 0, it) }
            r(warm, wR to 33, both to 200, wL to 33, open to 1000).let { check("$tag asimetrik kirpma sayilmaz", it.taps + it.backs + it.dragStarts == 0, it) }
            r(warm, wR to 330, open to 800).let { check("$tag sag goz kirp = 1 tik", it.taps == 1 && it.backs == 0 && it.dragStarts == 0, it) }
            r(warm, wR to 250, open to 800).let { check("$tag hizli sag goz kirp (0.25 sn) = 1 tik", it.taps == 1 && it.backs == 0 && it.dragStarts == 0, it) }
            r(warm, wR to 500, open to 800).let { check("$tag sag goz 0.5 sn = 1 tik", it.taps == 1 && it.backs == 0 && it.dragStarts == 0, it) }
            r(warm, wL to 450, open to 800).let { check("$tag sol goz kirp = geri", it.backs == 1 && it.taps == 0, it) }
            r(warm, wR to 1400, open to 800).let { check("$tag sag goz uzun = surukle", it.dragStarts == 1 && it.dragEnds == 1 && it.taps == 0, it) }
            r(warm, wR to 330, open to 700, wR to 330, open to 700, wL to 450, open to 700).let { check("$tag tik, tik, geri arka arkaya", it.taps == 2 && it.backs == 1, it) }
            r(warm, both to 2600, open to 800).let { check("$tag 2 sn kapali = merkezle", it.recenters == 1 && it.taps + it.backs == 0, it) }
            r(warm, wR to 200, null to 600, open to 1000).let { check("$tag yuz kaybolunca sorun yok", it.backs == 0 && it.dragStarts == 0, it) }
            r(warm, open to 5000).let { check("$tag sabit bakis: imlec ortada, eylem yok", it.acts.none { a -> a is Act.Tap || a is Act.Global } && abs(it.last.x - 0.5f) < 0.08f && abs(it.last.y - 0.5f) < 0.08f, it) }
            // Bas modu: bas cevirince imlec o yana, geri donunce ortaya; sonra kirpma hala calisir
            val yaw1 = r(warm, "${p}_yawR" to 1500); val yaw2 = r(warm, "${p}_yawR_m" to 1500)
            check("$tag bas cevirirken yanlis tik/geri yok", yaw1.taps + yaw1.backs + yaw2.taps + yaw2.backs == 0, "$yaw1 / $yaw2")
            check("$tag bas cevirme imleci yana tasir", abs(yaw1.last.x - 0.5f) > 0.3f && abs(yaw2.last.x - 0.5f) > 0.3f && (yaw1.last.x - 0.5f) * (yaw2.last.x - 0.5f) < 0, "${yaw1.last.x} / ${yaw2.last.x}")
            r(warm, "${p}_yawR" to 1500, open to 1200).let { check("$tag bas geri donunce imlec ortada", abs(it.last.x - 0.5f) < 0.1f && it.taps + it.backs == 0, it) }
            r(warm, "${p}_yawR_m" to 2500, open to 1200, wR to 330, open to 800).let { check("$tag bas cevirdikten sonra tik calisir", it.taps == 1 && it.backs == 0, it) }
            r(warm, "${p}_yawR" to 2500, open to 1200, wL to 450, open to 800).let { check("$tag bas cevirdikten sonra geri calisir", it.backs == 1 && it.taps == 0, it) }
        }
        // A: yukari / asagi, gulumseme; B: asagi bakis (gozler kisilir)
        for (seed in 1..6) {
            val up = run(frames, listOf("A_open_m" to 2500, "A_up_m" to 1200), seed = seed)
            val dn = run(frames, listOf("A_open_m" to 2500, "A_down_m" to 1200), seed = seed)
            check("A/$seed bas yukari/asagi imleci yukari/asagi tasir", up.last.y < 0.3f && dn.last.y > 0.7f, "%.2f / %.2f".format(up.last.y, dn.last.y))
            run(frames, listOf("A_open_m" to 2500, "A_smile_m" to 3000, "A_open_m" to 800), seed = seed).let {
                check("A/$seed gulumseme sayilmaz", it.taps + it.backs + it.dragStarts + it.recenters == 0, it) }
            run(frames, listOf("B_open_m" to 2500, "B_lookdown_m" to 3000, "B_open_m" to 800), seed = seed).let {
                check("B/$seed asagi bakis sayilmaz", it.taps + it.backs + it.dragStarts + it.recenters == 0, it) }
            for (p in listOf("A", "B")) run(frames, listOf("${p}_open_m" to 2500, "${p}_gazeD_m" to 3000, "${p}_open_m" to 800), seed = seed).let {
                check("$p/$seed gozle asagi bakis (kapaklar esit inmese de) sayilmaz", it.taps + it.backs + it.dragStarts + it.recenters == 0, it) }
            for (p in listOf("A")) run(frames, listOf("${p}_open_m" to 2500, "${p}_winkL" to 600, "${p}_open_m" to 800), seed = seed).let {
                check("$p/$seed yarim kirpma (goz tam kapanmadan) sayilmaz", it.taps + it.backs + it.dragStarts == 0, it) }
            run(frames, listOf("B_open_m" to 2500, "B_lookdown_m" to 2000, "B_open_m" to 800, "B_wkB" to 330, "B_open_m" to 800), seed = seed).let {
                check("B/$seed asagi baktiktan sonra tik calisir", it.taps == 1, it) }
            // Ters ayar: sag/sol yer degistirir
            run(frames, listOf("A_open_m" to 2500, "A_wkB" to 450, "A_open_m" to 800), FakeEyeSettings(eyeSwap = true), seed).let {
                check("A/$seed ters ayarda sag goz = geri", it.backs == 1 && it.taps == 0, it) }
        }
        return res
    }
}
