package com.yusufalper.airtouch

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.SystemClock
import android.util.Size
import android.view.Gravity
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** Radar modu: on / arka kamerada gorunen herkesi bulur, yuzden yas + cinsiyet tahmini gosterir. */
class RadarActivity : AppCompatActivity() {

    private lateinit var view: RadarView
    private lateinit var camBtn: TextView
    private lateinit var executor: ExecutorService
    private lateinit var settings: Settings
    @Volatile private var engine: RadarEngine? = null
    @Volatile private var front = false
    private var provider: ProcessCameraProvider? = null
    private var lastT = 0L
    private val dp get() = resources.displayMetrics.density

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        settings = Settings(this)
        front = !settings.radarBack
        executor = Executors.newSingleThreadExecutor()
        view = RadarView(this)
        view.status = "Modeller yükleniyor…"
        setContentView(layout())
        executor.execute {
            engine = try { RadarEngine(this) } catch (e: Exception) {
                runOnUiThread { view.status = "Model yüklenemedi: ${e.message}" }; null
            }
            if (engine != null) runOnUiThread { view.status = null }
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) bind()
        else ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), 2)
    }

    override fun onRequestPermissionsResult(rc: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(rc, perms, res)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) bind()
        else view.status = "Kamera izni gerekli."
    }

    private fun layout(): FrameLayout {
        val root = FrameLayout(this)
        root.addView(view, FrameLayout.LayoutParams(-1, -1))
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding((12 * dp).toInt(), (36 * dp).toInt(), (12 * dp).toInt(), 0)
        }
        camBtn = pill(camText()) { switchCam() }
        bar.addView(camBtn)
        bar.addView(pill("✕ Kapat") { finish() })
        root.addView(bar, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        return root
    }

    private fun camText() = if (front) "🔄 Ön kamera" else "🔄 Arka kamera"

    private fun pill(t: String, on: () -> Unit) = TextView(this).apply {
        text = t; textSize = 14f; setTextColor(Color.WHITE)
        setPadding((14 * dp).toInt(), (8 * dp).toInt(), (14 * dp).toInt(), (8 * dp).toInt())
        background = GradientDrawable().apply {
            setColor(Color.argb(170, 10, 16, 22)); cornerRadius = 20 * dp
            setStroke((1 * dp).toInt(), Color.rgb(0, 229, 160))
        }
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginStart = (8 * dp).toInt() }
        setOnClickListener { on() }
    }

    private fun switchCam() {
        front = !front
        settings.radarBack = !front
        camBtn.text = camText()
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
                val analysis = ImageAnalysis.Builder()
                    .setResolutionSelector(
                        ResolutionSelector.Builder().setResolutionStrategy(
                            ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
                        ).build()
                    )
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .build()
                analysis.setAnalyzer(executor, ::analyze)
                p.unbindAll()
                p.bindToLifecycle(this, sel, analysis)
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
                if (mirror) postScale(-1f, 1f) // on kamera: ayna gibi gorunsun
            }
            val frame: Bitmap = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            val t = SystemClock.uptimeMillis()
            val people = eng.process(frame, t)
            if (lastT > 0) view.fps = 0.9f * view.fps + 0.1f * (1000f / maxOf(1L, t - lastT))
            lastT = t
            view.fovDeg = eng.fovDeg
            view.update(frame, people)
        } catch (e: Exception) {
            runOnUiThread { view.status = "Kare işlenemedi: ${e.message}" }
        } finally {
            img.close()
        }
    }

    override fun onDestroy() {
        provider?.unbindAll()
        executor.execute { engine?.close(); engine = null }
        executor.shutdown()
        super.onDestroy()
    }
}
