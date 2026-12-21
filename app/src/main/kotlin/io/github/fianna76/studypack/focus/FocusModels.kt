package io.github.fianna76.studypack.focus

import kotlinx.serialization.Serializable
import java.time.LocalTime
import kotlin.random.Random

/** Background sound for a focus block. Generated on the phone; nothing is downloaded. */
enum class FocusSound {
    SILENCE,
    BROWN,
    PINK,
    WHITE,
    ;

    companion object {
        fun of(name: String?): FocusSound = entries.firstOrNull { it.name == name } ?: SILENCE
    }
}

/**
 * The focus timer's settings. Blocks have fixed breaks (25/5 by default, as in the Pomodoro studies), a wrap-up
 * warning before the end, optional thought probes ("Where was your attention?"), optional Do Not Disturb during work,
 * a bedtime after which starting a block asks first, and background sound (silence by default: any sound slightly
 * hurts reading). With [soundExperiment], each block gets silence or [sound] at random, so the dashboard can show which
 * goes better for this user.
 */
@Serializable
data class FocusSettings(
    val workMinutes: Int = 25,
    val breakMinutes: Int = 5,
    val wrapUpMinutes: Int = 2,
    val probes: Boolean = true,
    val probesPerBlock: Int = 2,
    val doNotDisturb: Boolean = false,
    /** Minutes after midnight; `null` for no bedtime. */
    val bedtimeMinutes: Int? = 23 * 60,
    val sound: String = FocusSound.SILENCE.name,
    val soundExperiment: Boolean = false,
    /** 0 to 1, capped at [MAX_VOLUME] to protect hearing. */
    val volume: Float = 0.25f,
) {
    fun normalized(): FocusSettings = copy(
        workMinutes = workMinutes.coerceIn(5, 120),
        breakMinutes = breakMinutes.coerceIn(1, 60),
        wrapUpMinutes = wrapUpMinutes.coerceIn(0, 10),
        probesPerBlock = probesPerBlock.coerceIn(1, 3),
        bedtimeMinutes = bedtimeMinutes?.coerceIn(0, 24 * 60 - 1),
        volume = volume.coerceIn(0f, MAX_VOLUME),
    )

    companion object {
        const val MAX_VOLUME = 0.6f

        /** The block lengths offered: work and break minutes. */
        val PRESETS = listOf(25 to 5, 12 to 3, 50 to 10)
    }
}

enum class FocusPhase {
    /** Working: the countdown runs (unless paused). */
    WORK,

    /** The work time is up: "Did you finish?" and the note for next time, then the break. */
    REVIEW,

    /** A break: move about, no phone. */
    BREAK,

    /** The break is over: the next block starts when the user is back. */
    READY,
}

/** What a thought probe found. */
enum class ProbeAnswer { ON_TASK, ZONED_OUT, PHONE }

/** The focus session going now: one block at a time, with its break. Times are wall-clock epoch ms. */
@Serializable
data class FocusRun(
    val task: String,
    val plan: String,
    val phase: FocusPhase = FocusPhase.WORK,
    /** When the current phase ends (for a paused phase, when it would end if resumed now: see [remainingMs]). */
    val phaseEndsAt: Long,
    /** While paused: when the pause started. */
    val pausedAt: Long? = null,
    /** Block number in this session, from 1. */
    val block: Int = 1,
    /** When the current block started. */
    val blockStartedAt: Long,
    val plannedMinutes: Int,
    val breakMinutes: Int,
    val sound: String = FocusSound.SILENCE.name,
    val experiment: Boolean = false,
    val probeTimes: List<Long> = emptyList(),
    /** A probe was shown and not answered yet. */
    val probePending: Boolean = false,
    val probesOnTask: Int = 0,
    val probesOffTask: Int = 0,
    val probesPhone: Int = 0,
    /** Paused time in this block, left out of the worked minutes. */
    val pausedMs: Long = 0,
    /** The wrap-up warning was given for this block. */
    val wrapUpShown: Boolean = false,
    /** The interruption filter before Do Not Disturb went on, to put back; `null` if it wasn't changed. */
    val dndRestore: Int? = null,
) {
    val isPaused: Boolean get() = pausedAt != null

    fun remainingMs(now: Long): Long = ((if (pausedAt != null) phaseEndsAt + (now - pausedAt) else phaseEndsAt) - now).coerceAtLeast(0)
}

/** The focus timer's rules, apart from Android so they can be tested. */
object FocusTimer {

    const val MINUTE = 60_000L

    /** Starts a block of work. */
    fun start(settings: FocusSettings, task: String, plan: String, now: Long, random: Random, block: Int = 1): FocusRun {
        val s = settings.normalized()
        val chosen = FocusSound.of(s.sound)
        val sound = if (s.soundExperiment) {
            // Silence against the chosen sound (brown noise if silence was chosen), half the blocks each.
            val other = if (chosen == FocusSound.SILENCE) FocusSound.BROWN else chosen
            if (random.nextBoolean()) FocusSound.SILENCE else other
        } else {
            chosen
        }
        val length = s.workMinutes * MINUTE
        return FocusRun(
            task = task.trim(),
            plan = plan.trim(),
            phase = FocusPhase.WORK,
            phaseEndsAt = now + length,
            block = block,
            blockStartedAt = now,
            plannedMinutes = s.workMinutes,
            breakMinutes = s.breakMinutes,
            sound = sound.name,
            experiment = s.soundExperiment,
            probeTimes = if (s.probes) probeTimes(now, length, s.probesPerBlock, random) else emptyList(),
        )
    }

    /**
     * Random probe times in the block, at least 3 minutes from its start and end and 3 minutes apart (fewer if the
     * block is too short), so they come unannounced.
     */
    fun probeTimes(start: Long, length: Long, count: Int, random: Random): List<Long> {
        val margin = 3 * MINUTE
        val usable = length - 2 * margin
        if (usable <= 0) return emptyList()
        val slots = minOf(count, (usable / margin).toInt().coerceAtLeast(1))
        val width = usable / slots
        return (0 until slots).map { i -> start + margin + i * width + (random.nextDouble() * (width - 1)).toLong() }
    }

    fun pause(run: FocusRun, now: Long): FocusRun = if (run.isPaused || run.phase != FocusPhase.WORK) run else run.copy(pausedAt = now)

    fun resume(run: FocusRun, now: Long): FocusRun {
        val at = run.pausedAt ?: return run
        val paused = now - at
        return run.copy(
            pausedAt = null,
            phaseEndsAt = run.phaseEndsAt + paused,
            pausedMs = run.pausedMs + paused,
            probeTimes = run.probeTimes.map { it + paused },
        )
    }

    /** Minutes worked in the current block so far (pauses left out). */
    fun workedMinutes(run: FocusRun, now: Long): Int {
        val end = minOf(now, run.phaseEndsAt.takeIf { run.phase != FocusPhase.WORK } ?: now)
        val pausedNow = run.pausedAt?.let { now - it } ?: 0
        return (((end - run.blockStartedAt) - run.pausedMs - pausedNow).coerceAtLeast(0) / MINUTE).toInt()
    }

    /** Work time is up (or "Finish block" was pressed): on to the review. */
    fun endWork(run: FocusRun, now: Long): FocusRun {
        val resumed = resume(run, now)
        return resumed.copy(phase = FocusPhase.REVIEW, phaseEndsAt = minOf(now, resumed.phaseEndsAt), probeTimes = emptyList(), probePending = false)
    }

    /** The review is done: the break starts. */
    fun startBreak(run: FocusRun, now: Long): FocusRun =
        run.copy(phase = FocusPhase.BREAK, phaseEndsAt = now + run.breakMinutes * MINUTE, pausedAt = null)

    fun endBreak(run: FocusRun): FocusRun = run.copy(phase = FocusPhase.READY)

    fun answerProbe(run: FocusRun, answer: ProbeAnswer): FocusRun = when (answer) {
        ProbeAnswer.ON_TASK -> run.copy(probesOnTask = run.probesOnTask + 1, probePending = false)
        ProbeAnswer.ZONED_OUT -> run.copy(probesOffTask = run.probesOffTask + 1, probePending = false)
        ProbeAnswer.PHONE -> run.copy(probesPhone = run.probesPhone + 1, probePending = false)
    }

    /** Whether [now] is past [bedtimeMinutes] (and before 5 am). */
    fun isPastBedtime(bedtimeMinutes: Int?, now: LocalTime): Boolean {
        val bedtime = bedtimeMinutes ?: return false
        val minutes = now.hour * 60 + now.minute
        return minutes >= bedtime || minutes < EARLY_MORNING
    }

    private const val EARLY_MORNING = 5 * 60
}
