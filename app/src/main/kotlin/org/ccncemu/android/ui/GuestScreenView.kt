package org.ccncemu.android.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.core.graphics.createBitmap
import org.ccncemu.core.Framebuffer
import org.ccncemu.core.VmSession

/** Shows the guest's screen, scaled to fit, and turns touches into the guest's pointer. */
@SuppressLint("ViewConstructor")
class GuestScreenView(context: Context, private val session: VmSession) : SurfaceView(context), SurfaceHolder.Callback {
    /** The guest draws a mouse pointer, which is of no use with a finger. */
    var hidePointer = true
    private var renderer: Renderer? = null
    private var finger = NO_FINGER
    private val hidePointerNow = Runnable { session.hidePointer() }

    init {
        holder.addCallback(this)
        isFocusable = false
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        renderer = Renderer(holder, session.screen).apply { start() }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        renderer?.redraw()
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        renderer?.finish()
        renderer = null
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(hidePointerNow)
        super.onDetachedFromWindow()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val (x, y) = position(event, 0) ?: return false
                removeCallbacks(hidePointerNow)
                finger = event.getPointerId(0)
                session.touch(x, y, true)
            }
            MotionEvent.ACTION_MOVE -> {
                val index = event.findPointerIndex(finger)
                if (index >= 0) position(event, index, clamp = true)?.let { (x, y) -> session.touch(x, y, true) }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> release(event)
            MotionEvent.ACTION_POINTER_UP -> if (event.getPointerId(event.actionIndex) == finger) release(event)
        }
        return true
    }

    override fun onHoverEvent(event: MotionEvent): Boolean {
        removeCallbacks(hidePointerNow)
        position(event, 0)?.let { (x, y) -> session.hover(x, y) }
        return true
    }

    private fun release(event: MotionEvent) {
        val index = event.findPointerIndex(finger)
        if (index < 0) return
        position(event, index, clamp = true)?.let { (x, y) -> session.touch(x, y, false) }
        finger = NO_FINGER
        if (hidePointer && event.getToolType(index) == MotionEvent.TOOL_TYPE_FINGER) postDelayed(hidePointerNow, POINTER_MILLIS)
    }

    /** Pixel of the guest's screen under a finger; null outside of the picture. */
    private fun position(event: MotionEvent, index: Int, clamp: Boolean = false): Pair<Int, Int>? {
        val screen = session.screen
        if (screen.width == 0 || width == 0 || height == 0) return null
        val picture = fit(screen.width, screen.height, width, height)
        val x = ((event.getX(index) - picture.left) * screen.width / picture.width()).toInt()
        val y = ((event.getY(index) - picture.top) * screen.height / picture.height()).toInt()
        if (!clamp && (x !in 0 until screen.width || y !in 0 until screen.height)) return null
        return x.coerceIn(0, screen.width - 1) to y.coerceIn(0, screen.height - 1)
    }

    private class Renderer(private val holder: SurfaceHolder, private val screen: Framebuffer) : Thread("ccnc-renderer") {
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        private var bitmap: Bitmap? = null
        @Volatile private var surfaceChanged = true

        fun redraw() {
            surfaceChanged = true
            screen.invalidate()
        }

        /** Returns when the surface is no longer in use. */
        fun finish() {
            interrupt()
            join()
        }

        override fun run() {
            screen.invalidate()
            try {
                while (!isInterrupted) {
                    val pictureChanged = screen.consume(IDLE_MILLIS) { pixels, width, height, damage ->
                        val target = bitmap?.takeIf { it.width == width && it.height == height }
                            ?: createBitmap(width, height).also { bitmap = it }
                        target.setPixels(
                            pixels, damage.top * width + damage.left, width,
                            damage.left, damage.top, damage.width, damage.height,
                        )
                    }
                    if (pictureChanged || surfaceChanged) {
                        surfaceChanged = false
                        draw()
                    } else if (screen.closed) {
                        sleep(IDLE_MILLIS)
                    }
                }
            } catch (_: InterruptedException) {
            }
        }

        private fun draw() {
            val canvas = try {
                holder.lockHardwareCanvas()
            } catch (_: IllegalStateException) {
                null
            } ?: return
            try {
                canvas.drawColor(Color.BLACK)
                bitmap?.let { canvas.drawBitmap(it, null, fit(it.width, it.height, canvas.width, canvas.height), paint) }
            } finally {
                holder.unlockCanvasAndPost(canvas)
            }
        }
    }

    private companion object {
        const val NO_FINGER = -1
        const val POINTER_MILLIS = 700L
        const val IDLE_MILLIS = 250L

        fun fit(width: Int, height: Int, outerWidth: Int, outerHeight: Int): Rect {
            val scale = minOf(outerWidth.toFloat() / width, outerHeight.toFloat() / height)
            val innerWidth = (width * scale).toInt()
            val innerHeight = (height * scale).toInt()
            val left = (outerWidth - innerWidth) / 2
            val top = (outerHeight - innerHeight) / 2
            return Rect(left, top, left + innerWidth, top + innerHeight)
        }
    }
}
