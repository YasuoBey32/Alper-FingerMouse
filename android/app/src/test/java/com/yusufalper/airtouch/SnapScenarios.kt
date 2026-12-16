package com.yusufalper.airtouch

import kotlin.random.Random

/**
 * "Dugmeye yapis" secici senaryolari (saf mantik): hedef secimi, histerezis, bekleme, izgara durum makinesi.
 * Ekran 1080x2400, dp = 2.75 (tipik telefon). 30 FPS kareler.
 */
object SnapScenarios {
    const val W = 1080f; const val H = 2400f; const val DP = 2.75f
    const val FR = 33L

    fun sel(dwell: Long = 0L, grid: Boolean = false) = SnapSelector(W, H, DP, dwell, grid)

    /** (x,y) noktasina ms boyunca bak; donen ciktilari topla. */
    fun look(s: SnapSelector, x: Float, y: Float, t0: Long, ms: Long, out: MutableList<SnapOut>, rnd: Random? = null, sigma: Float = 0f): Long {
        var t = t0
        while (t < t0 + ms) {
            val nx = if (rnd != null) x + (rnd.nextFloat() * 2 - 1 + rnd.nextFloat() * 2 - 1) * sigma else x
            val ny = if (rnd != null) y + (rnd.nextFloat() * 2 - 1 + rnd.nextFloat() * 2 - 1) * sigma else y
            val o = s.update(nx, ny, t); if (o != SnapOut.None) out += o
            t += FR
        }
        return t
    }

    // Tipik ekran: ust cubukta 3 simge, ortada genis bir liste ogesi, altta 4 sekme
    val back = SnapBox(20f, 80f, 160f, 220f)
    val search = SnapBox(780f, 80f, 920f, 220f)
    val menu = SnapBox(930f, 80f, 1070f, 220f)
    val wide = SnapBox(0f, 900f, 1080f, 1100f)
    val tabs = List(4) { SnapBox(it * 270f, 2200f, (it + 1) * 270f, 2380f) }
    val all = listOf(back, search, menu, wide) + tabs

    fun runAll(): List<String> {
        val res = ArrayList<String>()
        fun check(name: String, ok: Boolean, r: Any?) { res += (if (ok) "OK   " else "HATA ") + "snap $name: $r" }

        // 1) Icindeki kutu secilir
        sel().apply { setTargets(all); update(90f, 150f, 0) }.let { check("icindeki kutu", it.current == back, it.current) }
        // 2) Kutuya uzaklik agirligi: genis ogenin kenari yakin (merkezi uzak), kucuk simgenin merkezi daha yakin degil
        sel().apply {
            val icon = SnapBox(400f, 640f, 520f, 760f)
            setTargets(listOf(icon, wide)); update(300f, 860f, 0)
        }.let { check("genis ogenin kenari yakin", it.current == wide, it.current) }
        // 3) Ic ice: buyuk kart icindeki kucuk dugme kazanir
        sel().apply {
            val card = SnapBox(0f, 1200f, 1080f, 1700f); val btn = SnapBox(800f, 1550f, 1040f, 1680f)
            setTargets(listOf(card, btn)); update(900f, 1600f, 0)
        }.let { check("ic ice kucuk dugme", it.current?.l == 800f, it.current) }
        // 4) Histerezis: biraz daha yakin olan komsuya gecmez
        run {
            val s = sel(); s.setTargets(all); val o = ArrayList<SnapOut>()
            var t = look(s, 850f, 150f, 0, 300, o)       // search
            t = look(s, 930f, 150f, t, 600, o)            // search ile menu arasi, menuye cok az yakin
            check("histerezis hafif yakin komsu", s.current == search, s.current)
        }
        // 5) Acikca yakin hedef 200 ms'den kisa: gecmez; uzun: gecer
        run {
            val s = sel(); s.setTargets(all); val o = ArrayList<SnapOut>()
            var t = look(s, 850f, 150f, 0, 300, o)
            t = look(s, 1000f, 150f, t, 130, o)
            val kisa = s.current == search
            t = look(s, 1000f, 150f, t, 250, o)
            check("histerezis sure (kisa kalir, uzun gecer)", kisa && s.current == menu, "kisa=$kisa son=${s.current}")
        }
        // 6) Kare kare titreyen bakis (iki dugme arasi): hedef ziplamaz
        run {
            val s = sel(); s.setTargets(all); var t = 0L
            repeat(90) { i -> s.update(if (i % 2 == 0) 850f else 1000f, 150f, t); t += FR }
            check("titreyen bakista ziplama yok", s.switches == 0, "degisim=${s.switches}")
        }
        // 7) Gurultulu bakis (sigma ~ 1.5 cm) 3 sn: en fazla 1 degisim, yanlis tik yok
        for (seed in 1..5) {
            val s = sel(); s.setTargets(all); val o = ArrayList<SnapOut>()
            look(s, 270f + 135f, 2290f, 0, 3000, o, Random(seed), 80f)
            check("gurultulu bakis tohum $seed", s.switches <= 1 && o.isEmpty() && s.current == tabs[1], "degisim=${s.switches} cikti=$o hedef=${s.current}")
        }
        // 8) Kirpma: secili hedefe tik; hemen ikinci kirpma yok sayilir
        run {
            val s = sel(); s.setTargets(all); val o = ArrayList<SnapOut>()
            val t = look(s, 90f, 150f, 0, 300, o)
            val a = s.wink(t); val b = s.wink(t + 300)
            check("kirpma tik + cift kirpma yok", a == SnapOut.Click(back) && b == SnapOut.Ignored, "$a / $b")
            val c = s.wink(t + 2000)
            check("sonraki kirpma tekrar tik", c == SnapOut.Click(back), c)
        }
        // 9) Bekleme (dwell)
        run {
            val s = sel(dwell = 1000); s.setTargets(all); val o = ArrayList<SnapOut>()
            look(s, 90f, 150f, 0, 3000, o)
            check("bekleme 1 sn: tek tik", o == listOf(SnapOut.Click(back)), o)
            val s2 = sel(); s2.setTargets(all); val o2 = ArrayList<SnapOut>()
            look(s2, 90f, 150f, 0, 3000, o2)
            check("bekleme kapali: tik yok", o2.isEmpty(), o2)
            val s3 = sel(dwell = 1000); s3.setTargets(all); val o3 = ArrayList<SnapOut>()
            var t = look(s3, 90f, 150f, 0, 600, o3); t = look(s3, 850f, 150f, t, 700, o3)
            check("bekleme hedef degisince sifirlanir", o3.isEmpty(), o3)
        }
        // 10) Donuk (kirpma suruyor): bakis kaysa da hedef degismez
        run {
            val s = sel(); s.setTargets(all); val o = ArrayList<SnapOut>()
            var t = look(s, 90f, 150f, 0, 300, o)
            repeat(20) { s.update(1000f, 2300f, t, frozen = true); t += FR }
            check("donukken hedef sabit", s.current == back, s.current)
        }
        // 11) Yenileme: kucuk kaydirma hedefi korur, kaybolan hedef birakilir
        run {
            val s = sel(); s.setTargets(all); val o = ArrayList<SnapOut>()
            look(s, 90f, 150f, 0, 300, o)
            s.setTargets(all.map { SnapBox(it.l, it.t + 20f, it.r, it.b + 20f) })
            val ok1 = s.current == SnapBox(20f, 100f, 160f, 240f)
            s.setTargets(listOf(wide))
            check("yenilemede izleme / birakma", ok1 && s.current == null, "${s.current}")
        }
        // 12) Yakinda hedef yok: izgara; dugmeye yaklasinca hedef moduna doner
        run {
            val s = sel(); s.setTargets(all); val o = ArrayList<SnapOut>()
            var t = look(s, 540f, 1600f, 0, 400, o)
            val g = s.mode
            val q = s.quad   // x=540 merkezde (>= -> sag), y>1200 alt: ceyrek 3
            t = look(s, 90f, 150f, t, 400, o)
            check("hedef yoksa izgara, yakinda hedef: geri", s.mode == "target" && s.current == back && q == 3 && g == "grid", "q=$q mod=${s.mode} ilk=$g")
        }
        // 13) Izgara: 3 seviye, sonunda bakilan hucrenin merkezine dokunma
        run {
            val s = sel(); s.setTargets(emptyList()); val o = ArrayList<SnapOut>()
            val gx = 700f; val gy = 500f
            var t = look(s, gx, gy, 0, 400, o)
            val m0 = s.mode
            val z1 = s.wink(t); t = look(s, gx, gy, t + 700, 300, o)
            val z2 = s.wink(t); t = look(s, gx, gy, t + 700, 300, o)
            val lv = s.level
            val tp = s.wink(t)
            val ok = m0 == "grid" && z1 == SnapOut.Zoom && z2 == SnapOut.Zoom && lv == 3 && tp is SnapOut.Tap &&
                kotlin.math.abs(tp.x - gx) <= W / 16 && kotlin.math.abs(tp.y - gy) <= H / 16 && s.level == 1
            check("izgara 3 seviye + dokun", ok, "mod=$m0 $z1 $z2 lv=$lv $tp")
        }
        // 14) Izgara: hizli cift kirpma basa doner
        run {
            val s = sel(); val o = ArrayList<SnapOut>()
            var t = look(s, 200f, 300f, 0, 400, o)
            val z = s.wink(t); val r = s.wink(t + 300)
            check("izgara cift kirpma sifirlar", z == SnapOut.Zoom && r == SnapOut.Reset && s.level == 1, "$z $r lv=${s.level}")
        }
        // 15) Izgara: yuz kaybolunca / bolge disina uzun bakinca basa doner
        run {
            val s = sel(); val o = ArrayList<SnapOut>()
            var t = look(s, 200f, 300f, 0, 400, o); s.wink(t); t += 700
            var r: SnapOut = SnapOut.None; repeat(40) { val x = s.faceLost(t); if (x != SnapOut.None) r = x; t += FR }
            check("izgara yuz kaybi sifirlar", r == SnapOut.Reset && s.level == 1, "$r lv=${s.level}")
            t = look(s, 200f, 300f, t, 400, o); s.wink(t); t += 700
            o.clear(); t = look(s, 900f, 2000f, t, 1000, o)
            val stillZoomed = s.level == 2
            t = look(s, 900f, 2000f, t, 700, o)
            check("izgara disari bakis 1.5 sn sifirlar", stillZoomed && s.level == 1 && SnapOut.Reset in o, "kisa=$stillZoomed lv=${s.level} $o")
        }
        // 16) Izgara ceyrek histerezisi: kisa sicrama ceyregi degistirmez
        run {
            val s = sel(); val o = ArrayList<SnapOut>()
            var t = look(s, 200f, 300f, 0, 400, o)
            t = look(s, 900f, 300f, t, 100, o); val q1 = s.quad
            t = look(s, 900f, 300f, t, 200, o)
            check("izgara ceyrek histerezisi", q1 == 0 && s.quad == 1, "q1=$q1 q=${s.quad}")
        }
        // 17) Hep izgara secenegi: dugme olsa da izgara
        run {
            val s = sel(grid = true); s.setTargets(all); val o = ArrayList<SnapOut>()
            look(s, 90f, 150f, 0, 200, o)
            check("hep izgara", s.mode == "grid" && s.current == null, s.mode)
        }
        // 18) Izgarada bekleme: ceyrekte 1 sn durmak = yakinlas
        run {
            val s = sel(dwell = 1000); val o = ArrayList<SnapOut>()
            look(s, 200f, 300f, 0, 1500, o)
            check("izgara bekleme yakinlasir", o.firstOrNull() == SnapOut.Zoom && s.level == 2, "$o lv=${s.level}")
        }
        // 19) Ekrana sigmayan / dev kutular elenir
        run {
            val s = sel(); s.setTargets(listOf(SnapBox(0f, 0f, 1080f, 2400f), SnapBox(-50f, 80f, 100f, 200f)))
            check("dev kutu elenir, tasan kirpilir", s.targets == listOf(SnapBox(0f, 80f, 100f, 200f)), s.targets)
        }
        return res
    }
}
