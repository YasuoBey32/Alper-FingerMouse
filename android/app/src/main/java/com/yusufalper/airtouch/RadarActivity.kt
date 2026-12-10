package com.yusufalper.airtouch

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Radar modu: on / arka kamerada gorunen herkesi bulur, yuzden yas + cinsiyet tahmini gosterir. */
class RadarActivity : AppCompatActivity() {

    private lateinit var preview: PreviewView
    private lateinit var view: RadarView
    private lateinit var camBtn: TextView
    private lateinit var torchBtn: TextView
    private lateinit var zoomRow: LinearLayout
    private lateinit var executor: ExecutorService
    private lateinit var settings: Settings
    @Volatile private var engine: RadarEngine? = null
    @Volatile private var front = false
    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var torch = false
    private var lastT = 0L
    private val dp get() = resources.displayMetrics.density

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLog.install(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        settings = Settings(this)
        front = !settings.radarBack
        executor = Executors.newSingleThreadExecutor()
        preview = PreviewView(this).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
        view = RadarView(this).apply {
            status = "Modeller yükleniyor…"
            showMap = settings.radarMap
            showDist = settings.radarDist
            showAttrs = settings.radarAttrs
            bottomInset = 64 * dp
        }
        setContentView(layout())
        // Guvenli baslatma: onceki acilista model yuklenirken uygulama kapandiysa
        // (native cokme) bu sefer en sade ayarla ac.
        val guard = getSharedPreferences("radar_guard", MODE_PRIVATE)
        val safe = guard.getBoolean("initPending", false)
        val precise = settings.radarPrecise && !safe
        val attrs = settings.radarAttrs
        executor.execute {
            guard.edit().putBoolean("initPending", true).commit()
            engine = try {
                RadarEngine(this, precise, useOnnx = !safe).also { it.attributes = attrs }
            } catch (e: Throwable) {
                try { RadarEngine(this, false, useOnnx = false).also { it.attributes = attrs } } catch (e2: Throwable) {
                    runOnUiThread { view.status = "Model yüklenemedi: ${e2.message}" }; null
                }
            }
            guard.edit().putBoolean("initPending", false).commit()
            if (intent.getBooleanExtra("selftest", false)) engine?.let { selfTest(it) }
            if (engine != null) runOnUiThread {
                view.status = if (safe) "Güvenli mod (önceki açılış kapandı)" else null
                if (safe) view.postDelayed({ view.status = null }, 3000)
            }
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) bind()
        else ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), 2)
    }

    override fun onRequestPermissionsResult(rc: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(rc, perms, res)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) bind()
        else view.status = "Kamera izni gerekli."
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun layout(): FrameLayout {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        root.addView(preview, FrameLayout.LayoutParams(-1, -1))
        root.addView(view, FrameLayout.LayoutParams(-1, -1))

        // Iki parmakla yakinlastir, dokunarak odakla
        val scale = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                val cam = camera ?: return true
                val z = cam.cameraInfo.zoomState.value ?: return true
                cam.cameraControl.setZoomRatio((z.zoomRatio * d.scaleFactor).coerceIn(z.minZoomRatio, z.maxZoomRatio))
                return true
            }
        })
        view.setOnTouchListener { _, e ->
            scale.onTouchEvent(e)
            if (e.actionMasked == MotionEvent.ACTION_UP && !scale.isInProgress) {
                camera?.let { cam ->
                    val pt = preview.meteringPointFactory.createPoint(e.x, e.y)
                    cam.cameraControl.startFocusAndMetering(
                        FocusMeteringAction.Builder(pt).setAutoCancelDuration(4, TimeUnit.SECONDS).build()
                    )
                }
            }
            true
        }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding((10 * dp).toInt(), (34 * dp).toInt(), (10 * dp).toInt(), 0)
        }
        torchBtn = pill("🔦") { toggleTorch() }
        camBtn = pill(camText()) { switchCam() }
        bar.addView(torchBtn)
        bar.addView(camBtn)
        bar.addView(pill("✕") { finish() })
        root.addView(bar, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        zoomRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, (16 * dp).toInt())
        }
        for (z in listOf(1f, 2f, 5f)) zoomRow.addView(pill("${z.toInt()}x") { setZoom(z) })
        root.addView(zoomRow, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        return root
    }

    private fun camText() = if (front) "🔄 Ön" else "🔄 Arka"

    private fun pill(t: String, on: () -> Unit) = TextView(this).apply {
        text = t; textSize = 14f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
        setPadding((14 * dp).toInt(), (8 * dp).toInt(), (14 * dp).toInt(), (8 * dp).toInt())
        background = GradientDrawable().apply {
            setColor(Color.argb(170, 10, 16, 22)); cornerRadius = 20 * dp
            setStroke((1 * dp).toInt(), Color.rgb(0, 229, 160))
        }
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginStart = (6 * dp).toInt(); marginEnd = (6 * dp).toInt() }
        setOnClickListener { on() }
    }

    private fun setZoom(z: Float) {
        val cam = camera ?: return
        val st = cam.cameraInfo.zoomState.value ?: return
        cam.cameraControl.setZoomRatio(z.coerceIn(st.minZoomRatio, st.maxZoomRatio))
    }

    private fun toggleTorch() {
        val cam = camera ?: return
        if (!cam.cameraInfo.hasFlashUnit()) { view.status = "Bu kamerada fener yok"; view.postDelayed({ view.status = null }, 1500); return }
        torch = !torch
        cam.cameraControl.enableTorch(torch)
        torchBtn.alpha = if (torch) 1f else 0.7f
    }

    private fun switchCam() {
        front = !front
        settings.radarBack = !front
        camBtn.text = camText()
        torch = false
        executor.execute { engine?.reset() }
        bind()
    }

    private fun bind() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val p = future.get(); provider = p
                var sel = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
                if (!p.hasCamera(sel)) {
                    front = !front; camBtn.text = camText()
                    sel = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
                }
                // Onizleme ve analiz ayni en-boy oraninda: kutular goruntuyle tam ust uste gelir
                val rs = ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY).build()
                val pv = Preview.Builder().setResolutionSelector(rs).build()
                pv.setSurfaceProvider(preview.surfaceProvider)
                val analysis = ImageAnalysis.Builder()
                    .setResolutionSelector(
                        ResolutionSelector.Builder()
                            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                            .setResolutionStrategy(
                                androidx.camera.core.resolutionselector.ResolutionStrategy(
                                    android.util.Size(1280, 720),
                                    androidx.camera.core.resolutionselector.ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                                )
                            ).build()
                    )
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .build()
                analysis.setAnalyzer(executor, ::analyze)
                p.unbindAll()
                camera = p.bindToLifecycle(this, sel, pv, analysis)
                torchBtn.alpha = 0.7f
            } catch (e: Exception) {
                view.status = "Kamera açılamadı: ${e.message}"
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun analyze(img: ImageProxy) {
        val eng = engine
        if (eng == null) { img.close(); return }
        try {
            val bmp = img.toBitmap()
            val mirror = front
            val m = Matrix().apply {
                postRotate(img.imageInfo.rotationDegrees.toFloat())
                if (mirror) postScale(-1f, 1f) // on kamera onizlemesi ayna: kare de ayna olsun
            }
            val frame: Bitmap = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            val t = SystemClock.uptimeMillis()
            val people = eng.process(frame, t)
            if (lastT > 0) view.fps = 0.9f * view.fps + 0.1f * (1000f / maxOf(1L, t - lastT))
            lastT = t
            view.fovDeg = eng.fovDeg
            view.stats = eng.stats
            view.update(frame.width, frame.height, people)
        } catch (e: Throwable) {
            runOnUiThread { view.status = "Kare işlenemedi: ${e.message}" }
        } finally {
            img.close()
        }
    }

    /** Test: files/selftest icindeki jpg dosyalari uzerinde motoru calistirir, sonucu loga ve results.txt'ye yazar. */
    private fun selfTest(eng: RadarEngine) {
        val dir = getExternalFilesDir("selftest") ?: return
        val out = StringBuilder()
        var t = SystemClock.uptimeMillis() + 100_000L
        for (f in dir.listFiles().orEmpty().filter { it.name.endsWith(".jpg") }.sortedBy { it.name }) {
            val src = android.graphics.BitmapFactory.decodeFile(f.absolutePath) ?: continue
            val bmp = src.copy(Bitmap.Config.ARGB_8888, false)
            eng.reset()
            var res: List<RadarEngine.Seen> = emptyList()
            val t0 = SystemClock.uptimeMillis()
            repeat(8) { t += 300; res = eng.process(bmp, t) }
            val ms = (SystemClock.uptimeMillis() - t0) / 8
            val line = "${f.name} kisi=${res.size} ${ms}ms/kare " + res.joinToString(" | ") {
                "#${it.id} yas=%.1f±%.1f erkek=%.2f ornek=${it.samples} yuz=${it.face != null} m=%.1f".format(it.age, it.ageSpread, it.male, it.dist)
            }
            android.util.Log.i("RADARTEST", line + " DBG " + eng.debug)
            out.append(line).append(" DBG ").append(eng.debug).append('\n')
        }
        java.io.File(dir, "results.txt").writeText(out.toString())
        android.util.Log.i("RADARTEST", "DONE")
        eng.reset()
    }

    override fun onDestroy() {
        provider?.unbindAll()
        executor.execute { engine?.close(); engine = null }
        executor.shutdown()
        super.onDestroy()
    }
}
