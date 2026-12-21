package io.github.fianna76.studypack.quiz

import kotlin.random.Random

/**
 * What a session asks. The setup screen offers [MIXED] (a number of questions chosen with a slider), [WEAK_SPOTS] and
 * [MARKED_FOR_REVISION]; the fixed lengths remain for sessions saved before the slider.
 */
enum class QuizLength(val questionCount: Int?) {
    /** A chosen number of questions, spread across topics (all of them when no number is given). */
    MIXED(null),

    WARM_UP(12),
    BENCH_DEMO(25),
    FULL_MOCK(45),

    /** The whole (filtered) pool, shuffled. */
    EVERYTHING(null),

    /** Up to 25 of the most-missed questions. */
    WEAK_SPOTS(SessionBuilder.WEAK_SPOT_LIMIT),

    /** Questions skipped with "Don't know" and not answered right since, most-skipped first. */
    MARKED_FOR_REVISION(SessionBuilder.REVISION_LIMIT),

    /** Questions never answered or skipped yet (on this device), all of them, spread across topics. */
    NOT_YET_ANSWERED(null),

    /**
     * Spaced review: questions whose predicted recall has fallen below the target ([Recall]), most overdue first, up
     * to [SessionBuilder.DUE_LIMIT], with topics mixed so the same topic doesn't come twice in a row.
     */
    DUE(SessionBuilder.DUE_LIMIT),
}

/** Answer values with a special meaning. */
object Answers {
    /** "Don't know": the question was skipped, not answered. */
    const val SKIPPED = -1
}

/**
 * One question as asked in a session: [optionOrder] lists the answers in display order, as
 * indices into [Question.answers] (0 is the correct answer, 1 to 3 the distractors).
 */
data class SessionQuestion(
    val question: Question,
    val optionOrder: List<Int>,
) {
    init {
        require(optionOrder.sorted() == question.answers.indices.toList()) { "optionOrder must be a permutation of the answers" }
    }

    /** Answer texts in display order (A–D). */
    val options: List<String> get() = optionOrder.map { question.answers[it] }

    /** Display position of the correct answer. */
    val correctIndex: Int get() = optionOrder.indexOf(0)
}

/**
 * Builds quiz sessions, exactly like the web quiz:
 *
 * 1. The pool is filtered by topic (and optionally to `demo-asked` questions). Each variant group
 *    becomes one slot, filled by one instance chosen at random.
 * 2. Questions are chosen: fixed lengths use a stratified round-robin across topics so even short
 *    exams cover every topic; "everything" shuffles the whole pool; weak spots rank by
 *    `wrong / seen` (ties by `wrong`) and take the top 25.
 * 3. Each question's four answers are shuffled (Fisher–Yates), remembering where the correct one landed.
 *
 * All randomness comes from the given [Random], so a session is reproducible from its seed.
 */
object SessionBuilder {

    const val WEAK_SPOT_LIMIT = 25
    const val REVISION_LIMIT = 45
    const val DUE_LIMIT = 30

    /**
     * Questions in [questions] that match the topic filter (`null` = all topics) and the demo-asked filter, leaving out
     * any question in an [excluded] category.
     */
    fun filterPool(
        questions: List<Question>,
        topicIds: Set<String>?,
        demoAskedOnly: Boolean,
        excluded: Set<QuizCategory> = emptySet(),
    ): List<Question> =
        questions.filter { q ->
            (topicIds == null || q.topicId in topicIds) && (!demoAskedOnly || q.isDemoAsked) && excluded.none { it.matches(q) }
        }

    /**
     * The questions testing the memorisation items [itemKeys] (`packId/itemId`, as [memoriseKey] makes them): the quiz
     * after a memorisation run.
     */
    fun memorisationPool(questions: List<Question>, itemKeys: Set<String>): List<Question> =
        questions.filter { q -> q.memoriseId != null && memoriseKey(q.packId, q.memoriseId) in itemKeys }

    /** Names a memorisation item across packs (item IDs are only unique within their pack). */
    fun memoriseKey(packId: String, itemId: String): String = "$packId/$itemId"

    /**
     * Number of questions a session of [length] would have from [pool] (variant groups count once). [count] is the
     * number chosen for [QuizLength.MIXED].
     */
    fun sessionSize(
        pool: List<Question>,
        length: QuizLength,
        history: Map<QuestionKey, QuestionHistory>,
        count: Int? = null,
        now: Long = System.currentTimeMillis(),
    ): Int {
        val slots = slots(pool)
        return when (length) {
            QuizLength.DUE -> minOf(DUE_LIMIT, slots.count { slot -> slot.any { Recall.isDue(history[it.key], now) } })
            QuizLength.EVERYTHING -> slots.size
            QuizLength.MIXED -> (count ?: slots.size).coerceIn(0, slots.size)
            QuizLength.WEAK_SPOTS -> minOf(WEAK_SPOT_LIMIT, slots.count { slot -> slot.sumOf { history[it.key]?.wrong ?: 0 } > 0 })
            QuizLength.MARKED_FOR_REVISION -> minOf(REVISION_LIMIT, slots.count { slot -> slot.any { history[it.key]?.isMarkedForRevision == true } })
            QuizLength.NOT_YET_ANSWERED -> slots.count { untouched(it, history) }
            else -> minOf(length.questionCount ?: slots.size, slots.size)
        }
    }

    /** Number of slots (questions with variant groups collapsed) in [pool]. */
    fun slotCount(pool: List<Question>): Int = slots(pool).size

    /** True if any question in [pool] has been missed and not yet made up for. */
    /** True if any question in [pool] is marked for revision (skipped and not answered right since). */
    fun hasMarkedForRevision(pool: List<Question>, history: Map<QuestionKey, QuestionHistory>): Boolean =
        pool.any { history[it.key]?.isMarkedForRevision == true }

    /** True if any question in [pool] has never been answered or skipped. */
    fun hasNotYetAnswered(pool: List<Question>, history: Map<QuestionKey, QuestionHistory>): Boolean =
        slots(pool).any { untouched(it, history) }

    /** No instance of the slot has been answered or skipped. */
    private fun untouched(slot: List<Question>, history: Map<QuestionKey, QuestionHistory>): Boolean =
        slot.all { q -> history[q.key].let { it == null || (it.seen == 0 && it.skipped == 0 && it.lastSeenAt == null) } }

    /** Number of slots in [pool] due for spaced review at [now]. */
    fun dueCount(pool: List<Question>, history: Map<QuestionKey, QuestionHistory>, now: Long): Int =
        slots(pool).count { slot -> slot.any { Recall.isDue(history[it.key], now) } }

    fun hasWeakSpots(pool: List<Question>, history: Map<QuestionKey, QuestionHistory>): Boolean =
        pool.any { (history[it.key]?.wrong ?: 0) > 0 }

    fun build(
        pool: List<Question>,
        length: QuizLength,
        history: Map<QuestionKey, QuestionHistory>,
        random: Random,
        /** The number of questions for [QuizLength.MIXED]; `null` for all of them. */
        count: Int? = null,
        /** The time due questions are worked out for ([QuizLength.DUE]). */
        now: Long = System.currentTimeMillis(),
        /** Reorder the session so the same topic doesn't come twice in a row (mixed review). */
        mixTopics: Boolean = false,
    ): List<SessionQuestion> {
        val slots = slots(pool)
        val picked = when (length) {
            QuizLength.DUE -> due(slots, history, now, random)
            QuizLength.EVERYTHING -> slots.map { it.random(random) }.shuffled(random)
            QuizLength.MIXED -> stratified(slots.map { it.random(random) }, (count ?: slots.size).coerceIn(0, slots.size), random)
            QuizLength.WEAK_SPOTS -> weakSpots(slots, history, random)
            QuizLength.MARKED_FOR_REVISION -> markedForRevision(slots, history, random)
            QuizLength.NOT_YET_ANSWERED -> slots.filter { untouched(it, history) }.map { it.random(random) }.let { stratified(it, it.size, random) }
            else -> stratified(slots.map { it.random(random) }, length.questionCount ?: slots.size, random)
        }
        val chosen = if (mixTopics || length == QuizLength.DUE) interleave(picked) else picked
        return chosen.map { shuffleOptions(it, random) }
    }

    /**
     * Orders [questions] so that, as far as the topics allow, no two neighbours share a topic: interleaved practice,
     * which helps tell similar ideas apart. Keeps the given order within each topic, and starts each round with the
     * topic that has most left.
     */
    fun interleave(questions: List<Question>): List<Question> {
        if (questions.size < 3) return questions
        val queues = LinkedHashMap<String, ArrayDeque<Question>>()
        questions.forEach { queues.getOrPut(it.topicId) { ArrayDeque() }.addLast(it) }
        if (queues.size < 2) return questions
        val out = ArrayList<Question>(questions.size)
        var last: String? = null
        while (out.size < questions.size) {
            val next = queues.entries
                .filter { it.value.isNotEmpty() && it.key != last }
                .maxByOrNull { it.value.size }
                ?: queues.entries.first { it.value.isNotEmpty() }
            out += next.value.removeFirst()
            last = next.key
        }
        return out
    }

    /**
     * The order a question gate (an alarm or the Reels lock) asks [pool] in: questions due for review first (most
     * overdue first), then ones never answered, then the rest; within each group, questions that test understanding
     * come before plain recall, and ties are shuffled with [random]. With [missesFirst], questions last answered wrong
     * come before everything else. Variant groups count once. Answers count as reviews, so the gates double as spaced
     * practice through the day.
     */
    fun gateOrder(
        pool: List<Question>,
        history: Map<QuestionKey, QuestionHistory>,
        now: Long,
        random: Random,
        missesFirst: Boolean = false,
    ): List<SessionQuestion> {
        data class Ranked(val question: Question, val group: Int, val recall: Double, val tie: Double)
        val ranked = slots(pool).map { slot ->
            val question = slot.random(random)
            val h = history[question.key]
            val group = when {
                missesFirst && h?.lastCorrect == false && (h.seen > 0) -> 0
                Recall.isDue(h, now) -> 1
                h == null || h.lastSeenAt == null -> 2
                else -> 3
            }
            val understanding = if (question.testsUnderstanding) 0 else 1
            Ranked(question, group * 2 + understanding, Recall.recallNow(h, now) ?: 1.0, random.nextDouble())
        }
        val ordered = ranked.sortedWith(compareBy<Ranked> { it.group }.thenBy { if (it.group / 2 == 1) it.recall else it.tie })
        return ordered.map { shuffleOptions(it.question, random) }
    }

    /** A session over exactly [questions] (for "retry missed"): new order, new answer order, no variant swapping. */
    fun buildRetry(questions: List<Question>, random: Random): List<SessionQuestion> =
        questions.distinctBy { it.key }.shuffled(random).map { shuffleOptions(it, random) }

    fun shuffleOptions(question: Question, random: Random): SessionQuestion =
        SessionQuestion(question, question.answers.indices.toList().shuffled(random))

    /**
     * Groups the pool into slots, in pool order: a question without a variant group is a slot
     * of its own, and all instances of a group (within a pack) share one slot.
     */
    internal fun slots(pool: List<Question>): List<List<Question>> {
        val slots = LinkedHashMap<Any, MutableList<Question>>()
        for (question in pool) {
            val key: Any = question.variantGroup?.let { question.packId to it } ?: question.key
            slots.getOrPut(key) { ArrayList(1) } += question
        }
        return slots.values.toList()
    }

    /**
     * Stratified round-robin: group by topic, shuffle each group and the topic order, then take
     * one question per topic in turn until [count], and shuffle the result.
     */
    private fun stratified(questions: List<Question>, count: Int, random: Random): List<Question> {
        val byTopic = questions.groupBy { it.topicId }.values.map { it.shuffled(random).toMutableList() }.shuffled(random)
        val picked = ArrayList<Question>(minOf(count, questions.size))
        while (picked.size < count && byTopic.any { it.isNotEmpty() }) {
            for (group in byTopic) {
                if (picked.size >= count) break
                if (group.isNotEmpty()) picked += group.removeAt(0)
            }
        }
        return picked.shuffled(random)
    }

    /** Due slots, most overdue (lowest predicted recall) first, up to [DUE_LIMIT]. */
    private fun due(slots: List<List<Question>>, history: Map<QuestionKey, QuestionHistory>, now: Long, random: Random): List<Question> {
        data class Due(val question: Question, val recall: Double)
        return slots.mapNotNull { slot ->
            val due = slot.filter { Recall.isDue(history[it.key], now) }
            if (due.isEmpty()) return@mapNotNull null
            val question = due.random(random)
            Due(question, Recall.recallNow(history[question.key], now) ?: 0.0)
        }
            .sortedBy { it.recall }
            .take(DUE_LIMIT)
            .map { it.question }
    }

    /**
     * Marked slots, most-skipped first (ties: skipped longest ago first), up to [REVISION_LIMIT].
     * For a variant group, the instance that was skipped is asked again.
     */
    private fun markedForRevision(slots: List<List<Question>>, history: Map<QuestionKey, QuestionHistory>, random: Random): List<Question> {
        data class Marked(val question: Question, val skipped: Int, val lastSeen: Long)
        return slots.mapNotNull { slot ->
            val marked = slot.filter { history[it.key]?.isMarkedForRevision == true }
            if (marked.isEmpty()) return@mapNotNull null
            val question = marked.random(random)
            Marked(question, marked.sumOf { history[it.key]!!.skipped }, history[question.key]?.lastSeenAt ?: 0L)
        }
            .sortedWith(compareByDescending<Marked> { it.skipped }.thenBy { it.lastSeen })
            .take(REVISION_LIMIT)
            .map { it.question }
            .shuffled(random)
    }

    /** Missed slots ranked worst first, by `wrong / seen` then `wrong`, rolled up across variant instances. */
    private fun weakSpots(slots: List<List<Question>>, history: Map<QuestionKey, QuestionHistory>, random: Random): List<Question> {
        data class Ranked(val slot: List<Question>, val wrong: Int, val ratio: Double)
        return slots.mapNotNull { slot ->
            val wrong = slot.sumOf { history[it.key]?.wrong ?: 0 }
            val seen = slot.sumOf { history[it.key]?.seen ?: 0 }
            if (wrong <= 0) null else Ranked(slot, wrong, wrong.toDouble() / seen.coerceAtLeast(wrong))
        }
            .sortedWith(compareByDescending<Ranked> { it.ratio }.thenByDescending { it.wrong })
            .take(WEAK_SPOT_LIMIT)
            .map { it.slot.random(random) }
            .shuffled(random)
    }
}
