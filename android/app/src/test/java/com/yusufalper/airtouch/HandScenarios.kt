package com.yusufalper.airtouch

import kotlin.math.abs
import kotlin.random.Random

class FakeHandSettings(
    override val margin: Float = 0.18f,
    override val scrollSpeed: Float = 1f,
    override val flickSens: Float = 1f,
    override val flickInvert: Boolean = false,
) : HandSettings

/**
 * El modu senaryolari: gercek el fotografindan (isaret / pinch) MediaPipe Hand Landmarker ile cikarilmis 21 nokta.
 * Kaynak 768x1376 foto; uygulama karesi 480x640 (dikey). El, isaret parmagi kok eklemi (imlec noktasi) verilen
 * yere gelecek sekilde olceklenip tasinir. Olcek: yakin (~40 cm, avuc ~ kare genisliginin %18'i), uzak (~1.2 m, ~%6).
 */
object HandScenarios {
    fun load(text: String): Map<String, List<FloatArray>> = text.lines().filter { it.isNotBlank() }.associate { line ->
        val p = line.trim().split(" "); val v = p.drop(1).map { it.toFloat() }
        p[0] to List(v.size / 2) { floatArrayOf(v[2 * it], v[2 * it + 1]) }
    }

    const val NEAR = 0.343f; const val FAR = 0.114f

    fun place(src: List<FloatArray>, scale: Float, ax: Float, ay: Float): List<FloatArray> {
        val mx = src[Lm.INDEX_MCP][0]; val my = src[Lm.INDEX_MCP][1]
        return src.map { floatArrayOf(ax + (it[0] - mx) * 768f * scale / 480f, ay + (it[1] - my) * 1376f * scale / 640f) }
    }

    fun inFrame(h: List<FloatArray>) = h.all { it[0] in 0f..1f && it[1] in 0f..1f }

    class Sim(val eng: GestureEngine, seed: Int, val noise: Float = 1f) {
        val rnd = Random(seed); var t = 1000L; var last = EngineState()
        val acts = ArrayList<Act>(); val xs = ArrayList<Float>(); val ys = ArrayList<Float>()
        fun go(h: List<FloatArray>?, ms: Int) {
            var el = 0
            while (el < ms) {
                val f = h?.map { floatArrayOf(it[0] + (rnd.nextFloat() - 0.5f) * 0.004f * noise, it[1] + (rnd.nextFloat() - 0.5f) * 0.004f * noise) }
                val out = ArrayList<Act>(); last = eng.update(f, t, out); acts += out; xs += last.x; ys += last.y
                t += 33; el += 33
            }
        }
    }

    fun runAll(fr: Map<String, List<FloatArray>>): List<String> {
        val res = ArrayList<String>()
        fun check(name: String, ok: Boolean, r: Any) { res += (if (ok) "OK   " else "HATA ") + "$name: $r" }
        fun f2(v: Float) = "%.2f".format(v)
        // Hareket kisayollari: varsayilanlar eski davranisla ayni, yeni eylemler komut olarak gider
        val fs = FakeHandSettings()
        check("kisayol varsayilan: V = geri", GestureEngine.poseAct(fs.poseAction(Pose.PEACE)) == Act.Global(GestureEngine.BACK), fs.poseAction(Pose.PEACE))
        check("kisayol varsayilan: uc parmak = ana ekran", GestureEngine.poseAct(fs.poseAction(Pose.THREE)) == Act.Global(GestureEngine.HOME), fs.poseAction(Pose.THREE))
        check("kisayol varsayilan: orta parmak = kapat", GestureEngine.poseAct(fs.poseAction(Pose.MIDDLE)) == Act.StopApp, fs.poseAction(Pose.MIDDLE))
        check("kisayol: ses ac komutu", GestureEngine.poseAct("volup") == Act.Command("volup"), "")
        check("kisayol: kapali = eylem yok", GestureEngine.poseAct("off") == null, "")
        check("kisayol: tum eylemlerin adi var", PoseActions.all.keys.all { PoseActions.label(it).isNotBlank() } && PoseActions.defaults.size == 6, PoseActions.all.size)
        check("kisayol: bilinmeyen anahtar guvenli", GestureEngine.poseAct("xyz") == null, "")
        val pt = fr["H_point"]!!; val pn = fr["H_pinch"]!!
        for ((dist, sc) in listOf("yakin" to NEAR, "uzak" to FAR)) for (seed in 1..2) {
            val tag = "el $dist/$seed"
            // Her kose: kadraj icinde kalarak (tum eklemler 0..1) koseye ulasilabilir mi, orada tik olur mu
            for ((cname, c) in listOf("sol ust" to floatArrayOf(0f, 0f), "sag ust" to floatArrayOf(1f, 0f), "sol alt" to floatArrayOf(0f, 1f), "sag alt" to floatArrayOf(1f, 1f))) {
                val s = Sim(GestureEngine(FakeHandSettings()), seed)
                // Kullanici gibi: elin ortadan koseye dogru, kadrajdan cikmadan, kosede imlec durana kadar kaydir
                var ax = 0.5f; var ay = 0.42f
                s.go(place(pt, sc, ax, ay), 700)
                val step = 0.01f
                for (k in 0 until 120) {
                    val nx = ax + (if (c[0] > 0.5f) step else -step); val ny = ay + (if (c[1] > 0.5f) step else -step)
                    val okx = inFrame(place(pt, sc, nx, ay)) && inFrame(place(pn, sc, nx, ay))
                    val oky = inFrame(place(pt, sc, ax, ny)) && inFrame(place(pn, sc, ax, ny))
                    if (okx && abs(s.last.x - c[0]) > 0.005f) ax = nx
                    if (oky && abs(s.last.y - c[1]) > 0.005f) ay = ny
                    s.go(place(pt, sc, ax, ay), 66)
                }
                s.go(place(pt, sc, ax, ay), 400)
                val reached = abs(s.last.x - c[0]) < 0.03f && abs(s.last.y - c[1]) < 0.03f
                check("$tag $cname koseye kadrajdan cikmadan ulasilir", reached, "imlec ${f2(s.last.x)},${f2(s.last.y)} el ${f2(ax)},${f2(ay)}")
                val n0 = s.acts.size
                s.go(place(pn, sc, ax, ay), 165); s.go(place(pt, sc, ax, ay), 400)
                val taps = s.acts.drop(n0).filterIsInstance<Act.Tap>()
                check("$tag $cname kosede tik", taps.size == 1 && abs(taps[0].x - c[0]) < 0.05f && abs(taps[0].y - c[1]) < 0.05f, taps)
            }
            // Ortada sabit el: imlec titremez
            val s = Sim(GestureEngine(FakeHandSettings()), seed)
            s.go(place(pt, sc, 0.5f, 0.42f), 1500)
            val xs = s.xs.takeLast(20); val ys = s.ys.takeLast(20)
            val jit = maxOf(xs.max() - xs.min(), ys.max() - ys.min())
            check("$tag sabit elde imlec sabit (< %1.5)", jit < 0.015f, "oynama %${(jit * 1000).toInt() / 10f}")
            // Ortada tik
            val n0 = s.acts.size
            s.go(place(pn, sc, 0.5f, 0.42f), 165); s.go(place(pt, sc, 0.5f, 0.42f), 400)
            check("$tag ortada tik", s.acts.drop(n0).count { it is Act.Tap } == 1, s.acts.drop(n0))
        }
        // Yakin el: eski his korunur (merkezde ayni nokta)
        val s = Sim(GestureEngine(FakeHandSettings()), 3)
        s.go(place(pt, NEAR, 0.5f, 0.437f), 1000)
        check("el yakin: merkez ekran ortasi", abs(s.last.x - 0.5f) < 0.03f && abs(s.last.y - 0.5f) < 0.03f, "${f2(s.last.x)},${f2(s.last.y)}")
        return res
    }
}
