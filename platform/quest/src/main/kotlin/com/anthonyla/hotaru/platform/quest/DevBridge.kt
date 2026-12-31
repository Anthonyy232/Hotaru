package com.anthonyla.hotaru.platform.quest

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.ColorSpace
import android.graphics.HardwareRenderer
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RenderNode
import android.hardware.HardwareBuffer
import android.media.ImageReader
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

private const val ACTION = "com.anthonyla.hotaru.DEV"
private const val STEPS = 12
private const val EVENT_INTERVAL_MS = 16L
private const val TAG = "Hotaru/DevBridge"

private const val CAPTURE_TIMEOUT_MS = 5_000L

internal fun CoroutineScope.launchCapture(finish: () -> Unit, capture: suspend () -> Unit) {
    launch {
        withTimeout(CAPTURE_TIMEOUT_MS) { capture() }
    }
        .invokeOnCompletion { finish() }
}

class DevBridge(
    private val activity: Activity,
    private val panelName: String,
    private val panel: () -> View?,
    private val actions: Map<String, () -> Unit>,
) : BroadcastReceiver() {

    private val captures = MainScope()

    // Exported for `adb shell am broadcast`; only senders holding DUMP (the shell, not apps) get through.
    fun register() {
        if (activity.isDebuggable)
            activity.registerReceiver(
                this,
                IntentFilter(ACTION),
                Manifest.permission.DUMP,
                null,
                Context.RECEIVER_EXPORTED,
            )
    }

    fun unregister() {
        captures.cancel()
        if (activity.isDebuggable) activity.unregisterReceiver(this)
    }

    override fun onReceive(context: Context, intent: Intent) {
        val cmd = intent.getStringExtra("cmd")
        actions[cmd]?.let {
            return it()
        }
        val view = panel()
        if (view == null || !view.isAttachedToWindow) {
            Log.w(TAG, "$panelName is not shown yet")
            return
        }
        when (cmd) {
            "capture" -> {
                val scale = intent.getFloatExtra("scale", 1f)
                captures.launchCapture(goAsync()::finish) {
                    if (scale == 1f) capture(view) else render(view, scale)
                }
            }
            "tap",
            "swipe" -> {
                val density = view.resources.displayMetrics.density
                fun px(key: String) = intent.getFloatExtra(key, 0f) * density
                val (x1, y1) = px("x") to px("y")
                if (cmd == "tap") gesture(view, listOf(x1 to y1))
                else {
                    val (x2, y2) = px("x2") to px("y2")
                    gesture(view, (0..STEPS).map { i -> x1 + (x2 - x1) * i / STEPS to y1 + (y2 - y1) * i / STEPS })
                }
            }
            else -> Log.w(TAG, "unknown cmd $cmd")
        }
    }

    /**
     * PixelCopy reads the panel window's last queued buffer, so hardware bitmaps (Coil posters) come through. A panel
     * frame redraws only its damaged region and that buffer can be blank elsewhere, so invalidate the whole window and
     * copy once that full frame is committed.
     */
    private suspend fun capture(view: View) {
        val observer = view.viewTreeObserver
        val committed = CompletableDeferred<Unit>()
        val callback = Runnable { committed.complete(Unit) }
        observer.registerFrameCommitCallback(callback)
        try {
            view.rootView.invalidate()
            committed.await()
        } finally {
            if (observer.isAlive) observer.unregisterFrameCommitCallback(callback)
        }

        val copy = CompletableDeferred<PixelCopy.Result>()
        PixelCopy.request(PixelCopy.Request.Builder.ofWindow(view).build(), activity.mainExecutor) { copy.complete(it) }
        val result = copy.await()
        if (result.status == PixelCopy.SUCCESS) save(result.bitmap)
        else Log.w(TAG, "capture $panelName failed: ${result.status}")
    }

    private suspend fun render(view: View, scale: Float) {
        val root = view.rootView
        val video = root.surfaceViews().firstOrNull { it.isShown && it.width > 0 }
        if (video == null) return render(root, scale, null)
        val frame =
            Bitmap.createBitmap((video.width * scale).toInt(), (video.height * scale).toInt(), Bitmap.Config.ARGB_8888)
        val copy = CompletableDeferred<Int>()
        PixelCopy.request(video, frame, { copy.complete(it) }, video.handler)
        val status = copy.await()
        if (status != PixelCopy.SUCCESS) Log.w(TAG, "copy of $panelName video failed: $status")
        render(root, scale, if (status == PixelCopy.SUCCESS) video to frame else null)
    }

    private suspend fun render(root: View, scale: Float, video: Pair<SurfaceView, Bitmap>?) {
        val (w, h) = (root.width * scale).toInt() to (root.height * scale).toInt()
        val node = RenderNode(panelName).apply { setPosition(0, 0, w, h) }
        try {
            val canvas = node.beginRecording(w, h)
            try {
                canvas.save()
                canvas.scale(scale, scale)
                root.draw(canvas)
                canvas.restore()
                video?.let { (surface, frame) ->
                    val at = IntArray(2).also(surface::getLocationInWindow)
                    canvas.drawBitmap(
                        frame,
                        at[0] * scale,
                        at[1] * scale,
                        Paint().apply { blendMode = BlendMode.DST_OVER },
                    )
                }
            } finally {
                node.endRecording()
            }
            save(renderFrame(node, w, h))
        } finally {
            node.discardDisplayList()
        }
    }

    private fun renderFrame(node: RenderNode, w: Int, h: Int): Bitmap {
        val usage = HardwareBuffer.USAGE_GPU_COLOR_OUTPUT or HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE
        ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 1, usage).use { reader ->
            val renderer = HardwareRenderer()
            try {
                renderer.setSurface(reader.surface)
                renderer.setContentRoot(node)
                renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw()
                reader.acquireNextImage().use { image ->
                    image.hardwareBuffer!!.use { buffer ->
                        val bitmap = Bitmap.wrapHardwareBuffer(buffer, ColorSpace.get(ColorSpace.Named.SRGB))!!
                        return bitmap.copy(Bitmap.Config.ARGB_8888, false)
                    }
                }
            } finally {
                renderer.destroy()
            }
        }
    }

    private suspend fun save(bitmap: Bitmap) =
        withContext(Dispatchers.IO) {
            val file = File(activity.filesDir, "dev/$panelName.png").apply { parentFile?.mkdirs() }
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            Log.i(TAG, "captured $panelName ${bitmap.width}x${bitmap.height}")
            Unit
        }

    private fun View.surfaceViews(): Sequence<SurfaceView> =
        when (this) {
            is SurfaceView -> sequenceOf(this)
            is ViewGroup -> (0 until childCount).asSequence().flatMap { getChildAt(it).surfaceViews() }
            else -> emptySequence()
        }

    private fun gesture(view: View, points: List<Pair<Float, Float>>) {
        val path = if (points.size == 1) points + points else points
        val down = SystemClock.uptimeMillis()
        path.forEachIndexed { i, (x, y) ->
            val action =
                when (i) {
                    0 -> MotionEvent.ACTION_DOWN
                    path.lastIndex -> MotionEvent.ACTION_UP
                    else -> MotionEvent.ACTION_MOVE
                }
            view.postDelayed(
                {
                    val event =
                        MotionEvent.obtain(down, down + i * EVENT_INTERVAL_MS, action, x, y, 0).apply {
                            source = InputDevice.SOURCE_TOUCHSCREEN
                        }
                    view.rootView.dispatchTouchEvent(event)
                    event.recycle()
                },
                i * EVENT_INTERVAL_MS,
            )
        }
    }
}

val Context.isDebuggable: Boolean
    get() = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
