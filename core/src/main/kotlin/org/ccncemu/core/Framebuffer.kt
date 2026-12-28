package org.ccncemu.core

/** A rectangle of pixels; [right] and [bottom] are exclusive. */
data class Region(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top

    fun union(other: Region) = Region(
        minOf(left, other.left), minOf(top, other.top), maxOf(right, other.right), maxOf(bottom, other.bottom),
    )
}

/**
 * The guest's screen as opaque ARGB pixels. One thread writes while another one copies the changed
 * part to wherever it is shown.
 */
class Framebuffer {
    private val lock = Object()
    private var pixels = IntArray(0)
    private var damage: Region? = null

    /** The machine is off; the last picture stays available. */
    @Volatile
    var closed = false
        private set

    var width = 0
        private set
    var height = 0
        private set

    /** Number of updates so far, for measuring the frame rate. */
    @Volatile
    var updates = 0L
        private set

    fun resize(newWidth: Int, newHeight: Int) = synchronized(lock) {
        if (newWidth == width && newHeight == height) return@synchronized
        width = newWidth
        height = newHeight
        pixels = IntArray(newWidth * newHeight) { OPAQUE }
        addDamage(Region(0, 0, newWidth, newHeight))
    }

    /** Lets [write] change pixels inside [region]; the array holds rows of [width] pixels. */
    fun update(region: Region, write: (pixels: IntArray, stride: Int) -> Unit) = synchronized(lock) {
        require(region.left >= 0 && region.top >= 0 && region.right <= width && region.bottom <= height) {
            "update outside of the screen: $region in ${width}x$height"
        }
        write(pixels, width)
        addDamage(region)
    }

    /** Called after the last rectangle of one complete update. */
    fun finishUpdate() {
        updates++
        synchronized(lock) { lock.notifyAll() }
    }

    /** Marks everything as changed, for a new consumer that has no earlier contents. */
    fun invalidate() = synchronized(lock) {
        if (width > 0 && height > 0) addDamage(Region(0, 0, width, height))
        lock.notifyAll()
    }

    /**
     * Waits up to [timeoutMillis] for changes and hands them to [read] exactly once.
     * Returns false if there were none.
     */
    fun consume(timeoutMillis: Long, read: (pixels: IntArray, width: Int, height: Int, damage: Region) -> Unit): Boolean =
        synchronized(lock) {
            if (damage == null && !closed && timeoutMillis > 0) lock.wait(timeoutMillis)
            val changed = damage ?: return false
            damage = null
            read(pixels, width, height, changed)
            true
        }

    /** A copy of the current contents. */
    fun snapshot(): Triple<Int, Int, IntArray> = synchronized(lock) { Triple(width, height, pixels.copyOf()) }

    fun close() = synchronized(lock) {
        closed = true
        lock.notifyAll()
    }

    private fun addDamage(region: Region) {
        damage = damage?.union(region) ?: region
    }

    companion object {
        const val OPAQUE = 0xFF shl 24
    }
}
