package io.github.fianna76.studypack.quiz

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** How sure the user was before the answer was shown ("Sure", "Unsure", "Just guessing"). */
enum class Confidence {
    SURE,
    UNSURE,
    GUESS,
    ;

    companion object {
        fun of(name: String?): Confidence? = entries.firstOrNull { it.name == name }
    }
}

/**
 * How well a question is known, from its review history: [NOT_STARTED] until it is first answered, then by how long
 * the memory is expected to last (its stability). A wrong answer drops it back.
 */
enum class Mastery {
    NOT_STARTED,
    ATTEMPTED,
    FAMILIAR,
    PROFICIENT,
    MASTERED,
    ;

    /** Proficient or better: counts towards a topic's mastery percentage. */
    val isStrong: Boolean get() = this >= PROFICIENT
}

/**
 * The spaced-review scheduler: a small port of FSRS 4.5 (the open-source scheduler Anki uses), with its published
 * default weights. Each question keeps a memory *stability* (days until recall falls to 90 %) and a *difficulty*
 * (1 to 10). Recall is predicted from the time since the last review; a question is due once its predicted recall
 * drops below the target. There is no exam date: questions come back when they are about to be forgotten.
 *
 * Grades come from the answer: wrong or "Don't know" is Again, a right guess is Hard, a right answer is Good, and a
 * right answer the user was sure of, on a question already known, is Easy.
 */
object Recall {

    const val AGAIN = 1
    const val HARD = 2
    const val GOOD = 3
    const val EASY = 4

    /** Default target: a question is due when its predicted recall falls below 90 %. */
    const val DEFAULT_TARGET = 0.9

    const val DAY_MS = 86_400_000L

    private const val DECAY = -0.5
    private val FACTOR = 0.9.pow(1 / DECAY) - 1 // 19/81: recall is exactly 90 % after `stability` days.

    private val W = doubleArrayOf(
        0.4872, 1.4003, 3.7145, 13.8206, 5.1618, 1.2298, 0.8975, 0.031, 1.6474,
        0.1367, 1.0461, 2.1072, 0.0793, 0.3246, 1.587, 0.2272, 2.8755,
    )

    private const val MIN_STABILITY = 0.01
    private const val MAX_STABILITY = 36_500.0

    /** The grade an answer earns. */
    fun grade(correct: Boolean, confidence: Confidence?, known: Boolean): Int = when {
        !correct -> AGAIN
        confidence == Confidence.GUESS -> HARD
        confidence == Confidence.SURE && known -> EASY
        else -> GOOD
    }

    /** Predicted chance of recall [elapsedDays] after a review that left [stability]. */
    fun retrievability(stability: Double, elapsedDays: Double): Double {
        if (stability <= 0) return 0.0
        return (1 + FACTOR * max(0.0, elapsedDays) / stability).pow(DECAY)
    }

    /** Days after a review until recall falls to [target]. */
    fun intervalDays(stability: Double, target: Double = DEFAULT_TARGET): Double =
        stability / FACTOR * (target.pow(1 / DECAY) - 1)

    /** The memory state after a review graded [grade], [elapsedDays] after the previous one (none: first review). */
    fun review(stability: Double, difficulty: Double, grade: Int, elapsedDays: Double): Pair<Double, Double> {
        val g = grade.coerceIn(AGAIN, EASY)
        if (stability <= 0) {
            return W[g - 1].coerceIn(MIN_STABILITY, MAX_STABILITY) to initialDifficulty(g)
        }
        val r = retrievability(stability, elapsedDays)
        val newDifficulty = nextDifficulty(difficulty, g)
        val newStability = when {
            g == AGAIN -> min(
                stability,
                W[11] * difficulty.pow(-W[12]) * ((stability + 1).pow(W[13]) - 1) * exp(W[14] * (1 - r)),
            )
            // A second right answer on the same day (relearning in one sitting) doesn't stretch the memory.
            elapsedDays < 1.0 -> stability
            else -> {
                val hard = if (g == HARD) W[15] else 1.0
                val easy = if (g == EASY) W[16] else 1.0
                stability * (exp(W[8]) * (11 - difficulty) * stability.pow(-W[9]) * (exp(W[10] * (1 - r)) - 1) * hard * easy + 1)
            }
        }
        return newStability.coerceIn(MIN_STABILITY, MAX_STABILITY) to newDifficulty
    }

    private fun initialDifficulty(g: Int): Double = (W[4] - (g - 3) * W[5]).coerceIn(1.0, 10.0)

    private fun nextDifficulty(d: Double, g: Int): Double {
        val changed = d - W[6] * (g - 3)
        return (W[7] * initialDifficulty(GOOD) + (1 - W[7]) * changed).coerceIn(1.0, 10.0)
    }

    /** Predicted recall of a question now, or `null` if it has never been answered. */
    fun recallNow(history: QuestionHistory?, now: Long): Double? {
        val last = history?.lastSeenAt ?: return null
        if (history.stability <= 0) return null
        return retrievability(history.stability, (now - last).toDouble() / DAY_MS)
    }

    /** When the question falls due (epoch ms), or `null` if it has never been answered. */
    fun dueAt(history: QuestionHistory?, target: Double = DEFAULT_TARGET): Long? {
        val last = history?.lastSeenAt ?: return null
        if (history.stability <= 0) return null
        return last + (intervalDays(history.stability, target) * DAY_MS).toLong()
    }

    fun isDue(history: QuestionHistory?, now: Long, target: Double = DEFAULT_TARGET): Boolean {
        val due = dueAt(history, target) ?: return false
        return due <= now
    }

    fun mastery(history: QuestionHistory?): Mastery = when {
        history == null || (history.seen == 0 && history.lastSeenAt == null) -> Mastery.NOT_STARTED
        history.lastCorrect != true || history.stability < 1.0 -> Mastery.ATTEMPTED
        history.stability < 7.0 -> Mastery.FAMILIAR
        history.stability < 21.0 -> Mastery.PROFICIENT
        else -> Mastery.MASTERED
    }
}

/** Counts of questions at each [Mastery] level, for a topic or a whole module. */
data class MasteryCounts(val counts: Map<Mastery, Int>) {
    val total: Int get() = counts.values.sum()

    fun count(level: Mastery): Int = counts[level] ?: 0

    /** Share of questions at Proficient or better, 0 to 100. */
    val percent: Int get() = if (total == 0) 0 else (counts.filterKeys { it.isStrong }.values.sum() * 100 / total)

    /** The level most of the questions have reached (the median question's level). */
    val level: Mastery get() {
        if (total == 0) return Mastery.NOT_STARTED
        var seen = 0
        for (level in Mastery.entries.reversed()) {
            seen += count(level)
            if (seen * 2 >= total) return level
        }
        return Mastery.NOT_STARTED
    }

    companion object {
        fun of(questions: List<Question>, history: Map<QuestionKey, QuestionHistory>): MasteryCounts {
            // Variant groups count once, at the best-known instance.
            val slots = SessionBuilder.slots(questions)
            return MasteryCounts(slots.map { slot -> slot.maxOf { Recall.mastery(history[it.key]) } }.groupingBy { it }.eachCount())
        }
    }
}

/** How often answers given at each confidence level were right: are "sure" answers really sure? */
data class Calibration(val right: Map<Confidence, Int>, val total: Map<Confidence, Int>) {
    fun percent(level: Confidence): Int? = total[level]?.takeIf { it > 0 }?.let { (right[level] ?: 0) * 100 / it }

    val isEmpty: Boolean get() = total.values.sum() == 0

    companion object {
        fun of(answers: List<Pair<Confidence, Boolean>>): Calibration = Calibration(
            right = answers.filter { it.second }.groupingBy { it.first }.eachCount(),
            total = answers.groupingBy { it.first }.eachCount(),
        )
    }
}
