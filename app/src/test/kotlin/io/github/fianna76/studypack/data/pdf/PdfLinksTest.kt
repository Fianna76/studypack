package io.github.fianna76.studypack.data.pdf

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageXYZDestination
import io.github.fianna76.studypack.testing.TestPdfs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File

/** Tappable contents entries and internal links in the notes viewer, on real PDFs through PdfBox. */
@RunWith(AndroidJUnit4::class)
class PdfLinksTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val pdfs by lazy { PdfDocuments(context) }

    private fun sample(name: String): File {
        val file = File(tmp.root, name)
        context.assets.open("sample/DEMO101-circuits-overview.pdf").use { input -> file.outputStream().use { input.copyTo(it) } }
        return file
    }

    @Test
    fun theBundledSamplesOwnContentsLinksLeadToTheirSections() {
        val file = sample("sample.pdf")
        val extracted = pdfs.extract(file)
        val sections = NotesBook.from(extracted).chapters.drop(1)
        val links = pdfs.links(file, extracted.pages)

        // The sample's contents page has its own links (title and page number of each entry), to each section's page.
        assertTrue(links.isNotEmpty())
        assertTrue(links.all { it.page == 1 && it.left < it.right && it.top < it.bottom })
        assertEquals(sections.map { it.firstPage }.toSet(), links.map { it.targetPage }.toSet())
    }

    @Test
    fun contentsEntriesBecomeLinksWhenThePdfHasNone() {
        // The sample without its link annotations: the entries are found in the contents page's text.
        val file = sample("plain.pdf")
        PDDocument.load(file).use { document ->
            document.pages.forEach { page -> page.annotations = page.annotations.filterNot { it is PDAnnotationLink } }
            document.save(file)
        }
        val extracted = pdfs.extract(file)
        val sections = NotesBook.from(extracted).chapters.drop(1)
        val links = pdfs.links(file, extracted.pages)

        // One per section (Sources included), all on the contents page, in order, each to its section's first page.
        assertEquals(sections.size, links.size)
        assertTrue(links.all { it.page == 1 })
        assertEquals(sections.map { it.firstPage }, links.map { it.targetPage })
        // Entries are rows going down the page, and each scrolls to its heading.
        assertEquals(links.sortedBy { it.top }, links)
        links.forEach { link ->
            assertTrue(link.left < link.right && link.top < link.bottom)
            assertTrue(link.bottom - link.top < 0.1f)
            assertNotNull(link.targetTop)
        }
    }

    @Test
    fun aPdfsOwnInternalLinksAreUsed() {
        val file = TestPdfs.write(
            context,
            File(tmp.root, "linked.pdf"),
            listOf(listOf("Contents", "Go to the end"), listOf("Filler"), listOf("The end")),
        )
        PDDocument.load(file).use { document ->
            val link = PDAnnotationLink().apply {
                rectangle = PDRectangle(72f, 600f, 300f, 20f)
                destination = PDPageXYZDestination().apply {
                    page = document.getPage(2)
                    top = 396
                }
            }
            document.getPage(0).annotations.add(link)
            document.save(file)
        }
        val links = pdfs.links(file, pdfs.extract(file).pages)
        assertEquals(1, links.size)
        val link = links.single()
        assertEquals(0, link.page)
        assertEquals(2, link.targetPage)
        // Letter size is 612 × 792 points.
        assertEquals(72f / 612f, link.left, 0.001f)
        assertEquals((792f - 620f) / 792f, link.top, 0.001f)
        assertEquals(0.5f, link.targetTop!!, 0.001f)
    }

    @Test
    fun noContentsNoLinks() {
        val file = TestPdfs.write(context, File(tmp.root, "plain.pdf"), listOf(listOf("Just text"), listOf("More text")))
        assertEquals(emptyList<PdfLink>(), pdfs.links(file, pdfs.extract(file).pages))
    }
}
