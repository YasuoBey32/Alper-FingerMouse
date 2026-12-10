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

/** On kamera + MediaPipe el takibi. Sadece ekran ustu islem; goruntu kaydedilmez/gonderilmez. */
class CameraService : LifecycleService() {

    companion object {
        const val CH = "airtouch"
        const val ACTION_STOP = "stop"
        const val FAR_PALM = 0.07f
        fun start(ctx: Context) = ContextCompat.startForegroundService(ctx, Intent(ctx, CameraService::class.java))
        fun stop(ctx: Context) = ctx.startService(Intent(ctx, CameraService::class.java).setAction(ACTION_STOP))
    }

    private lateinit var executor: ExecutorService
    private var landmarker: HandLandmarker? = null
    // Uzak el: kadrajin bir bolgesini 2x buyutup ayri bir modelle ara/izle (kucuk el tam karede bulunamiyor)
    private var farLm: HandLandmarker? = null
    private var zoom = false; private var zx = 0.5f; private var zy = 0.45f
    private var miss = 0; private var zmiss = 0
    private var procMs = 0f
    private lateinit var engine: GestureEngine
    private lateinit var eyeEngine: EyeEngine
    private var face: FaceLandmarker? = null
    private var eyeMode = false
    private var provider: ProcessCameraProvider? = null
    private var lastFrameT = 0L

    override fun onCreate() {
        super.onCreate()
        executor = Executors.newSingleThreadExecutor()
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
        executor.execute {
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
            landmarker = try { createLandmarker(s.gpu) } catch (e: Exception) {
                try { createLandmarker(false) } catch (e2: Exception) {
                    AirBus.error("Model yuklenemedi: ${e2.message}"); null
                }
            }
            farLm = try { createLandmarker(s.gpu, 0.5f) } catch (e: Exception) {
                try { createLandmarker(false, 0.5f) } catch (e2: Exception) { null }
            }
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

    private fun analyzeEyes(img: ImageProxy, fl: FaceLandmarker) {
        try {
            val bmp = img.toBitmap()
            val m = Matrix().apply {
                postRotate(img.imageInfo.rotationDegrees.toFloat())
                postScale(-1f, 1f) // ayna: basini saga cevirince imlec saga
            }
            val frame = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, false)
            val t = SystemClock.uptimeMillis()
            val res = fl.detectForVideo(BitmapImageBuilder(frame).build(), t)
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
            if (lastFrameT > 0) AirBus.fps = 0.9f * AirBus.fps + 0.1f * (1000f / maxOf(1L, t - lastFrameT))
            lastFrameT = t
            AirBus.publish(st, null, acts)
        } catch (e: Exception) {
            AirBus.error("Kare islenemedi: ${e.message}")
        } finally {
            img.close()
        }
    }

    private fun analyze(img: ImageProxy) {
        val fl = face
        if (eyeMode) { if (fl == null) img.close() else analyzeEyes(img, fl); return }
        val lm = landmarker
        if (lm == null) { img.close(); return }
        try {
            val t0 = SystemClock.uptimeMillis()
            val bmp = img.toBitmap()
            val m = Matrix().apply {
                postRotate(img.imageInfo.rotationDegrees.toFloat())
                postScale(-1f, 1f) // on kamera: ayna, sag el saga gitsin
            }
            val frame = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, false)
            val t = SystemClock.uptimeMillis()
            val hand = findHand(lm, frame, t)
            val acts = ArrayList<Act>()
            val st = engine.update(hand, t, acts)
            procMs = 0.9f * procMs + 0.1f * (SystemClock.uptimeMillis() - t0)
            AirBus.procMs = procMs; AirBus.far = zoom
            if (lastFrameT > 0) AirBus.fps = 0.9f * AirBus.fps + 0.1f * (1000f / maxOf(1L, t - lastFrameT))
            lastFrameT = t
            AirBus.publish(st, hand, acts)
        } catch (e: Exception) {
            AirBus.error("Kare islenemedi: ${e.message}")
        } finally {
            img.close()
        }
    }

    private fun toHand(r: com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult, x0: Float, y0: Float, sx: Float, sy: Float): Hand? =
        r.landmarks().firstOrNull()?.map { floatArrayOf(x0 + it.x() * sx, y0 + it.y() * sy) }

    /** Bolgeyi (merkez cx,cy; boyut kadrajin yarisi = 2x) kirpip uzak el modeliyle ara; sonuc tam kare koordinatinda. */
    private fun runFar(fl: HandLandmarker, frame: Bitmap, cx: Float, cy: Float, t: Long): Hand? {
        val w = frame.width; val h = frame.height
        val cw = w / 2; val ch = h / 2
        val x0 = (cx * w - cw / 2f).toInt().coerceIn(0, w - cw); val y0 = (cy * h - ch / 2f).toInt().coerceIn(0, h - ch)
        val crop = Bitmap.createBitmap(frame, x0, y0, cw, ch)
        val r = fl.detectForVideo(BitmapImageBuilder(crop).build(), t)
        return toHand(r, x0.toFloat() / w, y0.toFloat() / h, cw.toFloat() / w, ch.toFloat() / h)
    }

    /**
     * Yakin el: tam kare. El kucukse (uzak) ya da tam karede bulunamiyorsa: 2x buyutulmus bolgede izle.
     * Bolge eli takip eder; el buyuyunce (yaklasinca) tam kareye donulur.
     */
    private fun findHand(lm: HandLandmarker, frame: Bitmap, t: Long): Hand? {
        val fl = farLm
        if (!zoom || fl == null) {
            val hand = toHand(lm.detectForVideo(BitmapImageBuilder(frame).build(), t), 0f, 0f, 1f, 1f)
            if (hand != null) {
                miss = 0
                if (fl != null && HandMath.palm(hand) < FAR_PALM) { zoom = true; zmiss = 0; zx = hand[Lm.MIDDLE_MCP][0]; zy = hand[Lm.MIDDLE_MCP][1] }
                return hand
            }
            miss++
            // El yok: her 2 karede bir ortadaki bolgeyi buyutup uzak el ara (bulunursa uzak moda gec)
            if (fl != null && miss >= 4 && miss % 2 == 0) {
                val ccx = if (miss % 4 == 0) 0.5f else zx; val ccy = if (miss % 4 == 0) 0.45f else zy
                val far = runFar(fl, frame, ccx, ccy, t)
                if (far != null) { zoom = true; zmiss = 0; zx = far[Lm.MIDDLE_MCP][0]; zy = far[Lm.MIDDLE_MCP][1]; return far }
            }
            return null
        }
        val hand = runFar(fl, frame, zx, zy, t)
        if (hand == null) {
            zmiss++
            if (zmiss > 8) { zoom = false; zmiss = 0; miss = 0 }
            return null
        }
        zmiss = 0
        val hx = hand[Lm.MIDDLE_MCP][0]; val hy = hand[Lm.MIDDLE_MCP][1]
        // El bolgenin kenarina yaklasirsa bolgeyi ele ortala (cerceve 1/2 boyutta: +-0.25)
        if (kotlin.math.abs(hx - zx) > 0.1f || kotlin.math.abs(hy - zy) > 0.1f) { zx = hx; zy = hy }
        if (HandMath.palm(hand) > FAR_PALM * 1.6f) zoom = false   // yaklasti: tam kareye don
        return hand
    }

    fun togglePause() = if (eyeMode) eyeEngine.setPaused(!eyeEngine.isPaused()) else engine.setPaused(!engine.isPaused())

    override fun onDestroy() {
        provider?.unbindAll()
        AirBus.setRunning(false)
        executor.execute { landmarker?.close(); landmarker = null; farLm?.close(); farLm = null; face?.close(); face = null }
        executor.shutdown()
        super.onDestroy()
    }
}
