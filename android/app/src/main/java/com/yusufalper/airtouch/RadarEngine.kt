package com.yusufalper.airtouch

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.RectF
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.components.containers.Detection
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facedetector.FaceDetector
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector
import org.tensorflow.lite.Interpreter
import java.io.Closeable
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Alper Radar motoru: karedeki tum insanlari bulur (govde + yuz), kararli kimlikle takip eder,
 * yuzden yas / cinsiyet tahmin eder. Her sey cihazda; kare kaydedilmez, gonderilmez.
 *
 * Modeller:
 *  - Insan: MediaPipe EfficientDet-Lite2 (hassas) / Lite0 (hizli)
 *  - Yuz + 6 nokta: MediaPipe BlazeFace short range (+ uzaktakiler icin bas bolgesi buyutulup tekrar aranir)
 *  - Yas + cinsiyet: InsightFace genderage (MIT) + shubham0204 UTKFace modelleri (MIT), birlesik (ensemble)
 */
class RadarEngine(ctx: Context, precise: Boolean, useOnnx: Boolean = true) : Closeable {

    data class Seen(
        val id: Int,
        val box: RectF,          // 0..1, cizilen karede
        val face: RectF?,
        val age: Float,          // -1: bilinmiyor
        val ageSpread: Float,    // +- yil
        val male: Float,         // 0..1, -1: bilinmiyor
        val dist: Float,         // metre, -1: bilinmiyor
        val angle: Float,        // derece (sag +)
        val samples: Int,
        val frontal: Boolean,    // yuz su an analize uygun mu
    )

    data class Stats(val now: Int, val men: Int, val women: Int, val avgAge: Float, val total: Int)

    private class Face(val box: RectF, val kp: FloatArray?) // kp: 6 nokta x,y (piksel)

    private class Track(val id: Int, val born: Long) {
        var body: RectF? = null
        var face: Face? = null
        var sm: RectF? = null           // yumusatilmis kutu (piksel)
        val ages = ArrayDeque<Pair<Float, Float>>()  // (yas, agirlik)
        var maleLogit = 0f; var maleW = 0f
        var n = 0
        var seen = 0L
        var attrT = 0L
        var dist = -1f
        var counted = false
    }

    private class Cand(val body: RectF?, var face: Face?)

    private val objDet: ObjectDetector
    private val faceDet: FaceDetector
    private val ageNet: Interpreter
    private val genNet: Interpreter
    private val ortEnv: OrtEnvironment? = if (useOnnx) try { OrtEnvironment.getEnvironment() } catch (e: Throwable) { null } else null
    private val gaNet: OrtSession?
    private val ageIn = ByteBuffer.allocateDirect(200 * 200 * 3 * 4).order(ByteOrder.nativeOrder())
    private val genIn = ByteBuffer.allocateDirect(128 * 128 * 3 * 4).order(ByteOrder.nativeOrder())
    private val gaIn = FloatBuffer.allocate(3 * 96 * 96)
    private val tracks = ArrayList<Track>()
    private var nextId = 1
    private var totalSeen = 0

    @Volatile var fovDeg = 60f
        private set
    @Volatile var stats = Stats(0, 0, 0, -1f, 0)
        private set
    @Volatile var attributes = true
    /** Son yas/cinsiyet cikarimi (test icin). */
    @Volatile var debug = ""

    init {
        objDet = createObj(ctx, if (precise) "efficientdet_lite2.tflite" else "efficientdet_lite0.tflite")
        faceDet = FaceDetector.createFromOptions(
            ctx, FaceDetector.FaceDetectorOptions.builder()
                .setBaseOptions(BaseOptions.builder().setModelAssetPath("blaze_face_short_range.tflite").build())
                .setRunningMode(RunningMode.IMAGE)
                .setMinDetectionConfidence(0.55f)
                .build()
        )
        ageNet = Interpreter(map(ctx, "age_model.tflite"), Interpreter.Options().setNumThreads(2))
        genNet = Interpreter(map(ctx, "gender_model.tflite"), Interpreter.Options().setNumThreads(2))
        val env0 = ortEnv
        gaNet = if (env0 == null) null else try {
            env0.createSession(
                ctx.assets.open("genderage.onnx").use { it.readBytes() },
                OrtSession.SessionOptions().apply { setIntraOpNumThreads(2) }
            )
        } catch (e: Throwable) { null }
    }

    private fun createObj(ctx: Context, model: String): ObjectDetector {
        fun make(d: Delegate) = ObjectDetector.createFromOptions(
            ctx, ObjectDetector.ObjectDetectorOptions.builder()
                .setBaseOptions(BaseOptions.builder().setModelAssetPath(model).setDelegate(d).build())
                .setRunningMode(RunningMode.IMAGE)
                .setMaxResults(15)
                .setScoreThreshold(0.38f)
                .setCategoryAllowlist(listOf("person"))
                .build()
        )
        // GPU delegate bazi cihazlarda native cokme yapiyor: sadece CPU (XNNPACK) kullan
        return make(Delegate.CPU)
    }

    private fun map(ctx: Context, name: String): MappedByteBuffer =
        ctx.assets.openFd(name).use { fd ->
            FileInputStream(fd.fileDescriptor).use { s ->
                s.channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
            }
        }

    private fun toFace(d: Detection, ox: Float, oy: Float, k: Float, iw: Int, ih: Int): Face {
        val b = d.boundingBox()
        val kp = d.keypoints().orElse(null)?.takeIf { it.size >= 3 }?.let { list ->
            FloatArray(list.size * 2).also { a ->
                list.forEachIndexed { i, p -> a[2 * i] = ox + p.x() * iw * k; a[2 * i + 1] = oy + p.y() * ih * k }
            }
        }
        return Face(RectF(ox + b.left * k, oy + b.top * k, ox + b.right * k, oy + b.bottom * k), kp)
    }

    fun process(frame: Bitmap, now: Long): List<Seen> {
        val w = frame.width.toFloat()
        val h = frame.height.toFloat()
        val fpx = max(w, h) * 0.785f       // uzun kenar ~65 derece
        fovDeg = Math.toDegrees(2.0 * atan(w / 2.0 / fpx)).toFloat()

        val img = BitmapImageBuilder(frame).build()
        val bodies = objDet.detect(img).detections().map { RectF(it.boundingBox()) }
            .filter { it.width() > 10 && it.height() > 18 }
        val faces = faceDet.detect(img).detections().map { toFace(it, 0f, 0f, 1f, frame.width, frame.height) }

        // Govde <-> yuz eslestirme
        val cands = ArrayList<Cand>()
        val used = BooleanArray(faces.size)
        for (b in bodies.sortedByDescending { it.height() }) {
            var best = -1; var bestA = 0f
            for (i in faces.indices) {
                if (used[i]) continue
                val f = faces[i].box
                if (f.centerX() in b.left..b.right && f.centerY() in b.top..(b.top + b.height() * 0.6f)) {
                    val a = f.width() * f.height()
                    if (a > bestA) { bestA = a; best = i }
                }
            }
            if (best >= 0) used[best] = true
            cands += Cand(b, if (best >= 0) faces[best] else null)
        }
        // Uzaktakiler: bas bolgesini buyutup yuzu tekrar ara
        var crops = 0
        for (c in cands) {
            val b = c.body ?: continue
            if (c.face == null && crops < 3 && b.height() > 50f) { c.face = headSearch(frame, b); crops++ }
        }
        for (i in faces.indices) if (!used[i]) cands += Cand(null, faces[i])

        // Takip
        val free = tracks.toMutableList()
        val out = ArrayList<Seen>()
        for (c in cands) {
            var best: Track? = null; var bestS = 0f
            for (tr in free) { val s = match(tr, c); if (s > bestS) { bestS = s; best = tr } }
            val tr = if (best != null && bestS > 0.22f) { free.remove(best); best }
                     else Track(nextId++, now).also { tracks += it }
            tr.body = c.body; tr.face = c.face; tr.seen = now

            val key = c.body ?: c.face!!.box
            val sm = tr.sm
            tr.sm = if (sm == null) RectF(key) else RectF(
                sm.left + (key.left - sm.left) * 0.55f, sm.top + (key.top - sm.top) * 0.55f,
                sm.right + (key.right - sm.right) * 0.55f, sm.bottom + (key.bottom - sm.bottom) * 0.55f
            )
            if (!tr.counted && now - tr.born > 800) { tr.counted = true; totalSeen++ }

            val f = c.face
            val q = f?.let { quality(it) } ?: 0f
            if (attributes && f != null && q > 0f && now - tr.attrT > 200) {
                tr.attrT = now
                infer(frame, f)?.let { (a, m) ->
                    tr.ages.addLast(a to q)
                    if (tr.ages.size > 20) tr.ages.removeFirst()
                    tr.maleLogit += m * q; tr.maleW += q
                    if (tr.maleW > 12f) { tr.maleLogit *= 12f / tr.maleW; tr.maleW = 12f } // eski orneklerin etkisi azalsin
                    tr.n++
                }
            }

            val d = distance(c, fpx, h)
            if (d > 0) tr.dist = if (tr.dist < 0) d else tr.dist + (d - tr.dist) * 0.25f

            val (age, spread) = ageOf(tr)
            val male = if (tr.maleW > 0f) 1f / (1f + exp(-tr.maleLogit / tr.maleW)) else -1f
            val s = tr.sm!!
            out += Seen(
                tr.id,
                RectF(s.left / w, s.top / h, s.right / w, s.bottom / h),
                f?.box?.let { RectF(it.left / w, it.top / h, it.right / w, it.bottom / h) },
                age, spread, male, tr.dist,
                Math.toDegrees(atan(((s.centerX() - w / 2f) / fpx).toDouble())).toFloat(),
                tr.n, q > 0f,
            )
        }
        tracks.removeAll { now - it.seen > 1500 }

        val known = out.filter { it.male >= 0f && it.samples >= 2 }
        val ages = known.filter { it.age > 0 }.map { it.age }
        stats = Stats(
            out.size, known.count { it.male >= 0.5f }, known.count { it.male < 0.5f },
            if (ages.isEmpty()) -1f else ages.average().toFloat(), max(totalSeen, out.size)
        )
        return out
    }

    fun reset() { tracks.clear() }

    /** Agirlikli medyan yas + yayilim. */
    private fun ageOf(tr: Track): Pair<Float, Float> {
        if (tr.ages.isEmpty()) return -1f to 0f
        val s = tr.ages.sortedBy { it.first }
        val tot = s.sumOf { it.second.toDouble() }
        var acc = 0.0; var med = s.last().first
        for ((a, wt) in s) { acc += wt; if (acc >= tot / 2) { med = a; break } }
        val mean = s.sumOf { (it.first * it.second).toDouble() } / tot
        val sd = sqrt(s.sumOf { ((it.first - mean) * (it.first - mean) * it.second).toDouble() } / tot).toFloat()
        val spread = (3f + med * 0.12f + sd * 0.5f + 6f / tr.ages.size).coerceIn(3f, 15f)
        return med to spread
    }

    /** 0: analize uygun degil; >0 agirlik (buyuk, karsidan bakan yuz = yuksek). */
    private fun quality(f: Face): Float {
        val wpx = f.box.width()
        if (wpx < 28f) return 0f
        var q = min(1f, (wpx - 20f) / 80f)
        val kp = f.kp
        if (kp != null && kp.size >= 6) {
            val ex = (kp[0] + kp[2]) / 2f; val ed = hypot(kp[2] - kp[0], kp[3] - kp[1])
            if (ed > 1f) {
                val yaw = abs(kp[4] - ex) / ed            // burun goz ortasindan ne kadar kaymis
                if (yaw > 0.6f) return 0f
                q *= (1f - yaw)
            }
        }
        return q
    }

    private fun distance(c: Cand, fpx: Float, h: Float): Float {
        val f = c.face
        if (f != null && f.box.width() > 4f) {
            val kp = f.kp
            // Goz arasi mesafe (~6.3 cm) bas donuslerinden daha az etkilenir
            if (kp != null && kp.size >= 4) {
                val ed = hypot(kp[2] - kp[0], kp[3] - kp[1])
                if (ed > 3f) return (0.063f * fpx / ed).coerceIn(0.2f, 25f)
            }
            return (0.15f * fpx / f.box.width()).coerceIn(0.2f, 25f)
        }
        val b = c.body ?: return -1f
        val whole = b.top > h * 0.02f && b.bottom < h * 0.97f
        val d = if (whole) 1.7f * fpx / b.height() else 0.45f * fpx / b.width()
        return d.coerceIn(0.2f, 25f)
    }

    private fun match(tr: Track, c: Cand): Float {
        val tb = tr.body; val cb = c.body; val tf = tr.face?.box; val cf = c.face?.box
        val a: RectF; val b: RectF
        when {
            tb != null && cb != null -> { a = tb; b = cb }
            tf != null && cf != null -> { a = tf; b = cf }
            else -> { a = tb ?: tf ?: return 0f; b = cb ?: cf ?: return 0f }
        }
        val iou = iou(a, b)
        val dd = hypot(a.centerX() - b.centerX(), a.centerY() - b.centerY()) / max(1f, max(a.width(), a.height()))
        val near = if (dd < 0.8f) 0.5f * (1f - dd / 0.8f) else 0f
        return max(iou, near)
    }

    private fun iou(a: RectF, b: RectF): Float {
        val l = max(a.left, b.left); val t = max(a.top, b.top)
        val r = min(a.right, b.right); val bt = min(a.bottom, b.bottom)
        if (r <= l || bt <= t) return 0f
        val i = (r - l) * (bt - t)
        return i / (a.width() * a.height() + b.width() * b.height() - i)
    }

    private fun headSearch(frame: Bitmap, b: RectF): Face? {
        val hh = min(b.height() * 0.5f, b.width() * 1.4f)
        val l = (b.left - b.width() * 0.15f).toInt().coerceIn(0, frame.width - 1)
        val r = (b.right + b.width() * 0.15f).toInt().coerceIn(l + 1, frame.width)
        val t = (b.top - hh * 0.1f).toInt().coerceIn(0, frame.height - 1)
        val bt = (b.top + hh).toInt().coerceIn(t + 1, frame.height)
        val cw = r - l; val ch = bt - t
        if (cw < 16 || ch < 16) return null
        val crop = Bitmap.createBitmap(frame, l, t, cw, ch)
        val scale = (288f / max(cw, ch)).coerceIn(1f, 5f)
        val img = if (scale > 1.05f)
            Bitmap.createScaledBitmap(crop, (cw * scale).toInt(), (ch * scale).toInt(), true) else crop
        val det = faceDet.detect(BitmapImageBuilder(img).build()).detections()
            .maxByOrNull { it.boundingBox().width() } ?: return null
        return toFace(det, l.toFloat(), t.toFloat(), cw.toFloat() / img.width, img.width, img.height)
    }

    /** Yuzu gozler yatay olacak sekilde dondurup kirpar. k: kutu kenarinin katsayisi. */
    private fun aligned(frame: Bitmap, f: Face, k: Float, out: Int): Bitmap? {
        val box = f.box
        val size = max(box.width(), box.height()) * k
        if (size < 8f) return null
        val cx = box.centerX(); val cy = box.centerY()
        var ang = 0f
        val kp = f.kp
        if (kp != null && kp.size >= 4) {
            // Gozleri resimdeki x'e gore sirala (on kamerada ayna oldugu icin sira degisebilir)
            val (lx, ly, rx, ry) = if (kp[0] <= kp[2]) listOf(kp[0], kp[1], kp[2], kp[3]) else listOf(kp[2], kp[3], kp[0], kp[1])
            val a = Math.toDegrees(atan2((ry - ly).toDouble(), (rx - lx).toDouble())).toFloat()
            if (abs(a) < 45f) ang = a
        }
        val m = Matrix().apply {
            postTranslate(-cx, -cy)
            postRotate(-ang)
            postScale(out / size, out / size)
            postTranslate(out / 2f, out / 2f)
        }
        val dst = Bitmap.createBitmap(out, out, Bitmap.Config.ARGB_8888)
        android.graphics.Canvas(dst).drawBitmap(frame, m, android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
        return dst
    }

    /** (yas, erkek logit). */
    private fun infer(frame: Bitmap, f: Face): Pair<Float, Float>? {
        // 1) InsightFace genderage: kutunun 1.8 kati (BlazeFace kutusuyla en iyi sonuc), 96x96, 0..255 RGB, NCHW
        val net = gaNet; val env = ortEnv
        var gaAge = -1f; var gaMale = 0f
        if (net != null && env != null) {
        val ga = aligned(frame, f, 1.8f, 96) ?: return null
        val px = IntArray(96 * 96)
        ga.getPixels(px, 0, 96, 0, 0, 96, 96)
        gaIn.rewind()
        for (ch in 0 until 3) {
            val sh = 16 - ch * 8
            for (p in px) gaIn.put(((p shr sh) and 0xFF).toFloat())
        }
        gaIn.rewind()
        OnnxTensor.createTensor(env, gaIn, longArrayOf(1, 3, 96, 96)).use { t ->
            net.run(mapOf(net.inputNames.first() to t)).use { r ->
                @Suppress("UNCHECKED_CAST")
                val o = (r[0].value as Array<FloatArray>)[0]
                gaMale = o[1] - o[0]              // [kadin, erkek] logit farki
                gaAge = o[2] * 100f
            }
        }
        }
        // 2) UTKFace modelleri: siki yuz kirpintisi
        val tight = aligned(frame, f, 1.0f, 200) ?: return null
        fill(ageIn, tight, 200)
        val ao = Array(1) { FloatArray(1) }
        ageNet.run(ageIn, ao)
        fill(genIn, tight, 128)
        val go = Array(1) { FloatArray(2) }
        genNet.run(genIn, go)
        val utkAge = ao[0][0] * 116f
        val pm = (go[0][0] / max(1e-6f, go[0][0] + go[0][1])).coerceIn(0.02f, 0.98f)
        val utkMale = kotlin.math.ln(pm / (1f - pm))

        debug = "box=%.0f,%.0f,%.0f,%.0f kp=%s ga=%.1f,%.2f utk=%.1f,%.3f".format(
            f.box.left, f.box.top, f.box.right, f.box.bottom,
            f.kp?.take(6)?.joinToString(",") { "%.0f".format(it) } ?: "-", gaAge, gaMale, utkAge, pm)
        if (gaAge < 0f) return utkAge.coerceIn(1f, 95f) to utkMale
        // Kalibrasyon (10 gercek fotograf, emulator testi): yas 0.6 InsightFace + 0.4 UTK,
        // cinsiyette InsightFace 10/10 dogru, UTK 2 hata -> cinsiyet sadece InsightFace
        val age = (0.6f * gaAge + 0.4f * utkAge).coerceIn(1f, 95f)
        val male = 0.6f * gaMale.coerceIn(-8f, 8f)
        return age to male
    }

    private fun fill(buf: ByteBuffer, src: Bitmap, n: Int) {
        val b = if (src.width == n && src.height == n) src else Bitmap.createScaledBitmap(src, n, n, true)
        val px = IntArray(n * n)
        b.getPixels(px, 0, n, 0, 0, n, n)
        buf.rewind()
        for (p in px) {
            buf.putFloat(((p shr 16) and 0xFF) / 255f)
            buf.putFloat(((p shr 8) and 0xFF) / 255f)
            buf.putFloat((p and 0xFF) / 255f)
        }
        buf.rewind()
    }

    override fun close() {
        objDet.close(); faceDet.close(); ageNet.close(); genNet.close(); gaNet?.close()
    }
}
