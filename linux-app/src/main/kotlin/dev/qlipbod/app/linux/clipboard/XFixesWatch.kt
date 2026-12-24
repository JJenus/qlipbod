package dev.qlipbod.app.linux.clipboard

import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.NativeLong
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import dev.qlipbod.sync.clipboard.ClipboardWatch
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** Blocks in XNextEvent: XFixes notifies CLIPBOARD ownership changes without polling (§8). */
internal class XFixesWatch(onChange: () -> Unit) : ClipboardWatch {
    private interface X11 : Library {
        fun XInitThreads(): Int
        fun XOpenDisplay(name: String?): Pointer?
        fun XDefaultRootWindow(display: Pointer): NativeLong
        fun XCreateSimpleWindow(display: Pointer, parent: NativeLong, x: Int, y: Int,
            width: Int, height: Int, borderWidth: Int, border: NativeLong, background: NativeLong): NativeLong
        fun XInternAtom(display: Pointer, name: String, onlyIfExists: Int): NativeLong
        fun XNextEvent(display: Pointer, event: Pointer): Int
        fun XSendEvent(display: Pointer, window: NativeLong, propagate: Int, mask: NativeLong, event: Pointer): Int
        fun XFlush(display: Pointer): Int
        fun XDestroyWindow(display: Pointer, window: NativeLong): Int
        fun XCloseDisplay(display: Pointer): Int
    }

    private interface XFixes : Library {
        fun XFixesQueryExtension(display: Pointer, eventBase: IntByReference, errorBase: IntByReference): Int
        fun XFixesSelectSelectionInput(display: Pointer, window: NativeLong, selection: NativeLong, mask: NativeLong)
    }

    companion object {
        private val x11: X11 = Native.load("X11", X11::class.java)
        private val fixes: XFixes = Native.load("Xfixes", XFixes::class.java)
        private val threadsAvailable = x11.XInitThreads() != 0
    }

    private val display = run {
        check(threadsAvailable) { "Xlib thread support unavailable" }
        checkNotNull(x11.XOpenDisplay(null)) { "X11 display unavailable" }
    }
    private val running = AtomicBoolean(true)
    private val lifecycle = Any()
    private var disposed = false
    private val eventBase = IntByReference()
    private val window: NativeLong
    private val stopAtom: NativeLong
    private val worker: Thread

    override val active: Boolean get() = running.get()

    init {
        try {
            check(fixes.XFixesQueryExtension(display, eventBase, IntByReference()) != 0) { "XFixes unavailable" }
            window = x11.XCreateSimpleWindow(display, x11.XDefaultRootWindow(display),
                0, 0, 1, 1, 0, NativeLong(0), NativeLong(0))
            stopAtom = x11.XInternAtom(display, "QLIPBOD_STOP", 0)
            fixes.XFixesSelectSelectionInput(display, window, x11.XInternAtom(display, "CLIPBOARD", 0), NativeLong(7))
            x11.XFlush(display)
        } catch (error: Throwable) {
            x11.XCloseDisplay(display)
            throw error
        }
        worker = thread(name = "qlipbod-xfixes", isDaemon = true) {
            try {
                Memory((24 * Native.LONG_SIZE).toLong()).use { event ->
                    while (running.get()) {
                        x11.XNextEvent(display, event)
                        if (running.get() && event.getInt(0) == eventBase.value) onChange()
                    }
                }
            } finally {
                synchronized(lifecycle) {
                    running.set(false)
                    disposed = true
                    x11.XDestroyWindow(display, window)
                    x11.XCloseDisplay(display)
                }
            }
        }
    }

    override fun close() {
        synchronized(lifecycle) {
            if (disposed || !running.getAndSet(false)) return
            // Wake the blocking native reader with a private ClientMessage. XEvent is
            // a 24-native-long union; these are the ABI offsets of XClientMessageEvent.
            Memory((24 * Native.LONG_SIZE).toLong()).use { event ->
                event.clear()
                event.setInt(0, 33)
                event.setInt((2 * Native.LONG_SIZE).toLong(), 1)
                event.setPointer((3 * Native.LONG_SIZE).toLong(), display)
                event.setNativeLong((4 * Native.LONG_SIZE).toLong(), window)
                event.setNativeLong((5 * Native.LONG_SIZE).toLong(), stopAtom)
                event.setInt((6 * Native.LONG_SIZE).toLong(), 32)
                x11.XSendEvent(display, window, 0, NativeLong(0), event)
                x11.XFlush(display)
            }
        }
        if (Thread.currentThread() != worker) worker.join(2_000)
    }
}
