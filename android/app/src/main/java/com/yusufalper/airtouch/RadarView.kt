package com.yusufalper.airtouch

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Kamera karesi + kisi kutulari + alt kisimda radar yelpazesi. */
class RadarView(ctx: Context) : View(ctx) {

    private val dp = resources.displayMetrics.density
    private val accent = Color.rgb(0, 229, 160)
    private val blue = Color.rgb(70, 160, 255)
    private val pink = Color.rgb(255, 95, 175)

    @Volatile private var frame: Bitmap? = null
    @Volatile private var people: List<RadarEngine.Seen> = emptyList()
    var fovDeg = 60f
    var fps = 0f
    var status: String? = null

    private val dst = RectF()
    private val bmpP = Paint(Paint.FILTER_BITMAP_FLAG)
    private val boxP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f * dp }
    private val thinP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.2f * dp }
    private val fillP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 14f * dp; typeface = Typeface.DEFAULT_BOLD
    }
    private val smallP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 11.5f * dp }
    private val hudP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accent; textSize = 13f * dp; typeface = Typeface.MONOSPACE
    }

    fun update(f: Bitmap, p: List<RadarEngine.Seen>) { frame = f; people = p }

    private fun colorOf(s: RadarEngine.Seen) = when {
        s.male < 0f -> accent
        s.male >= 0.5f -> blue
        else -> pink
    }

    private fun label(s: RadarEngine.Seen): Pair<String, String> {
        val d = if (s.dist > 0) " · ~%.1f m".format(s.dist) else ""
        if (s.face == null) return "İNSAN #${s.id}" to "yüz görünmüyor$d"
        if (s.samples == 0 || s.male < 0f) return "İNSAN #${s.id}" to "analiz ediliyor…$d"
        val age = s.age.roundToInt()
        val male = s.male >= 0.5f
        val g = when {
            age < 15 && male -> "Erkek çocuk"
            age < 15 -> "Kız çocuk"
            male -> "Erkek"
            else -> "Kadın"
        }
        val conf = ((if (male) s.male else 1f - s.male) * 100).roundToInt()
        return "$g · ~$age yaş" to "%$conf emin$d · #${s.id}"
    }

    override fun onDraw(c: Canvas) {
        c.drawColor(Color.BLACK)
        val f = frame
        if (f != null) {
            val s = max(width / f.width.toFloat(), height / f.height.toFloat())
            val bw = f.width * s; val bh = f.height * s
            val ox = (width - bw) / 2f; val oy = (height - bh) / 2f
            dst.set(ox, oy, ox + bw, oy + bh)
            c.drawBitmap(f, null, dst, bmpP)
            for (p in people) drawPerson(c, p, ox, oy, bw, bh)
        }
        drawRadar(c)
        // HUD
        c.drawText("📡 ALPER RADAR  ${people.size} KİŞİ  ${fps.roundToInt()} FPS", 16 * dp, 100 * dp, hudP)
        status?.let { c.drawText(it, 16 * dp, 120 * dp, smallP) }
        postInvalidateOnAnimation()
    }

    private fun drawPerson(c: Canvas, p: RadarEngine.Seen, ox: Float, oy: Float, bw: Float, bh: Float) {
        val col = colorOf(p)
        val r = RectF(ox + p.box.left * bw, oy + p.box.top * bh, ox + p.box.right * bw, oy + p.box.bottom * bh)
        boxP.color = col
        // Kose braketleri
        val k = min(r.width(), r.height()) * 0.22f
        val path = Path().apply {
            moveTo(r.left, r.top + k); lineTo(r.left, r.top); lineTo(r.left + k, r.top)
            moveTo(r.right - k, r.top); lineTo(r.right, r.top); lineTo(r.right, r.top + k)
            moveTo(r.right, r.bottom - k); lineTo(r.right, r.bottom); lineTo(r.right - k, r.bottom)
            moveTo(r.left + k, r.bottom); lineTo(r.left, r.bottom); lineTo(r.left, r.bottom - k)
        }
        c.drawPath(path, boxP)
        p.face?.let {
            thinP.color = col
            c.drawRect(ox + it.left * bw, oy + it.top * bh, ox + it.right * bw, oy + it.bottom * bh, thinP)
        }
        val (l1, l2) = label(p)
        val tw = max(textP.measureText(l1), smallP.measureText(l2)) + 16 * dp
        val th = 40 * dp
        var tx = r.left.coerceIn(4 * dp, max(4 * dp, width - tw - 4 * dp))
        var ty = r.top - th - 6 * dp
        if (ty < 130 * dp) ty = r.top + 6 * dp
        fillP.color = Color.argb(200, 8, 12, 16)
        c.drawRoundRect(tx, ty, tx + tw, ty + th, 8 * dp, 8 * dp, fillP)
        fillP.color = col
        c.drawRect(tx, ty, tx + 4 * dp, ty + th, fillP)
        tx += 10 * dp
        textP.color = col
        c.drawText(l1, tx, ty + 17 * dp, textP)
        c.drawText(l2, tx, ty + 33 * dp, smallP)
    }

    private fun drawRadar(c: Canvas) {
        val R = min(width * 0.40f, height * 0.24f)
        val cx = width / 2f
        val cy = height - 18 * dp
        val maxM = 6f
        val oval = RectF(cx - R, cy - R, cx + R, cy + R)
        fillP.color = Color.argb(150, 0, 20, 14)
        c.drawArc(oval, 180f, 180f, true, fillP)
        // Kamera gorus acisi yelpazesi
        val half = fovDeg / 2f
        fillP.color = Color.argb(45, 0, 229, 160)
        c.drawArc(oval, -90f - half, fovDeg, true, fillP)
        // Halkalar (metre)
        thinP.color = Color.argb(110, 0, 229, 160)
        for (m in 1..maxM.toInt()) {
            val rr = R * m / maxM
            c.drawArc(RectF(cx - rr, cy - rr, cx + rr, cy + rr), 180f, 180f, false, thinP)
            if (m % 2 == 0) c.drawText("${m}m", cx + 3 * dp, cy - rr + 12 * dp, smallP)
        }
        c.drawLine(cx - R, cy, cx + R, cy, thinP)
        // Tarama cizgisi
        val t = SystemClock.uptimeMillis() / 1000.0
        val a = Math.toRadians((-90.0 + half * sin(t * 2.2)))
        boxP.color = accent
        c.drawLine(cx, cy, cx + (R * cos(a)).toFloat(), cy + (R * sin(a)).toFloat(), boxP)
        // Kisiler
        for (p in people) {
            val ang = Math.toRadians((-90f + p.angle).toDouble())
            val rr = if (p.dist > 0) R * min(p.dist / maxM, 0.97f) else R * 0.9f
            val px = cx + (rr * cos(ang)).toFloat()
            val py = cy + (rr * sin(ang)).toFloat()
            fillP.color = colorOf(p)
            c.drawCircle(px, py, 7 * dp, fillP)
            fillP.color = Color.argb(70, Color.red(colorOf(p)), Color.green(colorOf(p)), Color.blue(colorOf(p)))
            c.drawCircle(px, py, 13 * dp, fillP)
            c.drawText("#${p.id}", px + 9 * dp, py - 6 * dp, smallP)
        }
        fillP.color = accent
        c.drawCircle(cx, cy, 4 * dp, fillP)
    }
}
