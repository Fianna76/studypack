package io.github.fianna76.studypack.data.pdf

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionGoTo
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDNamedDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitWidthDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitRectangleDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageXYZDestination
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import kotlinx.serialization.Serializable

/**
 * A place to tap on page [page] of a notes PDF that leads to [targetPage]: a contents entry or one of the PDF's own
 * internal links. The area is in fractions of the page, from its top left corner. [targetTop] is where on the target
 * page to scroll to (its section heading), as a fraction of the page's height, when known.
 */
@Serializable
data class PdfLink(
    val page: Int,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val targetPage: Int,
    val targetTop: Float? = null,
)

/** A line of text on a page, where it is (fractions of the page, from its top left corner). */
internal data class PlacedLine(val text: String, val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val key: String = NotesStructure.normalize(text)
}

/**
 * Finds the links of a notes PDF for the viewer:
 *
 * 1. the PDF's own internal links (link annotations that go to a page of the same document), on every page;
 * 2. on a contents page with none of those, its entries ([NotesStructure.contentsLinks]): each entry's line becomes a
 *    link to the page its section starts on, scrolled to the section's heading when the heading's line is found.
 */
internal object PdfLinkFinder {

    private const val CONTENTS_WITHIN = 10
    private val CONTENTS = Regex("(?i)(table of )?contents")

    fun find(document: PDDocument, pages: List<PageText>): List<PdfLink> {
        val own = runCatching { annotationLinks(document) }.getOrDefault(emptyList())
        val pagesWithLinks = own.map { it.page }.toSet()
        var all = NotesStructure.contentsLinks(pages)
        // No entries found, though there seems to be a contents page: its text may have come out of order (a row's
        // page number before its title), so it is read again by position.
        if (all.isEmpty() && pages.take(CONTENTS_WITHIN).any { page -> page.lines.any { CONTENTS.matches(it.trim()) } }) {
            all = runCatching { NotesStructure.contentsLinks(PdfDocuments.pageTexts(document, inReadingOrder = true)) }.getOrDefault(emptyList())
        }
        val entries = all.filter { it.contentsPage !in pagesWithLinks }
        if (entries.isEmpty()) return own
        val placed = runCatching { placedLines(document, entries.flatMap { listOf(it.contentsPage, it.targetPage) }.toSet()) }
            .getOrDefault(emptyMap())
        return own + contentsLinks(entries, placed)
    }

    /** The contents entries placed on their pages: the entries in order, each on the next line that reads the same. */
    internal fun contentsLinks(entries: List<ContentsLink>, placed: Map<Int, List<PlacedLine>>): List<PdfLink> {
        val links = ArrayList<PdfLink>()
        val used = HashMap<Int, Int>() // Per contents page: the first line not yet taken.
        for (entry in entries) {
            val lines = placed[entry.contentsPage] ?: continue
            val key = NotesStructure.normalize(entry.line)
            if (key.isEmpty()) continue
            val from = used[entry.contentsPage] ?: 0
            val index = (from until lines.size).firstOrNull { sameLine(lines[it].key, key) } ?: continue
            used[entry.contentsPage] = index + 1
            val line = lines[index]
            val heading = entry.heading?.let { NotesStructure.normalize(it) }
            val targetTop = heading?.let { h -> placed[entry.targetPage]?.firstOrNull { sameLine(it.key, h) }?.top }
            links += PdfLink(
                page = entry.contentsPage,
                // The whole row of the entry, a little taller than the text, so it is easy to tap.
                left = (line.left - 0.02f).coerceAtLeast(0f),
                top = (line.top - (line.bottom - line.top) * 0.35f).coerceAtLeast(0f),
                right = (line.right + 0.02f).coerceAtMost(1f),
                bottom = (line.bottom + (line.bottom - line.top) * 0.35f).coerceAtMost(1f),
                targetPage = entry.targetPage,
                targetTop = targetTop,
            )
        }
        return links
    }

    /** One line holds the other: a contents line may be extracted with or without its dot leaders and page number. */
    private fun sameLine(placed: String, wanted: String): Boolean =
        placed == wanted || placed.startsWith("$wanted ") || wanted.startsWith("$placed ") && placed.length >= 4

    private fun annotationLinks(document: PDDocument): List<PdfLink> {
        val links = ArrayList<PdfLink>()
        document.pages.forEachIndexed { index, page ->
            if (page.rotation % 360 != 0) return@forEachIndexed
            val box = page.cropBox
            if (box.width <= 0f || box.height <= 0f) return@forEachIndexed
            for (annotation in runCatching { page.annotations }.getOrDefault(emptyList())) {
                val link = annotation as? PDAnnotationLink ?: continue
                val destination = runCatching { link.destination ?: (link.action as? PDActionGoTo)?.destination }.getOrNull() ?: continue
                val target = when (destination) {
                    is PDPageDestination -> destination
                    is PDNamedDestination -> runCatching { document.documentCatalog.findNamedDestinationPage(destination) }.getOrNull()
                    else -> null
                } ?: continue
                val targetIndex = target.page?.let { document.pages.indexOf(it) }?.takeIf { it >= 0 }
                    ?: target.retrievePageNumber().takeIf { it in 0 until document.numberOfPages }
                    ?: continue
                val rect = link.rectangle ?: continue
                links += PdfLink(
                    page = index,
                    left = ((rect.lowerLeftX - box.lowerLeftX) / box.width).coerceIn(0f, 1f),
                    top = ((box.upperRightY - rect.upperRightY) / box.height).coerceIn(0f, 1f),
                    right = ((rect.upperRightX - box.lowerLeftX) / box.width).coerceIn(0f, 1f),
                    bottom = ((box.upperRightY - rect.lowerLeftY) / box.height).coerceIn(0f, 1f),
                    targetPage = targetIndex,
                    targetTop = targetTop(target, document.getPage(targetIndex)),
                )
            }
        }
        return links.filter { it.right > it.left && it.bottom > it.top }
    }

    /** Where on its page a destination points, from the top (fraction of the height), if it says. */
    private fun targetTop(destination: PDPageDestination, page: PDPage): Float? {
        val top = when (destination) {
            is PDPageXYZDestination -> destination.top
            is PDPageFitWidthDestination -> destination.top
            is PDPageFitRectangleDestination -> destination.top
            else -> -1
        }
        val box = page.cropBox
        if (top < 0 || box.height <= 0f) return null
        return ((box.upperRightY - top) / box.height).coerceIn(0f, 1f)
    }

    /** The lines of text on [pages], each with where it is. */
    internal fun placedLines(document: PDDocument, pages: Set<Int>): Map<Int, List<PlacedLine>> =
        pages.filter { it in 0 until document.numberOfPages }.associateWith { index ->
            val page = document.getPage(index)
            val box = page.cropBox
            val turned = page.rotation % 180 != 0
            val width = if (turned) box.height else box.width
            val height = if (turned) box.width else box.height
            val stripper = WordStripper()
            // In reading order: otherwise a contents row's page number can come out joined to its title.
            stripper.sortByPosition = true
            stripper.startPage = index + 1
            stripper.endPage = index + 1
            stripper.getText(document)
            if (width <= 0f || height <= 0f) emptyList() else lines(stripper.words, width, height)
        }

    private class Word(val text: String, val left: Float, val right: Float, val baseline: Float, val height: Float)

    /** Collects each word the text extractor finds, with its position (in points, from the top left). */
    private class WordStripper : PDFTextStripper() {
        val words = ArrayList<Word>()

        override fun writeString(text: String?, textPositions: MutableList<TextPosition>?) {
            val positions = textPositions.orEmpty()
            if (text.isNullOrBlank() || positions.isEmpty()) return
            val height = positions.maxOf { maxOf(it.heightDir, it.fontSizeInPt * 0.7f) }
            words += Word(
                text = text,
                left = positions.minOf { it.xDirAdj },
                right = positions.maxOf { it.xDirAdj + it.widthDirAdj },
                baseline = positions.maxOf { it.yDirAdj },
                height = height,
            )
        }
    }

    /** Words on the same baseline make a line, read left to right. */
    private fun lines(words: List<Word>, width: Float, height: Float): List<PlacedLine> {
        val rows = ArrayList<MutableList<Word>>()
        for (word in words.sortedBy { it.baseline }) {
            val row = rows.lastOrNull()
            if (row != null && kotlin.math.abs(row.first().baseline - word.baseline) <= maxOf(2f, row.first().height * 0.5f)) {
                row += word
            } else {
                rows += mutableListOf(word)
            }
        }
        return rows.map { row ->
            val sorted = row.sortedBy { it.left }
            val top = row.minOf { it.baseline - it.height }
            val bottom = row.maxOf { it.baseline + it.height * 0.25f }
            PlacedLine(
                text = sorted.joinToString(" ") { it.text },
                left = (sorted.first().left / width).coerceIn(0f, 1f),
                top = (top / height).coerceIn(0f, 1f),
                right = (sorted.maxOf { it.right } / width).coerceIn(0f, 1f),
                bottom = (bottom / height).coerceIn(0f, 1f),
            )
        }
    }
}
