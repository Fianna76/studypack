package io.github.fianna76.studypack.quiz

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

// Wire format of `.studypack.json` (schemaVersion 1). Every field is optional here so that a
// missing field becomes a clear validation error naming the question, not a decoding failure.

@Serializable
internal data class PackFileDto(
    val format: String? = null,
    val schemaVersion: Int? = null,
    val pack: PackInfoDto? = null,
    val topics: List<TopicDto>? = null,
    val questions: List<QuestionDto>? = null,
    /** Read leniently by [Diagrams.read], so a bad diagram never refuses the pack. */
    val diagrams: JsonElement? = null,
    /** Read leniently by [Memorise.read]. */
    val memorise: JsonElement? = null,
)

@Serializable
internal data class PackInfoDto(
    val id: String? = null,
    val title: String? = null,
    val moduleCode: String? = null,
    val moduleName: String? = null,
    val version: String? = null,
    val created: String? = null,
    val description: String? = null,
    val notes: List<String>? = null,
)

@Serializable
internal data class TopicDto(
    val id: String? = null,
    val name: String? = null,
    val description: String? = null,
)

@Serializable
internal data class QuestionDto(
    val id: String? = null,
    val topic: String? = null,
    val type: String? = null,
    val difficulty: Int? = null,
    val prompt: String? = null,
    val correct: String? = null,
    val distractors: List<String>? = null,
    val explanation: String? = null,
    val modelAnswer: String? = null,
    val sayIt: String? = null,
    val variantGroup: String? = null,
    val source: String? = null,
    val tags: List<String>? = null,
    // Diagrams: read leniently, so a mistake here is a warning and the question still imports.
    val diagram: JsonElement? = null,
    val diagramView: JsonElement? = null,
    val optionDiagrams: JsonElement? = null,
    val optionCaptions: JsonElement? = null,
    /** The memorisation item this question tests. */
    val memorise: String? = null,
    /** Why each distractor is wrong, in the order of `distractors`. */
    val distractorWhy: List<String>? = null,
    /** What the question asks: recall, understand, apply or process. */
    val level: String? = null,
)
