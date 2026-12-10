package com.yusufalper.airtouch

import kotlin.math.abs
import kotlin.random.Random

/** Testte kullanilan sahte ayarlar. */
class FakeEyeSettings(
    override var eyeCal: String = "",
    override var eyeCalNeeded: Boolean = true,
    override val eyeCursor: String = "head",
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
    fun load(text: String): Map<String, List<FloatArray>> = text.lines().filter { it.isNotBlank() }.associate { line ->
        val p = line.trim().split(" ")
        val v = p.drop(1).map { it.toFloat() }
        p[0] to List(v.size / 2) { floatArrayOf(v[2 * it], v[2 * it + 1]) }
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
    fun run(frames: Map<String, List<FloatArray>>, seq: List<Pair<String?, Int>>, s: EyeSettings = FakeEyeSettings(), seed: Int = 1, noise: Float = 1f): Run {
        val eng = EyeEngine(s); val rnd = Random(seed)
        val acts = ArrayList<Act>(); var t = 1000L; var last = EngineState()
        val xs = ArrayList<Float>(); val ys = ArrayList<Float>()
        for ((name, ms) in seq) {
            val base = name?.let { frames[it] ?: error("kare yok: $it") }
            var el = 0
            while (el < ms) {
                val f = base?.let { b ->
                    val sx = (rnd.nextFloat() - 0.5f) * 0.002f * noise; val sy = (rnd.nextFloat() - 0.5f) * 0.002f * noise
                    b.map { floatArrayOf(it[0] + sx + (rnd.nextFloat() - 0.5f) * 0.0025f * noise, it[1] + sy + (rnd.nextFloat() - 0.5f) * 0.0025f * noise) }
                }
                val out = ArrayList<Act>()
                last = eng.update(f, 0f, 0f, t, out)
                acts += out; xs += last.x; ys += last.y
                t += 33; el += 33
            }
        }
        return Run(acts, last, xs, ys)
    }

    /** Tum senaryolari kos; her satir "OK ..." ya da "HATA ...". */
    fun runAll(frames: Map<String, List<FloatArray>>): List<String> {
        val res = ArrayList<String>()
        fun check(name: String, ok: Boolean, r: Any) { res += (if (ok) "OK   " else "HATA ") + "$name: $r" }
        for (p in listOf("A", "B")) for (seed in 1..6) {
            val noise = if (seed > 3) 1.6f else 1f   // 4-6: daha gurultulu kamera (karanlik oda)
            val open = "${p}_open_m"; val both = "${p}_both_m"
            val wR = if (seed % 2 == 1) "${p}_winkL" else "${p}_winkR"      // sag goz kapali (aynali karede)
            val wL = if (seed % 2 == 1) "${p}_winkL_m" else "${p}_winkR_m"  // sol goz kapali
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
            run(frames, listOf("B_open_m" to 2500, "B_lookdown_m" to 2000, "B_open_m" to 800, "B_winkL" to 330, "B_open_m" to 800), seed = seed).let {
                check("B/$seed asagi baktiktan sonra tik calisir", it.taps == 1, it) }
            // Ters ayar: sag/sol yer degistirir
            run(frames, listOf("A_open_m" to 2500, "A_winkL" to 450, "A_open_m" to 800), FakeEyeSettings(eyeSwap = true), seed).let {
                check("A/$seed ters ayarda sag goz = geri", it.backs == 1 && it.taps == 0, it) }
        }
        return res
    }
}
