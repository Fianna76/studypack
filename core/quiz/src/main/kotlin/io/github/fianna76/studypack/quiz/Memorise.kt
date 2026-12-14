package io.github.fianna76.studypack.quiz

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.random.Random

/** What a memorisation item is; decides how it is played and which quiz questions it makes. */
@Serializable
enum class MemoriseKind(val wire: String) {
    @SerialName("acronym") ACRONYM("acronym"),

    /** A term and its definition. */
    @SerialName("term") TERM("term"),

    /** A whole formula: [MemoriseItem.cue] names it, [MemoriseItem.reveal] is the formula. */
    @SerialName("formula") FORMULA("formula"),

    /** One part of a formula: the cue shows the formula with a blank, the reveal is what fills it. */
    @SerialName("formula-part") FORMULA_PART("formula-part"),

    /** A whole diagram: the cue names it, [MemoriseItem.revealDiagram] draws it. */
    @SerialName("diagram") DIAGRAM("diagram"),

    /** One element of a diagram: [MemoriseItem.cueDiagram] masks or highlights it, the reveal names it. */
    @SerialName("diagram-part") DIAGRAM_PART("diagram-part"),

    /** An ordered list: [MemoriseItem.steps] in order matters. */
    @SerialName("sequence") SEQUENCE("sequence"),
    ;

    companion object {
        fun of(wire: String?): MemoriseKind? = entries.firstOrNull { it.wire == wire?.trim()?.lowercase() }
    }
}

/**
 * One thing to memorise, from the pack's `memorise` list. It is played as rapid cue-then-reveal cards
 * (the memorisation helper) and turned into quiz questions tagged [Question.MEMORISATION_TAG].
 */
@Serializable
data class MemoriseItem(
    val id: String,
    val kind: MemoriseKind,
    val topicId: String,
    /** Shown first: the acronym, the term, the formula's name, the formula with a blank, the sequence's name. */
    val cue: String,
    /** Shown second: the expansion, definition, formula, missing part or element name. Optional for sequences. */
    val reveal: String? = null,
    /** A sequence's steps, in order. */
    val steps: List<String> = emptyList(),
    val cueDiagram: DiagramView? = null,
    val revealDiagram: DiagramView? = null,
    /** Three wrong answers for the main quiz question; generated from other items when absent. */
    val distractors: List<String> = emptyList(),
    /** A memory hook (mnemonic, why it is so), shown with the reveal. */
    val note: String? = null,
    /** A longer explanation, shown while a Memorise run is paused. */
    val explain: String? = null,
    /** Replaces the main quiz question's generated wording. */
    val prompt: String? = null,
) {
    /** The diagrams this item draws. */
    val diagramIds: Set<String> get() = listOfNotNull(cueDiagram, revealDiagram).mapTo(LinkedHashSet()) { it.diagram }
}

/** Reads, stores and turns into questions a pack's `memorise` list. */
object Memorise {

    const val MIN_STEPS = 3
    const val MAX_STEPS = 12
    const val MAX_CUE = 300
    const val MAX_REVEAL = 300
    const val MAX_EXPLAIN = 1200

    private val ITEM_ID = Regex("^[a-z0-9][a-z0-9_-]*$")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    fun encode(item: MemoriseItem): String = json.encodeToString(MemoriseItem.serializer(), item)

    fun decode(text: String): MemoriseItem? = runCatching { json.decodeFromString(MemoriseItem.serializer(), text) }.getOrNull()

    /**
     * Reads the `memorise` list leniently: a problem is reported in [problems] and drops that item (or the bad part of it),
     * never the pack. [topics] are the pack's topic IDs in order; [diagrams] its diagrams by ID.
     */
    fun read(element: JsonElement?, topics: List<String>, diagrams: Map<String, Diagram>, problems: MutableList<String>): List<MemoriseItem> {
        val list = when (element) {
            null, is JsonNull -> return emptyList()
            is JsonArray -> element
            else -> {
                problems += "\"memorise\" must be a list; the memorisation items are left out."
                return emptyList()
            }
        }
        val seen = HashSet<String>()
        return list.mapIndexedNotNull { index, raw ->
            val obj = raw as? JsonObject ?: run {
                problems += "memorise item #${index + 1} is not an object; it is left out."
                return@mapIndexedNotNull null
            }
            fun text(key: String) = (obj[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()?.ifEmpty { null }
            fun texts(key: String): List<String> = (obj[key] as? JsonArray).orEmpty()
                .mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.ifEmpty { null } }

            val id = text("id")
            val name = id?.let { "memorise item \"$it\"" } ?: "memorise item #${index + 1}"
            fun drop(reason: String): MemoriseItem? {
                problems += "$name $reason; it is left out."
                return null
            }
            if (id == null) return@mapIndexedNotNull drop("has no id")
            if (!ITEM_ID.matches(id)) return@mapIndexedNotNull drop("has an id that is not lowercase letters, digits, hyphens or underscores")
            if (!seen.add(id)) return@mapIndexedNotNull drop("appears more than once")
            val kind = MemoriseKind.of(text("kind"))
                ?: return@mapIndexedNotNull drop("has kind \"${text("kind")}\"; use one of ${MemoriseKind.entries.joinToString { it.wire }}")
            val cue = text("cue") ?: return@mapIndexedNotNull drop("has no cue")
            val reveal = text("reveal")
            val steps = texts("steps")
            val topic = text("topic")
            val topicId = when {
                topic != null && topic in topics -> topic
                topics.isEmpty() -> return@mapIndexedNotNull drop("has no topic to belong to")
                else -> {
                    if (topic != null) problems += "$name: topic \"$topic\" is not in \"topics\"; using \"${topics.first()}\"."
                    topics.first()
                }
            }

            fun view(key: String): DiagramView? {
                val element = obj[key] ?: return null
                if (element is JsonNull) return null
                val viewProblems = ArrayList<String>()
                val read = Diagrams.readView(element, null, viewProblems)
                val diagram = read?.let { diagrams[it.diagram] }
                if (read != null && diagram == null) viewProblems += "diagram \"${read.diagram}\" is not in \"diagrams\"."
                val checked = diagram?.let { Diagrams.check(it, read, viewProblems) }
                viewProblems.forEach { problems += "$name, $key: $it" }
                return checked
            }
            val cueDiagram = view("cueDiagram")
            val revealDiagram = view("revealDiagram")

            when (kind) {
                MemoriseKind.SEQUENCE -> {
                    if (steps.size < MIN_STEPS) return@mapIndexedNotNull drop("needs at least $MIN_STEPS steps")
                    if (steps.size > MAX_STEPS) return@mapIndexedNotNull drop("has ${steps.size} steps; split it into sequences of at most $MAX_STEPS")
                    if (steps.map { it.lowercase() }.toSet().size != steps.size) return@mapIndexedNotNull drop("repeats a step")
                }
                MemoriseKind.DIAGRAM -> if (revealDiagram == null) return@mapIndexedNotNull drop("needs a revealDiagram that can be drawn")
                MemoriseKind.DIAGRAM_PART -> {
                    if (cueDiagram == null) return@mapIndexedNotNull drop("needs a cueDiagram that can be drawn")
                    if (reveal == null) return@mapIndexedNotNull drop("has no reveal")
                }
                else -> if (reveal == null) return@mapIndexedNotNull drop("has no reveal")
            }
            if (cue.length > MAX_CUE) problems += "$name: the cue is ${cue.length} characters; keep it to $MAX_CUE."
            if (reveal != null && reveal.length > MAX_REVEAL) problems += "$name: the reveal is ${reveal.length} characters; keep it to $MAX_REVEAL."

            var distractors = texts("distractors")
            if (distractors.isNotEmpty()) {
                val answer = if (kind == MemoriseKind.DIAGRAM) cue else reveal
                val distinct = distractors.map { it.lowercase() }.toSet()
                if (distractors.size != 3 || distinct.size != 3 || answer?.lowercase() in distinct) {
                    problems += "$name: \"distractors\" must be 3 different wrong answers; generated ones are used instead."
                    distractors = emptyList()
                }
            }
            val explain = text("explain")
            if (explain != null && explain.length > MAX_EXPLAIN) problems += "$name: the explanation is ${explain.length} characters; keep it to $MAX_EXPLAIN."
            (listOfNotNull(cue, reveal, text("note"), explain, text("prompt")) + steps + distractors).forEach { t ->
                MathMarkup.problems(t).forEach { problems += "$name: $it." }
            }
            MemoriseItem(
                id = id,
                kind = kind,
                topicId = topicId,
                cue = cue,
                reveal = reveal,
                steps = if (kind == MemoriseKind.SEQUENCE) steps else emptyList(),
                cueDiagram = cueDiagram,
                revealDiagram = revealDiagram,
                distractors = distractors,
                note = text("note"),
                explain = explain,
                prompt = text("prompt"),
            )
        }
    }

    /** The ID prefix of every generated question: `mem-<item id>-<variant>`. */
    const val QUESTION_PREFIX = "mem-"

    /**
     * Quiz questions testing [items], tagged [Question.MEMORISATION_TAG] and the item's kind, with [Question.memoriseId] set.
     * Distractors are the item's own, else (for an acronym) its expansion with words swapped for others with the same
     * initials, else answers of other items of the same kind (same topic first), so they stay plausible. Acronyms are
     * only asked acronym → expansion. Two directions of one item (and the instances of a sequence's "next" and "which step" questions)
     * share a variant group, so a session asks one of them. IDs already in [takenIds] are never reused.
     */
    fun questions(packId: String, items: List<MemoriseItem>, takenIds: Set<String> = emptySet()): List<Question> {
        val out = ArrayList<Question>()
        val ids = HashSet(takenIds)
        for (item in items) {
            val random = Random(("$packId/${item.id}").hashCode())
            fun add(
                variant: String,
                prompt: String,
                correct: String,
                distractors: List<String>?,
                explanation: String,
                group: String? = null,
                diagrams: QuestionDiagrams? = null,
            ) {
                if (distractors == null || distractors.size != 3) return
                val id = "$QUESTION_PREFIX${item.id}-$variant"
                if (!ids.add(id)) return
                out += Question(
                    packId = packId,
                    id = id,
                    topicId = item.topicId,
                    difficulty = 1,
                    prompt = prompt,
                    correct = correct,
                    distractors = distractors,
                    explanation = explanation,
                    variantGroup = group,
                    tags = listOf(Question.MEMORISATION_TAG, item.kind.wire),
                    diagrams = diagrams,
                    memoriseId = item.id,
                )
            }
            val hook = item.note?.let { " $it" }.orEmpty()
            when (item.kind) {
                MemoriseKind.SEQUENCE -> sequenceQuestions(item, items, random, ::add)
                MemoriseKind.DIAGRAM -> {
                    val prompt = item.prompt ?: "What does this diagram show?"
                    val wrong = item.distractors.ifEmpty { null } ?: pickOthers(item, items, random) { it.cue }
                    add("fwd", prompt, item.cue, wrong, "This is ${item.cue}.$hook", diagrams = QuestionDiagrams(prompt = item.revealDiagram))
                }
                else -> {
                    val reveal = item.reveal ?: continue
                    val prompt = item.prompt ?: when (item.kind) {
                        MemoriseKind.ACRONYM -> "What does ${item.cue} stand for?"
                        MemoriseKind.TERM -> "What is meant by \"${item.cue}\"?"
                        MemoriseKind.FORMULA -> "Which is the formula for ${item.cue}?"
                        // The cue is usually a question already ("Name the masked block.").
                        else -> if (item.cue.trimEnd().endsWith("?") || item.cueDiagram != null) item.cue else "What fills the gap? ${item.cue}"
                    }
                    // An acronym's wrong answers keep its letters (other expansions would give it away).
                    val wrong = item.distractors.ifEmpty { null }
                        ?: (if (item.kind == MemoriseKind.ACRONYM) lookalikes(reveal, items, random) else null)
                        ?: pickOthers(item, items, random) { it.reveal }
                    val explanation = when (item.kind) {
                        MemoriseKind.ACRONYM -> "${item.cue} stands for $reveal.$hook"
                        MemoriseKind.TERM -> "${item.cue}: $reveal$hook"
                        MemoriseKind.FORMULA -> "${item.cue}: $reveal$hook"
                        else -> "The answer is $reveal.$hook"
                    }
                    // No "which acronym stands for …?": the letters of the expansion give the answer away.
                    val reversible = item.kind in setOf(MemoriseKind.TERM, MemoriseKind.FORMULA)
                    val reverse = if (reversible) pickOthers(item, items, random) { it.cue } else null
                    val group = if (reverse != null) "$QUESTION_PREFIX${item.id}" else null
                    add(
                        "fwd", prompt, reveal, wrong, explanation, group,
                        diagrams = item.cueDiagram?.let { QuestionDiagrams(prompt = it) },
                    )
                    if (reverse != null) {
                        val back = when (item.kind) {
                            MemoriseKind.ACRONYM -> "Which acronym stands for \"$reveal\"?"
                            MemoriseKind.TERM -> "Which term has this meaning: \"$reveal\"?"
                            else -> "Which formula is this: $reveal"
                        }
                        add("rev", back, item.cue, reverse, explanation, group)
                    }
                }
            }
        }
        return out
    }

    private val SMALL_WORDS = setOf("a", "an", "and", "as", "at", "by", "for", "from", "in", "of", "on", "or", "the", "to", "via", "with")

    /** Stand-in words by first letter, for expansions whose pack has too few of its own. */
    private val STOCK_WORDS: Map<Char, List<String>> = listOf(
        "Access Adaptive Advanced Analog Application Array Automatic Average",
        "Balanced Band Base Binary Bit Block Buffer Bus",
        "Cell Central Channel Circuit Code Common Computer Control Current Cycle",
        "Data Delay Device Digital Direct Distributed Domain Dynamic",
        "Electronic Embedded Encoded Energy Error Event Extended External",
        "Fast Feedback Field File Filter Fixed Frame Frequency Function",
        "Gain Gate General Generic Global Graph Grid Group",
        "Hardware Header High Host Hybrid Hyper",
        "Image Index Input Integrated Interface Internal Interrupt Inverse",
        "Java Job Joint Junction",
        "Kernel Key Kinetic",
        "Layer Level Line Linear Link Load Local Logic Low",
        "Machine Main Management Matrix Memory Message Mode Module Multiple",
        "Name Native Network Node Noise Nominal Normal Number",
        "Object Offset Online Open Operating Optical Order Output",
        "Packet Parallel Peak Phase Point Power Primary Process Program Protocol",
        "Quadrature Quality Quantum Query Queue Quick",
        "Radio Random Range Rate Real Register Remote Request Resource Response",
        "Sample Secure Serial Service Signal Single Source Standard State Static System",
        "Table Target Terminal Test Thread Time Total Transfer Transmission Transport",
        "Unified Uniform Unit Universal User Utility",
        "Value Variable Vector Version Virtual Voltage",
        "Wave Web Wide Window Wireless Word",
        "Xenon",
        "Yield",
        "Zero Zone",
    ).flatMap { it.split(' ') }.groupBy { it[0].lowercaseChar() }

    private val WORD = Regex("^[A-Za-z][A-Za-z-]{2,}$")

    /**
     * Three wrong expansions with the same initials as [reveal]: one or two of its words swapped for others starting with
     * the same letter, taken from the pack's other answers first, then from a stock list. `null` if there aren't three.
     */
    internal fun lookalikes(reveal: String, items: List<MemoriseItem>, random: Random): List<String>? {
        val words = reveal.split(' ')
        val slots = words.indices.filter { WORD.matches(words[it]) && words[it].lowercase() !in SMALL_WORDS }
        if (slots.isEmpty()) return null
        val packWords = items.filter { it.kind == MemoriseKind.ACRONYM || it.kind == MemoriseKind.TERM }
            .flatMap { it.reveal.orEmpty().split(' ') }
            .filter { WORD.matches(it) && it.lowercase() !in SMALL_WORDS }
            .groupBy { it[0].lowercaseChar() }
        fun swap(word: String): String? {
            val letter = word[0].lowercaseChar()
            val own = packWords[letter].orEmpty().distinctBy { it.lowercase() }.shuffled(random)
            val stock = STOCK_WORDS[letter].orEmpty().shuffled(random)
            val pick = (own + stock).firstOrNull { !it.equals(word, ignoreCase = true) } ?: return null
            return when {
                word.all { !it.isLetter() || it.isUpperCase() } && word.length > 1 -> pick.uppercase()
                word[0].isUpperCase() -> pick.replaceFirstChar { it.uppercaseChar() }
                else -> pick.lowercase()
            }
        }
        val out = LinkedHashMap<String, String>()
        repeat(60) { attempt ->
            if (out.size == 3) return@repeat
            val changes = if (attempt < 20 || slots.size == 1) 1 else 2
            val chosen = slots.shuffled(random).take(changes)
            val next = words.toMutableList()
            for (i in chosen) next[i] = swap(words[i]) ?: return@repeat
            val text = next.joinToString(" ")
            val key = text.lowercase()
            if (key != reveal.lowercase() && key !in out) out[key] = text
        }
        return out.values.toList().takeIf { it.size == 3 }
    }

    /** Kinds whose answers look alike, so one can stand in as a wrong answer for the other. */
    private val ALIKE = listOf(
        setOf(MemoriseKind.ACRONYM, MemoriseKind.TERM),
        setOf(MemoriseKind.FORMULA, MemoriseKind.FORMULA_PART),
    )

    /**
     * Three different answers from other items of the same kind (same topic first), then of a kind that looks alike, or
     * `null` if there aren't three.
     */
    private fun pickOthers(item: MemoriseItem, items: List<MemoriseItem>, random: Random, answer: (MemoriseItem) -> String?): List<String>? {
        val own = answer(item)?.lowercase() ?: return null
        val alike = ALIKE.firstOrNull { item.kind in it } ?: setOf(item.kind)
        val others = items.filter { it.id != item.id && it.kind == item.kind }
        val near = items.filter { it.id != item.id && it.kind != item.kind && it.kind in alike }
        val ranked = others.filter { it.topicId == item.topicId }.shuffled(random) + others.filter { it.topicId != item.topicId }.shuffled(random) +
            near.shuffled(random)
        val picked = LinkedHashMap<String, String>()
        for (other in ranked) {
            val text = answer(other) ?: continue
            val key = text.lowercase()
            if (key != own && key !in picked) picked[key] = text
            if (picked.size == 3) break
        }
        return picked.values.toList().takeIf { it.size == 3 }
    }

    private fun sequenceQuestions(
        item: MemoriseItem,
        items: List<MemoriseItem>,
        random: Random,
        add: (String, String, String, List<String>?, String, String?, QuestionDiagrams?) -> Unit,
    ) {
        val steps = item.steps
        val n = steps.size
        val order = steps.joinToString(" → ")
        val explanation = "${item.cue}, in order: $order.${item.note?.let { " $it" }.orEmpty()}"
        // Wrong answers: other steps of this sequence first, then steps of other sequences.
        val foreign = items.filter { it.kind == MemoriseKind.SEQUENCE && it.id != item.id }.flatMap { it.steps }.shuffled(random)
        fun wrong(exclude: Set<String>): List<String>? {
            val pool = (steps.filter { it !in exclude }.shuffled(random) + foreign).distinctBy { it.lowercase() }
                .filter { c -> exclude.none { it.equals(c, ignoreCase = true) } }
            return pool.take(3).takeIf { it.size == 3 }
        }
        // "What comes after …?": one instance per step, one asked per session.
        for (i in 0 until n - 1) {
            add(
                "next-${i + 1}", "In ${item.cue}, what comes straight after \"${steps[i]}\"?", steps[i + 1],
                wrong(setOf(steps[i], steps[i + 1])), explanation, "$QUESTION_PREFIX${item.id}-next", null,
            )
        }
        // "Which is step k?"
        for (k in 0 until n) {
            add(
                "step-${k + 1}", "In ${item.cue}, which is step ${k + 1} of $n?", steps[k],
                wrong(setOf(steps[k])), explanation, "$QUESTION_PREFIX${item.id}-step", null,
            )
        }
        // "Which order is right?": four steps in a row (all, if there are no more), against three shuffles of them.
        val size = minOf(4, n)
        for (start in 0..n - size) {
            val window = steps.subList(start, start + size)
            val right = window.joinToString(" → ")
            if (right.length > PackParser.MAX_CORRECT) continue
            val shuffles = LinkedHashSet<String>()
            var tries = 0
            while (shuffles.size < 3 && tries++ < 200) {
                val s = window.shuffled(random).joinToString(" → ")
                if (s != right) shuffles += s
            }
            val prompt = when {
                size == n -> "Which is the right order for ${item.cue}?"
                else -> "In ${item.cue}, which is the right order for steps ${start + 1} to ${start + size}?"
            }
            add("order-${start + 1}", prompt, right, shuffles.toList(), explanation, "$QUESTION_PREFIX${item.id}-order", null)
        }
    }
}

/** How the memorisation helper plays items. Times are in milliseconds. */
data class MemoriseSettings(
    /** How long the cue shows alone (and each step of a sequence). */
    val cueMs: Long = 2_000,
    /** How long the cue shows with its answer. */
    val revealMs: Long = 3_000,
    /** The blank pause after each showing. */
    val pauseMs: Long = 1_500,
    /** Times each item is shown. */
    val repeats: Int = 3,
    /** `false`: each item's repeats in a row (A A A, B B B). `true`: the whole set, round after round (A B C, A B C). */
    val cycle: Boolean = false,
) {
    companion object {
        val CUE_RANGE = 500L..10_000L
        val REVEAL_RANGE = 500L..15_000L
        val PAUSE_RANGE = 0L..10_000L
        val REPEAT_RANGE = 1..10
    }
}

/** One card of the memorisation helper. */
data class MemoriseFrame(
    val item: MemoriseItem,
    val phase: Phase,
    /** Which showing of the item this is, from 1. */
    val repeat: Int,
    /** For [Phase.STEP]: the step shown, from 0. */
    val step: Int = -1,
    val durationMs: Long,
    /** The item's place in the run, from 0. */
    val position: Int = 0,
) {
    enum class Phase { CUE, STEP, REVEAL, PAUSE }
}

/** The memorisation helper's timeline. */
object MemorisePlan {

    /** The frames for one showing of [item]: cue, then (for a sequence) each step, then the reveal, then a pause. */
    fun showing(item: MemoriseItem, repeat: Int, settings: MemoriseSettings): List<MemoriseFrame> = buildList {
        add(MemoriseFrame(item, MemoriseFrame.Phase.CUE, repeat, durationMs = settings.cueMs))
        if (item.kind == MemoriseKind.SEQUENCE) {
            item.steps.indices.forEach { add(MemoriseFrame(item, MemoriseFrame.Phase.STEP, repeat, it, settings.cueMs)) }
        }
        add(MemoriseFrame(item, MemoriseFrame.Phase.REVEAL, repeat, durationMs = settings.revealMs))
        if (settings.pauseMs > 0) add(MemoriseFrame(item, MemoriseFrame.Phase.PAUSE, repeat, durationMs = settings.pauseMs))
    }

    fun frames(items: List<MemoriseItem>, settings: MemoriseSettings): List<MemoriseFrame> {
        val repeats = settings.repeats.coerceIn(MemoriseSettings.REPEAT_RANGE)
        fun one(i: Int, r: Int) = showing(items[i], r, settings).map { it.copy(position = i) }
        return if (settings.cycle) {
            (1..repeats).flatMap { r -> items.indices.flatMap { one(it, r) } }
        } else {
            items.indices.flatMap { i -> (1..repeats).flatMap { r -> one(i, r) } }
        }
    }

    /** The first frame of the next item (not the next showing of the same one), or `null` at the end. */
    fun nextItem(frames: List<MemoriseFrame>, index: Int): Int? {
        val here = frames.getOrNull(index)?.position ?: return null
        return (index + 1 until frames.size).firstOrNull { frames[it].phase == MemoriseFrame.Phase.CUE && frames[it].position != here }
    }

    /** Back to where this item's showings began, or to the item before if already there. */
    fun previousItem(frames: List<MemoriseFrame>, index: Int): Int {
        if (frames.isEmpty()) return 0
        val start = blockStart(frames, index)
        return if (start < index) start else if (start == 0) 0 else blockStart(frames, start - 1)
    }

    /** The first frame of the run of frames (one or more showings in a row) that [index] is part of. */
    private fun blockStart(frames: List<MemoriseFrame>, index: Int): Int {
        var i = index.coerceIn(frames.indices)
        while (i > 0 && frames[i - 1].position == frames[index].position) i--
        return i
    }

    /**
     * Where item [position] (from 0) starts: its first showing, or when the set cycles, its showing in the round that
     * [repeat] names (the current one), so jumping doesn't throw away the rounds already played.
     */
    fun frameOfItem(frames: List<MemoriseFrame>, position: Int, repeat: Int = 1): Int? {
        val cues = frames.indices.filter { frames[it].phase == MemoriseFrame.Phase.CUE && frames[it].position == position }
        return cues.firstOrNull { frames[it].repeat == repeat } ?: cues.firstOrNull()
    }

    fun totalMs(frames: List<MemoriseFrame>): Long = frames.sumOf { it.durationMs }

    /** A run's items after its choices changed part-way, and the position (from 0) to carry on from. */
    data class Rearranged<T>(val order: List<T>, val position: Int)

    /**
     * Applies new choices to a run in progress without starting again. [run] is the run's order and [position] the item
     * on screen; [chosen] is what the new choices pick. Items no longer chosen drop out, newly chosen ones join the end,
     * and [rest] reorders everything after the item carried on from (to shuffle it, or put it back in pack order). The
     * run carries on from the same item, or from the next one still chosen if it was dropped. `null` if nothing is chosen.
     */
    fun <T> rearrange(run: List<T>, position: Int, chosen: List<T>, rest: (List<T>) -> List<T> = { it }): Rearranged<T>? {
        if (chosen.isEmpty()) return null
        val keep = chosen.toSet()
        val kept = run.filter { it in keep }
        val inRun = run.toSet()
        val added = chosen.filter { it !in inRun }
        val at = position.coerceIn(0, (run.size - 1).coerceAtLeast(0))
        val here = run.drop(at).firstOrNull { it in keep }
        val before = if (here == null) kept else kept.subList(0, kept.indexOf(here) + 1)
        val after = rest(kept.drop(before.size) + added)
        val order = before + after
        val carryOn = if (here != null) before.size - 1 else before.size.coerceAtMost(order.size - 1)
        return Rearranged(order, carryOn)
    }
}

/** Kinds of question that quiz setup can leave out. */
enum class QuizCategory {
    /** Generated from or linked to memorisation items, or tagged `memorisation`. */
    MEMORISATION,

    /** Tagged `calculation`, or pre-computed variants of a calculation. */
    CALCULATION,

    /** Shown with a diagram or answered with diagrams. */
    DIAGRAM,
    ;

    fun matches(q: Question): Boolean = when (this) {
        MEMORISATION -> q.isMemorisation
        CALCULATION -> q.isCalculation
        DIAGRAM -> q.diagrams != null || Question.DIAGRAM_TAG in q.tags
    }

    companion object {
        fun of(name: String): QuizCategory? = entries.firstOrNull { it.name == name }
    }
}
