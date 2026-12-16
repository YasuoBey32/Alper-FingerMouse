package com.yusufalper.airtouch

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings as SysSettings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.Toast
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var settings: Settings
    private lateinit var status: TextView
    private lateinit var a11yBtn: Button
    private lateinit var startBtn: Button
    private lateinit var radarSw: Switch
    private lateinit var eyeSw: Switch
    private val dp get() = resources.displayMetrics.density
    private val accent = Color.rgb(0, 229, 160)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)
        // 1.12: radar ve goz modu ayni anda acik kalmisa (eski surum) goz modu kazanir; radar Baslat'i ele geciriyordu
        if (settings.radarMode && settings.eyeMode) settings.radarMode = false
        setContentView(build())
        AirBus.statusListener = { runOnUiThread { refresh() } }
        CrashLog.install(this)
        CrashLog.showIfAny(this)
        // Ekstralari sadece ilk acilista isle (dondurme/katlama ile yeniden olusunca tekrar tetiklenmesin)
        if (savedInstanceState == null) handleExtras(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleExtras(intent)
    }

    override fun onResume() { super.onResume(); refresh() }

    private fun a11yOn() = GestureAccessibilityService.instance != null

    private fun refresh() {
        val cam = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        a11yBtn.text = if (a11yOn()) "✓ Erişilebilirlik izni verildi" else "1) Erişilebilirlik iznini aç"
        a11yBtn.isEnabled = !a11yOn()
        startBtn.text = when {
            AirBus.running -> "AirTouch'ı durdur"
            settings.radarMode -> "📡 Radar'ı başlat"
            settings.eyeMode -> "👁 Göz modunu başlat"
            else -> "AirTouch'ı başlat"
        }
        val err = AirBus.lastError
        status.text = when {
            err != null && !AirBus.running -> "Hata: $err"
            settings.radarMode && !AirBus.running -> "Radar modu açık. Başlat'a basınca kamera açılır, kadrajdaki herkes algılanır."
            !a11yOn() -> "Önce erişilebilirlik iznini aç: Ayarlar → Erişilebilirlik → Yüklü uygulamalar → AirTouch."
            !cam -> "Kamera izni gerekli."
            AirBus.running && settings.eyeMode -> "Göz modu aktif. Nereye bakarsan imleç orada; sağ göz kırp = tıkla, sol göz kırp = geri."
            AirBus.running -> "Aktif. Uygulamadan çıkabilirsin; imleç her ekranda çalışır."
            settings.eyeMode -> "Göz modu açık. Başlat'a bas; ilk seferde 6 noktaya sadece gözünle bak."
            else -> "Hazır."
        }
    }

    private fun toggle() {
        if (AirBus.running) { CameraService.stop(this); return }
        if (settings.radarMode) { openRadar(); return }
        if (!a11yOn()) { openA11y(); return }
        val need = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
            need += Manifest.permission.CAMERA
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            need += Manifest.permission.POST_NOTIFICATIONS
        if (need.isNotEmpty()) { ActivityCompat.requestPermissions(this, need.toTypedArray(), 1); return }
        AirBus.lastError = null
        CameraService.start(this)
        refresh()
    }

    override fun onRequestPermissionsResult(rc: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(rc, perms, res)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) toggle()
        else refresh()
    }

    private fun handleExtras(i: Intent?) {
        if (i == null) return
        val toggleReq = i.getBooleanExtra("toggle", false)
        val radarReq = i.getBooleanExtra("radar", false)
        i.removeExtra("toggle"); i.removeExtra("radar")
        if (toggleReq) toggle()
        if (radarReq) openRadar()
    }

    private fun openRadar() {
        // Kamera ayni anda tek yerde acilabilir: AirTouch calisiyorsa durdur
        if (AirBus.running) {
            CameraService.stop(this)
            Toast.makeText(this, "Radar için AirTouch durduruldu", Toast.LENGTH_SHORT).show()
        }
        val selfTest = intent?.getBooleanExtra("selftest", false) == true
        intent?.removeExtra("selftest")
        startActivity(Intent(this, RadarActivity::class.java).putExtra("selftest", selfTest))
    }

    private fun openA11y() = startActivity(Intent(SysSettings.ACTION_ACCESSIBILITY_SETTINGS))

    // ---------------- Arayuz ----------------
    private fun build(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * dp).toInt(), (28 * dp).toInt(), (20 * dp).toInt(), (28 * dp).toInt())
            setBackgroundColor(Color.rgb(11, 15, 20))
        }
        root.addView(TextView(this).apply {
            text = "Alper AirTouch"; textSize = 30f; setTextColor(accent); typeface = Typeface.DEFAULT_BOLD
        })
        root.addView(TextView(this).apply {
            text = "Telefonunu dokunmadan, el hareketleriyle kontrol et."
            textSize = 15f; setTextColor(Color.rgb(170, 180, 190)); setPadding(0, 0, 0, (18 * dp).toInt())
        })
        a11yBtn = button("") { openA11y() }; root.addView(a11yBtn)
        startBtn = button("") { toggle() }; root.addView(startBtn)
        status = TextView(this).apply { textSize = 14f; setTextColor(Color.WHITE); setPadding(0, (10 * dp).toInt(), 0, (18 * dp).toInt()) }
        root.addView(status)

        root.addView(header("Hareketler"))
        val guide = listOf(
            "☝️  İşaret parmağı" to "İmleci oynat (eli kaydır)",
            "🤏  Baş + işaret kısa birleştir" to "Dokun (iki kez = çift dokun)",
            "🤏  Birleştir, tut ve hareket et" to "Canlı sürükle / uzun bas",
            "✌️  V yap, eli aşağı/yukarı indir-kaldır" to "Kaydır (tutunca devam eder)",
            "👋  Açık avucu sağa / sola savur" to "Sayfa değiştir (o yöne)",
            "👍  Başparmak yukarı 1 sn" to "Duraklat / devam",
            "✊  Yumruk" to "Bekle (hiçbir şey yapma)",
        )
        for ((g, a) in guide) root.addView(row(g, a))
        root.addView(header("Hareket kısayolları (dokun, değiştir)"))
        val poseNames = linkedMapOf(
            Pose.PEACE to "✌️  V işareti sabit ~1 sn", Pose.THREE to "🤟  Üç parmak 0.9 sn",
            Pose.PINKY to "🤙  Sadece serçe parmak 0.9 sn", Pose.ROCK to "🤘  İşaret + serçe 0.9 sn",
            Pose.THUMB_SIDE to "👈  Yumruk + başparmak yana 0.9 sn", Pose.MIDDLE to "🖕  Sadece orta parmak 0.9 sn",
        )
        for ((pose, g) in poseNames) {
            val r = row(g, PoseActions.label(settings.poseAction(pose)))
            val lbl = r.getChildAt(1) as TextView
            r.setOnClickListener {
                val keys = PoseActions.all.keys.toList()
                android.app.AlertDialog.Builder(this).setTitle(g.trim())
                    .setSingleChoiceItems(keys.map { PoseActions.label(it) }.toTypedArray(), keys.indexOf(settings.poseAction(pose))) { d, i ->
                        settings.setPoseAction(pose, keys[i]); lbl.text = PoseActions.label(keys[i]); d.dismiss()
                    }.setNegativeButton("Vazgeç", null).show()
            }
            root.addView(r)
        }
        root.addView(button("↺  Kısayolları varsayılana döndür") {
            for (pose in poseNames.keys) settings.setPoseAction(pose, PoseActions.defaults.getValue(pose))
            recreate()
        })

        root.addView(header("📡  Radar modu (insan algılama)"))
        radarSw = switch("Radar modunu aç (el kontrolü yerine)", settings.radarMode) {
            settings.radarMode = it
            if (it) {
                // Radar ve goz modu ayni anda olmaz: biri acilinca digeri kapanir
                if (::eyeSw.isInitialized && eyeSw.isChecked) eyeSw.isChecked = false
                if (AirBus.running) CameraService.stop(this)
                openRadar()
            }
            refresh()
        }
        root.addView(radarSw)
        val radarGuide = listOf(
            "👥  Kadrajdaki herkes" to "Ön ya da arka kamerada görünen tüm insanlar kutulanır, her birine numara verilir",
            "🧑  Yüz görünüyorsa" to "Yaş (aralıkla) + erkek / kadın, yüzde kaç emin olduğuyla",
            "🛰  Alttaki radar" to "Her kişinin yönü ve tahmini uzaklığı (metre)",
            "📊  Üst panel" to "Şu an kaç kişi, kaç erkek / kadın, ortalama yaş, toplam görülen",
            "🤏  İki parmak / 1x 2x 5x" to "Yakınlaştır (uzaktakiler için)  ·  dokun = odakla",
            "🔄  🔦  Sağ üst" to "Ön / arka kamera, fener",
        )
        for ((g, a) in radarGuide) root.addView(row(g, a))
        root.addView(switch("Yaş / cinsiyet tahmini", settings.radarAttrs) { settings.radarAttrs = it })
        root.addView(switch("Hassas uzak algılama (kapalı = daha hızlı)", settings.radarPrecise) { settings.radarPrecise = it })
        root.addView(switch("Radar haritası", settings.radarMap) { settings.radarMap = it })
        root.addView(switch("Uzaklığı göster", settings.radarDist) { settings.radarDist = it })
        root.addView(switch("Arka kamerayla başla", settings.radarBack) { settings.radarBack = it })

        root.addView(header("👁  Göz modu (sadece gözle)"))
        eyeSw = switch("Göz modunu aç (el yerine yüz / göz ile kontrol)", settings.eyeMode) {
            settings.eyeMode = it
            if (it && radarSw.isChecked) radarSw.isChecked = false
            if (AirBus.running) { CameraService.stop(this); status.postDelayed({ CameraService.start(this) }, 700) }
            refresh()
        }
        root.addView(eyeSw)
        root.addView(button("🎯  Göz kalibrasyonunu yenile") {
            settings.eyeCalNeeded = true
            if (AirBus.running && settings.eyeMode) { CameraService.stop(this); status.postDelayed({ CameraService.start(this) }, 700) }
            else Toast.makeText(this, "Göz modunu açıp başlatınca kalibrasyon ekranı gelecek", Toast.LENGTH_LONG).show()
        })
        val eyeGuide = listOf(
            "🎯  İlk açılışta 6 noktaya sadece gözünle bak" to "Kalibrasyon (~15 sn, kaydedilir; sonra her açılışta 1.5 sn merkez)",
            "👀  Kafanı oynatma, sadece gözünle bak" to "Baktığın yere en yakın düğme yeşil çerçeveyle seçilir",
            "🧲  Yeşil çerçeve" to "Sağ gözü kırpınca o düğmeye tıklanır (istersen bakıp beklemek de tıklar)",
            "🔲  Yakında düğme yoksa 4'lü ızgara" to "Bakışla bir parça seç, kırp: o parça yeniden 4'e bölünür (3 kez), sonra ortasına dokunur",
            "↩️  Izgarada hızlı iki kırpma ya da başka yere bakma" to "Izgara başa döner",
            "😉  Sağ gözü kısa kırp" to "Tıkla / aç",
            "😉  Sağ gözü uzun kapalı tut (0.7 sn)" to "Sürükle: sol gözle taşı, sağ gözü açınca bırak",
            "😜  Sol gözü kırp" to "Geri",
            "⬇️  İmleci alt / üst kenarda 1.2 sn tut" to "Aşağı / yukarı kaydır (ayardan kapatılır)",
            "😑  İki gözü 2 sn kapat" to "Yeniden merkezle (ortaya bak)",
            "😌  Normal göz kırpma, gülümseme, aşağı bakma" to "Sayılmaz",
        )
        for ((g, a2) in eyeGuide) root.addView(row(g, a2))
        root.addView(slider("Dikey hassasiyet (aşağı/yukarı yetişmiyorsa artır)", ((settings.eyeVGain - 0.8f) / 1.2f * 100).toInt()) {
            settings.eyeVGain = 0.8f + it / 100f * 1.2f
        })
        root.addView(slider("Yatay hassasiyet", ((settings.eyeHGain - 0.8f) / 1.2f * 100).toInt()) {
            settings.eyeHGain = 0.8f + it / 100f * 1.2f
        })
        root.addView(switch("İmleci gözle değil kafa çevirerek yönet", settings.eyeCursor == "head") {
            settings.eyeCursor = if (it) "head" else "gaze"
            if (!it) settings.eyeCalNeeded = true
        })
        root.addView(slider("Kafa hassasiyeti (az çevirip çok gitsin istiyorsan artır)", ((settings.eyeHeadGain - 0.5f) / 1.5f * 100).toInt()) {
            settings.eyeHeadGain = 0.5f + it / 100f * 1.5f
        })
        root.addView(switch("Sağ / sol gözü ters çevir", settings.eyeSwap) { settings.eyeSwap = it })
        root.addView(switch("Göz: düğmeye yapış (kapalı = serbest imleç)", settings.eyeSnapTarget) { settings.eyeSnapTarget = it })
        root.addView(switch("Bakarak tıkla (düğmede bekleyince)", settings.eyeDwell) { settings.eyeDwell = it })
        root.addView(slider("Bekleme süresi (0.6 - 2 sn)", ((settings.eyeDwellMs - 600) / 14).coerceIn(0, 100)) {
            settings.eyeDwellMs = 600 + it * 14
        })
        root.addView(switch("Düğme arama, hep 4'lü ızgara kullan", settings.eyeGridOnly) { settings.eyeGridOnly = it })
        root.addView(switch("Serbest imleçte mıknatıs: tıklamayı en yakın simgeye yapıştır", settings.eyeSnap) { settings.eyeSnap = it })
        root.addView(switch("Kenara bakınca kaydır", settings.eyeEdgeScroll) { settings.eyeEdgeScroll = it })
        root.addView(slider("Göz imleci sabitliği", ((settings.eyeDeadzone - 0.004f) / 0.03f * 100).toInt()) {
            settings.eyeDeadzone = 0.004f + it / 100f * 0.03f
        })

        root.addView(header("Ayarlar"))
        root.addView(slider("İmleç hassasiyeti", ((settings.margin - 0.05f) / 0.30f * 100).toInt()) {
            settings.margin = 0.05f + it / 100f * 0.30f
        })
        root.addView(slider("Kaydırma hızı", ((settings.scrollSpeed - 0.5f) / 1.5f * 100).toInt()) {
            settings.scrollSpeed = 0.5f + it / 100f * 1.5f
        })
        root.addView(slider("Sayfa savurma kolaylığı", ((1.6f - settings.flickSens) / 1.1f * 100).toInt()) {
            settings.flickSens = 1.6f - it / 100f * 1.1f
        })
        root.addView(switch("Savurma yönünü ters çevir", settings.flickInvert) { settings.flickInvert = it })
        root.addView(switch("Titreşimli geri bildirim", settings.haptics) { settings.haptics = it })
        root.addView(switch("Köşede el iskeleti + FPS", settings.showPreview) { settings.showPreview = it })
        root.addView(switch("GPU hızlandırma (yeniden başlatınca)", settings.gpu) { settings.gpu = it })

        root.addView(TextView(this).apply {
            text = "\nİpuçları: Telefonu sabit bir yere koy, elin kameradan 30-50 cm uzakta olsun, ortam aydınlık olsun. " +
                "Bildirim çekmecesine AirTouch kutucuğunu ekleyip hızlı aç/kapat yapabilirsin.\n\n" +
                "Gizlilik: Kamera görüntüsü sadece cihazda işlenir; kaydedilmez, hiçbir yere gönderilmez. " +
                "Ekran içeriği okunmaz."
            textSize = 13f; setTextColor(Color.rgb(140, 150, 160))
        })
        return ScrollView(this).apply { addView(root); setBackgroundColor(Color.rgb(11, 15, 20)) }
    }

    private fun button(t: String, on: () -> Unit) = Button(this).apply {
        text = t; isAllCaps = false; textSize = 16f; setTextColor(Color.rgb(11, 15, 20))
        background = GradientDrawable().apply { setColor(accent); cornerRadius = 14 * dp }
        layoutParams = LinearLayout.LayoutParams(-1, (54 * dp).toInt()).apply { topMargin = (10 * dp).toInt() }
        setOnClickListener { on() }
    }

    private fun header(t: String) = TextView(this).apply {
        text = t; textSize = 18f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
        setPadding(0, (16 * dp).toInt(), 0, (8 * dp).toInt())
    }

    private fun row(g: String, a: String) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding((12 * dp).toInt(), (8 * dp).toInt(), (12 * dp).toInt(), (8 * dp).toInt())
        background = GradientDrawable().apply { setColor(Color.rgb(20, 27, 35)); cornerRadius = 10 * dp }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = (6 * dp).toInt() }
        addView(TextView(context).apply { text = g; textSize = 14f; setTextColor(Color.WHITE) })
        addView(TextView(context).apply { text = a; textSize = 13f; setTextColor(accent) })
    }

    private fun slider(label: String, value: Int, on: (Int) -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(TextView(context).apply { text = label; setTextColor(Color.WHITE); textSize = 14f })
        addView(SeekBar(context).apply {
            max = 100; progress = value.coerceIn(0, 100)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) { if (u) on(p) }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        })
    }

    @Suppress("UseSwitchCompatOrMaterialCode")
    private fun switch(label: String, value: Boolean, on: (Boolean) -> Unit) = Switch(this).apply {
        text = label; isChecked = value; setTextColor(Color.WHITE); textSize = 14f; gravity = Gravity.CENTER_VERTICAL
        setPadding(0, (8 * dp).toInt(), 0, (8 * dp).toInt())
        setOnCheckedChangeListener { _, c -> on(c) }
    }
}
