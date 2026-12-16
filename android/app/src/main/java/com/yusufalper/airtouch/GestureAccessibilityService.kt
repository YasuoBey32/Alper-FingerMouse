package com.yusufalper.airtouch

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import kotlin.math.max
import kotlin.math.min

/** Hareketleri gercek dokunmaya ceviren servis. Goz modu miknatisi icin sadece tiklanabilir ogelerin konumunu okur (metin okumaz, hicbir yere gondermez). */
class GestureAccessibilityService : AccessibilityService(), AirBus.Sink {

    companion object { @Volatile var instance: GestureAccessibilityService? = null }

    private lateinit var wm: WindowManager
    private lateinit var settings: Settings
    private var overlay: CursorOverlay? = null

    override fun onServiceConnected() {
        instance = this
        settings = Settings(this)
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        AirBus.sink = this
        AirBus.statusListener?.invoke()
        if (AirBus.running) showOverlay()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Dugmeye yapis: pencere icerigi degisti, hedef listesi yenilenecek (kisilmis, arka planda)
        if (event != null) snapDirty = true
    }
    override fun onInterrupt() {}

    override fun onDestroy() {
        hideOverlay()
        snapThread?.quitSafely(); snapThread = null; snapHandler = null
        if (AirBus.sink === this) AirBus.sink = null
        instance = null
        AirBus.statusListener?.invoke()
        super.onDestroy()
    }

    private fun showOverlay() {
        if (overlay != null) return
        val v = CursorOverlay(this, settings)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        if (Build.VERSION.SDK_INT >= 28)
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        wm.addView(v, lp)
        overlay = v
    }

    private fun hideOverlay() {
        overlay?.let { runCatching { wm.removeView(it) } }
        overlay = null
    }

    /** Katlanabilir ekran / donme icin her seferinde guncel boyut. */
    private fun screen(): Point {
        val o = overlay
        if (o != null && o.width > 0) return Point(o.width, o.height)
        return if (Build.VERSION.SDK_INT >= 30) {
            val b = wm.currentWindowMetrics.bounds; Point(b.width(), b.height())
        } else {
            val p = Point(); @Suppress("DEPRECATION") wm.defaultDisplay.getRealSize(p); p
        }
    }

    override fun onRunning(running: Boolean) { if (running) showOverlay() else hideOverlay() }

    override fun onState(s: EngineState, hand: Hand?) {
        val o = overlay ?: return
        o.state = s; o.hand = hand
        if (snapActive()) { snapFrame(o, s); o.invalidate(); return }
        o.snapGrid = null; o.snapFaint = false; o.snapProgress = 0f
        // Serbest imlec miknatisi: bakilan yerin yakinindaki tiklanabilir hedefi vurgula (saniyede ~6 kez)
        if (settings.eyeMode && settings.eyeSnap && (s.mode == "move" || s.mode == "pinch")) {
            val now = System.currentTimeMillis()
            if (now - snapAt > 160) { snapAt = now; val (px, py) = px(s.x, s.y); o.snap = findTarget(px, py) }
        } else o.snap = null
        o.invalidate()
    }

    private var snapAt = 0L

    // ---------------------------------------------------------------- dugmeye yapis (1.16)
    private var selector: SnapSelector? = null
    @Volatile private var snapDirty = true
    private var snapCollectAt = 0L
    private var snapBusy = false
    private var snapNodes: Map<SnapBox, AccessibilityNodeInfo> = emptyMap()
    private var snapThread: android.os.HandlerThread? = null
    private var snapHandler: android.os.Handler? = null
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    private fun snapActive() = settings.eyeMode && settings.eyeSnapTarget

    private fun selector(): SnapSelector {
        val sc = screen()
        val sel = selector ?: SnapSelector(sc.x.toFloat(), sc.y.toFloat(), resources.displayMetrics.density).also { selector = it }
        sel.resize(sc.x.toFloat(), sc.y.toFloat())
        sel.dwellMs = if (settings.eyeDwell) settings.eyeDwellMs.toLong() else 0L
        sel.gridOnly = settings.eyeGridOnly
        return sel
    }

    /** Her kare: bakis noktasini seciciye ver, vurguyu ciz, bekleme dolduysa tikla. */
    private fun snapFrame(o: CursorOverlay, s: EngineState) {
        val now = android.os.SystemClock.uptimeMillis()
        val sel = selector()
        o.snapFaint = true
        if (s.mode == "calib" || s.mode == "calibmsg") { o.snap = null; o.snapGrid = null; return }
        refreshTargets(now)
        val out = when {
            s.paused -> SnapOut.None
            !s.hand -> sel.faceLost(now)
            else -> {
                val (gx, gy) = px(s.x, s.y)
                val frozen = s.mode != "move"   // kirpma, surukleme, kaydirma suruyor
                sel.update(gx, gy, now, frozen)
            }
        }
        snapDo(out)
        val hl = sel.highlight()
        o.snap = hl?.let { Rect(it.l.toInt(), it.t.toInt(), it.r.toInt(), it.b.toInt()) }
        o.snapGrid = if (sel.mode == "grid") sel.region.let { Rect(it.l.toInt(), it.t.toInt(), it.r.toInt(), it.b.toInt()) } else null
        o.snapLevel = sel.level
        o.snapProgress = sel.progress
    }

    private fun snapDo(out: SnapOut) {
        when (out) {
            is SnapOut.Click -> clickBox(out.box)
            is SnapOut.Tap -> tapPx(out.x, out.y)
            SnapOut.Zoom -> buzz(15)
            SnapOut.Reset -> buzz(30)
            else -> {}
        }
    }

    /** Hedefe tikla: once erisilebilirlik ACTION_CLICK, olmazsa kutunun merkezine dokunma. */
    private fun clickBox(b: SnapBox) {
        val n = snapNodes[b]
        val ok = n != null && runCatching { n.refresh() && (n.isClickable || n.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }) && n.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)
        if (ok) buzz(12) else tapPx(b.cx, b.cy)
        snapDirty = true
    }

    /** Hedef listesini yenile: icerik degistiyse en fazla 300 ms'de bir, degismediyse 1.5 sn'de bir. */
    private fun refreshTargets(now: Long) {
        if (snapBusy) return
        val due = now - snapCollectAt >= (if (snapDirty) 300L else 1500L)
        if (!due) return
        snapBusy = true; snapDirty = false; snapCollectAt = now
        val h = snapHandler ?: run {
            val th = android.os.HandlerThread("snap").also { it.start(); snapThread = it }
            android.os.Handler(th.looper).also { snapHandler = it }
        }
        val sc = screen()
        h.post {
            val found = runCatching { collectTargets(sc) }.getOrDefault(emptyList())
            mainHandler.post {
                snapBusy = false
                snapNodes = found.toMap()
                selector?.setTargets(found.map { it.first })
            }
        }
    }

    /** Gorunen tiklanabilir / odaklanabilir ogeler ve ekran kutulari (tum etkilesimli pencereler, ustteki pencere alttakini orter). */
    private fun collectTargets(sc: Point): List<Pair<SnapBox, AccessibilityNodeInfo>> {
        val roots = ArrayList<Pair<AccessibilityNodeInfo, Rect?>>()
        val ws = runCatching { windows }.getOrNull().orEmpty()
            .filter { it.type != android.view.accessibility.AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
            .sortedByDescending { it.layer }
        for (w in ws) { val r = runCatching { w.root }.getOrNull() ?: continue; val b = Rect(); w.getBoundsInScreen(b); roots += r to b }
        if (roots.isEmpty()) runCatching { rootInActiveWindow }.getOrNull()?.let { roots += it to null }
        val res = ArrayList<Pair<SnapBox, AccessibilityNodeInfo>>()
        val covered = ArrayList<Rect>()
        val maxArea = sc.x.toLong() * sc.y / 4
        var n = 0
        for ((root, wb) in roots) {
            val stack = ArrayDeque<AccessibilityNodeInfo>(); stack.addLast(root)
            while (stack.isNotEmpty() && n < 1200) {
                val node = stack.removeLast(); n++
                if (!node.isVisibleToUser) continue
                val can = node.isClickable || node.isLongClickable || node.isCheckable || node.isEditable ||
                    (node.isFocusable && node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK })
                if (can) {
                    val r = Rect(); node.getBoundsInScreen(r)
                    if (r.intersect(0, 0, sc.x, sc.y)) {
                        val area = r.width().toLong() * r.height()
                        if (area in 1 until maxArea && covered.none { it.contains(r.centerX(), r.centerY()) })
                            res += SnapBox(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat()) to node
                    }
                }
                for (i in 0 until node.childCount) node.getChild(i)?.let { stack.addLast(it) }
            }
            if (wb != null) covered += wb
        }
        return res
    }

    /** (px,py) noktasini iceren en kucuk tiklanabilir oge, yoksa 56dp icindeki en yakin oge. */
    private fun findTarget(px: Float, py: Float): Rect? {
        val root = runCatching { rootInActiveWindow }.getOrNull() ?: return null
        val scr = screen(); val maxArea = scr.x.toLong() * scr.y / 4
        val radius = 56 * resources.displayMetrics.density
        var inside: Rect? = null; var insideArea = Long.MAX_VALUE
        var near: Rect? = null; var nearD = radius
        val stack = ArrayDeque<AccessibilityNodeInfo>(); stack.addLast(root)
        var n = 0
        while (stack.isNotEmpty() && n < 600) {
            val node = stack.removeLast(); n++
            if (!node.isVisibleToUser) continue
            if (node.isClickable || node.isLongClickable || node.isCheckable || node.isEditable) {
                val r = Rect(); node.getBoundsInScreen(r)
                val area = r.width().toLong() * r.height()
                if (area in 1 until maxArea) {
                    if (r.contains(px.toInt(), py.toInt())) { if (area < insideArea) { inside = r; insideArea = area } }
                    else {
                        val dx = max(0f, max(r.left - px, px - r.right)); val dy = max(0f, max(r.top - py, py - r.bottom))
                        val d = kotlin.math.hypot(dx, dy)
                        if (d < nearD) { nearD = d; near = r }
                    }
                }
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let { stack.addLast(it) }
        }
        return inside ?: near
    }

    override fun onActions(a: List<Act>) {
        for (act in a) when (act) {
            is Act.Tap -> if (snapActive()) snapDo(selector().wink(android.os.SystemClock.uptimeMillis())) else {
                val (px, py) = px(act.x, act.y)
                val r = if (settings.eyeMode && settings.eyeSnap) findTarget(px, py) else null
                val sc = screen()
                val useCenter = r != null && (!r.contains(px.toInt(), py.toInt()) || r.width() * r.height() < sc.x * sc.y / 12)
                if (useCenter && r != null) tapPx(r.exactCenterX(), r.exactCenterY()) else tap(act.x, act.y)
            }
            is Act.Stroke -> stroke(act.pts)
            is Act.DragStart -> dragStart(act.x, act.y)
            is Act.DragMove -> { dragTarget = px(act.x, act.y); pumpDrag() }
            is Act.DragEnd -> { dragTarget = px(act.x, act.y); dragEnding = true; pumpDrag() }
            is Act.Swipe -> { swipe(act); if (act.dy == 0f) buzz(15) }
            is Act.Global -> { performGlobalAction(act.action); buzz(25) }
            is Act.Screenshot -> {
                if (Build.VERSION.SDK_INT >= 28) performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
                buzz(40)
            }
            is Act.Haptic -> buzz(act.ms)
            is Act.Command -> { command(act.name); buzz(25) }
            is Act.StopApp -> { buzz(60); CameraService.stop(this) }
            is Act.PauseToggled -> {
                buzz(60)
                overlay?.apply {
                    toast = if (state.paused) "Duraklatildi" else "Devam"
                    toastUntil = System.currentTimeMillis() + 1200
                    invalidate()
                }
            }
        }
    }

    private fun px(x: Float, y: Float): Pair<Float, Float> {
        val s = screen()
        return Pair(min(s.x - 1f, max(0f, x * s.x)), min(s.y - 1f, max(0f, y * s.y)))
    }

    private fun dispatch(path: Path, durationMs: Long) {
        val d = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, max(1L, min(durationMs, GestureDescription.getMaxGestureDuration() - 1))))
            .build()
        dispatchGesture(d, null, null)
    }

    private fun tapPx(px: Float, py: Float) {
        dispatch(Path().apply { moveTo(px, py) }, 40)
        buzz(12)
    }

    private fun tap(x: Float, y: Float) {
        val (px, py) = px(x, y)
        dispatch(Path().apply { moveTo(px, py) }, 40)
        buzz(12)
    }

    /** Surukle: kaydedilen yolu ayni zamanlamayla oynat (basta beklemek = uzun bas + surukle). */
    private fun stroke(pts: List<TPoint>) {
        if (pts.isEmpty()) return
        val path = Path()
        val (sx, sy) = px(pts[0].x, pts[0].y)
        path.moveTo(sx, sy)
        var moved = false
        for (i in 1 until pts.size) {
            val (x, y) = px(pts[i].x, pts[i].y)
            path.lineTo(x, y); moved = moved || (x != sx || y != sy)
        }
        if (!moved) path.lineTo(sx + 0.5f, sy) // hareketsiz uzun basma
        val dur = pts.last().t - pts.first().t
        dispatch(path, max(60L, dur))
        buzz(20)
    }

    // ---- Canli surukleme (continueStroke): parmak basili, el hareketiyle akar ----
    private var dragStroke: GestureDescription.StrokeDescription? = null
    private var dragPos: Pair<Float, Float>? = null
    private var dragTarget: Pair<Float, Float>? = null
    private var dragBusy = false
    private var dragEnding = false

    private fun dragStart(x: Float, y: Float) {
        val p = px(x, y)
        dragPos = p; dragTarget = p; dragEnding = false
        val path = Path().apply { moveTo(p.first, p.second); lineTo(p.first + 0.5f, p.second) }
        val sd = GestureDescription.StrokeDescription(path, 0, 30, true)
        dragStroke = sd
        sendDrag(sd, Pair(p.first + 0.5f, p.second))
        buzz(20)
    }

    private fun pumpDrag() {
        val sd = dragStroke ?: return
        if (dragBusy) return
        val from = dragPos ?: return
        val to = dragTarget ?: return
        val end = dragEnding
        if (!end && kotlin.math.hypot(to.first - from.first, to.second - from.second) < 2f) return
        val path = Path().apply {
            moveTo(from.first, from.second)
            // ayni nokta ise kucuk bir adim (bos yol kabul edilmez)
            if (to == from) lineTo(to.first + 0.5f, to.second) else lineTo(to.first, to.second)
        }
        val next = try { sd.continueStroke(path, 0, 30, !end) } catch (e: Exception) { dragReset(); return }
        dragStroke = if (end) null else next
        sendDrag(next, if (to == from) Pair(to.first + 0.5f, to.second) else to)
        if (end) { dragEnding = false }
    }

    private fun sendDrag(sd: GestureDescription.StrokeDescription, endPos: Pair<Float, Float>) {
        dragBusy = true
        val ok = dispatchGesture(GestureDescription.Builder().addStroke(sd).build(), object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(g: GestureDescription?) {
                dragBusy = false; dragPos = endPos
                if (dragStroke != null || dragEnding) pumpDrag()
            }
            override fun onCancelled(g: GestureDescription?) { dragReset() }
        }, null)
        if (!ok) dragReset()
    }

    private fun dragReset() { dragBusy = false; dragStroke = null; dragEnding = false }

    private fun swipe(s: Act.Swipe) {
        val (x0, y0) = px(s.x - s.dx / 2, s.y - s.dy / 2)
        val (x1, y1) = px(s.x + s.dx / 2, s.y + s.dy / 2)
        dispatch(Path().apply { moveTo(x0, y0); lineTo(x1, y1) }, s.ms)
    }

    /** Hareketlere atanan ek eylemler. */
    private fun command(name: String) {
        val am = getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
        fun key(code: Int) {
            am.dispatchMediaKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, code))
            am.dispatchMediaKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, code))
        }
        when (name) {
            "quick" -> performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
            "lock" -> if (Build.VERSION.SDK_INT >= 28) performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
            "volup" -> am.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_RAISE, android.media.AudioManager.FLAG_SHOW_UI)
            "voldown" -> am.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_LOWER, android.media.AudioManager.FLAG_SHOW_UI)
            "media" -> key(android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            "next" -> key(android.view.KeyEvent.KEYCODE_MEDIA_NEXT)
        }
    }

    private fun buzz(ms: Long) {
        if (!settings.haptics) return
        val v = getSystemService(Vibrator::class.java) ?: return
        if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createOneShot(ms, 80))
    }
}
