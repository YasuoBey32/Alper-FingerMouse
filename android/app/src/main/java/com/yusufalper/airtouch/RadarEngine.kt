package com.yusufalper.airtouch

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facedetector.FaceDetector
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector
import org.tensorflow.lite.Interpreter
import java.io.Closeable
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import kotlin.math.atan
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Radar: karedeki tum insanlari bulur (govde + yuz), takip eder ve yuzden yas / cinsiyet tahmin eder.
 * Her sey cihazda calisir; kare kaydedilmez, hicbir yere gonderilmez.
 *
 * Modeller: MediaPipe EfficientDet-Lite0 (insan), BlazeFace short range (yuz),
 * yas + cinsiyet: shubham0204/Age-Gender_Estimation_TF-Android (MIT, UTKFace ile egitilmis).
 */
class RadarEngine(ctx: Context) : Closeable {

    /** Ekrana cizilecek bir kisi. Kutular 0..1 normalize, cizilen karenin koordinatlarinda. */
    data class Seen(
        val id: Int,
        val box: RectF,
        val face: RectF?,
        val age: Float,      // -1: bilinmiyor
        val male: Float,     // 0..1 erkek olasiligi, -1: bilinmiyor
        val dist: Float,     // metre, -1: bilinmiyor
        val angle: Float,    // derece, kamera eksenine gore (sag +)
        val samples: Int,
    )

    private class Track(val id: Int) {
        var body: RectF? = null
        var face: RectF? = null
        var age = -1f
        var male = -1f
        var n = 0
        var seen = 0L
        var attrT = 0L
        var dist = -1f
    }

    private class Cand(val body: RectF?, var face: RectF?)

    private val objDet: ObjectDetector
    private val faceDet: FaceDetector
    private val ageNet: Interpreter
    private val genNet: Interpreter
    private val ageIn = ByteBuffer.allocateDirect(200 * 200 * 3 * 4).order(ByteOrder.nativeOrder())
    private val genIn = ByteBuffer.allocateDirect(128 * 128 * 3 * 4).order(ByteOrder.nativeOrder())
    private val tracks = ArrayList<Track>()
    private var nextId = 1

    /** Son karenin yatay gorus acisi (derece), radar yelpazesi icin. */
    @Volatile var fovDeg = 60f
        private set

    init {
        objDet = ObjectDetector.createFromOptions(
            ctx, ObjectDetector.ObjectDetectorOptions.builder()
                .setBaseOptions(BaseOptions.builder().setModelAssetPath("efficientdet_lite0.tflite").build())
                .setRunningMode(RunningMode.IMAGE)
                .setMaxResults(12)
                .setScoreThreshold(0.35f)
                .setCategoryAllowlist(listOf("person"))
                .build()
        )
        faceDet = FaceDetector.createFromOptions(
            ctx, FaceDetector.FaceDetectorOptions.builder()
                .setBaseOptions(BaseOptions.builder().setModelAssetPath("blaze_face_short_range.tflite").build())
                .setRunningMode(RunningMode.IMAGE)
                .setMinDetectionConfidence(0.5f)
                .build()
        )
        ageNet = Interpreter(map(ctx, "age_model.tflite"), Interpreter.Options().setNumThreads(2))
        genNet = Interpreter(map(ctx, "gender_model.tflite"), Interpreter.Options().setNumThreads(2))
    }

    private fun map(ctx: Context, name: String): MappedByteBuffer =
        ctx.assets.openFd(name).use { fd ->
            FileInputStream(fd.fileDescriptor).use { s ->
                s.channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
            }
        }

    fun process(frame: Bitmap, now: Long): List<Seen> {
        val w = frame.width.toFloat()
        val h = frame.height.toFloat()
        // Odak uzakligi (piksel): uzun kenar ~65 derece kabul
        val fpx = max(w, h) * 0.785f
        fovDeg = Math.toDegrees(2.0 * atan(w / 2.0 / fpx)).toFloat()

        val img = BitmapImageBuilder(frame).build()
        val bodies = objDet.detect(img).detections().map { RectF(it.boundingBox()) }
            .filter { it.width() > 8 && it.height() > 8 }
        val faces = faceDet.detect(img).detections().map { RectF(it.boundingBox()) }

        // Govde + yuz eslestir
        val cands = ArrayList<Cand>()
        val used = BooleanArray(faces.size)
        for (b in bodies.sortedByDescending { it.height() }) {
            var best = -1; var bestA = 0f
            for (i in faces.indices) {
                if (used[i]) continue
                val f = faces[i]
                if (f.centerX() in b.left..b.right && f.centerY() in b.top..(b.top + b.height() * 0.6f)) {
                    val a = f.width() * f.height()
                    if (a > bestA) { bestA = a; best = i }
                }
            }
            if (best >= 0) used[best] = true
            cands += Cand(b, if (best >= 0) faces[best] else null)
        }
        // Uzaktaki insanlar: bas bolgesini buyutup yuzu orada ara
        var crops = 0
        for (c in cands) {
            val b = c.body ?: continue
            if (c.face == null && crops < 6 && b.height() > 60f) { c.face = headSearch(frame, b); crops++ }
        }
        for (i in faces.indices) if (!used[i]) cands += Cand(null, faces[i])

        // Takip
        val free = tracks.toMutableList()
        val out = ArrayList<Seen>()
        for (c in cands) {
            var best: Track? = null; var bestS = 0f
            for (tr in free) { val s = match(tr, c); if (s > bestS) { bestS = s; best = tr } }
            val tr = if (best != null && bestS > 0.25f) { free.remove(best); best }
                     else Track(nextId++).also { tracks += it }
            tr.body = c.body; tr.face = c.face; tr.seen = now

            val f = c.face
            if (f != null && f.width() >= 22f && now - tr.attrT > 250) {
                tr.attrT = now
                infer(frame, f)?.let { (a, m) ->
                    if (tr.n == 0) { tr.age = a; tr.male = m }
                    else { tr.age += (a - tr.age) * 0.2f; tr.male += (m - tr.male) * 0.25f }
                    tr.n++
                }
            }

            val d = distance(c, fpx, h)
            if (d > 0) tr.dist = if (tr.dist < 0) d else tr.dist + (d - tr.dist) * 0.3f

            val key = c.body ?: c.face!!
            out += Seen(
                tr.id,
                RectF(key.left / w, key.top / h, key.right / w, key.bottom / h),
                f?.let { RectF(it.left / w, it.top / h, it.right / w, it.bottom / h) },
                tr.age, tr.male, tr.dist,
                Math.toDegrees(atan(((key.centerX() - w / 2f) / fpx).toDouble())).toFloat(),
                tr.n,
            )
        }
        tracks.removeAll { now - it.seen > 1500 }
        return out
    }

    fun reset() { tracks.clear() }

    private fun distance(c: Cand, fpx: Float, h: Float): Float {
        val f = c.face
        if (f != null && f.width() > 4f) return (0.15f * fpx / f.width()).coerceIn(0.2f, 25f)
        val b = c.body ?: return -1f
        val whole = b.top > h * 0.02f && b.bottom < h * 0.97f
        val d = if (whole) 1.7f * fpx / b.height() else 0.45f * fpx / b.width()
        return d.coerceIn(0.2f, 25f)
    }

    private fun match(tr: Track, c: Cand): Float {
        val a: RectF; val b: RectF
        val tb = tr.body; val cb = c.body; val tf = tr.face; val cf = c.face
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

    private fun headSearch(frame: Bitmap, b: RectF): RectF? {
        val hh = min(b.height() * 0.5f, b.width() * 1.4f)
        val l = (b.left - b.width() * 0.15f).toInt().coerceIn(0, frame.width - 1)
        val r = (b.right + b.width() * 0.15f).toInt().coerceIn(l + 1, frame.width)
        val t = (b.top - hh * 0.1f).toInt().coerceIn(0, frame.height - 1)
        val bt = (b.top + hh).toInt().coerceIn(t + 1, frame.height)
        val cw = r - l; val ch = bt - t
        if (cw < 16 || ch < 16) return null
        val crop = Bitmap.createBitmap(frame, l, t, cw, ch)
        val scale = (256f / max(cw, ch)).coerceIn(1f, 4f)
        val img = if (scale > 1.05f)
            Bitmap.createScaledBitmap(crop, (cw * scale).toInt(), (ch * scale).toInt(), true) else crop
        val det = faceDet.detect(BitmapImageBuilder(img).build()).detections()
            .maxByOrNull { it.boundingBox().width() } ?: return null
        val bb = det.boundingBox()
        val k = cw.toFloat() / img.width
        return RectF(l + bb.left * k, t + bb.top * k, l + bb.right * k, t + bb.bottom * k)
    }

    /** Yuz kirpintisindan (yas, erkek olasiligi). */
    private fun infer(frame: Bitmap, f: RectF): Pair<Float, Float>? {
        val l = f.left.toInt().coerceIn(0, frame.width - 1)
        val t = f.top.toInt().coerceIn(0, frame.height - 1)
        val r = f.right.toInt().coerceIn(l + 1, frame.width)
        val b = f.bottom.toInt().coerceIn(t + 1, frame.height)
        if (r - l < 8 || b - t < 8) return null
        val crop = Bitmap.createBitmap(frame, l, t, r - l, b - t)
        fill(ageIn, crop, 200)
        val ao = Array(1) { FloatArray(1) }
        ageNet.run(ageIn, ao)
        fill(genIn, crop, 128)
        val go = Array(1) { FloatArray(2) }
        genNet.run(genIn, go)
        val age = (ao[0][0] * 116f).coerceIn(1f, 100f)
        val s = go[0][0] + go[0][1]
        val male = if (s > 0f) go[0][0] / s else 0.5f
        return age to male
    }

    private fun fill(buf: ByteBuffer, src: Bitmap, n: Int) {
        val b = Bitmap.createScaledBitmap(src, n, n, true)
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
        objDet.close(); faceDet.close(); ageNet.close(); genNet.close()
    }
}
