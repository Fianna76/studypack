package io.github.fianna76.studypack.game

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The Android engine must behave exactly like the desktop one: it replays the scripted game the desktop tests wrote
 * (game/fixtures/scenario.json) and compares the public state after every step.
 */
class GameEngineTest {

    private val fixture: JsonObject by lazy {
        val file = listOf(File("../game/fixtures/scenario.json"), File("game/fixtures/scenario.json")).first { it.isFile }
        Json.parseToJsonElement(file.readText()).jsonObject
    }

    private fun questions() = fixture.getValue("questions").jsonArray.map { q ->
        val o = q.jsonObject
        GameQuestion(
            prompt = o.getValue("prompt").jsonPrimitive.content,
            options = o.getValue("options").jsonArray.map { it.jsonPrimitive.content },
            correct = o.getValue("correct").jsonPrimitive.int,
            explanation = o.getValue("explanation").jsonPrimitive.content,
            sayIt = (o["sayIt"] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull,
            topic = o.getValue("topic").jsonPrimitive.content,
        )
    }

    @Test
    fun replaysTheDesktopScenarioStateForState() {
        val engine = GameEngine(fixture.getValue("title").jsonPrimitive.content, questions(), fixture.getValue("durationMs").jsonPrimitive.long)
        val steps = fixture.getValue("steps").jsonArray
        steps.forEachIndexed { i, element ->
            val step = element.jsonObject
            val op = step.getValue("step").jsonArray
            val args = op.drop(1).map { it.jsonPrimitive }
            val now = step.getValue("now").jsonPrimitive.long
            val result: Any? = when (op[0].jsonPrimitive.content) {
                "join" -> engine.join(args[0].content, args[1].content)
                "start" -> engine.start(args[0].long).let { null }
                "control" -> engine.control(args[0].content, args[1].content, args[2].takeIf { it !is JsonNull }?.content, args[3].long)
                "answer" -> engine.answer(args[0].content, args[1].int, args[2].int, args[3].long)
                "reveal" -> engine.reveal(args[0].long).let { null }
                "next" -> engine.next(args[0].long).let { null }
                "remove" -> engine.remove(args[0].content).let { null }
                "finish" -> engine.finish(args[0].long).let { null }
                "state" -> null
                else -> error("unknown step ${op[0]}")
            }
            val expected = step.getValue("result")
            when (result) {
                is String -> assertEquals("step $i result", expected.jsonPrimitive.content, result)
                is Boolean -> assertEquals("step $i result", expected.jsonPrimitive.booleanOrNull, result)
                else -> assertEquals("step $i result", JsonNull, expected)
            }
            assertEquals("state after step $i ($op)", step.getValue("state"), engine.publicState(now))
        }
    }

    @Test
    fun theOpenQuestionHidesTheAnswer() {
        val engine = GameEngine("T", questions(), 10_000)
        engine.join("a", "A")
        engine.start(0)
        assertFalse(engine.publicState(0).toString().contains("\"correct\""))
        assertTrue(engine.answer("a", 0, 1, 100))
        assertTrue(engine.shouldReveal(100))
        engine.reveal(100)
        assertEquals(1, engine.publicState(100).getValue("reveal").jsonObject.getValue("correct").jsonPrimitive.int)
    }

    @Test
    fun theFirstPlayerHostsAndHandsOver() {
        val engine = GameEngine("T", questions())
        assertEquals(30_000L, engine.durationMs)
        engine.join("a", "Ann")
        engine.join("b", "Bob")
        assertEquals("a", engine.hostId)
        assertFalse(engine.control("b", "start", null, 0))
        assertTrue(engine.control("a", "start", null, 0))
        assertTrue(engine.control("a", "reveal", null, 1_000))
        assertEquals(30_000L, engine.nextInMs(1_000))
        assertTrue(engine.shouldAdvance(31_000))
        assertTrue(engine.control("a", "transfer", "b", 2_000))
        assertFalse(engine.control("a", "next", null, 2_000))
        engine.remove("b")
        assertEquals("a", engine.hostId)
    }

    @Test
    fun aPlayerCanLeaveAndTheHostMovesOn() {
        val engine = GameEngine("T", questions())
        engine.join("a", "Ann")
        engine.join("b", "Bob")
        assertTrue(engine.control("a", "leave", null, 0))
        assertEquals(1, engine.playerCount)
        assertEquals("b", engine.hostId)
        assertFalse(engine.control("a", "leave", null, 0))
    }

    @Test
    fun anotherQuizOpensInTheSameLobby() {
        val engine = GameEngine("First", questions(), 20_000)
        engine.join("a", "Ann")
        engine.join("b", "Bob")
        engine.start(0)
        engine.answer("a", 0, questions()[0].correct, 1_000)
        engine.finish(2_000)
        assertEquals(GamePhase.END, engine.phase)
        engine.load("Second", questions().take(1))
        val state = PublicState.from(engine.publicState(3_000))
        assertEquals("Second", state.title)
        assertEquals("lobby", state.phase)
        assertEquals(1, state.total)
        assertEquals(20_000L, state.durationMs)
        assertEquals("a", state.hostId)
        // Everyone is still in, scores back to zero.
        assertEquals(listOf("Ann", "Bob"), state.players.map { it.name })
        assertTrue(state.leaderboard.all { it.score == 0 })
        assertTrue(engine.control("a", "start", null, 4_000))
        assertEquals(GamePhase.QUESTION, engine.phase)
    }

    @Test
    fun namesAndPoints() {
        val engine = GameEngine("T", questions())
        assertEquals("Sam OBrien", engine.join("a", "  Sam\n  O\u0007Brien  "))
        assertEquals("sam obrien 2", engine.join("b", "sam obrien"))
        assertEquals("Player 3", engine.join("c", ""))
        assertEquals(1000, GameEngine.pointsFor(0, 20_000, 1))
        assertEquals(500, GameEngine.pointsFor(20_000, 20_000, 1))
        assertEquals(1500, GameEngine.pointsFor(0, 20_000, 20))
        val state = PublicState.from(engine.publicState(0))
        assertEquals(listOf("Sam OBrien", "sam obrien 2", "Player 3"), state.players.map { it.name })
        assertTrue(state.players.none { it.answered })
        assertEquals("lobby", state.phase)
        assertEquals(1, state.leaderboard.first().rank)
    }
}
