/*
 * Adapted from ShinKu (https://github.com/Harrys-HQ/ShinKu), Copyright (c) ShinKu contributors.
 * Licensed under the Apache License, Version 2.0.
 */
package tachiyomi.domain.ai

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import tachiyomi.domain.manga.model.MetadataField

/** The metadata of one series, as currently shown to the user. */
data class MangaMetadataSnapshot(
    val title: String,
    val author: String?,
    val artist: String?,
    val description: String?,
    val genres: List<String>,
    val status: Long,
)

/**
 * An AI-proposed correction set. A field is null when the model did not
 * propose a change for it (or proposed the value the series already has) —
 * null always means "leave it alone". Nothing in here is applied anywhere
 * by this class; the caller shows the proposal to the user and applies only
 * the fields they approve.
 */
data class MangaMetadataProposal(
    val title: String? = null,
    val author: String? = null,
    val artist: String? = null,
    val description: String? = null,
    val genres: List<String>? = null,
    val status: Long? = null,
) {
    val isEmpty: Boolean
        get() = fields().isEmpty()

    fun fields(): Set<MetadataField> = buildSet {
        if (title != null) add(MetadataField.TITLE)
        if (author != null) add(MetadataField.AUTHOR)
        if (artist != null) add(MetadataField.ARTIST)
        if (description != null) add(MetadataField.DESCRIPTION)
        if (genres != null) add(MetadataField.GENRE)
        if (status != null) add(MetadataField.STATUS)
    }
}

/** The outcome of an [AiMetadataFixer.propose] request. */
sealed interface MetadataFixResult {
    /** The model answered; [proposal] is empty when it suggested no change. */
    data class Success(val proposal: MangaMetadataProposal) : MetadataFixResult

    /** The request did not answer within the fix deadline; nothing was applied. */
    data object TimedOut : MetadataFixResult

    /**
     * AI is unavailable or the request failed; nothing was applied.
     * [message] carries the underlying failure's own description (e.g. the
     * Gemini API error) so the UI can show the real reason instead of
     * mistaking a failure for an empty proposal; null when the failure has
     * no description of its own (AI simply unavailable).
     */
    data class Failed(val message: String?) : MetadataFixResult
}

const val METADATA_FIX_INSTRUCTIONS = """
You are a manga librarian. Correct and complete the metadata for the supplied series using your knowledge of it.

Return ONLY a JSON object with any of these fields:
- "title": the corrected or canonical title
- "author": the author's name
- "artist": the artist's name
- "description": a high-quality, professional, engaging summary in English
- "genres": an array of relevant genre tags (e.g. ["Action", "Psychological"])
- "status": one of "ONGOING", "COMPLETED", "LICENSED", "PUBLISHING_FINISHED", "CANCELLED", "ON_HIATUS", "UNKNOWN"

Include a field ONLY when you are confident it corrects or completes the current value. Omit fields that are already correct. No extra text.
"""

/**
 * "Fix with AI": proposes corrected series metadata through the consent
 * gate. The current values travel as the required
 * [RemoteAiContext.SERIES_DETAILS] section, so they are sanitized before
 * the consent preview and only sent when the user opts that category in.
 *
 * The result is a PROPOSAL ONLY. Unlike ShinKu's version — which wrote the
 * enriched description and tags straight into the series after consent —
 * this class never writes anything; approval per field happens in the UI
 * before any value is applied.
 */
@Inject
@SingleIn(AppScope::class)
class AiMetadataFixer(
    private val engine: CloudGeminiEngine,
) {

    val isAvailable: Boolean
        get() = engine.isAvailable

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun buildPrompt(current: MangaMetadataSnapshot): RemoteAiPrompt {
        val details = buildString {
            appendLine("Title: ${current.title}")
            appendLine("Author: ${current.author.orEmpty()}")
            appendLine("Artist: ${current.artist.orEmpty()}")
            appendLine("Status: ${statusName(current.status)}")
            appendLine("Genres: ${current.genres.joinToString(", ")}")
            append("Description: ${current.description.orEmpty()}")
        }
        return RemoteAiPrompt(
            instructions = METADATA_FIX_INSTRUCTIONS.trim(),
            sections = mapOf(RemoteAiContext.SERIES_DETAILS to details),
            required = setOf(RemoteAiContext.SERIES_DETAILS),
        )
    }

    /**
     * Parses a model answer into a proposal, relative to [current]: fields
     * that are blank, unparseable, or equal to what the series already has
     * are dropped. Malformed answers yield an empty proposal.
     */
    fun parseProposal(text: String, current: MangaMetadataSnapshot): MangaMetadataProposal {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}') + 1
        if (start == -1 || end <= start) return MangaMetadataProposal()
        val root = try {
            json.parseToJsonElement(text.substring(start, end)) as? JsonObject
        } catch (e: Exception) {
            null
        } ?: return MangaMetadataProposal()

        // Strict element-level validation, mirroring VibeSearch.parseTitles:
        // a field that is present but holds the wrong JSON type (a number
        // where a name belongs, a non-string genre, ...) makes the whole
        // answer malformed. The lenient typed decode used before silently
        // coerced such values into plausible-looking strings.
        var malformed = false

        fun stringField(name: String): String? {
            val element = root[name] ?: return null
            if (element is JsonNull) return null
            val primitive = element as? JsonPrimitive
            if (primitive?.isString != true) {
                malformed = true
                return null
            }
            return primitive.content
        }

        val rawGenres: List<String>? = when (val element = root["genres"]) {
            null, JsonNull -> null
            is JsonArray -> {
                if (element.any { (it as? JsonPrimitive)?.isString != true }) {
                    malformed = true
                    null
                } else {
                    element.map { (it as JsonPrimitive).content }
                }
            }
            else -> {
                malformed = true
                null
            }
        }

        val rawTitle = stringField("title")
        val rawAuthor = stringField("author")
        val rawArtist = stringField("artist")
        val rawDescription = stringField("description")
        val rawStatus = stringField("status")
        if (malformed) return MangaMetadataProposal()

        return MangaMetadataProposal(
            title = rawTitle.clean()?.takeUnless { it == current.title.trim() },
            author = rawAuthor.clean()?.takeUnless { it == current.author?.trim() },
            artist = rawArtist.clean()?.takeUnless { it == current.artist?.trim() },
            description = rawDescription.clean()
                ?.take(MAX_DESCRIPTION_LENGTH)
                ?.takeUnless { it == current.description?.trim() },
            genres = rawGenres
                ?.mapNotNull { it.clean() }
                ?.distinct()
                ?.take(MAX_GENRES)
                // An empty cleaned list proposes nothing; it must not
                // surface as a "clear all genres" change.
                ?.takeIf { it.isNotEmpty() }
                ?.takeUnless { it == current.genres },
            status = rawStatus?.let { parseStatus(it) }
                ?.takeUnless { it == current.status },
        )
    }

    /**
     * Asks the AI for a proposal for [current]: [MetadataFixResult.Success]
     * with the parsed proposal (empty when the answer holds no usable
     * change), [MetadataFixResult.Failed] when AI is unavailable or the
     * engine fails, and [MetadataFixResult.TimedOut] when the request
     * does not answer within [PROPOSE_TIMEOUT_MS]. The deadline covers
     * only the network phase — the time the user spends on the consent
     * prompt does not count against it — and when it fires, the
     * underlying HTTP call is cancelled rather than left running.
     * Throws [AiConsentDeclined] when the user declines the consent
     * prompt — in that case nothing was sent.
     */
    suspend fun propose(current: MangaMetadataSnapshot, authorize: AuthorizeAiContext): MetadataFixResult {
        if (!engine.isAvailable) return MetadataFixResult.Failed(null)
        return try {
            val text = sendApprovedAiContext(
                destination = GEMINI_DESTINATION,
                prompt = buildPrompt(current),
                authorize = authorize,
                send = { rendered ->
                    withTimeout(PROPOSE_TIMEOUT_MS) { engine.generateText(rendered).getOrThrow() }
                },
            )
            MetadataFixResult.Success(parseProposal(text, current))
        } catch (e: TimeoutCancellationException) {
            MetadataFixResult.TimedOut
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            MetadataFixResult.Failed(e.message)
        }
    }

    private fun String?.clean(): String? = this?.trim()?.takeIf { it.isNotEmpty() }

    private fun parseStatus(raw: String): Long? = when (raw.trim().uppercase().replace(' ', '_')) {
        "ONGOING" -> SManga.ONGOING.toLong()
        "COMPLETED" -> SManga.COMPLETED.toLong()
        "LICENSED" -> SManga.LICENSED.toLong()
        "PUBLISHING_FINISHED" -> SManga.PUBLISHING_FINISHED.toLong()
        "CANCELLED", "CANCELED" -> SManga.CANCELLED.toLong()
        "ON_HIATUS", "HIATUS" -> SManga.ON_HIATUS.toLong()
        "UNKNOWN" -> SManga.UNKNOWN.toLong()
        else -> raw.trim().toLongOrNull()?.takeIf { it in STATUS_RANGE }
    }

    private fun statusName(status: Long): String = when (status) {
        SManga.ONGOING.toLong() -> "ONGOING"
        SManga.COMPLETED.toLong() -> "COMPLETED"
        SManga.LICENSED.toLong() -> "LICENSED"
        SManga.PUBLISHING_FINISHED.toLong() -> "PUBLISHING_FINISHED"
        SManga.CANCELLED.toLong() -> "CANCELLED"
        SManga.ON_HIATUS.toLong() -> "ON_HIATUS"
        else -> "UNKNOWN"
    }

    private companion object {
        /** Ceiling for one fix request's network phase; see [propose]. */
        const val PROPOSE_TIMEOUT_MS = 30_000L
        const val MAX_DESCRIPTION_LENGTH = 4000
        const val MAX_GENRES = 25
        val STATUS_RANGE = SManga.UNKNOWN.toLong()..SManga.ON_HIATUS.toLong()
    }
}
