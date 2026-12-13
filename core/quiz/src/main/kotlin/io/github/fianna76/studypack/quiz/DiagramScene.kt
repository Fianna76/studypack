package io.github.fianna76.studypack.quiz

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sin

/** Palette names, remapped by the app for light and dark themes. [AXIS] and [TICK] are the frame's own. */
enum class DiagramColor { INK, BLUE, RED, GREEN, ORANGE, PURPLE, GREY, AXIS, TICK, GRID, BACKGROUND;

    companion object {
        fun of(name: String?): DiagramColor = when (name) {
            "blue" -> BLUE
            "red" -> RED
            "green" -> GREEN
            "orange" -> ORANGE
            "purple" -> PURPLE
            "grey" -> GREY
            else -> INK
        }
    }
}

data class Pt(val x: Double, val y: Double)

/**
 * A diagram laid out as plain shapes in its own units (points at print size, y down), so a
 * renderer only has to scale and paint. The geometry matches the builder skill's SVG renderer.
 */
data class DiagramScene(
    val width: Double,
    val height: Double,
    /** The plot area of an axes frame: lines, paths and circles marked [Shape.clipped] stay inside it. */
    val plot: Rect?,
    val shapes: List<Shape>,
) {
    data class Rect(val left: Double, val top: Double, val width: Double, val height: Double)

    enum class Anchor { START, MIDDLE, END }

    enum class Baseline { MIDDLE, BOTTOM }

    sealed interface Shape {
        val emphasis: Emphasis
        val clipped: Boolean
    }

    /** A polyline or polygon. A [fill] is drawn as a light tint unless [solid]. */
    data class Poly(
        val points: List<Pt>,
        val closed: Boolean,
        val stroke: DiagramColor?,
        val width: Double,
        val dash: Boolean = false,
        val fill: DiagramColor? = null,
        val solid: Boolean = false,
        override val emphasis: Emphasis = Emphasis.NORMAL,
        override val clipped: Boolean = false,
    ) : Shape

    data class Circle(
        val center: Pt,
        val r: Double,
        val stroke: DiagramColor?,
        val width: Double,
        val dash: Boolean = false,
        val fill: DiagramColor? = null,
        val solid: Boolean = false,
        override val emphasis: Emphasis = Emphasis.NORMAL,
        override val clipped: Boolean = false,
    ) : Shape

    /** A rectangle, kept separate from [Poly] so a renderer can round its corners. */
    data class Box(
        val rect: Rect,
        val cornerRadius: Double,
        val stroke: DiagramColor,
        val width: Double,
        val dash: Boolean,
        val fill: DiagramColor?,
        val solid: Boolean = false,
        override val emphasis: Emphasis = Emphasis.NORMAL,
        override val clipped: Boolean = false,
    ) : Shape

    /** Text centred vertically on [at] (or sitting on it for [Baseline.BOTTOM]), with a halo in the background colour. */
    data class Label(
        val at: Pt,
        val text: String,
        val fontSize: Double,
        val anchor: Anchor,
        val color: DiagramColor,
        val italic: Boolean = false,
        val baseline: Baseline = Baseline.MIDDLE,
        override val emphasis: Emphasis = Emphasis.NORMAL,
        override val clipped: Boolean = false,
    ) : Shape

    /**
     * An embedded picture filling [rect]: [src] is the element's data URI (decode it with
     * [Diagrams.imageBytes]). A masked picture is drawn as a [Box] and a "?" [Label] instead.
     */
    data class Image(
        val rect: Rect,
        val src: String,
        val description: String? = null,
        override val emphasis: Emphasis = Emphasis.NORMAL,
        override val clipped: Boolean = false,
    ) : Shape

    companion object {
        const val STROKE = 1.2
        const val HEAD = 8.0
        const val POINT_R = 3.5
        private val FONT = mapOf("s" to 10.0, "m" to 12.0, "l" to 14.0)

        // Axes-frame margins, as in the SVG renderer.
        private const val L = 44.0
        private const val T = 14.0
        private const val R = 14.0
        private const val B = 34.0
        private val OFF = mapOf(
            "n" to (0 to -1), "s" to (0 to 1), "e" to (1 to 0), "w" to (-1 to 0),
            "ne" to (1 to -1), "nw" to (-1 to -1), "se" to (1 to 1), "sw" to (-1 to 1),
        )

        fun fontSize(size: String?, default: String = "m"): Double = FONT[size] ?: FONT.getValue(default)

        /** Tick values from [a] to [b]: every [step], or a round step giving about five ticks. */
        fun ticks(a: Double, b: Double, step: Double? = null): List<Double> {
            val s = if (step != null && step > 0) {
                step
            } else {
                val r = (b - a) / 5
                val p = 10.0.pow(floor(log10(r)))
                listOf(1.0, 2.0, 2.5, 5.0, 10.0).map { it * p }.minBy { abs(r - it) }
            }
            val first = ceil(a / s - 1e-9).toLong()
            val last = floor(b / s + 1e-9).toLong()
            if (last - first > 200) return emptyList()
            return (first..last).map { (it * s * 1e10).roundToLong() / 1e10 }
        }

        /** A number as a tick label: no trailing zeros, and a real minus sign. */
        fun tickLabel(v: Double): String {
            val text = if (v == floor(v) && abs(v) < 1e15) v.toLong().toString() else "%.6g".format(v).trimEnd('0').trimEnd('.')
            return text.replace('-', '−')
        }

        fun layout(diagram: Diagram): DiagramScene = Builder(diagram).build()
    }

    private class BoxGeom(val c: Pt, val w: Double, val h: Double, val shape: String)

    private class Builder(private val d: Diagram) {
        private val f = d.frame
        private val out = ArrayList<Shape>()
        private val width: Double
        private val height: Double
        private val k: Double
        private val plot: Rect?
        private val p: (Double, Double) -> Pt

        init {
            if (f.isAxes) {
                val (x0, x1) = f.x!!
                val (y0, y1) = f.y!!
                val pw = (f.w ?: 360.0) - L - R
                val ph = if (f.equal) pw * (y1 - y0) / (x1 - x0) else (f.h ?: 240.0) - T - B
                width = pw + L + R
                height = ph + T + B
                k = pw / (x1 - x0)
                plot = Rect(L, T, pw, ph)
                p = { x, y -> Pt(L + (x - x0) / (x1 - x0) * pw, T + (y1 - y) / (y1 - y0) * ph) }
            } else {
                width = f.w!!
                height = f.h!!
                k = 1.0
                plot = null
                p = { x, y -> Pt(x, y) }
            }
        }

        private fun at(v: List<Double>) = p(v[0], v[1])

        fun build(): DiagramScene {
            if (f.isAxes) frame()
            val boxes = d.elements.filter { it.type == "box" && it.id != null }.associate { it.id!! to boxGeom(it) }
            d.elements.forEach { element(it, boxes) }
            return DiagramScene(width, height, plot, out)
        }

        private fun frame() {
            val (x0, x1) = f.x!!
            val (y0, y1) = f.y!!
            val ay = if (y0 <= 0 && 0 <= y1) 0.0 else y0
            val ax = if (x0 <= 0 && 0 <= x1) 0.0 else x0
            val stepX = f.ticks?.getOrNull(0)
            val stepY = f.ticks?.getOrNull(1)
            val xs = ticks(x0, x1, stepX)
            val ys = ticks(y0, y1, stepY)
            if (f.grid) {
                xs.forEach { out += Poly(listOf(p(it, y0), p(it, y1)), false, DiagramColor.GRID, 0.6) }
                ys.forEach { out += Poly(listOf(p(x0, it), p(x1, it)), false, DiagramColor.GRID, 0.6) }
            }
            out += Poly(listOf(p(x0, ay), p(x1, ay)), false, DiagramColor.AXIS, 1.0)
            out += Poly(listOf(p(ax, y0), p(ax, y1)), false, DiagramColor.AXIS, 1.0)
            val small = fontSize("s")
            xs.filter { it != 0.0 || ax != 0.0 }.forEach { v ->
                val q = p(v, ay)
                out += Label(Pt(q.x, q.y + 11), tickLabel(v), small, Anchor.MIDDLE, DiagramColor.TICK)
            }
            ys.filter { it != 0.0 || ay != 0.0 }.forEach { v ->
                val q = p(ax, v)
                out += Label(Pt(q.x - 5, q.y), tickLabel(v), small, Anchor.END, DiagramColor.TICK)
            }
            val plot = plot!!
            f.xLabel?.let { out += Label(Pt(plot.left + plot.width, plot.top + plot.height + 26), it, fontSize("m"), Anchor.END, DiagramColor.INK, italic = true) }
            f.yLabel?.let { out += Label(Pt(L + 4, T - 4), it, fontSize("m"), Anchor.START, DiagramColor.INK, italic = true, baseline = Baseline.BOTTOM) }
        }

        private fun boxGeom(e: DiagramElement): BoxGeom {
            val shape = e.shape ?: "rect"
            val w = k * (e.w ?: 80.0)
            val h = k * (e.h ?: if (shape == "circle") e.w ?: 80.0 else 36.0)
            return BoxGeom(at(e.at!!), w, h, shape)
        }

        /** Where the line from [b]'s centre toward [to] leaves its outline. */
        private fun edge(b: BoxGeom, to: Pt): Pt {
            val dx = to.x - b.c.x
            val dy = to.y - b.c.y
            if (dx == 0.0 && dy == 0.0) return b.c
            val s = when (b.shape) {
                "circle" -> b.w / 2 / hypot(dx, dy)
                "diamond" -> 1 / (abs(dx) / (b.w / 2) + abs(dy) / (b.h / 2))
                else -> min(if (dx != 0.0) b.w / 2 / abs(dx) else 1e9, if (dy != 0.0) b.h / 2 / abs(dy) else 1e9)
            }
            return Pt(b.c.x + dx * s, b.c.y + dy * s)
        }

        private fun head(a: Pt, b: Pt, c: DiagramColor, em: Emphasis, clipped: Boolean): Poly {
            val t = atan2(b.y - a.y, b.x - a.x)
            val pts = listOf(b) + listOf(-0.4, 0.4).map { Pt(b.x - HEAD * cos(t + it), b.y - HEAD * sin(t + it)) }
            return Poly(pts, true, null, 0.0, fill = c, solid = true, emphasis = em, clipped = clipped)
        }

        /** A label placed off ([x], [y]) toward the compass point [pos], as the SVG renderer does. */
        private fun label(x: Double, y: Double, text: String, pos: String, gap: Double, e: DiagramElement, c: DiagramColor) {
            val custom = e.labelAt?.takeIf { it.size == 2 }?.let(::at)
            val (dx, dy) = OFF[pos] ?: (0 to -1)
            val anchor = when {
                dx > 0 -> Anchor.START
                dx < 0 -> Anchor.END
                else -> Anchor.MIDDLE
            }
            val spot = custom?.let { Pt(it.x + dx * gap, it.y + dy * gap) } ?: Pt(x + dx * gap, y + dy * gap)
            out += Label(spot, text, fontSize(e.size, "s"), anchor, c, emphasis = e.emphasis)
        }

        private fun element(e: DiagramElement, boxes: Map<String, BoxGeom>) {
            val c = DiagramColor.of(e.color)
            val em = e.emphasis
            val clip = f.isAxes && e.type in setOf("line", "arrow", "path", "circle")
            val fill = e.fill?.takeIf { it != "none" && e.type in setOf("box", "circle", "path") }?.let(DiagramColor::of)
            val w = e.weight?.takeIf { it > 0 } ?: STROKE
            when (e.type) {
                "box" -> {
                    val b = e.id?.let(boxes::get) ?: boxGeom(e)
                    out += when (b.shape) {
                        "circle" -> Circle(b.c, b.w / 2, c, w, e.dash, fill, emphasis = em)
                        "diamond" -> Poly(
                            listOf(Pt(b.c.x, b.c.y - b.h / 2), Pt(b.c.x + b.w / 2, b.c.y), Pt(b.c.x, b.c.y + b.h / 2), Pt(b.c.x - b.w / 2, b.c.y)),
                            true, c, w, e.dash, fill, emphasis = em,
                        )
                        else -> Box(Rect(b.c.x - b.w / 2, b.c.y - b.h / 2, b.w, b.h), if (b.shape == "round") 6.0 else 0.0, c, w, e.dash, fill, emphasis = em)
                    }
                    val lines = e.label?.takeIf { it.isNotEmpty() }?.split("\n").orEmpty()
                    val fs = fontSize(e.size)
                    lines.forEachIndexed { i, s ->
                        if (s.isNotEmpty()) {
                            out += Label(Pt(b.c.x, b.c.y + (i - (lines.size - 1) / 2.0) * fs * 1.15), s, fs, Anchor.MIDDLE, DiagramColor.INK, emphasis = em)
                        }
                    }
                }
                "line", "arrow" -> {
                    val from = e.fromEnd!!
                    val to = e.toEnd!!
                    fun centre(end: DiagramElement.End) = when (end) {
                        is DiagramElement.End.Box -> boxes.getValue(end.id).c
                        is DiagramElement.End.Point -> p(end.x, end.y)
                    }
                    var a = centre(from)
                    var b = centre(to)
                    if (from is DiagramElement.End.Box) a = edge(boxes.getValue(from.id), b)
                    if (to is DiagramElement.End.Box) b = edge(boxes.getValue(to.id), a)
                    val heads = e.arrow ?: if (e.type == "arrow") "end" else "none"
                    out += Poly(listOf(a, b), false, c, w, e.dash, emphasis = em, clipped = clip)
                    if (heads == "end" || heads == "both") out += head(a, b, c, em, clip)
                    if (heads == "start" || heads == "both") out += head(b, a, c, em, clip)
                    e.label?.let { label((a.x + b.x) / 2, (a.y + b.y) / 2, it, e.labelPos ?: "n", 6.0, e, c) }
                }
                "path" -> {
                    val q = e.points!!.map(::at)
                    out += Poly(q, e.closed, c, w, e.dash, fill, emphasis = em, clipped = clip)
                    if (e.arrow == "end") out += head(q[q.size - 2], q.last(), c, em, clip)
                    e.label?.let { label(q.last().x, q.last().y, it, e.labelPos ?: "e", 5.0, e, c) }
                }
                "circle" -> out += Circle(at(e.at!!), k * e.r!!, c, w, e.dash, fill, emphasis = em, clipped = clip)
                "point" -> {
                    val q = at(e.at!!)
                    val r = POINT_R
                    out += when (e.marker ?: "dot") {
                        "o" -> Circle(q, r + 1, c, 1.6, fill = DiagramColor.BACKGROUND, solid = true, emphasis = em)
                        "x" -> Poly(listOf(Pt(q.x - r, q.y - r), Pt(q.x + r, q.y + r)), false, c, 2.0, emphasis = em)
                        "square" -> Poly(
                            listOf(Pt(q.x - r, q.y - r), Pt(q.x + r, q.y - r), Pt(q.x + r, q.y + r), Pt(q.x - r, q.y + r)),
                            true, null, 0.0, fill = c, solid = true, emphasis = em,
                        )
                        else -> Circle(q, r, null, 0.0, fill = c, solid = true, emphasis = em)
                    }
                    if (e.marker == "x") out += Poly(listOf(Pt(q.x - r, q.y + r), Pt(q.x + r, q.y - r)), false, c, 2.0, emphasis = em)
                    e.label?.let { label(q.x, q.y, it, e.labelPos ?: "ne", 7.0, e, c) }
                }
                "image" -> {
                    val c0 = at(e.at!!)
                    val iw = k * e.w!!
                    val ih = k * e.h!!
                    val rect = Rect(c0.x - iw / 2, c0.y - ih / 2, iw, ih)
                    if (e.label == Diagrams.MASK) {
                        out += Box(rect, 6.0, DiagramColor.GREY, w, true, DiagramColor.GREY, emphasis = em)
                        out += Label(c0, Diagrams.MASK, fontSize("l") * 3, Anchor.MIDDLE, DiagramColor.GREY, emphasis = em)
                    } else {
                        out += Image(rect, e.src!!, e.text, emphasis = em, clipped = clip)
                        e.label?.let { out += Label(Pt(c0.x, rect.top + ih + 10), it, fontSize(e.size, "s"), Anchor.MIDDLE, c, emphasis = em) }
                    }
                }
                "text" -> {
                    val anchor = when (e.anchor) {
                        "start" -> Anchor.START
                        "end" -> Anchor.END
                        else -> Anchor.MIDDLE
                    }
                    out += Label(at(e.at!!), e.text!!, fontSize(e.size), anchor, c, e.italic, emphasis = em)
                }
            }
        }
    }
}
