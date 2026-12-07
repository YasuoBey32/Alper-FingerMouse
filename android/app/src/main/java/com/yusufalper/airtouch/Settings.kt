package com.yusufalper.airtouch

import android.content.Context

class Settings(ctx: Context) {
    private val p = ctx.getSharedPreferences("airtouch", Context.MODE_PRIVATE)

    /** Kamera kenar boslugu: buyudukce imlec daha hassas (az el hareketiyle tum ekran). */
    var margin: Float
        get() = p.getFloat("margin", 0.18f)
        set(v) = p.edit().putFloat("margin", v).apply()

    var scrollSpeed: Float
        get() = p.getFloat("scroll", 1.0f)
        set(v) = p.edit().putFloat("scroll", v).apply()

    var haptics: Boolean
        get() = p.getBoolean("haptics", true)
        set(v) = p.edit().putBoolean("haptics", v).apply()

    var showPreview: Boolean
        get() = p.getBoolean("preview", true)
        set(v) = p.edit().putBoolean("preview", v).apply()

    /** Savurma esigi carpani: kucuk = daha kolay tetiklenir. */
    var flickSens: Float
        get() = p.getFloat("flick", 1.0f)
        set(v) = p.edit().putFloat("flick", v).apply()

    /** Varsayilan: el saga -> sayfa saga kayar (ekrani elle itmek gibi). Ters: el saga -> sonraki sayfa. */
    var flickInvert: Boolean
        get() = p.getBoolean("flickInv", false)
        set(v) = p.edit().putBoolean("flickInv", v).apply()

    var gpu: Boolean
        get() = p.getBoolean("gpu", true)
        set(v) = p.edit().putBoolean("gpu", v).apply()
}
