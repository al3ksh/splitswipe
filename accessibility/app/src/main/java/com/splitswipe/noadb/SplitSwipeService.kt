package com.splitswipe.noadb

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.accessibilityservice.TouchInteractionController
import android.app.KeyguardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Region
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.MotionEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import java.util.concurrent.Executor
import kotlin.math.abs

/**
 * Split swipe without ADB. While the launcher is in front, the system hands touches to this service
 * first. A downward swipe from the top zone opens notifications and never reaches the launcher;
 * every other touch is delegated, i.e. passed on to the launcher untouched.
 */
class SplitSwipeService : AccessibilityService() {

    private lateinit var touch: Handler   // gesture decisions
    private lateinit var probe: Handler   // window queries (they wait for the launcher's UI thread)
    private var controller: TouchInteractionController? = null
    private var launcherPkg = ""
    private lateinit var keyguard: KeyguardManager
    private lateinit var power: PowerManager
    @Volatile private var height = 0
    @Volatile private var density = 1f

    @Volatile private var active = false  // launcher in front -> touches come here first

    private var homeSince = 0L            // probe thread: since when the home screen looks settled

    @Volatile private var retries = 0     // rechecks since the last window event

    // Everything below is used on the touch thread only.
    private var tracking = false
    private var gesture = 0
    private var home: Boolean? = null     // answer for the current gesture, null = not known yet
    private var wantFire = false          // it is a swipe down, still waiting for the answer
    private var x0 = 0f
    private var y0 = 0f
    private var x = 0f
    private var y = 0f
    private var t0 = 0L
    private var replayUntil = 0L

    override fun onServiceConnected() {
        // touch exploration draws a green focus frame on popups; make it invisible
        setAccessibilityFocusAppearance(resources.displayMetrics.density.toInt().coerceAtLeast(1), android.graphics.Color.TRANSPARENT)
        launcherPkg = packageManager.resolveActivity(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
            PackageManager.MATCH_DEFAULT_ONLY
        )?.activityInfo?.packageName.orEmpty()
        readScreen()
        keyguard = getSystemService(KeyguardManager::class.java)
        power = getSystemService(PowerManager::class.java)
        touch = handler("ss-touch")
        probe = handler("ss-probe")
        controller = getTouchInteractionController(Display.DEFAULT_DISPLAY).also {
            it.registerCallback(Executor { r -> touch.post(r) }, callback)
        }
        running = true
        log { "connected launcher=$launcherPkg height=$height density=$density" }
        probe.post(::updateActive)
    }

    private fun handler(name: String) =
        Handler(HandlerThread(name, Process.THREAD_PRIORITY_URGENT_DISPLAY).apply { start() }.looper)

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        retries = 0
        probe.removeCallbacks(updateActiveTask)
        probe.post(updateActiveTask)
    }

    private val updateActiveTask = Runnable { updateActive() }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        readScreen()                       // rotation, resolution or display size changed
    }

    private fun readScreen() {
        height = getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds.height()
        density = resources.displayMetrics.density
    }

    /**
     * Interception must never be switched while a finger is down: that cancels the running gesture
     * (swipe up to leave an app snaps back into the app).
     *  - on: once isHome() has been true for SETTLE_MS. While the finger is still dragging an app
     *    away the launcher is in front already, but its home view is not visible until release.
     *  - stays on in the drawer, Finder and recents, so it is ready the moment the user is back.
     *  - off: when another app is in front, only between touches; onStateChanged(CLEAR) asks again.
     */
    private fun updateActive() {
        // On the lock screen touches (PIN, fingerprint) must take their normal path.
        val locked = keyguard.isKeyguardLocked
        val pkg = if (locked) LOCKED else rootInActiveWindow?.packageName?.toString()
        if (active) {
            when (pkg) {
                launcherPkg, "com.android.systemui" -> {}
                null -> recheck()
                else -> if (controller?.state == TouchInteractionController.STATE_CLEAR) setActive(false, pkg)
            }
            return
        }
        if (pkg != launcherPkg) {
            homeSince = 0L
            if (pkg == null || locked) recheck()   // unlocking may finish after the last window event
            return
        }
        val now = SystemClock.uptimeMillis()
        if (isHome()) {
            if (homeSince == 0L) homeSince = now
            val left = homeSince + SETTLE_MS - now
            if (left > 0) probe.postDelayed(updateActiveTask, left) else setActive(true, pkg)
        } else {
            homeSince = 0L
            recheck()
        }
    }

    /** Ask again soon, but only for a while after the last window event: no polling when idle. */
    private fun recheck() {
        if (retries++ >= MAX_RETRIES || !power.isInteractive) return
        probe.removeCallbacks(updateActiveTask); probe.postDelayed(updateActiveTask, 50)
    }

    private fun setActive(next: Boolean, pkg: String?) {
        val info = serviceInfo ?: return
        active = next
        homeSince = 0L
        retries = 0
        val flag = AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE
        info.flags = if (next) info.flags or flag else info.flags and flag.inv()
        serviceInfo = info
        log { "active=$next pkg=$pkg" }
    }

    /** True only for the plain home screen: not the drawer, Finder, recents, an open folder or edit mode. */
    private fun isHome(): Boolean {
        val root = rootInActiveWindow ?: return false
        if (root.packageName?.toString() != launcherPkg) return false
        fun shown(id: String) =
            root.findAccessibilityNodeInfosByViewId("$launcherPkg:id/$id").any { it.isVisibleToUser }
        return HOME_IDS.any(::shown) && BUSY_IDS.none(::shown)
    }

    /** Something floats above the home screen here (chat bubble, edge panel handle): not our touch. */
    private fun isCovered(px: Int, py: Int): Boolean {
        val region = Region()
        val top = windows
            // an app or keyboard that is still animating away stays in the list for ~0.5 s; it does not cover us
            .filter { it.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            .filter { it.type != AccessibilityWindowInfo.TYPE_APPLICATION || it.isInPictureInPictureMode || it.isActive }
            .filter { it.getRegionInScreen(region); region.contains(px, py) }
            .maxByOrNull { it.layer } ?: return false
        if (top.id == rootInActiveWindow?.windowId) return false
        log { "covered by id=${top.id} type=${top.type} title=${top.title} pkg=${top.root?.packageName} region=$region/${Rect().also(top::getBoundsInScreen)}" }
        return true
    }

    private val callback = object : TouchInteractionController.Callback {
        override fun onMotionEvent(event: MotionEvent) = handle(event)
        override fun onStateChanged(state: Int) {
            log { "state=${TouchInteractionController.stateToString(state)}" }
            if (state == TouchInteractionController.STATE_CLEAR) {
                probe.removeCallbacks(updateActiveTask); probe.post(updateActiveTask)
            }
        }
    }

    private fun handle(e: MotionEvent) {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                x0 = e.rawX; y0 = e.rawY; x = x0; y = y0; t0 = e.eventTime
                gesture++
                home = null
                wantFire = false
                tracking = true
                val own = SystemClock.uptimeMillis() < replayUntil
                if (own || y0 < TOP_EDGE * height || y0 >= SPLIT * height) {
                    delegate(if (own) "own tap" else "outside top zone")
                    return
                }
                log { "DOWN $x0,$y0 lag=${SystemClock.uptimeMillis() - t0}ms" }
                val id = gesture
                val px = x0.toInt(); val py = y0.toInt()
                probe.postAtFrontOfQueue {
                    val s = SystemClock.uptimeMillis()
                    val h = runCatching { isHome() }.getOrDefault(false)
                    val covered = h && runCatching { isCovered(px, py) }.getOrDefault(false)
                    val took = SystemClock.uptimeMillis() - s
                    touch.post { onHomeKnown(id, h, covered, took) }
                }
                touch.postDelayed({ checkStill(id) }, STILL_MS)
            }

            MotionEvent.ACTION_MOVE -> {
                if (!tracking) return
                x = e.rawX; y = e.rawY
                val dx = abs(x - x0)
                val dy = y - y0
                when {
                    dy > FIRE_DP * density && dy > dx -> { wantFire = true; tryFire() }
                    dx > AWAY_DP * density && dx >= dy -> delegate("sideways")
                    -dy > AWAY_DP * density -> delegate("up")
                }
            }

            MotionEvent.ACTION_POINTER_DOWN -> if (tracking) delegate("second finger")

            MotionEvent.ACTION_UP -> {
                if (!tracking) return
                if (wantFire) return          // very fast flick: the pending answer will finish it
                tracking = false
                replayTap()
            }

            MotionEvent.ACTION_CANCEL -> tracking = false
        }
    }

    private fun onHomeKnown(id: Int, isHome: Boolean, covered: Boolean, took: Long) {
        if (id != gesture || !tracking) return
        home = isHome && !covered
        log { "home=$isHome covered=$covered query=${took}ms" }
        if (!isHome) delegate("not home") else if (covered) delegate("other window") else if (wantFire) tryFire()
    }

    /**
     * A finger that is not heading down by now is a tap or a long press: hand it over so icons react
     * normally. The launcher's long-press timer starts only then, so this wait must stay short.
     */
    private fun checkStill(id: Int) {
        if (id != gesture || !tracking || wantFire) return
        val headingDown = y - y0 > STILL_DP * density && y - y0 > abs(x - x0)
        if (!headingDown || SystemClock.uptimeMillis() - t0 > MAX_MS) delegate(if (headingDown) "slow" else "still")
        else touch.postDelayed({ checkStill(id) }, 10)
    }

    private fun tryFire() {
        if (home != true) return
        tracking = false
        val ok = performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
        log { "NOTIFICATIONS y0=${y0.toInt()} after ${SystemClock.uptimeMillis() - t0}ms ok=$ok" }
    }

    private fun delegate(why: String) {
        tracking = false
        try {
            controller?.requestDelegating()
            // how far the finger got: needed to tune STILL_MS / STILL_DP
            val moved = "dx=%.1f dy=%.1f dp".format((x - x0) / density, (y - y0) / density)
            log { "pass: $why ${if (y0 < SPLIT * height) "y0=${y0.toInt()} $moved" else ""} after ${SystemClock.uptimeMillis() - t0}ms" }
        } catch (e: IllegalStateException) {
            log { "delegate refused ($why): ${e.message}" }
        }
    }

    /** The finger left before we handed the touch over, so the launcher never saw it. Repeat it. */
    private fun replayTap() {
        replayUntil = SystemClock.uptimeMillis() + 150
        val path = Path().apply { moveTo(x0, y0) }
        val ok = dispatchGesture(
            GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, 20)).build(),
            null, null
        )
        log { "quick tap repeated after ${SystemClock.uptimeMillis() - t0}ms ok=$ok" }
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        running = false
        controller?.unregisterAllCallbacks()
        if (::touch.isInitialized) { touch.looper.quitSafely(); probe.looper.quitSafely() }
        return false
    }

    /** Off by default. To debug: adb shell setprop log.tag.SplitSwipe DEBUG */
    private inline fun log(message: () -> String) {
        if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, message())
    }

    companion object {
        private const val TAG = "SplitSwipe"
        private const val SPLIT = 0.7f       // top 70% -> notifications, the rest -> Finder
        private const val TOP_EDGE = 0.05f   // status bar keeps the system pull-down
        private const val FIRE_DP = 5f       // this far down -> decide
        private const val AWAY_DP = 4f       // this far sideways or up -> the launcher's gesture
        private const val SETTLE_MS = 60L
        private const val MAX_RETRIES = 30   // x 50 ms
        private const val LOCKED = "(lock screen)"
        private const val STILL_DP = 1.5f
        private const val STILL_MS = 90L    // real swipes start moving up to ~95 ms after touching
        private const val MAX_MS = 150L
        private val HOME_IDS = listOf("home_screen", "workspace")
        private val BUSY_IDS = listOf("folder_container", "page_edit_panel")  // on top of the home view

        @Volatile var running = false
    }
}
