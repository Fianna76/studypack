package io.github.fianna76.studypack.focus

import android.app.NotificationManager
import android.content.Context
import androidx.core.content.getSystemService
import io.github.fianna76.studypack.data.db.FocusBlockEntity
import io.github.fianna76.studypack.data.db.FocusDao
import kotlin.random.Random

/** Starts, pauses and ends focus blocks for the Focus screen and the service, and saves finished blocks. */
class FocusController(
    private val context: Context,
    private val store: FocusStore,
    private val dao: FocusDao,
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: Random = Random.Default,
) {

    suspend fun start(task: String, plan: String) {
        val settings = store.currentSettings()
        val block = store.currentRun()?.block?.plus(1) ?: 1
        store.saveRun(FocusTimer.start(settings, task, plan, clock(), random, block))
        FocusService.poke(context)
    }

    /** After the break: the next block, with the same task and plan unless changed. */
    suspend fun startNext(task: String? = null, plan: String? = null) {
        val run = store.currentRun() ?: return
        val settings = store.currentSettings()
        store.saveRun(FocusTimer.start(settings, task ?: run.task, plan ?: run.plan, clock(), random, run.block + 1))
        FocusService.poke(context)
    }

    suspend fun pause() = change { FocusTimer.pause(it, clock()) }

    suspend fun resume() = change { FocusTimer.resume(it, clock()) }

    /** "Finish block": ends the work time now. */
    suspend fun finishWork() = change { if (it.phase == FocusPhase.WORK) FocusTimer.endWork(it, clock()) else it }

    /**
     * The review after a block: whether the task got done ([finished]: `yes`, `partly` or `no`) and where to pick up
     * next time. Saves the block and starts the break.
     */
    suspend fun review(finished: String?, note: String) {
        val run = store.currentRun() ?: return
        val now = clock()
        save(run, now, finished, note)
        if (note.isNotBlank()) store.park(ParkedNote(run.task, run.plan, note.trim(), now))
        store.saveRun(FocusTimer.startBreak(run, now))
        FocusService.poke(context)
    }

    /** Skips the rest of the break. */
    suspend fun endBreak() = change { if (it.phase == FocusPhase.BREAK) FocusTimer.endBreak(it) else it }

    suspend fun answerProbe(answer: ProbeAnswer) {
        store.updateRun { if (it.probePending) FocusTimer.answerProbe(it, answer) else it }
        FocusService.cancelProbe(context)
    }

    /** Ends the session. A block stopped during work is saved if any work was done. */
    suspend fun stop() {
        val run = store.currentRun() ?: return
        val now = clock()
        if (run.phase == FocusPhase.WORK && FocusTimer.workedMinutes(run, now) >= 1) save(FocusTimer.endWork(run, now), now, null, "")
        run.dndRestore?.let { filter ->
            runCatching { context.getSystemService<NotificationManager>()?.setInterruptionFilter(filter) }
        }
        store.saveRun(null)
        FocusService.poke(context)
    }

    private suspend fun change(change: (FocusRun) -> FocusRun) {
        store.updateRun(change)
        FocusService.poke(context)
    }

    private suspend fun save(run: FocusRun, now: Long, finished: String?, note: String) {
        dao.insert(
            FocusBlockEntity(
                startedAt = run.blockStartedAt,
                endedAt = minOf(now, run.phaseEndsAt),
                plannedMinutes = run.plannedMinutes,
                workedMinutes = FocusTimer.workedMinutes(run, now),
                task = run.task,
                plan = run.plan,
                finished = finished,
                parkNote = note.trim().ifEmpty { null },
                sound = run.sound,
                experiment = run.experiment,
                probesOnTask = run.probesOnTask,
                probesOffTask = run.probesOffTask,
                probesPhone = run.probesPhone,
            ),
        )
    }
}
