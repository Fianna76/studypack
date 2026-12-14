package io.github.fianna76.studypack.quiz

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

// Diagrams (`diagrams` in a .studypack.json): small declarative drawings, a frame plus primitive
// elements with plain-Unicode labels. The same spec is drawn as SVG in the notes PDF by the
// study-pack-builder skill and natively by the app, so the field names here match that skill.

/** One diagram from a pack's `diagrams` list. */
@Serializable
data class Diagram(
    val id: String,
    val title: String,
    /** Everything the diagram shows, in words: read by screen readers. */
    val alt: String,
    val topic: String? = null,
    val frame: DiagramFrame,
    val elements: List<DiagramElement>,
)

/**
 * `canvas`: free drawing in points, origin top left, y down ([w] × [h]).
 * `axes`: data coordinates ([x] and [y] ranges), y up, with axes and tick labels drawn for you.
 */
@Serializable
data class DiagramFrame(
    val type: String = CANVAS,
    val w: Double? = null,
    val h: Double? = null,
    val x: List<Double>? = null,
    val y: List<Double>? = null,
    /** Axes only: the same scale both ways; the height follows from the width. */
    val equal: Boolean = false,
    /** Axes only: tick steps `[x, y]`; 0 or missing picks one. */
    val ticks: List<Double>? = null,
    val xLabel: String? = null,
    val yLabel: String? = null,
    /** Axes only: light grid lines at the ticks. */
    val grid: Boolean = false,
) {
    val isAxes: Boolean get() = type == AXES

    companion object {
        const val CANVAS = "canvas"
        const val AXES = "axes"
    }
}

/** How a question wants an element shown. Never read from a file: set by [DiagramView]. */
enum class Emphasis { NORMAL, HIGHLIGHT, DIM }

/**
 * One primitive. Which fields apply depends on [type]: `box`, `arrow`, `line`, `path`, `circle`,
 * `point`, `text` or `image` (see the builder skill's section 6.1). [from] and [to] are a box ID or `[x, y]`.
 * An `image` is a picture embedded in the pack as a `data:image/png|jpeg|webp;base64,…` URI in [src],
 * drawn into the [w] × [h] box centred on [at]; masking it shows a "?" panel instead.
 */
@Serializable
data class DiagramElement(
    val type: String,
    /** Boxes need one to be joined by arrows; any element can have one so a question can highlight it. */
    val id: String? = null,
    val at: List<Double>? = null,
    val w: Double? = null,
    val h: Double? = null,
    val label: String? = null,
    val shape: String? = null,
    val from: JsonElement? = null,
    val to: JsonElement? = null,
    val arrow: String? = null,
    val labelPos: String? = null,
    /** Where to put the label instead of the default spot (same coordinates as the frame). */
    val labelAt: List<Double>? = null,
    val points: List<List<Double>>? = null,
    val closed: Boolean = false,
    val r: Double? = null,
    val marker: String? = null,
    val text: String? = null,
    val anchor: String? = null,
    val italic: Boolean = false,
    val color: String? = null,
    val fill: String? = null,
    val dash: Boolean = false,
    val size: String? = null,
    /** Line width in points (default 1.2). */
    val weight: Double? = null,
    /** `image` only: the picture as a data URI. Links to the web are never fetched. */
    val src: String? = null,
    @Transient val emphasis: Emphasis = Emphasis.NORMAL,
) {
    /** The end of a line or arrow: a box ID or a point. */
    sealed interface End {
        data class Box(val id: String) : End
        data class Point(val x: Double, val y: Double) : End
    }

    val fromEnd: End? get() = end(from)
    val toEnd: End? get() = end(to)

    companion object {
        val TYPES = setOf("box", "arrow", "line", "path", "circle", "point", "text", "image")
        val COLORS = setOf("ink", "blue", "red", "green", "orange", "purple", "grey")
        val SHAPES = setOf("rect", "round", "circle", "diamond")
        val MARKERS = setOf("dot", "x", "o", "square")

        private fun end(value: JsonElement?): End? = when (value) {
            is JsonPrimitive -> value.contentOrNull?.takeIf { value.isString && it.isNotBlank() }?.let { End.Box(it) }
            is JsonArray -> {
                val xy = value.mapNotNull { (it as? JsonPrimitive)?.doubleOrNull }
                if (value.size == 2 && xy.size == 2) End.Point(xy[0], xy[1]) else null
            }
            else -> null
        }
    }
}

/**
 * How a question shows a diagram: which one, and what to change for this question. Highlighted
 * elements stand out and the rest fade; hidden ones are left out; masked ones show "?" for their
 * label; [patch] overrides fields of elements by ID (a field set to `null` is removed).
 */
@Serializable
data class DiagramView(
    val diagram: String,
    val highlight: List<String> = emptyList(),
    val hide: List<String> = emptyList(),
    val mask: List<String> = emptyList(),
    val patch: Map<String, JsonObject> = emptyMap(),
    /** Replaces the diagram's alt text when the changes make it wrong. */
    val alt: String? = null,
    /** Replaces the diagram's title (its caption in the quiz). */
    val title: String? = null,
) {
    /** True if this view shows the diagram exactly as written. */
    val isPlain: Boolean get() = highlight.isEmpty() && hide.isEmpty() && mask.isEmpty() && patch.isEmpty() && alt == null && title == null

    /** Patches, hidden or masked elements can make the diagram's own title wrong, so it is shown only with a [title] of the view's own. */
    val keepsTitle: Boolean get() = title != null || (hide.isEmpty() && mask.isEmpty() && patch.isEmpty())
}

/**
 * A question's diagrams: [prompt] is shown with the question; [options], when present, are four
 * diagrams in answer order (correct first, then the distractors) shown as the answers themselves,
 * with the answer texts as captions unless [optionCaptions] is false.
 */
@Serializable
data class QuestionDiagrams(
    val prompt: DiagramView? = null,
    val options: List<DiagramView>? = null,
    val optionCaptions: Boolean = true,
) {
    val ids: Set<String> get() = (listOfNotNull(prompt) + options.orEmpty()).mapTo(LinkedHashSet()) { it.diagram }

    /** The diagrams to draw, with each view applied, or `null` if one the question needs is missing. */
    fun resolve(lookup: (String) -> Diagram?): ResolvedDiagrams? {
        val prompt = prompt?.let { view -> lookup(view.diagram)?.let { Diagrams.apply(it, view) } ?: return null }
        val options = options?.map { view -> lookup(view.diagram)?.let { Diagrams.apply(it, view) } ?: return null }
        return ResolvedDiagrams(prompt, options, optionCaptions)
    }
}

/** A question's diagrams ready to draw. [options] are in answer order, like [Question.answers]. */
data class ResolvedDiagrams(
    val prompt: Diagram?,
    val options: List<Diagram>?,
    val optionCaptions: Boolean = true,
)

/** Reading, checking and changing diagrams. */
object Diagrams {

    const val MAX_ELEMENTS = 400
    const val MAX_POINTS = 2000
    const val MASK = "?"

    /** The largest embedded picture accepted, as written in the file (base64 included). */
    const val MAX_IMAGE_CHARS = 400_000

    private val DATA_URI = Regex("^data:image/(png|jpeg|jpg|webp);base64,[A-Za-z0-9+/=\\s]+$")

    /** The bytes of an `image` element's [src], or `null` if it is not a usable data URI. */
    fun imageBytes(src: String?): ByteArray? {
        if (src == null || src.length > MAX_IMAGE_CHARS || !DATA_URI.matches(src)) return null
        val data = src.substringAfter(',').filterNot { it.isWhitespace() }
        return runCatching { java.util.Base64.getDecoder().decode(data) }.getOrNull()
    }

    /** How diagrams are stored in the app's database. */
    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        explicitNulls = false
    }

    private val ID = Regex("^[A-Za-z0-9][A-Za-z0-9_.-]*$")

    /**
     * Reads one diagram from a pack, leniently: an element that can't be drawn is left out with a
     * problem, and the diagram itself is `null` only if it has no usable ID, frame or elements.
     */
    fun read(element: JsonElement, problems: MutableList<String>): Diagram? {
        val obj = element as? JsonObject ?: run {
            problems += "a diagram is not a JSON object."
            return null
        }
        val id = (obj["id"] as? JsonPrimitive)?.contentOrNull?.trim()
        if (id.isNullOrEmpty() || !ID.matches(id)) {
            problems += "a diagram has no usable id (letters, digits, hyphens or underscores)."
            return null
        }
        val name = "Diagram \"$id\""
        val frame = (obj["frame"] as? JsonObject)?.let { runCatching { json.decodeFromJsonElement(DiagramFrame.serializer(), it) }.getOrNull() }
        if (frame == null || !frameOk(frame)) {
            problems += "$name: the frame is missing or wrong. Use {\"type\": \"canvas\", \"w\": …, \"h\": …} or {\"type\": \"axes\", \"x\": [min, max], \"y\": [min, max]}."
            return null
        }
        val raw = obj["elements"] as? JsonArray
        if (raw.isNullOrEmpty()) {
            problems += "$name has no elements."
            return null
        }
        if (raw.size > MAX_ELEMENTS) problems += "$name has ${raw.size} elements; only the first $MAX_ELEMENTS are drawn."
        val decoded = raw.take(MAX_ELEMENTS).mapIndexedNotNull { i, e ->
            val el = (e as? JsonObject)?.let { runCatching { json.decodeFromJsonElement(DiagramElement.serializer(), it) }.getOrNull() }
            if (el == null) problems += "$name: element ${i + 1} has a value of the wrong type; it is left out."
            el
        }
        val elements = clean(name, decoded, problems)
        if (elements.isEmpty()) {
            problems += "$name has no elements that can be drawn."
            return null
        }
        val title = (obj["title"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val alt = (obj["alt"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        if (alt.isEmpty()) problems += "$name has no alt text. Describe everything it shows in words, for screen readers."
        return Diagram(
            id = id,
            title = title,
            alt = alt.ifEmpty { title },
            topic = (obj["topic"] as? JsonPrimitive)?.contentOrNull?.trim()?.ifEmpty { null },
            frame = frame,
            elements = elements,
        )
    }

    private fun frameOk(f: DiagramFrame): Boolean = when (f.type) {
        DiagramFrame.AXES -> {
            val x = f.x
            val y = f.y
            x != null && y != null && x.size == 2 && y.size == 2 && x[0] < x[1] && y[0] < y[1] &&
                (f.w == null || f.w > 0) && (f.h == null || f.h > 0)
        }
        DiagramFrame.CANVAS -> (f.w ?: 0.0) > 0 && (f.h ?: 0.0) > 0
        else -> false
    }

    /** Drops elements that can't be drawn and fixes unknown style names, reporting each. */
    private fun clean(name: String, elements: List<DiagramElement>, problems: MutableList<String>): List<DiagramElement> {
        val boxes = elements.filter { it.type == "box" }.mapNotNullTo(HashSet()) { it.id }
        return elements.mapIndexedNotNull { i, e ->
            val what = "$name: element ${i + 1} (${e.type})"
            val reason = problem(e, boxes)
            if (reason != null) {
                problems += "$what $reason; it is left out."
                return@mapIndexedNotNull null
            }
            var fixed = e
            if (e.color != null && e.color !in DiagramElement.COLORS) {
                problems += "$what: colour \"${e.color}\" is not a palette name; using ink."
                fixed = fixed.copy(color = null)
            }
            if (e.fill != null && e.fill != "none" && e.fill !in DiagramElement.COLORS) {
                problems += "$what: fill \"${e.fill}\" is not a palette name; using none."
                fixed = fixed.copy(fill = null)
            }
            fixed
        }
    }

    private fun xy(v: List<Double>?) = v != null && v.size == 2 && v.all { it.isFinite() }

    /** Why [e] can't be drawn, or `null` if it can. */
    fun problem(e: DiagramElement, boxes: Set<String>): String? {
        fun endOk(end: DiagramElement.End?) = when (end) {
            is DiagramElement.End.Box -> end.id in boxes
            is DiagramElement.End.Point -> end.x.isFinite() && end.y.isFinite()
            null -> false
        }
        return when (e.type) {
            !in DiagramElement.TYPES -> "has an unknown type"
            "box" -> if (!xy(e.at)) "needs \"at\": [x, y]" else if ((e.w ?: 1.0) <= 0 || (e.h ?: 1.0) <= 0) "needs a positive size" else null
            "arrow", "line" -> if (!endOk(e.fromEnd) || !endOk(e.toEnd)) "needs \"from\" and \"to\" as [x, y] or the id of a box" else null
            "path" -> {
                val pts = e.points
                if (pts == null || pts.size < 2 || pts.size > MAX_POINTS || !pts.all(::xy)) "needs 2 to $MAX_POINTS \"points\" as [x, y]" else null
            }
            "circle" -> if (!xy(e.at) || (e.r ?: 0.0) <= 0) "needs \"at\" and a positive \"r\"" else null
            "point" -> if (!xy(e.at)) "needs \"at\": [x, y]" else null
            "text" -> if (!xy(e.at) || e.text.isNullOrBlank()) "needs \"at\" and \"text\"" else null
            "image" -> when {
                !xy(e.at) || (e.w ?: 0.0) <= 0 || (e.h ?: 0.0) <= 0 -> "needs \"at\" and a positive \"w\" and \"h\""
                (e.src?.length ?: 0) > MAX_IMAGE_CHARS -> "has a picture over ${MAX_IMAGE_CHARS / 1000} k characters"
                imageBytes(e.src) == null -> "needs \"src\" as a data:image/png, jpeg or webp base64 URI"
                else -> null
            }
            else -> null
        }
    }

    /**
     * Reads a question's `diagramView` or one entry of `optionDiagrams`: `{"diagram": id, "highlight": [...],
     * "hide": [...], "mask": [...], "patch": {elementId: {...}}, "alt": "..."}`. Returns `null` with a
     * problem if it is unusable.
     */
    fun readView(element: JsonElement?, defaultDiagram: String?, problems: MutableList<String>): DiagramView? {
        if (element == null || element is JsonNull) return defaultDiagram?.let { DiagramView(it) }
        // A bare id is the diagram as written.
        if (element is JsonPrimitive && element.isString) {
            return element.content.trim().ifEmpty { null }?.let { DiagramView(it) } ?: run {
                problems += "a diagram view names no diagram."
                null
            }
        }
        val obj = element as? JsonObject ?: run {
            problems += "a diagram view must be an object like {\"diagram\": \"id\", \"highlight\": [\"element-id\"]}."
            return null
        }
        val id = (obj["diagram"] as? JsonPrimitive)?.contentOrNull?.trim()?.ifEmpty { null } ?: defaultDiagram ?: run {
            problems += "a diagram view names no diagram."
            return null
        }
        fun ids(key: String): List<String> = when (val v = obj[key]) {
            null, is JsonNull -> emptyList()
            is JsonArray -> v.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.ifEmpty { null } }
            is JsonPrimitive -> listOfNotNull(v.contentOrNull?.trim()?.ifEmpty { null })
            else -> {
                problems += "\"$key\" must be a list of element ids."
                emptyList()
            }
        }
        val patch = when (val p = obj["patch"]) {
            null, is JsonNull -> emptyMap()
            is JsonObject -> p.entries.mapNotNull { (k, v) ->
                (v as? JsonObject)?.let { k to it } ?: run {
                    problems += "patch for \"$k\" must be an object of element fields."
                    null
                }
            }.toMap()
            else -> {
                problems += "\"patch\" must be an object keyed by element id."
                emptyMap()
            }
        }
        fun text(key: String) = (obj[key] as? JsonPrimitive)?.contentOrNull?.trim()?.ifEmpty { null }
        return DiagramView(id, ids("highlight"), ids("hide"), ids("mask"), patch, text("alt"), text("title"))
    }

    /**
     * Checks [view] against [diagram]: unknown element IDs and patches that break an element are
     * problems. Returns `null` if the view can't be shown at all.
     */
    fun check(diagram: Diagram, view: DiagramView, problems: MutableList<String>): DiagramView? {
        val ids = diagram.elements.mapNotNullTo(HashSet()) { it.id }
        val unknown = (view.highlight + view.hide + view.mask + view.patch.keys).filter { it !in ids }.distinct()
        if (unknown.isNotEmpty()) problems += "diagram \"${diagram.id}\" has no element with id ${unknown.joinToString { "\"$it\"" }}."
        val applied = runCatching { apply(diagram, view, strict = true) }.getOrElse {
            problems += "a patch to diagram \"${diagram.id}\" can't be drawn: ${it.message}."
            return null
        }
        if (applied.elements.isEmpty()) {
            problems += "the view of diagram \"${diagram.id}\" hides every element."
            return null
        }
        return view
    }

    /** [diagram] as [view] shows it: patched, with hidden elements removed, masked labels and emphasis set. */
    fun apply(diagram: Diagram, view: DiagramView, strict: Boolean = false): Diagram {
        if (view.isPlain) return diagram
        val patched = diagram.elements.map { e ->
            val patch = e.id?.let(view.patch::get) ?: return@map e
            val base = json.encodeToJsonElement(DiagramElement.serializer(), e) as JsonObject
            val merged = JsonObject(
                (base + patch).filterValues { it !is JsonNull },
            )
            val decoded = runCatching { json.decodeFromJsonElement(DiagramElement.serializer(), merged) }.getOrElse {
                if (strict) throw IllegalArgumentException("element \"${e.id}\" has a value of the wrong type")
                return@map e
            }
            decoded
        }
        val hidden = view.hide.toSet()
        val kept = patched.filter { it.id == null || it.id !in hidden }
        val boxes = kept.filter { it.type == "box" }.mapNotNullTo(HashSet()) { it.id }
        val drawable = kept.filter { e ->
            val reason = problem(e, boxes)
            if (reason != null && strict && (e.id == null || e.id !in hidden)) {
                // An arrow to a hidden box goes with it; anything else broken by a patch is an error.
                val toHidden = listOf(e.fromEnd, e.toEnd).any { it is DiagramElement.End.Box && it.id in hidden }
                if (!toHidden) throw IllegalArgumentException("element ${e.id?.let { "\"$it\"" } ?: "(${e.type})"} $reason")
            }
            reason == null
        }
        val masked = view.mask.toSet()
        val highlighted = view.highlight.toSet()
        val elements = drawable.map { e ->
            var out = e
            if (e.id != null && e.id in masked) {
                out = if (e.type == "text") out.copy(text = MASK) else out.copy(label = MASK)
            }
            val emphasis = when {
                highlighted.isEmpty() -> Emphasis.NORMAL
                e.id != null && e.id in highlighted -> Emphasis.HIGHLIGHT
                else -> Emphasis.DIM
            }
            out.copy(emphasis = emphasis)
        }
        val title = view.title ?: if (view.keepsTitle) diagram.title else ""
        return diagram.copy(title = title, alt = view.alt ?: diagram.alt, elements = elements)
    }

    fun encode(diagram: Diagram): String = json.encodeToString(Diagram.serializer(), diagram)

    fun decode(text: String): Diagram? = runCatching { json.decodeFromString(Diagram.serializer(), text) }.getOrNull()

    fun encode(diagrams: QuestionDiagrams): String = json.encodeToString(QuestionDiagrams.serializer(), diagrams)

    fun decodeQuestion(text: String?): QuestionDiagrams? =
        text?.let { runCatching { json.decodeFromString(QuestionDiagrams.serializer(), it) }.getOrNull() }
}
