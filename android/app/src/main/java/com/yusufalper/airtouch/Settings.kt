package com.yusufalper.airtouch

import android.content.Context

class Settings(ctx: Context) : EyeSettings, HandSettings {
    private val p = ctx.getSharedPreferences("airtouch", Context.MODE_PRIVATE)

    /** Kamera kenar boslugu: buyudukce imlec daha hassas (az el hareketiyle tum ekran). */
    override var margin: Float
        get() = p.getFloat("margin", 0.18f)
        set(v) = p.edit().putFloat("margin", v).apply()

    override var scrollSpeed: Float
        get() = p.getFloat("scroll", 1.0f)
        set(v) = p.edit().putFloat("scroll", v).apply()

    var haptics: Boolean
        get() = p.getBoolean("haptics", true)
        set(v) = p.edit().putBoolean("haptics", v).apply()

    var showPreview: Boolean
        get() = p.getBoolean("preview", true)
        set(v) = p.edit().putBoolean("preview", v).apply()

    /** Savurma esigi carpani: kucuk = daha kolay tetiklenir. */
    override var flickSens: Float
        get() = p.getFloat("flick", 1.0f)
        set(v) = p.edit().putFloat("flick", v).apply()

    /** Varsayilan: el saga -> sayfa saga kayar (ekrani elle itmek gibi). Ters: el saga -> sonraki sayfa. */
    override fun poseAction(p: Pose): String = this.p.getString("pose_" + p.name, null) ?: (PoseActions.defaults[p] ?: "off")
    fun setPoseAction(p: Pose, a: String) = this.p.edit().putString("pose_" + p.name, a).apply()

    override var flickInvert: Boolean
        get() = p.getBoolean("flickInv", false)
        set(v) = p.edit().putBoolean("flickInv", v).apply()

    /** Sadece gozle kontrol (el yerine yuz/goz takibi). */
    var eyeMode: Boolean
        get() = p.getBoolean("eyeMode", false)
        set(v) = p.edit().putBoolean("eyeMode", v).apply()

    /** Goz bebeginin (iris) bas yonune gore agirligi: buyudukce sadece gozle daha cok oynar. */
    var irisWeight: Float
        get() = p.getFloat("iris", 1.5f)
        set(v) = p.edit().putFloat("iris", v).apply()

    /** Goz imleci olu bolgesi (ekran orani): buyudukce daha sabit, daha az hassas. */
    override var eyeDeadzone: Float
        get() = p.getFloat("eyeDead", 0.012f)
        set(v) = p.edit().putFloat("eyeDead", v).apply()

    /** Kayitli goz kalibrasyonu (3 model). */
    override var eyeCal: String
        get() = p.getString("eyeCal", "") ?: ""
        set(v) = p.edit().putString("eyeCal", v).apply()

    /** Bir sonraki baslangicta tam kalibrasyon yap. */
    override var eyeCalNeeded: Boolean
        get() = p.getBoolean("eyeCalNeeded", true)
        set(v) = p.edit().putBoolean("eyeCalNeeded", v).apply()

    /** Goz modunda tiklamayi en yakin dugme/simgeye yapistir. */
    var eyeSnap: Boolean
        get() = p.getBoolean("eyeSnap", true)
        set(v) = p.edit().putBoolean("eyeSnap", v).apply()

    /** 1.16: goz modunda serbest imlec yerine bakilan yere en yakin dugmeye yapis (izgara yedekli). Kapaliysa eski serbest imlec. */
    var eyeSnapTarget: Boolean
        get() = p.getBoolean("eyeSnapTarget", true)
        set(v) = p.edit().putBoolean("eyeSnapTarget", v).apply()

    /** Dugmeye yapis: ayni hedefe bakip beklemek = tikla. */
    var eyeDwell: Boolean
        get() = p.getBoolean("eyeDwell", false)
        set(v) = p.edit().putBoolean("eyeDwell", v).apply()

    /** Bekleme suresi (ms). */
    var eyeDwellMs: Int
        get() = p.getInt("eyeDwellMs", 1000)
        set(v) = p.edit().putInt("eyeDwellMs", v).apply()

    /** Dugme aramadan hep 2x2 izgara ile sec. */
    var eyeGridOnly: Boolean
        get() = p.getBoolean("eyeGridOnly", false)
        set(v) = p.edit().putBoolean("eyeGridOnly", v).apply()

    /** Imlec kaynagi: "head" (bas donusu, varsayilan, en saglam) ya da "gaze" (goz bakisi, kalibrasyonlu). 1.12: varsayilan head. */
    override var eyeCursor: String
        get() = p.getString("eyeCursor4", "gaze") ?: "gaze"
        set(v) = p.edit().putString("eyeCursor4", v).apply()

    /** Goz modu dikey / yatay hassasiyet (merkez etrafinda genisletme). */
    override var eyeVGain: Float
        get() = p.getFloat("eyeVGain", 1.15f)
        set(v) = p.edit().putFloat("eyeVGain", v).apply()
    override var eyeHGain: Float
        get() = p.getFloat("eyeHGain", 1.05f)
        set(v) = p.edit().putFloat("eyeHGain", v).apply()

    /** Bas modu hassasiyeti (carpan). */
    override var eyeHeadGain: Float
        get() = p.getFloat("eyeHeadGain", 1f)
        set(v) = p.edit().putFloat("eyeHeadGain", v).apply()

    /** Kenara bakinca kaydir. */
    override var eyeEdgeScroll: Boolean
        get() = p.getBoolean("eyeEdgeScroll", true)
        set(v) = p.edit().putBoolean("eyeEdgeScroll", v).apply()

    /** Sag/sol goz ters algilaniyorsa. */
    override var eyeSwap: Boolean
        get() = p.getBoolean("eyeSwap2", false)
        set(v) = p.edit().putBoolean("eyeSwap2", v).apply()

    /** Radar modu: Baslat'a basinca el kontrolu yerine insan algilama radari acilir. */
    var radarMode: Boolean
        get() = p.getBoolean("radarMode", false)
        set(v) = p.edit().putBoolean("radarMode", v).apply()

    /** Hassas (uzak) insan algilama: EfficientDet-Lite2. Kapaliysa Lite0 (daha hizli). */
    var radarPrecise: Boolean
        get() = p.getBoolean("radarPrecise", true)
        set(v) = p.edit().putBoolean("radarPrecise", v).apply()

    /** Yas / cinsiyet tahmini. */
    var radarAttrs: Boolean
        get() = p.getBoolean("radarAttrs", true)
        set(v) = p.edit().putBoolean("radarAttrs", v).apply()

    var radarMap: Boolean
        get() = p.getBoolean("radarMap", true)
        set(v) = p.edit().putBoolean("radarMap", v).apply()

    var radarDist: Boolean
        get() = p.getBoolean("radarDist", true)
        set(v) = p.edit().putBoolean("radarDist", v).apply()

    /** Radar modunda arka kamera (false = on kamera). */
    var radarBack: Boolean
        get() = p.getBoolean("radarBack", false)
        set(v) = p.edit().putBoolean("radarBack", v).apply()

    var gpu: Boolean
        get() = p.getBoolean("gpu", true)
        set(v) = p.edit().putBoolean("gpu", v).apply()
}
