package dev.wingsuit.probe

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.*
import android.content.*
import android.graphics.*
import android.hardware.display.DisplayManager
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.*
import android.util.Log
import android.view.*
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.io.File

const val TAG = "WSProbe"

/** adb shell am broadcast -n dev.wingsuit.probe/.Command --es op <op> ... */
class Command : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val op = intent.getStringExtra("op") ?: return
        val ax = ProbeA11y.instance
        Log.i(TAG, "cmd $op a11y=${ax != null}")
        when (op) {
            "windows" -> ax?.dumpWindows(intent.getBooleanExtra("tree", false))
            "tap" -> ax?.tap(intent.getFloatExtra("x", 0f), intent.getFloatExtra("y", 0f),
                intent.getIntExtra("display", -1), intent.getLongExtra("ms", 50))
            "swipe" -> ax?.swipe(intent.getFloatExtra("x", 0f), intent.getFloatExtra("y", 0f),
                intent.getFloatExtra("x2", 0f), intent.getFloatExtra("y2", 0f), intent.getIntExtra("display", -1))
            "click" -> ax?.clickText(intent.getStringExtra("text") ?: "")
            "global" -> Log.i(TAG, "global ${intent.getIntExtra("action", 0)} -> ${ax?.performGlobalAction(intent.getIntExtra("action", 0))}")
            "metrics" -> metrics(context)
            "capture" -> context.startActivity(Intent(context, ConsentActivity::class.java)
                .putExtras(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            "stop" -> context.stopService(Intent(context, CaptureService::class.java))
            "cancelconsent" -> ConsentActivity.instance?.run { finishActivity(1); finish() }
            "burst" -> ax?.burst(intent.getIntExtra("window", -1), intent.getIntExtra("n", 30), intent.getLongExtra("gap", 0))
            "shot" -> ax?.shot(intent.getIntExtra("window", -1), intent.getIntExtra("display", 0), intent.getStringExtra("tag") ?: "shot")
        }
    }

    private fun metrics(context: Context) {
        val dm = context.getSystemService(DisplayManager::class.java)
        for (d in dm.displays) {
            val m = android.util.DisplayMetrics().also { d.getRealMetrics(it) }
            Log.i(TAG, "display ${d.displayId} '${d.name}' ${m.widthPixels}x${m.heightPixels} dpi=${m.densityDpi} flags=${d.flags} state=${d.state}")
        }
        val wm = (ProbeA11y.instance ?: context).getSystemService(WindowManager::class.java)
        Log.i(TAG, "maximumWindowMetrics=${wm.maximumWindowMetrics.bounds} current=${wm.currentWindowMetrics.bounds}")
    }
}

class ProbeA11y : AccessibilityService() {
    companion object { var instance: ProbeA11y? = null }
    private val main = Handler(Looper.getMainLooper())
    override fun onServiceConnected() { instance = this; Log.i(TAG, "a11y connected") }
    override fun onUnbind(intent: Intent?): Boolean { instance = null; return super.onUnbind(intent) }
    override fun onInterrupt() {}
    override fun onAccessibilityEvent(e: AccessibilityEvent) {
        if (e.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || e.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED ||
            e.eventType == AccessibilityEvent.TYPE_TOUCH_INTERACTION_START || e.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED)
            Log.i(TAG, "event ${AccessibilityEvent.eventTypeToString(e.eventType)} pkg=${e.packageName} cls=${e.className} display=${e.displayId} win=${e.windowId} text=${e.text}")
    }

    fun dumpWindows(tree: Boolean) {
        val all = windowsOnAllDisplays
        for (i in 0 until all.size()) {
            val display = all.keyAt(i)
            for (w in all.valueAt(i)) {
                val r = Rect().also { w.getBoundsInScreen(it) }
                val root = w.root
                Log.i(TAG, "window display=$display id=${w.id} type=${w.type} layer=${w.layer} focused=${w.isFocused} active=${w.isActive} bounds=$r title=${w.title} pkg=${root?.packageName}")
                if (tree && root != null) dump(root, 1)
            }
        }
    }

    private fun dump(n: AccessibilityNodeInfo, depth: Int) {
        if (depth > 12) return
        val r = Rect().also { n.getBoundsInScreen(it) }
        val label = n.text ?: n.contentDescription
        if (label != null || n.isClickable || n.isScrollable || n.isEditable)
            Log.i(TAG, "  ".repeat(depth) + "${n.className} '$label' id=${n.viewIdResourceName} $r click=${n.isClickable} scroll=${n.isScrollable} edit=${n.isEditable}")
        for (i in 0 until n.childCount) n.getChild(i)?.let { dump(it, depth + 1) }
    }

    fun clickText(text: String) {
        val all = windowsOnAllDisplays
        for (i in 0 until all.size()) for (w in all.valueAt(i)) {
            val root = w.root ?: continue
            for (n in root.findAccessibilityNodeInfosByText(text)) {
                var c: AccessibilityNodeInfo? = n
                while (c != null && !c.isClickable) c = c.parent
                val ok = c?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                Log.i(TAG, "click '$text' in display=${all.keyAt(i)} win=${w.id} node=${n.text} -> $ok")
                if (ok == true) return
            }
        }
        Log.i(TAG, "click '$text' not found")
    }

    private fun send(path: Path, ms: Long, display: Int, what: String) {
        val b = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, ms))
        if (display >= 0) b.setDisplayId(display)
        val ok = dispatchGesture(b.build(), object : GestureResultCallback() {
            override fun onCompleted(g: GestureDescription) { Log.i(TAG, "$what completed") }
            override fun onCancelled(g: GestureDescription) { Log.i(TAG, "$what cancelled") }
        }, main)
        Log.i(TAG, "$what dispatched=$ok")
    }

    fun shot(window: Int, display: Int, tag: String) {
        val started = SystemClock.elapsedRealtime()
        val cb = object : TakeScreenshotCallback {
            override fun onSuccess(r: ScreenshotResult) {
                val hw = Bitmap.wrapHardwareBuffer(r.hardwareBuffer, r.colorSpace)!!
                val bmp = hw.copy(Bitmap.Config.ARGB_8888, false)
                r.hardwareBuffer.close()
                val f = File(getExternalFilesDir(null), "$tag.png")
                f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                Log.i(TAG, "shot window=$window display=$display ${bmp.width}x${bmp.height} in ${SystemClock.elapsedRealtime() - started} ms -> $f")
            }
            override fun onFailure(code: Int) { Log.i(TAG, "shot window=$window display=$display failed code=$code") }
        }
        val exec = mainExecutor
        if (window >= 0) takeScreenshotOfWindow(window, exec, cb) else takeScreenshot(display, exec, cb)
    }

    /** Rate test: request window screenshots back to back (or every gap ms). */
    fun burst(window: Int, n: Int, gap: Long) {
        val t0 = SystemClock.elapsedRealtime(); var ok = 0; var fail = 0; var done = 0
        val codes = mutableMapOf<Int, Int>()
        fun next() {
            if (done == n) { Log.i(TAG, "burst window=$window n=$n gap=$gap ok=$ok fail=$fail codes=$codes in ${SystemClock.elapsedRealtime()-t0} ms"); return }
            val cb = object : TakeScreenshotCallback {
                override fun onSuccess(r: ScreenshotResult) { r.hardwareBuffer.close(); ok++; done++; main.postDelayed({ next() }, gap) }
                override fun onFailure(code: Int) { fail++; done++; codes[code] = (codes[code] ?: 0) + 1; main.postDelayed({ next() }, gap) }
            }
            if (window >= 0) takeScreenshotOfWindow(window, mainExecutor, cb) else takeScreenshot(0, mainExecutor, cb)
        }
        next()
    }

    fun tap(x: Float, y: Float, display: Int, ms: Long) =
        send(Path().apply { moveTo(x, y) }, ms, display, "tap($x,$y,d=$display)")
    fun swipe(x: Float, y: Float, x2: Float, y2: Float, display: Int) =
        send(Path().apply { moveTo(x, y); lineTo(x2, y2) }, 300, display, "swipe($x,$y->$x2,$y2,d=$display)")
}

/** Full-window grid that logs every touch it receives. */
class ProbeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(Grid(this))
    }
    class Grid(context: Context) : View(context) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 22f }
        private val dots = mutableListOf<PointF>()
        override fun onDraw(c: Canvas) {
            c.drawColor(Color.WHITE)
            val loc = IntArray(2).also { getLocationOnScreen(it) }
            for (x in 0..width step 50) { p.color = if (x % 250 == 0) Color.RED else Color.LTGRAY; c.drawLine(x.toFloat(), 0f, x.toFloat(), height.toFloat(), p) }
            for (y in 0..height step 50) { p.color = if (y % 250 == 0) Color.RED else Color.LTGRAY; c.drawLine(0f, y.toFloat(), width.toFloat(), y.toFloat(), p) }
            p.color = Color.BLACK
            for (x in 0..width step 250) for (y in 0..height step 250) c.drawText("$x,$y", x + 4f, y + 24f, p)
            c.drawText("view ${width}x$height at screen ${loc[0]},${loc[1]}", 20f, height / 2f, p)
            p.color = Color.BLUE
            for (d in dots) c.drawCircle(d.x, d.y, 14f, p)
        }
        override fun onTouchEvent(e: MotionEvent): Boolean {
            val loc = IntArray(2).also { getLocationOnScreen(it) }
            Log.i(TAG, "touch ${MotionEvent.actionToString(e.actionMasked)} x=${e.x} y=${e.y} raw=${e.rawX},${e.rawY} display=${display?.displayId} src=${e.source} tool=${e.getToolType(0)} dev=${e.deviceId} view=${width}x$height@${loc[0]},${loc[1]}")
            if (e.actionMasked == MotionEvent.ACTION_DOWN) { dots.add(PointF(e.x, e.y)); invalidate() }
            return true
        }
    }
}

class ConsentActivity : Activity() {
    companion object { var instance: ConsentActivity? = null }
    override fun onDestroy() { if (instance === this) instance = null; super.onDestroy() }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        instance = this
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val mode = intent.getStringExtra("mode") ?: "default"
        val req = when (mode) {
            "display" -> mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
            "choice" -> mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForUserChoice())
            else -> mpm.createScreenCaptureIntent()
        }
        Log.i(TAG, "requesting projection mode=$mode intent=$req")
        startActivityForResult(req, 1)
    }
    @Deprecated("probe") override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        Log.i(TAG, "projection result=$resultCode data=${data != null}")
        if (resultCode == RESULT_OK && data != null)
            startForegroundService(Intent(this, CaptureService::class.java).putExtras(intent).putExtra("data", data))
        finish()
    }
}

class CaptureService : Service() {
    private var projection: MediaProjection? = null
    private var display: android.hardware.display.VirtualDisplay? = null
    private var reader: ImageReader? = null
    private lateinit var thread: HandlerThread
    override fun onBind(intent: Intent?) = null
    override fun onStartCommand(intent: Intent, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("cap", "Capture", NotificationManager.IMPORTANCE_LOW))
        startForeground(1, Notification.Builder(this, "cap").setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("Probe capturing").build(), android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        val w = intent.getIntExtra("w", 1376); val h = intent.getIntExtra("h", 736)
        val n = intent.getIntExtra("n", 4); val every = intent.getLongExtra("every", 1500)
        val tag = intent.getStringExtra("tag") ?: "cap"
        thread = HandlerThread("cap").also { it.start() }
        val handler = Handler(thread.looper)
        val mp = getSystemService(MediaProjectionManager::class.java)
            .getMediaProjection(Activity.RESULT_OK, intent.getParcelableExtra("data", Intent::class.java)!!)!!
        projection = mp
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { Log.i(TAG, "projection stopped") }
            override fun onCapturedContentResize(width: Int, height: Int) { Log.i(TAG, "capturedContentResize ${width}x$height") }
            override fun onCapturedContentVisibilityChanged(isVisible: Boolean) { Log.i(TAG, "capturedContentVisible=$isVisible") }
        }, handler)
        val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)
        reader = r
        val dir = getExternalFilesDir(null)!!
        var saved = 0; var last = 0L; var frames = 0
        r.setOnImageAvailableListener({ ir ->
            val img = ir.acquireLatestImage() ?: return@setOnImageAvailableListener
            frames++
            val now = SystemClock.elapsedRealtime()
            if (saved < n && now - last >= every) {
                last = now
                val plane = img.planes[0]
                val bmp = Bitmap.createBitmap(plane.rowStride / plane.pixelStride, img.height, Bitmap.Config.ARGB_8888)
                bmp.copyPixelsFromBuffer(plane.buffer)
                val f = File(dir, "${tag}_$saved.png")
                f.outputStream().use { Bitmap.createBitmap(bmp, 0, 0, img.width, img.height).compress(Bitmap.CompressFormat.PNG, 100, it) }
                Log.i(TAG, "saved $f ${img.width}x${img.height} frames=$frames")
                saved++
                if (saved == n) handler.postDelayed({ stopSelf() }, 200)
            }
            img.close()
        }, handler)
        display = mp.createVirtualDisplay("probe", w, h, resources.displayMetrics.densityDpi,
            android.hardware.display.DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, handler)
        Log.i(TAG, "virtual display ${w}x$h created id=${display?.display?.displayId}")
        return START_NOT_STICKY
    }
    override fun onDestroy() {
        display?.release(); reader?.close(); projection?.stop()
        if (::thread.isInitialized) thread.quitSafely()
        Log.i(TAG, "capture service destroyed")
        super.onDestroy()
    }
}
