package io.github.fianna76.studypack.reels

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.content.getSystemService
import io.github.fianna76.studypack.R
import io.github.fianna76.studypack.StudyPackApplication
import io.github.fianna76.studypack.alarm.GuardLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import java.time.LocalDate

/**
 * Watches Instagram (only Instagram: see res/xml/reels_watcher.xml) and counts the time spent in Reels. Once today's
 * allowance is used up ([ReelsUsage.isLocked]), Reels lock: the questions ([ReelsChallengeActivity]) cover Instagram
 * whenever Reels are on screen, until they are answered. The rest of Instagram is left alone.
 *
 * Needs the user to switch it on under Settings > Accessibility. It reads only which of Instagram's views are on
 * screen (their IDs), never text or images, and nothing leaves the phone.
 */
class ReelsWatcher : AccessibilityService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handler = Handler(Looper.getMainLooper())
    private val store by lazy { (application as StudyPackApplication).container.reelsStore }

    private var settings = ReelsSettings()
    private var usage = ReelsUsage()

    /** Reels time not yet written to the store. */
    private var pendingMs = 0L
    private var lastTick = 0L
    private var lastFlush = 0L
    private var ticking = false
    private var inReels = false
    private var lastShown = 0L

    /** While backing out of Reels ("Leave Reels"), the questions don't come back up. */
    private var leavingUntil = 0L

    /** When Reels were last on screen (or the pause let them through): coming back within [AWAY_MS] is no new visit. */
    private var lastReelsAt = 0L
    private var lastPauseShown = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = WeakReference(this)
        running.value = true
        scope.launch { store.settings.collect { settings = it } }
        scope.launch { store.usage.collect { usage = it } }
        GuardLog.add(this, "Reels: watcher connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!settings.enabled) return
        if (event?.packageName?.toString() != ReelsDetector.INSTAGRAM) return
        check()
        if (inReels && !ticking) startTicking()
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        running.value = false
        stopTicking()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        running.value = false
        stopTicking()
        scope.cancel()
        super.onDestroy()
    }

    /** Looks at the screen now: are Reels showing, and should the questions cover them? */
    private fun check() {
        val was = inReels
        inReels = settings.enabled && screenOn() && reelsOnScreen()
        if (inReels != was) GuardLog.add(this, if (inReels) "Reels: on screen" else "Reels: left")
        if (!inReels) return
        val now = SystemClock.elapsedRealtime()
        val newVisit = !was && now - lastReelsAt > AWAY_MS
        lastReelsAt = now
        if (newVisit) scope.launch { usage = store.recordAttempt(today()) }
        when {
            current().isLocked(settings) -> showQuestions()
            newVisit && settings.pauseEnabled -> showPause()
        }
    }

    /** A breathing pause before Reels, with the choice to close Instagram ([ReelsPauseActivity]). */
    private fun showPause() {
        val now = SystemClock.elapsedRealtime()
        if (ReelsPauseActivity.inFront.value || now - lastPauseShown < SHOW_AGAIN_MS || now < leavingUntil) return
        lastPauseShown = now
        GuardLog.add(this, "Reels: pause before opening")
        try {
            startActivity(ReelsPauseActivity.intent(this))
        } catch (e: RuntimeException) {
            GuardLog.add(this, "Reels: could not show the pause (${e.javaClass.simpleName})")
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            check()
            if (inReels) {
                pendingMs += (now - lastTick).coerceIn(0, ReelsBudget.MAX_STEP_MS)
                // Only while the questions aren't covering Reels (they are in front of Instagram then, so
                // reelsOnScreen is false anyway), and never past the moment Reels lock.
                if (current().isLocked(settings)) showQuestions()
            }
            lastTick = now
            if (pendingMs > 0 && (!inReels || now - lastFlush >= FLUSH_MS)) flush(now)
            if (inReels) handler.postDelayed(this, TICK_MS) else stopTicking()
        }
    }

    private fun startTicking() {
        ticking = true
        lastTick = SystemClock.elapsedRealtime()
        lastFlush = lastTick
        handler.postDelayed(tick, TICK_MS)
    }

    private fun stopTicking() {
        handler.removeCallbacks(tick)
        ticking = false
        if (pendingMs > 0) flush(SystemClock.elapsedRealtime())
    }

    private fun flush(now: Long) {
        val ms = pendingMs
        pendingMs = 0
        lastFlush = now
        scope.launch { usage = store.addWatched(today(), ms) }
    }

    /** Today's usage with the time not yet written counted in. */
    private fun current(): ReelsUsage = ReelsBudget.forDay(usage, today()).let { it.copy(watchedMs = it.watchedMs + pendingMs) }

    private fun showQuestions() {
        val now = SystemClock.elapsedRealtime()
        // The questions are already in front (or were opened a moment ago and are still coming up).
        if (ReelsChallengeActivity.inFront.value || ReelsPauseActivity.inFront.value || now - lastShown < SHOW_AGAIN_MS || now < leavingUntil) return
        lastShown = now
        if (pendingMs > 0) flush(now)
        scope.launch {
            store.lock(getString(R.string.reels_lock_label))
            GuardLog.add(this@ReelsWatcher, "Reels: locked, showing questions")
            try {
                startActivity(ReelsChallengeActivity.intent(this@ReelsWatcher))
            } catch (e: RuntimeException) {
                GuardLog.add(this@ReelsWatcher, "Reels: could not show questions (${e.javaClass.simpleName}), leaving Reels")
                performGlobalAction(GLOBAL_ACTION_BACK)
            }
        }
    }

    private fun reelsOnScreen(): Boolean {
        val root = try {
            rootInActiveWindow
        } catch (_: RuntimeException) {
            null
        } ?: return false
        if (root.packageName?.toString() != ReelsDetector.INSTAGRAM) return false
        val seen = buildList {
            (ReelsDetector.VIEWER_IDS + ReelsDetector.REELS_TAB).forEach { id ->
                root.findAccessibilityNodeInfosByViewId(id).orEmpty().forEach { node: AccessibilityNodeInfo ->
                    add(ReelsDetector.Seen(id, node.isVisibleToUser, node.isSelected))
                }
            }
        }
        return ReelsDetector.isReels(root.packageName, seen)
    }

    private fun screenOn(): Boolean = getSystemService<PowerManager>()?.isInteractive != false

    private fun today(): Long = LocalDate.now().toEpochDay()

    /**
     * Backs out of Reels (the questions' "Leave Reels"), so Instagram goes back to where it was before them: Back,
     * once more if Reels are still showing, and the home screen if even that didn't do it.
     */
    private fun leave(tries: Int = 0) {
        if (!reelsOnScreen()) {
            leavingUntil = 0
            return
        }
        if (tries >= LEAVE_TRIES) {
            leavingUntil = 0
            GuardLog.add(this, "Reels: Back didn't leave Reels, going to the home screen")
            performGlobalAction(GLOBAL_ACTION_HOME)
            return
        }
        performGlobalAction(GLOBAL_ACTION_BACK)
        handler.postDelayed({ leave(tries + 1) }, LEAVE_WAIT_MS)
    }

    companion object {
        private const val TICK_MS = 1_000L
        private const val FLUSH_MS = 15_000L
        private const val SHOW_AGAIN_MS = 1_500L
        private const val LEAVE_TRIES = 2
        private const val LEAVE_WAIT_MS = 700L

        /** Away from Reels this long, opening them again is a new visit (counted, and paused before). */
        private const val AWAY_MS = 60_000L

        private var instance: WeakReference<ReelsWatcher>? = null

        /** The pause's "Continue": Reels open without another pause until the user has been away from them. */
        fun letThrough() {
            val watcher = instance?.get() ?: return
            watcher.lastReelsAt = SystemClock.elapsedRealtime()
        }

        /** Leaves Reels once the questions have closed (they ask for this, then finish). */
        fun leaveReels() {
            val watcher = instance?.get() ?: return
            watcher.leavingUntil = SystemClock.elapsedRealtime() + LEAVE_WAIT_MS * (LEAVE_TRIES + 2)
            watcher.handler.postDelayed({ watcher.leave() }, LEAVE_WAIT_MS)
        }

        /** Whether the watcher is switched on and connected now. */
        val running = MutableStateFlow(false)

        fun component(context: Context) = ComponentName(context, ReelsWatcher::class.java)

        /** Whether the user has switched the watcher on in Settings > Accessibility. */
        fun isEnabled(context: Context): Boolean {
            val list = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            val me = component(context)
            return list.split(':').any { ComponentName.unflattenFromString(it) == me }
        }

        fun settingsIntent(): Intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
    }
}
