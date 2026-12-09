package io.github.fianna76.studypack.game

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** One question of a group game, with its options in display order. */
data class GameQuestion(
    val prompt: String,
    val options: List<String>,
    val correct: Int,
    val explanation: String,
    val sayIt: String?,
    val topic: String,
)

enum class GamePhase(val wire: String) { LOBBY("lobby"), QUESTION("question"), REVEAL("reveal"), LEADERBOARD("leaderboard"), END("end") }

data class RankedPlayer(val id: String, val name: String, val score: Int, val rank: Int)

/**
 * Group game ("Play together"): the host's game logic. A port of the desktop app's desktop/src/game/engine.ts, with the
 * same rules and the same public state (game/fixtures/scenario.json checks both), so either host works with the same
 * player page (game/web/player). See docs/GROUP_GAME.md.
 *
 * - Players join with a name, in the lobby or later. Names are made unique. The first to join is the host and can run
 *   the game from their phone ([control]) and hand that role on; a removed host is replaced by the next player.
 * - Each question runs for [durationMs] (30 s by default); a player's first answer counts. It ends when time is up or
 *   everyone answered. The reveal and the leaderboard move on by themselves after [AUTO_ADVANCE_MS].
 * - The reveal shows the right answer, the votes for each option and the group's choice (the most-voted option; none
 *   on a tie).
 * - A right answer scores 1000 (instant) down to 500 (at the buzzer), plus 100 per answer in a row after the first
 *   (at most +500).
 * - The right answer is not in the state while a question is open.
 */
class GameEngine(title: String, questions: List<GameQuestion>, durationMs: Long = DEFAULT_DURATION_MS) {

    /** The quiz being played; [load] replaces it with the next one, in the same lobby. */
    var title: String = title
        private set
    var questions: List<GameQuestion> = questions
        private set

    private class Answer(val choice: Int, val ms: Long)

    private class Player(val id: String, var name: String) {
        var score = 0
        var streak = 0
        val answers = HashMap<Int, Answer>()
        val points = HashMap<Int, Int>()
    }

    private class Result(val counts: List<Int>, val groupChoice: Int?, val rightCount: Int, val answeredCount: Int)

    var durationMs: Long = durationMs
        private set
    var phase: GamePhase = GamePhase.LOBBY
        private set
    var q: Int = -1
        private set
    /** The player who can run the game from their phone (the first to join), or `null` with no players. */
    var hostId: String? = null
        private set
    private var startedAt = 0L
    private var phaseAt = 0L

    /** The host is holding the reveal or leaderboard (for discussion), and how long it had left to run. */
    var held: Boolean = false
        private set
    private var heldLeft = 0L
    private val players = LinkedHashMap<String, Player>()
    private val results = HashMap<Int, Result>()

    val playerCount: Int get() = players.size

    fun hasPlayer(id: String) = id in players

    /** Changes the time per question: in the lobby only, to one of [DURATIONS]. */
    fun setDuration(ms: Long): Boolean {
        if (phase != GamePhase.LOBBY || ms !in DURATIONS) return false
        durationMs = ms
        return true
    }

    /**
     * The next quiz, in the same room: everyone stays in, back in the lobby with scores at 0, with the same host and
     * time per question. Players don't need to join again.
     */
    fun load(title: String, questions: List<GameQuestion>) {
        this.title = title
        this.questions = questions
        phase = GamePhase.LOBBY
        held = false
        q = -1
        results.clear()
        for (p in players.values) {
            p.score = 0
            p.streak = 0
            p.answers.clear()
            p.points.clear()
        }
    }

    /** Makes another player the host. */
    fun transferHost(to: String): Boolean {
        if (to !in players) return false
        hostId = to
        return true
    }

    /**
     * A control from a player's phone. Any player can leave (the app's in-app player does when its Leave is tapped);
     * the rest count from the host only. Actions: start, reveal, next, end, hold and resume (the reveal or leaderboard),
     * transfer ([arg]: the new host's ID),
     * duration ([arg]: milliseconds). Returns whether anything changed.
     */
    fun control(id: String, action: String, arg: String?, now: Long): Boolean {
        if (action == "leave") {
            if (id !in players) return false
            remove(id)
            return true
        }
        if (id != hostId) return false
        val before = listOf(phase, q, hostId, durationMs, held)
        when (action) {
            "start" -> start(now)
            "reveal" -> reveal(now)
            "next" -> next(now)
            "end" -> finish(now)
            "hold" -> hold(true, now)
            "resume" -> hold(false, now)
            "transfer" -> transferHost(arg.orEmpty())
            "duration" -> setDuration(arg?.toDoubleOrNull()?.toLong() ?: -1)
            else -> return false
        }
        return before != listOf(phase, q, hostId, durationMs, held)
    }

    /** Adds a player, or renames one who rejoins. Returns the name used, or `null` when the game is full. */
    fun join(id: String, rawName: String): String? {
        val existing = players[id]
        var name = cleanName(rawName).ifEmpty { existing?.name ?: "Player ${players.size + 1}" }
        fun taken(n: String) = players.values.any { it.id != id && it.name.equals(n, ignoreCase = true) }
        if (taken(name)) {
            val base = name.take(MAX_NAME - 3)
            var k = 2
            while (taken("$base $k")) k++
            name = "$base $k"
        }
        if (existing != null) {
            existing.name = name
            return name
        }
        if (players.size >= MAX_PLAYERS) return null
        players[id] = Player(id, name)
        if (hostId == null) hostId = id
        return name
    }

    /** Removes a player. A removed host is replaced by the next player in joining order. */
    fun remove(id: String) {
        players.remove(id)
        if (hostId == id) hostId = players.keys.firstOrNull()
    }

    fun start(now: Long) {
        if (phase != GamePhase.LOBBY || questions.isEmpty()) return
        open(0, now)
    }

    private fun open(index: Int, now: Long) {
        q = index
        phase = GamePhase.QUESTION
        held = false
        startedAt = now
    }

    fun remainingMs(now: Long): Long = if (phase == GamePhase.QUESTION) maxOf(0, durationMs - (now - startedAt)) else 0

    /** Records an answer to the open question; only the first one counts, and only while it is open. */
    fun answer(id: String, question: Int, choice: Int, now: Long): Boolean {
        val p = players[id] ?: return false
        if (phase != GamePhase.QUESTION || question != q || q in p.answers) return false
        if (choice !in questions[q].options.indices) return false
        val ms = now - startedAt
        if (ms > durationMs) return false
        p.answers[q] = Answer(choice, maxOf(0, ms))
        return true
    }

    fun answeredCount(): Int = players.values.count { q in it.answers }

    fun shouldReveal(now: Long): Boolean =
        phase == GamePhase.QUESTION && (remainingMs(now) <= 0 || (players.isNotEmpty() && answeredCount() == players.size))

    fun reveal(now: Long) {
        if (phase != GamePhase.QUESTION) return
        phaseAt = now
        val question = questions[q]
        val counts = MutableList(question.options.size) { 0 }
        var right = 0
        var answered = 0
        for (p in players.values) {
            val a = p.answers[q]
            if (a == null) {
                p.streak = 0
                p.points[q] = 0
                continue
            }
            answered++
            counts[a.choice]++
            if (a.choice == question.correct) {
                right++
                p.streak++
                val pts = pointsFor(a.ms, durationMs, p.streak)
                p.score += pts
                p.points[q] = pts
            } else {
                p.streak = 0
                p.points[q] = 0
            }
        }
        val top = counts.max()
        val leaders = counts.indices.filter { counts[it] == top && top > 0 }
        results[q] = Result(counts, leaders.singleOrNull(), right, answered)
        phase = GamePhase.REVEAL
    }

    /** Reveal → leaderboard (or the end after the last question); leaderboard → next question. */
    fun next(now: Long) {
        held = false
        when (phase) {
            GamePhase.REVEAL -> {
                phase = if (q + 1 >= questions.size) GamePhase.END else GamePhase.LEADERBOARD
                phaseAt = now
            }
            GamePhase.LEADERBOARD -> open(q + 1, now)
            else -> Unit
        }
    }

    fun finish(now: Long) {
        if (phase == GamePhase.QUESTION) reveal(now)
        phase = GamePhase.END
        held = false
    }

    /** Time until the reveal or the leaderboard moves on by itself (0 in other phases). */
    fun nextInMs(now: Long): Long =
        if (held) 0 else if (phase == GamePhase.REVEAL || phase == GamePhase.LEADERBOARD) maxOf(0, AUTO_ADVANCE_MS - (now - phaseAt)) else 0

    /** The reveal or the leaderboard has been shown for [AUTO_ADVANCE_MS]: time to move on. */
    fun shouldAdvance(now: Long): Boolean = (phase == GamePhase.REVEAL || phase == GamePhase.LEADERBOARD) && !held && nextInMs(now) <= 0

    /**
     * Holds the reveal or leaderboard so it doesn't move on by itself (time to talk the question through), or lets it
     * run again with the time it had left. Moving on (next or end) also ends the hold.
     */
    fun hold(on: Boolean, now: Long) {
        if (phase != GamePhase.REVEAL && phase != GamePhase.LEADERBOARD) return
        if (on && !held) {
            heldLeft = nextInMs(now)
            held = true
        } else if (!on && held) {
            held = false
            phaseAt = now - (AUTO_ADVANCE_MS - heldLeft)
        }
    }

    /** By score; ties share a rank and are ordered by name (case-insensitively, then exactly), as on the desktop. */
    fun leaderboard(): List<RankedPlayer> {
        val list = players.values.sortedWith(compareByDescending<Player> { it.score }.thenBy { it.name.lowercase() }.thenBy { it.name })
        var rank = 0
        return list.mapIndexed { i, p ->
            if (i == 0 || p.score != list[i - 1].score) rank = i + 1
            RankedPlayer(p.id, p.name, p.score, rank)
        }
    }

    /** What every player sees (and the host screen shows), as the JSON the player page reads. */
    fun publicState(now: Long): JsonObject {
        val question = questions.getOrNull(q)
        val showQuestion = phase == GamePhase.QUESTION || phase == GamePhase.REVEAL
        val result = results[q]
        return buildJsonObject {
            put("v", PROTOCOL)
            put("title", title)
            put("phase", phase.wire)
            put("q", q)
            put("total", questions.size)
            put("durationMs", durationMs)
            put("remainingMs", remainingMs(now))
            put("nextInMs", nextInMs(now))
            put("held", held)
            put("hostId", hostId?.let(::JsonPrimitive) ?: JsonNull)
            putJsonArray("players") {
                players.values.forEach { p ->
                    add(
                        buildJsonObject {
                            put("id", p.id)
                            put("name", p.name)
                            put("score", p.score)
                            put("answered", phase == GamePhase.QUESTION && q in p.answers)
                        },
                    )
                }
            }
            if (showQuestion && question != null) {
                putJsonObject("question") {
                    put("prompt", question.prompt)
                    put("options", JsonArray(question.options.map(::JsonPrimitive)))
                    put("topic", question.topic)
                }
            } else {
                put("question", JsonNull)
            }
            if (phase == GamePhase.REVEAL && question != null && result != null) {
                putJsonObject("reveal") {
                    put("correct", question.correct)
                    put("counts", JsonArray(result.counts.map(::JsonPrimitive)))
                    put("groupChoice", result.groupChoice?.let(::JsonPrimitive) ?: JsonNull)
                    put("groupRight", result.groupChoice == question.correct)
                    put("rightCount", result.rightCount)
                    put("answeredCount", result.answeredCount)
                    put("explanation", question.explanation)
                    put("sayIt", question.sayIt?.let(::JsonPrimitive) ?: JsonNull)
                    putJsonObject("answers") { players.values.forEach { p -> p.answers[q]?.let { put(p.id, it.choice) } } }
                    putJsonObject("points") { players.values.forEach { p -> put(p.id, p.points[q] ?: 0) } }
                    putJsonObject("streaks") { players.values.forEach { p -> put(p.id, p.streak) } }
                }
            } else {
                put("reveal", JsonNull)
            }
            put(
                "leaderboard",
                buildJsonArray {
                    leaderboard().forEach { p ->
                        add(
                            buildJsonObject {
                                put("id", p.id)
                                put("name", p.name)
                                put("score", p.score)
                                put("rank", p.rank)
                            },
                        )
                    }
                },
            )
            if (phase == GamePhase.END) {
                val done = results.keys.sorted()
                putJsonObject("summary") {
                    put("groupRightCount", done.count { results.getValue(it).groupChoice == questions[it].correct })
                    putJsonArray("questions") {
                        // Every question played, for reviewing at the end.
                        done.forEach { i ->
                            val r = results.getValue(i)
                            val question = questions[i]
                            add(
                                buildJsonObject {
                                    put("prompt", question.prompt)
                                    put("topic", question.topic)
                                    put("options", JsonArray(question.options.map(::JsonPrimitive)))
                                    put("correctIndex", question.correct)
                                    put("correct", question.options[question.correct])
                                    put("counts", JsonArray(r.counts.map(::JsonPrimitive)))
                                    put("groupChoice", r.groupChoice?.let(::JsonPrimitive) ?: JsonNull)
                                    put("groupRight", r.groupChoice == question.correct)
                                    put("rightCount", r.rightCount)
                                    put("answeredCount", r.answeredCount)
                                    put("explanation", question.explanation)
                                    put("sayIt", question.sayIt?.let(::JsonPrimitive) ?: JsonNull)
                                    putJsonObject("answers") { players.values.forEach { p -> p.answers[i]?.let { put(p.id, it.choice) } } }
                                },
                            )
                        }
                    }
                }
            } else {
                put("summary", JsonNull)
            }
        }
    }

    companion object {
        const val PROTOCOL = 2
        const val DEFAULT_DURATION_MS = 30_000L

        /** The reveal and the leaderboard move on by themselves after this long. */
        const val AUTO_ADVANCE_MS = 30_000L
        const val MAX_NAME = 24
        const val MAX_PLAYERS = 60
        val DURATIONS = listOf(10_000L, 20_000L, 30_000L, 60_000L)

        private val CONTROL = Regex("[\\u0000-\\u001f\\u007f]")

        /** JavaScript's \s, which Java's \s (ASCII only) is not. */
        private val SPACES = Regex("[\\s\\u00a0\\u1680\\u2000-\\u200a\\u2028\\u2029\\u202f\\u205f\\u3000\\ufeff]+")

        /** Trims, collapses spaces, removes control characters and limits a player's name. */
        fun cleanName(raw: String): String = raw.replace(CONTROL, "").replace(SPACES, " ").trim().take(MAX_NAME).trim()

        fun pointsFor(ms: Long, durationMs: Long, streak: Int): Int {
            val t = ms.coerceIn(0, durationMs).toDouble() / durationMs
            return Math.round(1000 * (1 - t / 2)).toInt() + (streak - 1).coerceIn(0, 5) * 100
        }
    }
}
