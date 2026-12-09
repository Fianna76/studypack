package io.github.fianna76.studypack.game

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * The game's public state as players receive it ([GameEngine.publicState]). The host screen reads the same, so what
 * it shows always matches the phones.
 */
@Serializable
data class PublicState(
    val v: Int,
    val title: String,
    val phase: String,
    val q: Int,
    val total: Int,
    val durationMs: Long,
    val remainingMs: Long,
    val nextInMs: Long = 0,
    /** The host is holding the reveal or leaderboard for discussion. */
    val held: Boolean = false,
    val hostId: String? = null,
    val players: List<Player>,
    val question: Question? = null,
    val reveal: Reveal? = null,
    val leaderboard: List<Ranked>,
    val summary: Summary? = null,
) {
    @Serializable
    data class Player(val id: String, val name: String, val score: Int, val answered: Boolean)

    @Serializable
    data class Question(val prompt: String, val options: List<String>, val topic: String)

    @Serializable
    data class Reveal(
        val correct: Int,
        val counts: List<Int>,
        val groupChoice: Int? = null,
        val groupRight: Boolean,
        val rightCount: Int,
        val answeredCount: Int,
        val explanation: String,
        val sayIt: String? = null,
        val answers: Map<String, Int>,
        val points: Map<String, Int>,
        val streaks: Map<String, Int>,
    )

    @Serializable
    data class Ranked(val id: String, val name: String, val score: Int, val rank: Int)

    @Serializable
    data class Summary(val groupRightCount: Int, val questions: List<SummaryQuestion>)

    @Serializable
    data class SummaryQuestion(
        val prompt: String,
        val topic: String = "",
        val options: List<String> = emptyList(),
        val correctIndex: Int = 0,
        val correct: String,
        val counts: List<Int> = emptyList(),
        val groupChoice: Int? = null,
        val groupRight: Boolean,
        val rightCount: Int,
        val answeredCount: Int,
        val explanation: String = "",
        val sayIt: String? = null,
        val answers: Map<String, Int> = emptyMap(),
    )

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun from(state: JsonObject): PublicState = json.decodeFromJsonElement(serializer(), state)
    }
}
