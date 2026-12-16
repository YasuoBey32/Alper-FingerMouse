package com.yusufalper.airtouch

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/** Ekran ustu imlec + basili tutma halkasi + kose HUD'unda el iskeleti. Dokunmalari engellemez. */
class CursorOverlay(ctx: Context, private val settings: Settings) : View(ctx) {
    private val dp = resources.displayMetrics.density
    var state = EngineState()
    var hand: Hand? = null
    var toast: String? = null
    var toastUntil = 0L
    var snap: android.graphics.Rect? = null
    private val snapPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.argb(230, 0, 229, 160) }
    /** Dugmeye yapis: izgara bolgesi (null = izgara yok), seviye, bekleme ilerlemesi, imlec soluk mu. */
    var snapGrid: android.graphics.Rect? = null
    var snapLevel = 1
    var snapProgress = 0f
    var snapFaint = false
    private val gridLine = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.argb(150, 255, 255, 255) }
    private val gridFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(60, 0, 229, 160) }
    private val gridShade = Paint().apply { color = Color.argb(70, 0, 0, 0) }
    private val snapBar = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0, 229, 160) }

    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3 * dp }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val prog = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4 * dp; strokeCap = Paint.Cap.ROUND; color = Color.WHITE }
    private val bone = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 2 * dp; color = Color.argb(220, 0, 229, 160) }
    private val joint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val hud = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(150, 11, 15, 20) }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 12 * dp }
    private val big = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 15 * dp; textAlign = Paint.Align.CENTER }
    private val oval = RectF()
    private val dim = Paint().apply { color = Color.argb(225, 7, 10, 16) }
    private val accent = Color.rgb(0, 229, 160)
    private val calTitle = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 24 * dp; textAlign = Paint.Align.CENTER; isFakeBoldText = true }
    private val calText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(190, 200, 210); textSize = 15 * dp; textAlign = Paint.Align.CENTER }
    private val tRing = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3 * dp; color = Color.rgb(0, 229, 160) }
    private val tDot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val barBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(70, 255, 255, 255) }
    private val barFg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0, 229, 160) }

    /** Tam ekran kalibrasyon: karartma, baslik, hedef (kuculen halka), toplam ilerleme cubugu. */
    private fun drawCalibration(c: Canvas, w: Float, h: Float) {
        c.drawRect(0f, 0f, w, h, dim)
        val target = state.mode == "calib"
        // Yazi hedefin ustune binmesin: hedef ustteyse yazi altta
        val ty = if (target && state.y < 0.45f) h * 0.62f else h * 0.24f
        if (state.title.isNotEmpty()) c.drawText(state.title, w / 2, ty, calTitle)
        var ly = ty + 30 * dp
        for (line in state.text.split("\n")) { c.drawText(line, w / 2, ly, calText); ly += 21 * dp }
        if (target) {
            val x = state.x * w; val y = state.y * h
            val r = (34 - 24 * state.progress) * dp
            tRing.alpha = 255
            c.drawCircle(x, y, r, tRing)
            tRing.alpha = 90
            c.drawCircle(x, y, r + 10 * dp * (1 - state.progress), tRing)
            c.drawCircle(x, y, 5 * dp, tDot)
            tDot.color = accent; c.drawCircle(x, y, 2 * dp, tDot); tDot.color = Color.WHITE
        }
        if (state.overall > 0f) {
            val bw = w * 0.6f; val bx = (w - bw) / 2; val by = h - 70 * dp
            c.drawRoundRect(bx, by, bx + bw, by + 6 * dp, 3 * dp, 3 * dp, barBg)
            c.drawRoundRect(bx, by, bx + bw * state.overall.coerceIn(0f, 1f), by + 6 * dp, 3 * dp, 3 * dp, barFg)
        }
    }

    private val bones = intArrayOf(0,1, 1,2, 2,3, 3,4, 0,5, 5,6, 6,7, 7,8, 5,9, 9,10, 10,11, 11,12,
        9,13, 13,14, 14,15, 15,16, 13,17, 17,18, 18,19, 19,20, 0,17)

    private fun color(): Int = when {
        state.paused -> Color.rgb(140, 140, 140)
        state.mode == "pinch" || state.mode == "tap" -> Color.rgb(255, 196, 0)
        state.mode == "drag" -> Color.rgb(255, 80, 80)
        state.mode == "scroll" -> Color.rgb(80, 170, 255)
        state.mode == "hold" -> Color.rgb(200, 120, 255)
        state.mode == "calib" -> Color.rgb(255, 230, 0)
        else -> Color.rgb(0, 229, 160)
    }

    fun label(): String = when {
        state.paused -> "Duraklatildi"
        state.text.isNotEmpty() -> state.text
        state.mode == "drag" -> "Surukle"
        state.mode == "scroll" && state.progress > 0.2f -> "Geri"
        state.mode == "scroll" -> "Kaydir"
        state.mode == "flick" -> "Sayfa"
        state.pose == Pose.PEACE -> "Geri"
        state.pose == Pose.THREE -> "Ana ekran"
        state.pose == Pose.PINKY -> "Son uygulamalar"
        state.pose == Pose.ROCK -> "Bildirimler"
        state.pose == Pose.MIDDLE -> "AirTouch kapat"
        state.pose == Pose.THUMBS_UP -> "Duraklat"
        state.pose == Pose.THUMB_SIDE -> "Ekran goruntusu"
        else -> ""
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        if (state.mode == "calib" || state.mode == "calibmsg") { drawCalibration(c, w, h); return }
        val loc = IntArray(2); getLocationOnScreen(loc)
        snapGrid?.let { g ->
            // Izgara: bolge disi hafif karartilir, bolge 4'e bolunur, secili ceyrek dolu
            val l = g.left - loc[0].toFloat(); val t = g.top - loc[1].toFloat(); val r = g.right - loc[0].toFloat(); val b = g.bottom - loc[1].toFloat()
            if (snapLevel > 1) {
                c.drawRect(0f, 0f, w, t, gridShade); c.drawRect(0f, b, w, h, gridShade)
                c.drawRect(0f, t, l, b, gridShade); c.drawRect(r, t, w, b, gridShade)
            }
            gridLine.strokeWidth = 1.5f * dp
            c.drawRect(l, t, r, b, gridLine)
            c.drawLine((l + r) / 2, t, (l + r) / 2, b, gridLine); c.drawLine(l, (t + b) / 2, r, (t + b) / 2, gridLine)
            snap?.let { q -> c.drawRect(q.left - loc[0].toFloat(), q.top - loc[1].toFloat(), q.right - loc[0].toFloat(), q.bottom - loc[1].toFloat(), gridFill) }
            c.drawText("Izgara $snapLevel/${SnapSelector.LEVELS}", (l + r) / 2, t + 22 * dp, big)
        }
        snap?.let { r ->
            // Overlay ekranin tamamini kaplar (LAYOUT_NO_LIMITS); ekran koordinatlari ile ayni
            val winking = state.mode == "pinch"
            snapPaint.strokeWidth = (if (snapFaint) 3.5f else 2.5f) * dp
            snapPaint.color = if (winking) Color.rgb(255, 196, 0) else Color.argb(230, 0, 229, 160)
            val pad = if (snapGrid != null) 0f else 4 * dp
            val l = r.left - loc[0] - pad; val t = r.top - loc[1] - pad; val rr = r.right - loc[0] + pad; val b = r.bottom - loc[1] + pad
            c.drawRoundRect(l, t, rr, b, 14 * dp, 14 * dp, snapPaint)
            // Bekleme ilerlemesi: cercevenin altinda dolan cubuk
            if (snapProgress > 0f) c.drawRoundRect(l, b + 3 * dp, l + (rr - l) * snapProgress.coerceIn(0f, 1f), b + 7 * dp, 2 * dp, 2 * dp, snapBar)
        }
        if (snapFaint && state.hand && !state.paused && state.mode != "drag") {
            // Dugmeye yapis: imlec sadece soluk bir nokta (bakis birkac cm sapar, asil secim cerceve)
            val x = state.x * w; val y = state.y * h
            fill.color = Color.argb(70, 255, 255, 255)
            c.drawCircle(x, y, 5 * dp, fill)
            val l = label()
            if (l.isNotEmpty() && (state.mode == "scroll" || state.mode == "hold" || state.text.isNotEmpty())) c.drawText(l, x, y - 18 * dp, big)
        } else if (state.hand || state.paused) {
            val x = state.x * w; val y = state.y * h
            val col = color()
            val r = (if (state.mode == "calib") 22 else if (state.mode == "pinch" || state.mode == "drag") 10 else 14) * dp
            fill.color = Color.argb(90, Color.red(col), Color.green(col), Color.blue(col))
            ring.color = col
            c.drawCircle(x, y, r, fill)
            c.drawCircle(x, y, r, ring)
            c.drawCircle(x, y, 2.5f * dp, joint)
            if (state.progress > 0f && state.mode != "pinch") {
                val rr = r + 7 * dp
                oval.set(x - rr, y - rr, x + rr, y + rr)
                c.drawArc(oval, -90f, 360f * state.progress, false, prog)
            }
            val l = label()
            if (l.isNotEmpty() && (state.progress > 0.05f || state.mode == "drag" || state.mode == "scroll" || state.paused || state.text.isNotEmpty()))
                c.drawText(l, x, y - r - 14 * dp, big)
        }
        if (!state.hand && !state.paused && state.text.isNotEmpty()) c.drawText(state.text, w / 2, h / 2, big)
        // Kose HUD: el iskeleti + FPS
        val hd = hand
        if (settings.showPreview && AirBus.running) {
            val s = 92 * dp; val left = w - s - 10 * dp; val top = 40 * dp
            c.drawRoundRect(left, top, left + s, top + s, 12 * dp, 12 * dp, hud)
            if (hd != null) {
                for (i in bones.indices step 2) {
                    val a = hd[bones[i]]; val b = hd[bones[i + 1]]
                    c.drawLine(left + a[0] * s, top + a[1] * s, left + b[0] * s, top + b[1] * s, bone)
                }
                for (p in hd) c.drawCircle(left + p[0] * s, top + p[1] * s, 1.8f * dp, joint)
            }
            // Iki satir, ekrana sigacak sekilde (sag kenarda kesilmesin)
            val l1 = "${AirBus.fps.toInt()} fps  ${AirBus.procMs.toInt()}ms  model ${AirBus.modelMs.toInt()}ms"
            val l2 = (if (AirBus.far) "uzak · " else "") + AirBus.delegate + " · " + state.debug.ifEmpty { state.pose.name.lowercase() }
            for ((i, ln) in listOf(l1, l2).withIndex()) {
                val tw = text.measureText(ln)
                val tx = minOf(left + 6 * dp, w - 4 * dp - tw).coerceAtLeast(4 * dp)
                val ty = top + s + (13 + 15 * i) * dp
                c.drawRoundRect(tx - 4 * dp, ty - 12 * dp, tx + tw + 4 * dp, ty + 4 * dp, 6 * dp, 6 * dp, hud)
                c.drawText(ln, tx, ty, text)
            }
        }
        val t = toast
        if (t != null && System.currentTimeMillis() < toastUntil) {
            c.drawRoundRect(w / 2 - 110 * dp, h - 140 * dp, w / 2 + 110 * dp, h - 104 * dp, 18 * dp, 18 * dp, hud)
            c.drawText(t, w / 2, h - 116 * dp, big)
        }
    }
}
