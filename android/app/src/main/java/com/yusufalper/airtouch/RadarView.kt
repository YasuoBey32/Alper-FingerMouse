package com.yusufalper.airtouch

import android.content.Context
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

/** Kamera onizlemesinin ustune: kisi kutulari, etiketler, istatistik ve radar. */
class RadarView(ctx: Context) : View(ctx) {

    private val dp = resources.displayMetrics.density
    private val accent = Color.rgb(0, 229, 160)
    private val blue = Color.rgb(70, 160, 255)
    private val pink = Color.rgb(255, 95, 175)

    @Volatile private var people: List<RadarEngine.Seen> = emptyList()
    @Volatile private var frameW = 720
    @Volatile private var frameH = 1280
    @Volatile var stats: RadarEngine.Stats? = null
    var fovDeg = 60f
    var fps = 0f
    var status: String? = null
    var showMap = true
    var showDist = true
    var showAttrs = true
    var bottomInset = 0f

    /** Ekranda cizilen (yumusak hareket eden) kutular, kimlige gore. */
    private val shown = HashMap<Int, RectF>()

    private val boxP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f * dp; strokeCap = Paint.Cap.ROUND }
    private val thinP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.2f * dp }
    private val fillP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 15f * dp; typeface = Typeface.DEFAULT_BOLD }
    private val smallP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(220, 228, 235); textSize = 11.5f * dp }
    private val hudP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent; textSize = 12.5f * dp; typeface = Typeface.MONOSPACE }

    fun update(fw: Int, fh: Int, p: List<RadarEngine.Seen>) { frameW = fw; frameH = fh; people = p }

    private fun colorOf(s: RadarEngine.Seen) = when {
        !showAttrs || s.male < 0f || s.samples < 2 -> accent
        s.male >= 0.5f -> blue
        else -> pink
    }

    private fun label(s: RadarEngine.Seen): Pair<String, String> {
        val d = if (showDist && s.dist > 0) "~%.1f m".format(s.dist) else ""
        fun join(vararg x: String) = x.filter { it.isNotEmpty() }.joinToString(" · ")
        if (!showAttrs) return "KİŞİ #${s.id}" to join(if (s.face == null) "yüz yok" else "yüz", d)
        if (s.face == null && s.samples < 2) return "KİŞİ #${s.id}" to join("yüz görünmüyor", d)
        if (s.samples < 2 || s.male < 0f) return "KİŞİ #${s.id}" to join(if (s.frontal) "analiz ediliyor…" else "yüzünü çevirsin", d)
        val age = s.age.roundToInt()
        val lo = max(1, (s.age - s.ageSpread).roundToInt()); val hi = (s.age + s.ageSpread).roundToInt()
        val male = s.male >= 0.5f
        val g = when {
            age < 14 && male -> "Erkek çocuk"
            age < 14 -> "Kız çocuk"
            male -> "Erkek"
            else -> "Kadın"
        }
        val conf = ((if (male) s.male else 1f - s.male) * 100).roundToInt().coerceAtMost(99)
        return "$g · $age yaş" to join("$lo–$hi", "%$conf", d, "#${s.id}")
    }

    override fun onDraw(c: Canvas) {
        val fw = frameW.toFloat(); val fh = frameH.toFloat()
        // PreviewView FILL_CENTER ile ayni donusum
        val s = max(width / fw, height / fh)
        val bw = fw * s; val bh = fh * s
        val ox = (width - bw) / 2f; val oy = (height - bh) / 2f
        val ps = people
        val ids = HashSet<Int>()
        for (p in ps) {
            ids += p.id
            val target = RectF(ox + p.box.left * bw, oy + p.box.top * bh, ox + p.box.right * bw, oy + p.box.bottom * bh)
            val r = shown.getOrPut(p.id) { RectF(target) }
            r.left += (target.left - r.left) * 0.35f; r.top += (target.top - r.top) * 0.35f
            r.right += (target.right - r.right) * 0.35f; r.bottom += (target.bottom - r.bottom) * 0.35f
            drawPerson(c, p, r, ox, oy, bw, bh)
        }
        shown.keys.retainAll(ids)

        if (showMap) drawRadar(c, ps)
        drawHud(c)
        postInvalidateOnAnimation()
    }

    private fun drawHud(c: Canvas) {
        val st = stats
        val y = 96 * dp
        fillP.color = Color.argb(150, 6, 10, 14)
        c.drawRoundRect(10 * dp, y - 18 * dp, width - 10 * dp, y + 26 * dp, 10 * dp, 10 * dp, fillP)
        c.drawText("📡 ALPER RADAR   ${people.size} KİŞİ   ${fps.roundToInt()} FPS", 18 * dp, y, hudP)
        val line2 = status ?: if (st == null) "" else buildString {
            if (showAttrs) {
                append("♂ ${st.men}  ♀ ${st.women}")
                if (st.avgAge > 0) append("  ·  ort. ${st.avgAge.roundToInt()} yaş")
                append("  ·  ")
            }
            append("toplam görülen: ${st.total}")
        }
        c.drawText(line2, 18 * dp, y + 18 * dp, smallP)
    }

    private fun drawPerson(c: Canvas, p: RadarEngine.Seen, r: RectF, ox: Float, oy: Float, bw: Float, bh: Float) {
        val col = colorOf(p)
        boxP.color = col
        val k = min(r.width(), r.height()) * 0.22f
        val path = Path().apply {
            moveTo(r.left, r.top + k); lineTo(r.left, r.top); lineTo(r.left + k, r.top)
            moveTo(r.right - k, r.top); lineTo(r.right, r.top); lineTo(r.right, r.top + k)
            moveTo(r.right, r.bottom - k); lineTo(r.right, r.bottom); lineTo(r.right - k, r.bottom)
            moveTo(r.left + k, r.bottom); lineTo(r.left, r.bottom); lineTo(r.left, r.bottom - k)
        }
        c.drawPath(path, boxP)
        fillP.color = Color.argb(28, Color.red(col), Color.green(col), Color.blue(col))
        c.drawRect(r, fillP)
        p.face?.let {
            thinP.color = col
            c.drawRect(ox + it.left * bw, oy + it.top * bh, ox + it.right * bw, oy + it.bottom * bh, thinP)
        }
        val (l1, l2) = label(p)
        val tw = max(textP.measureText(l1), smallP.measureText(l2)) + 20 * dp
        val th = 42 * dp
        var tx = r.left.coerceIn(6 * dp, max(6 * dp, width - tw - 6 * dp))
        var ty = r.top - th - 6 * dp
        if (ty < 128 * dp) ty = r.top + 8 * dp
        fillP.color = Color.argb(215, 8, 12, 16)
        c.drawRoundRect(tx, ty, tx + tw, ty + th, 9 * dp, 9 * dp, fillP)
        fillP.color = col
        c.drawRoundRect(tx, ty, tx + 4 * dp, ty + th, 2 * dp, 2 * dp, fillP)
        tx += 12 * dp
        textP.color = col
        c.drawText(l1, tx, ty + 18 * dp, textP)
        c.drawText(l2, tx, ty + 34 * dp, smallP)
    }

    private fun drawRadar(c: Canvas, ps: List<RadarEngine.Seen>) {
        val R = min(width * 0.38f, height * 0.22f)
        val cx = width / 2f
        val cy = height - bottomInset - 10 * dp
        val maxM = 6f
        val oval = RectF(cx - R, cy - R, cx + R, cy + R)
        fillP.color = Color.argb(160, 0, 18, 13)
        c.drawArc(oval, 180f, 180f, true, fillP)
        val half = fovDeg / 2f
        fillP.color = Color.argb(45, 0, 229, 160)
        c.drawArc(oval, -90f - half, fovDeg, true, fillP)
        thinP.color = Color.argb(110, 0, 229, 160)
        for (m in 1..maxM.toInt()) {
            val rr = R * m / maxM
            c.drawArc(RectF(cx - rr, cy - rr, cx + rr, cy + rr), 180f, 180f, false, thinP)
            if (m % 2 == 0) c.drawText("${m}m", cx + 3 * dp, cy - rr + 12 * dp, smallP)
        }
        c.drawLine(cx - R, cy, cx + R, cy, thinP)
        val t = SystemClock.uptimeMillis() / 1000.0
        val a = Math.toRadians(-90.0 + half * sin(t * 2.2))
        boxP.color = accent
        c.drawLine(cx, cy, cx + (R * cos(a)).toFloat(), cy + (R * sin(a)).toFloat(), boxP)
        for (p in ps) {
            val ang = Math.toRadians((-90f + p.angle).toDouble())
            val rr = if (p.dist > 0) R * min(p.dist / maxM, 0.97f) else R * 0.9f
            val px = cx + (rr * cos(ang)).toFloat()
            val py = cy + (rr * sin(ang)).toFloat()
            val col = colorOf(p)
            fillP.color = Color.argb(70, Color.red(col), Color.green(col), Color.blue(col))
            c.drawCircle(px, py, 13 * dp, fillP)
            fillP.color = col
            c.drawCircle(px, py, 6.5f * dp, fillP)
            c.drawText("#${p.id}", px + 9 * dp, py - 6 * dp, smallP)
        }
        fillP.color = accent
        c.drawCircle(cx, cy, 4 * dp, fillP)
    }
}
