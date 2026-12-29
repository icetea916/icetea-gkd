package local.dramaswipe

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import li.gkd.app.matching.action.awaitSwipe
import java.io.FileDescriptor
import java.io.PrintWriter
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume

const val RUN = "running"
const val OCR = "ocr"
const val COUNT = "count"
const val LAST = "last"
const val WHEN = "time"

val Context.settings: SharedPreferences get() = getSharedPreferences("local", Context.MODE_PRIVATE)
val SharedPreferences.usingOcr get() = Build.VERSION.SDK_INT >= 30 && getBoolean(OCR, true)

class DramaService : AccessibilityService(), SharedPreferences.OnSharedPreferenceChangeListener {
    companion object {
        @Volatile var connected = false
            private set
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val epoch = AtomicLong()
    private var observer: Job? = null
    private val gate = SwipeGate()
    private val prefs by lazy { settings }
    private val power by lazy { getSystemService(PowerManager::class.java) }
    private val lock by lazy { getSystemService(KeyguardManager::class.java) }
    @Volatile private var touchedAt = 0L
    // Only reason codes and relative timings. Never include UI labels or bitmaps.
    private val history = ArrayDeque<Pair<Long, String>>()
    private fun mark(state: String) = synchronized(history) {
        val now = SystemClock.elapsedRealtime()
        if (history.lastOrNull()?.second == state) history.removeLast()
        if (history.size >= 48) history.removeFirst()
        history.addLast(now to state)
    }

    override fun dump(fd: FileDescriptor, writer: PrintWriter, args: Array<out String>?) {
        writer.println("connected=$connected running=${prefs.getBoolean(RUN,false)} observer=${observer?.isActive} ocr=${prefs.usingOcr} count=${prefs.getInt(COUNT,0)}")
        val now = SystemClock.elapsedRealtime()
        synchronized(history) { history.toList() }.forEach { (t,state) ->
            writer.println("${now-t}ms ago  $state")
        }
    }

    override fun onServiceConnected() {
        connected = true
        prefs.registerOnSharedPreferenceChangeListener(this)
        if (observer?.isActive != true) observer = scope.launch { watch() }
        wake.trySend(Unit)
    }

    override fun onSharedPreferenceChanged(p: SharedPreferences?, key: String?) {
        if (key == RUN || key == OCR) {
            epoch.incrementAndGet()
            wake.trySend(Unit)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.packageName?.toString() != DOUYIN || !prefs.getBoolean(RUN,false)) return
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED ||
            event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
            touchedAt = SystemClock.elapsedRealtime()
        }
        wake.trySend(Unit)
    }

    override fun onInterrupt() { epoch.incrementAndGet() }

    override fun onDestroy() {
        connected = false
        epoch.incrementAndGet()
        prefs.unregisterOnSharedPreferenceChangeListener(this)
        scope.cancel()
        super.onDestroy()
    }

    private fun active() = connected && prefs.getBoolean(RUN,false) &&
        power.isInteractive && !lock.isKeyguardLocked

    // Enforce the package and the foreground window again before both capture and dispatch.
    @Suppress("DEPRECATION")
    private fun inspect(collect: Boolean = true): Scan? {
        if (!active()) return null
        val root = rootInActiveWindow ?: return null
        try {
            if (root.packageName?.toString() != DOUYIN) return null
            val window = root.window ?: return null
            val bounds = Rect()
            try {
                if (!window.isActive || !window.isFocused ||
                    window.type != AccessibilityWindowInfo.TYPE_APPLICATION) return null
                if (Build.VERSION.SDK_INT >= 30 && window.displayId != Display.DEFAULT_DISPLAY) return null
                window.getBoundsInScreen(bounds)
            } finally { if (Build.VERSION.SDK_INT < 33) window.recycle() }
            val metrics = DisplayMetrics()
            getSystemService(WindowManager::class.java).defaultDisplay.getRealMetrics(metrics)
            val w = metrics.widthPixels
            val h = metrics.heightPixels
            if (w <= 0 || w >= h || bounds.width() < w * .93 || bounds.height() < h * .86 ||
                bounds.left > .05*w || bounds.top > .09*h) return null
            val scan = Scan(Page(root.windowId, w, h))
            if (!collect) return scan
            val rect = Rect()
            var remaining = 450
            fun walk(node: AccessibilityNodeInfo, depth: Int) {
                if (depth > 45 || remaining-- <= 0) return
                if (node.isVisibleToUser) {
                    if (node.isEditable && node.isFocused) scan.blocked = true
                    node.getBoundsInScreen(rect)
                    if (rect.intersects(0,0,w,h)) {
                        val y = rect.exactCenterY() / h
                        val x = rect.exactCenterX() / w
                        scan.add(node.text, y, x)
                        scan.add(node.contentDescription, y, x)
                    }
                }
                val children = node.childCount.coerceAtMost(100)
                for (i in 0 until children) {
                    if (remaining <= 0 || scan.blocked) break
                    val child = node.getChild(i) ?: continue
                    try { walk(child, depth+1) }
                    finally { if (Build.VERSION.SDK_INT < 33) child.recycle() }
                }
            }
            walk(root, 0)
            return scan
        } finally { if (Build.VERSION.SDK_INT < 33) root.recycle() }
    }

    private suspend fun capture(page: Page, token: Long): Frame? {
        if (Build.VERSION.SDK_INT < 30 || !prefs.usingOcr || inspect(false)?.page != page ||
            token != epoch.get()) return null
        return withTimeoutOrNull(1800) {
            suspendCancellableCoroutine { pending ->
                val callback = object : TakeScreenshotCallback {
                    override fun onFailure(errorCode: Int) {
                        mark("capture-failure-$errorCode")
                        pending.resume(null)
                    }
                    override fun onSuccess(result: ScreenshotResult) {
                        val buffer = result.hardwareBuffer
                        val frame = try {
                            if (!pending.isActive || !active() || token != epoch.get() ||
                                inspect(false)?.page != page || buffer.width < 1 || buffer.height <= buffer.width) null
                            else {
                                val image = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)
                                try { image?.let { copyRegions(it) } }
                                finally { image?.recycle() }
                            }
                        } catch (_: Exception) { null }
                        finally { buffer.close() }
                        pending.resume(frame)
                    }
                }
                val executor = Dispatchers.Default.asExecutor()
                if (Build.VERSION.SDK_INT >= 34) takeScreenshotOfWindow(page.id, executor, callback)
                else takeScreenshot(Display.DEFAULT_DISPLAY, executor, callback)
            }
        }
    }

    private fun copyRegions(image: Bitmap): Frame? {
        val cpu = image.copy(Bitmap.Config.ARGB_8888,false) ?: return null
        try {
            return regions(cpu.width, cpu.height) { x, y, w, h ->
                val pixels = IntArray(w*h)
                cpu.getPixels(pixels,0,w,x,y,w,h)
                Band(w,h,pixels)
            }
        } finally { cpu.recycle() }
    }

    private fun record(message: String, count: Boolean = false) {
        if (!count && prefs.getString(LAST,null) == message) return
        val edit = prefs.edit().putString(LAST,message).putLong(WHEN,System.currentTimeMillis())
        if (count) edit.putInt(COUNT,prefs.getInt(COUNT,0)+1)
        edit.apply()
    }

    private suspend fun watch() {
        val reader = CaptionReader { name -> assets.open(name).use { it.readBytes() } }
        try {
            while (currentCoroutineContext().isActive) {
                // A transient empty window can be the last event before a static ad.
                // Recheck the foreground while enabled, even when no new event arrives.
                if (prefs.getBoolean(RUN,false)) withTimeoutOrNull(5000L) { wake.receive() }
                else wake.receive()
                gate.interrupt()
                while (currentCoroutineContext().isActive && active()) {
                    val token = epoch.get()
                    try {
                        val scan = inspect()
                        if (scan == null) {
                            mark("no-eligible-window")
                            break
                        }
                        val wait = evaluate(scan, reader, token)
                        delay(wait)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        gate.interrupt()
                        mark("interrupted-${e.javaClass.simpleName}")
                        record("本次识别未完成，已跳过")
                        delay(3500)
                    } catch (_: LinkageError) {
                        gate.interrupt()
                        mark("ocr-linkage")
                        prefs.edit().putBoolean(OCR,false).apply()
                        record("此设备无法运行图像识别，已切换至控件模式")
                    }
                }
                reader.close()
            }
        } finally { reader.close() }
    }

    private suspend fun evaluate(scan: Scan, reader: CaptionReader, token: Long): Long {
        val page = scan.page
        val now = SystemClock.elapsedRealtime()
        if (scan.blocked || now - touchedAt < 1000) {
            mark(if (scan.blocked) "blocked" else "recent-interaction")
            gate.interrupt()
            return 1250
        }
        val useImage = scan.signal() == Signal.NONE && prefs.usingOcr
        val visual = if (useImage) {
            val frame = capture(page,token)
            if (frame == null) {
                mark("capture-unavailable")
                if (scan.drama) record("截屏不可用，仍在识别界面控件")
                gate.interrupt()
                return 2200
            }
            reader.detect(scan,frame)
        } else Visual()
        val signal = scan.signal(visual)
        val done = SystemClock.elapsedRealtime()
        if (epoch.get() != token || !active() || done - touchedAt < 1000 ||
            done - now > 1900 || inspect(false)?.page != page) {
            mark("stale-or-interrupted")
            gate.interrupt()
            return 1100
        }
        val step = gate.see(page,signal,done)
        mark("$step $signal drama=${scan.drama} ocr=$useImage tries=${gate.tries}")
        return when (step) {
            Step.IDLE -> if (scan.drama) 1700 else 3200
            Step.CONFIRM -> CONFIRM_MS + 60
            Step.HOLD -> 2400
            Step.SWIPE -> {
                val check = inspect()
                val matches = check != null && check.page == page && check.signal(visual) == signal &&
                    (!useImage || prefs.usingOcr)
                if (matches && active() && token == epoch.get() &&
                    SystemClock.elapsedRealtime() - done < 500 && SystemClock.elapsedRealtime() - touchedAt >= 1000) {
                    // Start above the product card or to the left of a live preview button.
                    val x = page.width * (if (signal == Signal.LIVE) .21f else .43f)
                    val startY = page.height * (if (signal == Signal.PRODUCT) .64f else .71f)
                    mark("dispatch $signal")
                    val ok = try {
                        awaitSwipe(x, startY, x, page.height*.28f, 340L)
                    } finally {
                        gate.dispatched(page, signal, SystemClock.elapsedRealtime())
                    }
                    mark("finished $signal ok=$ok tries=${gate.tries}")
                    val method = when {
                        signal == Signal.LIVE -> "短剧直播预览"
                        signal == Signal.PRODUCT -> "短剧商品卡"
                        useImage -> "离线识别"
                        else -> "界面控件"
                    }
                    record(if (ok) "$method · 已上滑" else "手势未完成，等待重新确认", ok)
                } else {
                    gate.interrupt()
                    mark("veto-before-dispatch")
                }
                2000
            }
        }
    }
}
