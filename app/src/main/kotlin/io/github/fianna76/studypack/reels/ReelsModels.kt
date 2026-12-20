package io.github.fianna76.studypack.reels

import io.github.fianna76.studypack.alarm.ChallengeRules
import kotlinx.serialization.Serializable

/**
 * The Instagram Reels lock: the first [graceMinutes] of Reels each day are free; after that, Reels lock and
 * [rules] (the same rules as an alarm's questions) unlock them for another [intervalMinutes] of watching. Only time
 * spent in Reels counts; the rest of Instagram (feed, stories, messages) is never locked.
 */
@Serializable
data class ReelsSettings(
    val enabled: Boolean = false,
    val graceMinutes: Int = DEFAULT_GRACE,
    val intervalMinutes: Int = DEFAULT_INTERVAL,
    val rules: ChallengeRules = ChallengeRules(),
) {
    val graceMs: Long get() = graceMinutes * MINUTE
    val intervalMs: Long get() = intervalMinutes * MINUTE

    fun normalized(): ReelsSettings = copy(
        graceMinutes = graceMinutes.coerceIn(0, MAX_MINUTES),
        intervalMinutes = intervalMinutes.coerceIn(1, MAX_MINUTES),
        rules = rules.normalized(),
    )

    companion object {
        const val DEFAULT_GRACE = 10
        const val DEFAULT_INTERVAL = 10
        const val MAX_MINUTES = 240
        const val MINUTE = 60_000L
    }
}

/**
 * Reels watched on [day] (an epoch day in the phone's time zone). Until the first unlock the limit is the grace
 * period (so changing it in settings applies at once); after an unlock it is [allowedUntilMs] of watching.
 */
@Serializable
data class ReelsUsage(
    val day: Long = 0,
    val watchedMs: Long = 0,
    /** Times the questions have unlocked Reels today. */
    val unlocks: Int = 0,
    /** Once [unlocks] is above 0: how much watching today is allowed before Reels lock again. */
    val allowedUntilMs: Long = 0,
) {
    fun allowedMs(settings: ReelsSettings): Long = if (unlocks == 0) settings.graceMs else allowedUntilMs

    fun isLocked(settings: ReelsSettings): Boolean = settings.enabled && watchedMs >= allowedMs(settings)

    /** Watching time left before Reels lock (0 when locked). */
    fun remainingMs(settings: ReelsSettings): Long = (allowedMs(settings) - watchedMs).coerceAtLeast(0)
}

/** The arithmetic of the Reels lock, kept apart from Android so it can be tested on its own. */
object ReelsBudget {

    /** [usage] as it stands on [today]: a new day starts again with the grace period. */
    fun forDay(usage: ReelsUsage, today: Long): ReelsUsage = if (usage.day == today) usage else ReelsUsage(day = today)

    /**
     * Adds [elapsedMs] of Reels to [usage]. Gaps longer than [MAX_STEP_MS] (the phone slept, the watcher was held
     * up) only count as [MAX_STEP_MS], so a stall never locks Reels on its own.
     */
    fun watch(usage: ReelsUsage, elapsedMs: Long): ReelsUsage =
        usage.copy(watchedMs = usage.watchedMs + elapsedMs.coerceIn(0, MAX_STEP_MS))

    /** The questions were answered: another interval of watching from now. */
    fun unlock(usage: ReelsUsage, settings: ReelsSettings): ReelsUsage =
        usage.copy(unlocks = usage.unlocks + 1, allowedUntilMs = usage.watchedMs + settings.intervalMs)

    const val MAX_STEP_MS = 3_000L
}

/**
 * Tells whether Instagram is showing Reels, from the view IDs on screen (Instagram's own resource names, which can
 * change with its updates). Reels count when the Reels tab is the selected tab, or when Reels' full-screen swiping
 * viewer is showing (a reel opened from the feed, Explore, a profile or a message).
 */
object ReelsDetector {
    const val INSTAGRAM = "com.instagram.android"

    /** The selected bottom tab when the Reels tab is open. */
    const val REELS_TAB = "$INSTAGRAM:id/clips_tab"

    /** Reels' full-screen swiping viewer. */
    val VIEWER_IDS = listOf(
        "$INSTAGRAM:id/clips_viewer_view_pager",
        "$INSTAGRAM:id/clips_viewer_container",
    )

    /** One view on screen, as far as detection needs it. */
    data class Seen(val id: String, val visible: Boolean, val selected: Boolean = false)

    fun isReels(packageName: CharSequence?, seen: List<Seen>): Boolean {
        if (packageName?.toString() != INSTAGRAM) return false
        return seen.any { (it.id == REELS_TAB && it.selected) || (it.id in VIEWER_IDS && it.visible) }
    }
}
