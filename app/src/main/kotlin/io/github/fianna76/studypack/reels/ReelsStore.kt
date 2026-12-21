package io.github.fianna76.studypack.reels

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import io.github.fianna76.studypack.alarm.ActiveAlarm
import io.github.fianna76.studypack.alarm.AlarmSource
import io.github.fianna76.studypack.alarm.ChallengeSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.builtins.ListSerializer
import java.io.IOException
import java.time.LocalDate
import kotlin.random.Random

/**
 * The Reels lock's settings, today's Reels time, and the questions asked while Reels are locked, in their own
 * DataStore file. The questions are kept as an [ActiveAlarm] so the alarm's question screen can ask them; this store
 * is separate from the alarms', so nothing here ever rings.
 */
class ReelsStore(private val dataStore: DataStore<Preferences>) : ChallengeSource {

    private val prefs: Flow<Preferences> = dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }

    /** The settings in force today: saved settings that loosen the lock take over from tomorrow ([pending]). */
    val settings: Flow<ReelsSettings> = prefs.map { it.effective(today()) }.distinctUntilChanged()

    /** Looser settings waiting for tomorrow, if any. */
    val pending: Flow<PendingReelsSettings?> = prefs.map { p ->
        p.decode(PENDING, PendingReelsSettings.serializer())?.takeIf { it.fromDay > today() }
    }.distinctUntilChanged()

    /** Past days of Reels, newest first (up to [HISTORY_DAYS]), not counting today. */
    val history: Flow<List<ReelsDay>> = prefs.map { it.decode(HISTORY, HISTORY_SERIALIZER).orEmpty() }.distinctUntilChanged()

    val usage: Flow<ReelsUsage> = prefs.map { it.decode(USAGE, ReelsUsage.serializer()) ?: ReelsUsage() }.distinctUntilChanged()

    override val active: Flow<ActiveAlarm?> = prefs.map { it.decode(ACTIVE, ActiveAlarm.serializer()) }.distinctUntilChanged()

    suspend fun currentSettings(): ReelsSettings = settings.first()

    suspend fun currentUsage(): ReelsUsage = usage.first()

    override suspend fun currentActive(): ActiveAlarm? = active.first()

    /**
     * Saves new settings. Changes that make Reels stricter apply at once; any that loosen the lock wait until tomorrow
     * (returns `true` then), so a limit set the night before holds for the day.
     */
    suspend fun saveSettings(settings: ReelsSettings, today: Long = today()): Boolean {
        var waits = false
        dataStore.edit { prefs ->
            val current = prefs.effective(today)
            val next = settings.normalized()
            if (current.loosenedBy(next)) {
                waits = true
                prefs.encode(SETTINGS, current, ReelsSettings.serializer())
                prefs.encode(PENDING, PendingReelsSettings(next, today + 1), PendingReelsSettings.serializer())
            } else {
                prefs.encode(SETTINGS, next, ReelsSettings.serializer())
                prefs.remove(PENDING)
            }
        }
        return waits
    }

    /** Drops looser settings waiting for tomorrow (today's stay). */
    suspend fun cancelPending() {
        dataStore.edit { it.remove(PENDING) }
    }

    /** Reels were opened after a while away: counted for the pause screen and the dashboard. */
    suspend fun recordAttempt(today: Long): ReelsUsage = updateUsage(today) { it.copy(attempts = it.attempts + 1) }

    /** The pause's "Close Instagram" ([closed]) or "Continue". */
    suspend fun recordPause(today: Long, closed: Boolean): ReelsUsage =
        updateUsage(today) { if (closed) it.copy(closed = it.closed + 1) else it.copy(continued = it.continued + 1) }

    private suspend fun updateUsage(today: Long, change: (ReelsUsage) -> ReelsUsage): ReelsUsage {
        lateinit var updated: ReelsUsage
        dataStore.edit { prefs ->
            updated = change(prefs.usageFor(today))
            prefs.encode(USAGE, updated, ReelsUsage.serializer())
        }
        return updated
    }

    /** Adds [ms] of Reels watched on [today] (a new day starts again with the grace period); returns the new total. */
    suspend fun addWatched(today: Long, ms: Long): ReelsUsage {
        lateinit var updated: ReelsUsage
        dataStore.edit { prefs ->
            val usage = prefs.usageFor(today)
            updated = usage.copy(watchedMs = usage.watchedMs + ms.coerceAtLeast(0))
            prefs.encode(USAGE, updated, ReelsUsage.serializer())
        }
        return updated
    }

    /**
     * Today's usage. On a new day, yesterday's goes into [history], and settings waiting for today take over.
     */
    private fun MutablePreferences.usageFor(today: Long): ReelsUsage {
        val stored = decode(USAGE, ReelsUsage.serializer()) ?: ReelsUsage()
        if (stored.day == today) return stored
        if (stored.day != 0L && (stored.watchedMs > 0 || stored.attempts > 0)) {
            val days = (listOf(stored.toDay()) + decode(HISTORY, HISTORY_SERIALIZER).orEmpty()).take(HISTORY_DAYS)
            encode(HISTORY, days, HISTORY_SERIALIZER)
        }
        decode(PENDING, PendingReelsSettings.serializer())?.takeIf { it.fromDay <= today }?.let {
            encode(SETTINGS, it.settings, ReelsSettings.serializer())
            remove(PENDING)
        }
        return ReelsUsage(day = today)
    }

    private fun Preferences.effective(today: Long): ReelsSettings {
        val pending = decode(PENDING, PendingReelsSettings.serializer())
        if (pending != null && pending.fromDay <= today) return pending.settings
        return decode(SETTINGS, ReelsSettings.serializer()) ?: ReelsSettings()
    }

    /**
     * Reels have locked: starts a run of questions with the current rules, unless one is going already (then it
     * carries on with its answers so far). Returns the run.
     */
    suspend fun lock(label: String, now: Long = System.currentTimeMillis(), today: Long = today()): ActiveAlarm {
        lateinit var run: ActiveAlarm
        dataStore.edit { prefs ->
            val settings = prefs.effective(today)
            val usage = prefs.usageFor(today)
            // The cooldown runs from the moment an unlocked interval ran out.
            if (usage.unlocks > 0 && usage.lockedAt == 0L) prefs.encode(USAGE, usage.copy(lockedAt = now), ReelsUsage.serializer())
            val current = prefs.decode(ACTIVE, ActiveAlarm.serializer())
            // Each unlock asks more than the one before.
            val rules = settings.rules.copy(requiredCorrect = settings.requiredFor(usage.unlocks))
            run = current?.takeUnless { it.isComplete }
                ?: ActiveAlarm(AlarmSource.Test(null), label, rules, now, Random.nextLong())
            prefs.encode(ACTIVE, run, ActiveAlarm.serializer())
        }
        return run
    }

    override suspend fun recordAnswer(right: Boolean): ActiveAlarm? =
        updateActive { it.copy(progress = it.progress.record(right), asked = it.asked + 1) }

    override suspend fun skipQuestion(): ActiveAlarm? = updateActive { it.copy(asked = it.asked + 1) }

    /** The questions are done: Reels unlock for another interval of watching. */
    override suspend fun clearActive() {
        dataStore.edit { prefs ->
            if (prefs[ACTIVE] == null) return@edit
            prefs.remove(ACTIVE)
            val today = today()
            val settings = prefs.effective(today)
            val usage = prefs.usageFor(today)
            prefs.encode(USAGE, ReelsBudget.unlock(usage, settings), ReelsUsage.serializer())
        }
    }

    private suspend fun updateActive(change: (ActiveAlarm) -> ActiveAlarm): ActiveAlarm? {
        var updated: ActiveAlarm? = null
        dataStore.edit { prefs ->
            val current = prefs.decode(ACTIVE, ActiveAlarm.serializer()) ?: return@edit
            updated = change(current).also { prefs.encode(ACTIVE, it, ActiveAlarm.serializer()) }
        }
        return updated
    }

    private fun <T> Preferences.decode(key: Preferences.Key<String>, serializer: KSerializer<T>): T? {
        val text = this[key] ?: return null
        return try {
            JSON.decodeFromString(serializer, text)
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun <T> MutablePreferences.encode(key: Preferences.Key<String>, value: T, serializer: KSerializer<T>) {
        this[key] = JSON.encodeToString(serializer, value)
    }

    private fun today(): Long = LocalDate.now().toEpochDay()

    private companion object {
        val SETTINGS = stringPreferencesKey("settings")
        val PENDING = stringPreferencesKey("pending")
        val USAGE = stringPreferencesKey("usage")
        val HISTORY = stringPreferencesKey("history")
        val ACTIVE = stringPreferencesKey("active")
        val JSON = Json { ignoreUnknownKeys = true }
        val HISTORY_SERIALIZER = ListSerializer(ReelsDay.serializer())
        const val HISTORY_DAYS = 30
    }
}
