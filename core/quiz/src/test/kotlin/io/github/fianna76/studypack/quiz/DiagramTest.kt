package io.github.fianna76.studypack.quiz

import io.github.fianna76.studypack.quiz.TestPacks.text
import io.github.fianna76.studypack.quiz.TestPacks.with
import io.github.fianna76.studypack.quiz.TestPacks.withQuestion
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DiagramTest {

    private fun json(text: String): JsonElement = Json.parseToJsonElement(text)

    private val blocks = json(
        """
        {"id": "chain", "title": "Signal chain", "alt": "Input to amplifier to filter.",
         "frame": {"type": "canvas", "w": 300, "h": 100},
         "elements": [
           {"type": "box", "id": "amp", "at": [60, 50], "w": 80, "h": 40, "label": "Amp\nG = 10"},
           {"type": "box", "id": "lpf", "at": [200, 50], "label": "LPF"},
           {"type": "arrow", "id": "link", "from": "amp", "to": "lpf", "label": "v₁"},
           {"type": "text", "id": "note", "at": [150, 90], "text": "gain stage"}
         ]}
        """,
    )

    private val plot = json(
        """
        {"id": "pz", "title": "Poles", "alt": "Unit circle with a pole at 0.9.",
         "frame": {"type": "axes", "x": [-1.5, 1.5], "y": [-1.5, 1.5], "equal": true, "w": 300, "ticks": [0.5, 0.5]},
         "elements": [
           {"type": "circle", "at": [0, 0], "r": 1, "color": "grey", "dash": true},
           {"type": "point", "id": "p", "at": [0.9, 0], "marker": "x", "color": "red", "label": "p"}
         ]}
        """,
    )

    private fun read(element: JsonElement): Pair<Diagram?, List<String>> {
        val problems = ArrayList<String>()
        return Diagrams.read(element, problems) to problems
    }

    private fun packWith(diagrams: List<JsonElement>, vararg fields: Pair<String, JsonElement>): JsonObject {
        var pack = TestPacks.pack().with("diagrams", JsonArray(diagrams))
        fields.forEach { (k, v) -> pack = pack.withQuestion(0, k, v) }
        return pack
    }

    private val card = json(
        """
        {"id": "card", "title": "A card", "alt": "A painted card.",
         "frame": {"type": "canvas", "w": 160, "h": 320},
         "elements": [
           {"type": "image", "id": "art", "at": [80, 160], "w": 160, "h": 320, "src": "data:image/png;base64,PNG"},
           {"type": "image", "at": [80, 160], "w": 160, "h": 320, "src": "https://example.com/card.jpg"},
           {"type": "image", "at": [80, 160], "src": "data:image/png;base64,PNG"}
         ]}
        """.replace("PNG", "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=="),
    )

    @Test
    fun readsEmbeddedImagesAndRefusesLinksOrMissingSizes() {
        val (diagram, problems) = read(card)
        assertEquals(listOf("image"), diagram!!.elements.map { it.type })
        assertEquals(2, problems.size)
        assertTrue(problems.toString(), problems[0].contains("data:image"))
        assertTrue(problems.toString(), problems[1].contains("\"w\""))
        assertTrue(Diagrams.imageBytes(diagram.elements[0].src)!!.size > 8)
    }

    @Test
    fun imagesBecomeImageShapesAndMaskedOnesAQuestionMark() {
        val (diagram, _) = read(card)
        val plain = DiagramScene.layout(diagram!!).shapes
        val image = plain.single() as DiagramScene.Image
        assertEquals(DiagramScene.Rect(0.0, 0.0, 160.0, 320.0), image.rect)
        val masked = DiagramScene.layout(Diagrams.apply(diagram, DiagramView("card", mask = listOf("art")))).shapes
        assertTrue(masked.none { it is DiagramScene.Image })
        assertEquals(Diagrams.MASK, masked.filterIsInstance<DiagramScene.Label>().single().text)
    }

    @Test
    fun readsADiagramWithItsElements() {
        val (diagram, problems) = read(blocks)
        assertNotNull(diagram)
        assertTrue(problems.toString(), problems.isEmpty())
        assertEquals("chain", diagram!!.id)
        assertEquals(4, diagram.elements.size)
        assertEquals(DiagramElement.End.Box("amp"), diagram.elements[2].fromEnd)
        assertEquals(DiagramElement.End.Point(0.0, 1.5), diagram.elements[2].copy(from = json("[0, 1.5]")).fromEnd)
    }

    @Test
    fun badElementsAreLeftOutNotFatal() {
        val bad = json(
            """
            {"id": "x", "title": "t", "alt": "a", "frame": {"type": "canvas", "w": 100, "h": 100},
             "elements": [
               {"type": "box", "id": "a", "at": [10, 10]},
               {"type": "arrow", "from": "a", "to": "missing"},
               {"type": "hexagon", "at": [1, 1]},
               {"type": "point", "at": [5, 5], "color": "pink"}
             ]}
            """,
        )
        val (diagram, problems) = read(bad)
        assertEquals(listOf("box", "point"), diagram!!.elements.map { it.type })
        assertNull("Unknown colours fall back to ink", diagram.elements[1].color)
        assertEquals(3, problems.size)
    }

    @Test
    fun unusableDiagramsAreNull() {
        assertNull(read(json("""{"id": "x", "title": "t", "alt": "a", "frame": {"type": "axes", "x": [1, 0], "y": [0, 1]}, "elements": [{"type": "point", "at": [0, 0]}]}""")).first)
        assertNull(read(json("""{"title": "t", "frame": {"type": "canvas", "w": 1, "h": 1}, "elements": []}""")).first)
        assertNull(read(json("""{"id": "x", "title": "t", "frame": {"type": "canvas", "w": 1, "h": 1}, "elements": []}""")).first)
    }

    @Test
    fun packWithDiagramsParsesAndAttachesThemToQuestions() {
        val pack = packWith(listOf(blocks), "diagram" to JsonPrimitive("chain"), "diagramView" to json("""{"highlight": ["amp"]}"""))
        val result = PackParser.parse(pack.text())
        val parsed = checkNotNull(result.pack) { result.issues.toString() }
        assertTrue(result.warnings.toString(), result.warnings.isEmpty())
        assertEquals(listOf("chain"), parsed.diagrams.map { it.id })
        val q = parsed.questions[0]
        assertEquals(DiagramView("chain", highlight = listOf("amp")), q.diagrams!!.prompt)
        assertNull(parsed.questions[1].diagrams)
    }

    @Test
    fun diagramProblemsAreWarningsAndNeverRefuseThePack() {
        val pack = packWith(
            listOf(blocks, JsonPrimitive("not a diagram"), blocks),
            "diagram" to JsonPrimitive("nope"),
        ).withQuestion(1, "optionDiagrams", json("""["chain", "chain"]"""))
            .withQuestion(2, "diagram", json("""{"id": "chain"}"""))
            .withQuestion(3, "diagram", JsonPrimitive("chain"))
            .withQuestion(3, "diagramView", json("""{"highlight": ["ghost"]}"""))
        val result = PackParser.parse(pack.text())
        val parsed = checkNotNull(result.pack) { result.errors.toString() }
        val warnings = result.warnings.joinToString("\n") { it.message }
        assertTrue(warnings, warnings.contains("appears more than once"))
        assertTrue(warnings, warnings.contains("diagram \"nope\" is not in \"diagrams\""))
        assertTrue(warnings, warnings.contains("needs 4 entries"))
        assertTrue(warnings, warnings.contains("\"diagram\" must be a diagram id"))
        assertTrue(warnings, warnings.contains("no element with id \"ghost\""))
        assertNull(parsed.questions[0].diagrams)
        assertNull(parsed.questions[1].diagrams)
        assertNull(parsed.questions[2].diagrams)
        // An unknown element ID is only a warning: the diagram is still shown.
        assertEquals("chain", parsed.questions[3].diagrams!!.prompt!!.diagram)
    }

    @Test
    fun wrongTypeForDiagramsIsAWarning() {
        val result = PackParser.parse(TestPacks.pack().with("diagrams", JsonPrimitive(3)).text())
        assertNotNull(result.pack)
        assertTrue(result.warnings.any { it.field == "diagrams" })
    }

    @Test
    fun optionDiagramsAcceptIdsAndViews() {
        val pack = packWith(
            listOf(blocks),
            "optionDiagrams" to json(
                """["chain", {"diagram": "chain", "hide": ["note"]}, {"diagram": "chain", "patch": {"amp": {"label": "Amp\nG = 100"}}},
                    {"diagram": "chain", "mask": ["amp"]}]""",
            ),
            "optionCaptions" to JsonPrimitive(false),
        )
        val result = PackParser.parse(pack.text())
        val q = checkNotNull(result.pack) { result.issues.toString() }.questions[0]
        assertTrue(result.warnings.toString(), result.warnings.isEmpty())
        assertTrue(q.hasDiagramOptions)
        val diagrams = q.diagrams!!
        assertFalse(diagrams.optionCaptions)
        val resolved = diagrams.resolve { id -> result.pack!!.diagrams.find { it.id == id } }!!
        assertEquals(4, resolved.options!!.size)
        assertEquals(4, resolved.options[0].elements.size)
        assertEquals(3, resolved.options[1].elements.size)
        assertEquals("Amp\nG = 100", resolved.options[2].elements[0].label)
        assertEquals(Diagrams.MASK, resolved.options[3].elements[0].label)
    }

    @Test
    fun patchThatBreaksAnElementDropsTheOptionDiagrams() {
        val pack = packWith(
            listOf(blocks),
            "optionDiagrams" to json("""["chain", "chain", "chain", {"diagram": "chain", "patch": {"link": {"to": "nowhere"}}}]"""),
        )
        val result = PackParser.parse(pack.text())
        assertNull(result.pack!!.questions[0].diagrams)
        assertTrue(result.warnings.joinToString { it.message }.contains("shown as text"))
    }

    @Test
    fun viewsHighlightHideAndMask() {
        val diagram = read(blocks).first!!
        val highlighted = Diagrams.apply(diagram, DiagramView("chain", highlight = listOf("lpf")))
        assertEquals(listOf(Emphasis.DIM, Emphasis.HIGHLIGHT, Emphasis.DIM, Emphasis.DIM), highlighted.elements.map { it.emphasis })

        // Hiding a box takes the arrows joined to it with it.
        val hidden = Diagrams.apply(diagram, DiagramView("chain", hide = listOf("lpf")))
        assertEquals(listOf("amp", "note"), hidden.elements.map { it.id })

        val masked = Diagrams.apply(diagram, DiagramView("chain", mask = listOf("note", "link"), alt = "Hidden"))
        assertEquals("?", masked.elements[3].text)
        assertEquals("?", masked.elements[2].label)
        assertEquals("Hidden", masked.alt)

        assertEquals(diagram, Diagrams.apply(diagram, DiagramView("chain")))
    }

    @Test
    fun storedFormRoundTrips() {
        val diagram = read(plot).first!!
        assertEquals(diagram, Diagrams.decode(Diagrams.encode(diagram)))
        val q = QuestionDiagrams(DiagramView("pz", highlight = listOf("p")), listOf(DiagramView("pz")), optionCaptions = false)
        assertEquals(q, Diagrams.decodeQuestion(Diagrams.encode(q)))
        assertNull(Diagrams.decodeQuestion("{broken"))
    }

    @Test
    fun resolveFailsWhenADiagramIsMissing() {
        val q = QuestionDiagrams(DiagramView("gone"))
        assertNull(q.resolve { null })
    }

    @Test
    fun canvasLayoutKeepsPointsAndStopsArrowsAtBoxEdges() {
        val scene = DiagramScene.layout(read(blocks).first!!)
        assertEquals(300.0, scene.width, 0.0)
        assertEquals(100.0, scene.height, 0.0)
        assertNull(scene.plot)
        val boxes = scene.shapes.filterIsInstance<DiagramScene.Box>()
        assertEquals(DiagramScene.Rect(20.0, 30.0, 80.0, 40.0), boxes[0].rect)
        val arrow = scene.shapes.filterIsInstance<DiagramScene.Poly>().first { !it.closed }
        // From the right edge of "amp" (x = 100) to the left edge of "lpf" (default width 80: x = 160).
        assertEquals(100.0, arrow.points[0].x, 1e-9)
        assertEquals(160.0, arrow.points[1].x, 1e-9)
        val labels = scene.shapes.filterIsInstance<DiagramScene.Label>().map { it.text }
        assertEquals(listOf("Amp", "G = 10", "LPF", "v₁", "gain stage"), labels)
    }

    @Test
    fun axesLayoutMapsDataToThePlot() {
        val scene = DiagramScene.layout(read(plot).first!!)
        val plot = scene.plot!!
        // Equal scale: the plot is as tall as it is wide.
        assertEquals(plot.width, plot.height, 1e-9)
        val circle = scene.shapes.filterIsInstance<DiagramScene.Circle>().first { it.dash }
        assertEquals(plot.left + plot.width / 2, circle.center.x, 1e-9)
        assertEquals(plot.width / 3, circle.r, 1e-9)
        assertTrue(circle.clipped)
        val ticks = scene.shapes.filterIsInstance<DiagramScene.Label>().filter { it.color == DiagramColor.TICK }.map { it.text }
        assertTrue(ticks.toString(), ticks.containsAll(listOf("−1.5", "−1", "0.5", "1.5")))
    }

    @Test
    fun ticksAreRound() {
        assertEquals(listOf(0.0, 1.0, 2.0, 3.0, 4.0, 5.0), DiagramScene.ticks(0.0, 5.0))
        assertEquals(listOf(0.0, 0.5, 1.0), DiagramScene.ticks(0.0, 1.1, 0.5))
        assertEquals("−0.25", DiagramScene.tickLabel(-0.25))
        assertEquals("3", DiagramScene.tickLabel(3.0))
    }

    @Test
    fun samplePackDiagramsAllDraw() {
        val file = File("../../app/src/main/assets/sample/demo.studypack.json")
        val result = PackParser.parse(file.readBytes())
        val pack = checkNotNull(result.pack) { result.issues.toString() }
        assertTrue(result.warnings.joinToString("\n") { it.message }, result.warnings.isEmpty())
        val byId = pack.diagrams.associateBy { it.id }
        val withDiagrams = pack.questions.filter { it.diagrams != null }
        // Three written questions, and two generated from the memorisation items that draw a diagram.
        assertEquals(3, withDiagrams.count { it.memoriseId == null })
        assertEquals(2, withDiagrams.count { it.memoriseId != null })
        withDiagrams.forEach { q ->
            val resolved = assertNotNull(q.diagrams!!.resolve(byId::get))
            (listOfNotNull(resolved.prompt) + resolved.options.orEmpty()).forEach { DiagramScene.layout(it) }
        }
    }

    private fun <T> assertNotNull(value: T?): T {
        org.junit.Assert.assertNotNull(value)
        return value!!
    }
}
