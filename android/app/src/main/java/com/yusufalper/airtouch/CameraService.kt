package com.yusufalper.airtouch

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Matrix
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.util.Range
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import android.os.Build
import android.os.SystemClock
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** On kamera + MediaPipe el takibi. Sadece ekran ustu islem; goruntu kaydedilmez/gonderilmez. */
class CameraService : LifecycleService() {

    companion object {
        const val CH = "airtouch"
        const val ACTION_STOP = "stop"
        const val FAR_PALM = 0.07f
        const val FAR_PX = 320       // uzak bolge modele en fazla bu boyutta verilir (model zaten 192-224 px goruyor)
        fun start(ctx: Context) = ContextCompat.startForegroundService(ctx, Intent(ctx, CameraService::class.java))
        fun stop(ctx: Context) = ctx.startService(Intent(ctx, CameraService::class.java).setAction(ACTION_STOP))
    }

    private lateinit var executor: ExecutorService
    private lateinit var infer: ExecutorService
    @Volatile private var near: Slot? = null
    @Volatile private var far: Slot? = null
    private val landmarker: HandLandmarker? get() = near?.lm
    private var modelMs = 0f
    // Uzak el: kadrajin bir bolgesini 2x buyutup ayri bir modelle ara/izle (kucuk el tam karede bulunamiyor)
    private val farLm: HandLandmarker? get() = far?.lm
    @Volatile private var zoom = false; private var zx = 0.5f; private var zy = 0.45f
    private var miss = 0; private var zmiss = 0
    private var procMs = 0f
    private lateinit var engine: GestureEngine
    private lateinit var eyeEngine: EyeEngine
    @Volatile private var face: FaceLandmarker? = null
    @Volatile private var eyeMode = false
    private var provider: ProcessCameraProvider? = null
    private var lastFrameT = 0L

    override fun onCreate() {
        super.onCreate()
        executor = Executors.newSingleThreadExecutor()
        infer = Executors.newSingleThreadExecutor()
        engine = GestureEngine(Settings(this))
        eyeEngine = EyeEngine(Settings(this))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        try {
            ServiceCompat.startForeground(
                this, 7, notification(),
                if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA else 0
            )
        } catch (e: Exception) {
            AirBus.error("Kamera servisi baslatilamadi: ${e.message}")
            stopSelf(); return START_NOT_STICKY
        }
        if (landmarker == null && face == null) setup()
        return START_NOT_STICKY
    }

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26)
            nm.createNotificationChannel(NotificationChannel(CH, "AirTouch", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, CameraService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CH)
            .setSmallIcon(R.drawable.ic_hand)
            .setContentTitle("Alper AirTouch aktif")
            .setContentText(if (Settings(this).eyeMode) "Göz modu: bak = imleç, sağ göz kırp = tıkla, sol göz kırp = geri"
                else "El hareketleri izleniyor. Basparmak yukari 1 sn: duraklat")
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0, "Durdur", stop)
            .build()
    }

    private fun createLandmarker(gpu: Boolean, conf: Float = 0.7f): HandLandmarker {
        val base = BaseOptions.builder().setModelAssetPath("hand_landmarker.task")
            .setDelegate(if (gpu) Delegate.GPU else Delegate.CPU).build()
        val opts = HandLandmarker.HandLandmarkerOptions.builder()
            .setBaseOptions(base)
            .setRunningMode(RunningMode.VIDEO)
            .setNumHands(1)
            .setMinHandDetectionConfidence(conf)
            .setMinHandPresenceConfidence(conf)
            .setMinTrackingConfidence(if (conf < 0.6f) 0.5f else 0.6f)
            .build()
        return HandLandmarker.createFromOptions(this, opts)
    }

    private fun createFace(gpu: Boolean): FaceLandmarker {
        val base = BaseOptions.builder().setModelAssetPath("face_landmarker.task")
            .setDelegate(if (gpu) Delegate.GPU else Delegate.CPU).build()
        val opts = FaceLandmarker.FaceLandmarkerOptions.builder()
            .setBaseOptions(base)
            .setRunningMode(RunningMode.VIDEO)
            .setNumFaces(1)
            .setOutputFaceBlendshapes(true)
            .setMinFaceDetectionConfidence(0.6f)
            .setMinFacePresenceConfidence(0.6f)
            .setMinTrackingConfidence(0.6f)
            .build()
        return FaceLandmarker.createFromOptions(this, opts)
    }

    /** On kameranin destekledigi en yuksek FPS araligi (60'a kadar; alt siniri en az 15, karanlikta cok dusmesin). */
    private fun frontFpsRange(): Range<Int>? = try {
        val cm = getSystemService(CameraManager::class.java)
        cm.cameraIdList.mapNotNull { id ->
            val c = cm.getCameraCharacteristics(id)
            if (c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT)
                c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)?.toList() else null
        }.flatten().filter { it.upper in 24..60 && it.lower >= 15 }.maxWithOrNull(compareBy({ it.upper }, { it.lower }))
    } catch (e: Exception) { null }

    @OptIn(markerClass = [ExperimentalCamera2Interop::class])
    private fun setup() {
        eyeMode = Settings(this).eyeMode
        infer.execute {
            val s = Settings(this)
            eyeMode = s.eyeMode
            if (eyeMode) {
                face = try { createFace(false) } catch (e: Exception) {
                    try { createFace(false) } catch (e2: Exception) {
                        AirBus.error("Goz modeli yuklenemedi: ${e2.message}"); null
                    }
                }
                eyeEngine.recalibrate()
                return@execute
            }
            near = Slot(0.7f).also { it.init(s.gpu) }
            if (near?.lm == null) AirBus.error("Model yuklenemedi")
            far = Slot(0.5f).also { it.init(s.gpu) }
        }
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val p = future.get(); provider = p
                val analysis = ImageAnalysis.Builder()
                    .setResolutionSelector(
                        ResolutionSelector.Builder().setResolutionStrategy(
                            ResolutionStrategy(if (eyeMode) Size(640, 480) else Size(960, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
                        ).build()
                    )
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .also { b -> frontFpsRange()?.let { r ->
                        Camera2Interop.Extender(b).setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, r)
                    } }
                    .build()
                analysis.setAnalyzer(executor, ::analyze)
                p.unbindAll()
                p.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, analysis)
                AirBus.lastError = null
                AirBus.setRunning(true)
            } catch (e: Exception) {
                AirBus.error("On kamera acilamadi: ${e.message}")
                stopSelf()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    // ------------------------------------------------------------ boru hatti
    // Kamera is parcacigi kareyi bitmap'e cevirir (ve gerekirse dondurur), model ayri is parcaciginda kosar:
    // donusum ile model ust uste biner, kare hizi = 1000 / model suresi. Model mesgulse sadece EN SON kare bekler.
    private class Frame(val raw: Bitmap, val rot: Int, val full: Bitmap?, val t0: Long)
    private val pending = AtomicReference<Frame?>(null)
    private val busy = AtomicBoolean(false)

    private fun upright(bmp: Bitmap, rot: Int): Bitmap {
        val m = Matrix().apply {
            postRotate(rot.toFloat())
            postScale(-1f, 1f) // on kamera: ayna, sag el saga gitsin
        }
        return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, false)
    }

    /** Gorunen (donmus + aynali) normalize nokta -> ham kamera karesindeki normalize nokta. */
    private fun toRaw(u: Float, v: Float, rot: Int): FloatArray {
        val a = 1f - u; val b = v
        return when (((rot % 360) + 360) % 360) {
            90 -> floatArrayOf(b, 1f - a)
            180 -> floatArrayOf(1f - a, 1f - b)
            270 -> floatArrayOf(1f - b, a)
            else -> floatArrayOf(a, b)
        }
    }

    private fun analyze(img: ImageProxy) {
        try {
            if (eyeMode) { if (face == null) return }
            else if (landmarker == null) return
            val t0 = SystemClock.uptimeMillis()
            val raw = img.toBitmap(); val rot = img.imageInfo.rotationDegrees
            // Uzak modda tam kare donusumu gereksiz: model sadece kucuk bolgeyi alir (kirpip orada dondururuz)
            val full = if (!eyeMode && zoom && farLm != null) null else upright(raw, rot)
            pending.set(Frame(raw, rot, full, t0))
            if (busy.compareAndSet(false, true)) infer.execute(::drain)
        } catch (e: Exception) {
            AirBus.error("Kare islenemedi: ${e.message}")
        } finally {
            img.close()
        }
    }

    private fun drain() {
        try {
            while (true) {
                val f = pending.getAndSet(null) ?: break
                try { if (eyeMode) face?.let { processEyes(f, it) } else landmarker?.let { process(f, it) } }
                catch (e: Exception) { AirBus.error("Kare islenemedi: ${e.message}") }
            }
        } finally {
            busy.set(false)
            // yaris: biz cikarken yeni kare geldiyse tekrar basla
            if (pending.get() != null && busy.compareAndSet(false, true)) infer.execute(::drain)
        }
    }

    private fun tick(t: Long, t0: Long) {
        procMs = 0.9f * procMs + 0.1f * (SystemClock.uptimeMillis() - t0)
        AirBus.procMs = procMs
        if (lastFrameT > 0) AirBus.fps = 0.9f * AirBus.fps + 0.1f * (1000f / maxOf(1L, t - lastFrameT))
        lastFrameT = t
    }

    private fun processEyes(f: Frame, fl: FaceLandmarker) {
        val frame = f.full ?: upright(f.raw, f.rot)
        val t = maxOf(SystemClock.uptimeMillis(), lastFrameT + 1)
        val m0 = SystemClock.uptimeMillis()
        val res = fl.detectForVideo(BitmapImageBuilder(frame).build(), t)
        modelMs = 0.9f * modelMs + 0.1f * (SystemClock.uptimeMillis() - m0); AirBus.modelMs = modelMs
        val pts: List<FloatArray>? = res.faceLandmarks().firstOrNull()?.map { floatArrayOf(it.x(), it.y()) }
        val acts = ArrayList<Act>()
        // Bakis blendshape'leri: [inR, outR, upR, downR, inL, outL, upL, downL]
        val bs = FloatArray(8)
        val names = arrayOf("eyeLookInRight", "eyeLookOutRight", "eyeLookUpRight", "eyeLookDownRight",
            "eyeLookInLeft", "eyeLookOutLeft", "eyeLookUpLeft", "eyeLookDownLeft")
        res.faceBlendshapes().orElse(null)?.firstOrNull()?.forEach { c ->
            val i = names.indexOf(c.categoryName()); if (i >= 0) bs[i] = c.score()
        }
        val st = eyeEngine.update(pts, if (pts != null) bs else null, t, acts)
        tick(t, f.t0)
        AirBus.far = false; AirBus.delegate = "cpu"
        AirBus.publish(st, null, acts)
    }

    private fun process(f: Frame, lm: HandLandmarker) {
        val t = maxOf(SystemClock.uptimeMillis(), lastFrameT + 1)
        val hand = findHand(lm, f, t)
        val acts = ArrayList<Act>()
        val st = engine.update(hand, t, acts)
        tick(t, f.t0)
        AirBus.far = zoom
        AirBus.publish(st, hand, acts)
    }

    private fun toHand(r: com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult, x0: Float, y0: Float, sx: Float, sy: Float): Hand? =
        r.landmarks().firstOrNull()?.map { floatArrayOf(x0 + it.x() * sx, y0 + it.y() * sy) }

    // ------------------------------------------------------------ model + otomatik GPU/CPU secimi
    // Bazi telefonlarda GPU (bitmap yukleme/geri okuma yuzunden) CPU'dan yavas. Her model icin ikisini de
    // olcup hizli olani tutuyoruz: once ayardaki, ~45 karede ortalama, sonra digeri, kazanan kalir.
    private inner class Slot(val conf: Float) {
        var lm: HandLandmarker? = null; var gpu = false
        var n = 0; var sum = 0f; var firstMs = -1f; var decided = false
        var lastT = 0L
        fun init(wantGpu: Boolean) {
            lm = try { createLandmarker(wantGpu, conf).also { gpu = wantGpu } } catch (e: Exception) {
                try { createLandmarker(false, conf).also { gpu = false; decided = true } } catch (e2: Exception) { null }
            }
        }
        fun detect(bmp: Bitmap, t0: Long): com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult? {
            val l = lm ?: return null
            val t = maxOf(t0, lastT + 1); lastT = t
            val m0 = SystemClock.uptimeMillis()
            val r = l.detectForVideo(BitmapImageBuilder(bmp).build(), t)
            val dt = (SystemClock.uptimeMillis() - m0).toFloat()
            modelMs = 0.9f * modelMs + 0.1f * dt; AirBus.modelMs = modelMs
            AirBus.delegate = if (gpu) "gpu" else "cpu"
            if (!decided) {
                n++
                if (n > 15) sum += dt          // ilk kareler isinma, sayma
                if (n >= 60) bench()
            }
            return r
        }
        private fun bench() {
            val ms = sum / (n - 15)
            if (firstMs < 0f) {
                // ikinci delegate'i dene
                val alt = try { createLandmarker(!gpu, conf) } catch (e: Exception) { null }
                if (alt == null) { decided = true; return }
                firstMs = ms; lm?.close(); lm = alt; gpu = !gpu; n = 0; sum = 0f
            } else {
                decided = true
                if (ms > firstMs * 1.05f) {
                    val back = try { createLandmarker(!gpu, conf) } catch (e: Exception) { null }
                    if (back != null) { lm?.close(); lm = back; gpu = !gpu }
                }
            }
        }
        fun close() { lm?.close(); lm = null }
    }

    /**
     * Uzak bolge: merkez (cx,cy), boyut kadrajin yarisi (2x). Ham (donmemis) kareden SADECE o bolge kesilip
     * dondurulur/aynalanir ve modele kucultulerek verilir (tam kare donusumu yok -> hizli). Sonuc tam kare koordinatinda.
     */
    private fun runFar(sl: Slot, f: Frame, cx: Float, cy: Float, t: Long): Hand? {
        val sw = 0.5f; val sh = 0.5f
        val x0 = (cx - sw / 2).coerceIn(0f, 1f - sw); val y0 = (cy - sh / 2).coerceIn(0f, 1f - sh)
        val crop: Bitmap = if (f.full != null) {
            val w = f.full.width; val h = f.full.height
            Bitmap.createBitmap(f.full, (x0 * w).toInt(), (y0 * h).toInt(), (sw * w).toInt(), (sh * h).toInt())
        } else {
            val r = f.raw
            // gorunen (donmus+aynali) dikdortgenin ham karedeki karsiligi
            val a = toRaw(x0, y0, f.rot); val b = toRaw(x0 + sw, y0 + sh, f.rot)
            val rx0 = (minOf(a[0], b[0]) * r.width).toInt().coerceIn(0, r.width - 2)
            val ry0 = (minOf(a[1], b[1]) * r.height).toInt().coerceIn(0, r.height - 2)
            val rw = ((kotlin.math.abs(a[0] - b[0])) * r.width).toInt().coerceIn(2, r.width - rx0)
            val rh = ((kotlin.math.abs(a[1] - b[1])) * r.height).toInt().coerceIn(2, r.height - ry0)
            val big = maxOf(rw, rh)
            val k = if (big > FAR_PX) FAR_PX.toFloat() / big else 1f
            val m = Matrix().apply { postRotate(f.rot.toFloat()); postScale(-k, k) }
            Bitmap.createBitmap(r, rx0, ry0, rw, rh, m, true)
        }
        val res = sl.detect(crop, t) ?: return null
        return toHand(res, x0, y0, sw, sh)
    }

    /**
     * Yakin el: tam kare. El kucukse (uzak) ya da tam karede bulunamiyorsa: 2x buyutulmus bolgede izle.
     * Bolge eli takip eder; el buyuyunce (yaklasinca) tam kareye donulur.
     */
    private fun findHand(lm: HandLandmarker, f: Frame, t: Long): Hand? {
        val fs = far
        val farOk = fs?.lm != null
        if (!zoom || !farOk || fs == null) {
            val full = f.full ?: upright(f.raw, f.rot)
            val fr = Frame(f.raw, f.rot, full, f.t0)
            // Yakin el icin tam cozunurluk gereksiz (model zaten 224'e kucultur): yariya indirip ver,
            // GPU'ya yukleme/donusum suresi ~4 kat azalir -> FPS dususleri azalir. Uzak kirpma yine tam kareden.
            val nb = if (full.width > 560) Bitmap.createScaledBitmap(full, full.width / 2, full.height / 2, true) else full
            val hand = near?.detect(nb, t)?.let { toHand(it, 0f, 0f, 1f, 1f) }
            if (hand != null) {
                miss = 0
                if (farOk && HandMath.palm(hand) < FAR_PALM) { zoom = true; zmiss = 0; zx = hand[Lm.MIDDLE_MCP][0]; zy = hand[Lm.MIDDLE_MCP][1] }
                return hand
            }
            miss++
            // El yok: her 3 karede bir bolgeyi buyutup uzak el ara (bulunursa uzak moda gec)
            if (farOk && fs != null && miss >= 4 && miss % 3 == 0) {
                val ccx = if (miss % 6 == 0) 0.5f else zx; val ccy = if (miss % 6 == 0) 0.45f else zy
                val fh = runFar(fs, fr, ccx, ccy, t)
                if (fh != null) { zoom = true; zmiss = 0; zx = fh[Lm.MIDDLE_MCP][0]; zy = fh[Lm.MIDDLE_MCP][1]; return fh }
            }
            return null
        }
        val hand = runFar(fs, f, zx, zy, t)
        if (hand == null) {
            zmiss++
            if (zmiss > 8) { zoom = false; zmiss = 0; miss = 0 }
            return null
        }
        zmiss = 0
        val hx = hand[Lm.MIDDLE_MCP][0]; val hy = hand[Lm.MIDDLE_MCP][1]
        // El bolgenin kenarina yaklasirsa bolgeyi ele ortala (cerceve 1/2 boyutta: +-0.25).
        // Sik kaydirma modelin takibini bozup avuc aramayi (yavas) tetikler: sadece kenara yaklasinca kaydir.
        if (kotlin.math.abs(hx - zx) > 0.13f || kotlin.math.abs(hy - zy) > 0.13f) { zx = hx; zy = hy }
        if (HandMath.palm(hand) > FAR_PALM * 1.6f) zoom = false   // yaklasti: tam kareye don
        return hand
    }

    fun togglePause() = if (eyeMode) eyeEngine.setPaused(!eyeEngine.isPaused()) else engine.setPaused(!engine.isPaused())

    override fun onDestroy() {
        provider?.unbindAll()
        AirBus.setRunning(false)
        infer.execute { near?.close(); near = null; far?.close(); far = null; face?.close(); face = null }
        infer.shutdown()
        executor.shutdown()
        super.onDestroy()
    }
}
