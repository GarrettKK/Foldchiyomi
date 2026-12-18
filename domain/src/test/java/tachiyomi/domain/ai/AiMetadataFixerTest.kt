/*
 * Adapted from ShinKu (https://github.com/Harrys-HQ/ShinKu), Copyright (c) ShinKu contributors.
 * Licensed under the Apache License, Version 2.0.
 *
 * Fix-with-AI tests. As with the vibe search tests, the HTTP layer is a
 * recording fixture client: after a consent decline, zero requests may
 * exist. Parsing tests pin the "proposal only ever contains real changes"
 * contract the review UI relies on.
 */
package tachiyomi.domain.ai

import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.source.model.SManga
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.Preference
import tachiyomi.domain.family.FamilyModePreferences
import tachiyomi.domain.manga.model.MetadataField
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class AiMetadataFixerTest {

    private val requests = mutableListOf<Request>()

    private val current = MangaMetadataSnapshot(
        title = "Fixture Pirates",
        author = "Wrong Author",
        artist = null,
        description = "A short wrong summary.",
        genres = listOf("Action"),
        status = SManga.ONGOING.toLong(),
    )


    private fun familyModeOff(): FamilyModePreferences {
        val pref = mockk<Preference<Boolean>> { every { get() } returns false }
        return mockk { every { enabled } returns pref }
    }

    private fun preferences(enabled: Boolean, key: String): AiPreferences {
        fun <T> pref(value: T): Preference<T> = mockk { every { get() } returns value }
        return mockk {
            every { aiEnabled } returns pref(enabled)
            every { geminiApiKey } returns pref(key)
            every { geminiModel } returns pref("gemini-3.5-flash-lite")
        }
    }

    private fun fixer(preferences: AiPreferences, answerText: String): AiMetadataFixer {
        val transport = OkHttpClient.Builder()
            .addInterceptor { chain ->
                requests.add(chain.request())
                val escaped = answerText.replace("\\", "\\\\").replace("\"", "\\\"")
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("Fixture")
                    .body(
                        """{"candidates":[{"content":{"parts":[{"text":"$escaped"}]}}]}"""
                            .toResponseBody(),
                    )
                    .build()
            }
            .build()
        val network = mockk<NetworkHelper> { every { client } returns OkHttpClient() }
        val engine = CloudGeminiEngine(network, preferences, familyModeOff()).apply {
            apiFactory = { GeminiApi(transport) }
        }
        return AiMetadataFixer(engine)
    }

    /** A fixer whose transport answers every request with the given HTTP error. */
    private fun failingFixer(preferences: AiPreferences, code: Int, body: String): AiMetadataFixer {
        val transport = OkHttpClient.Builder()
            .addInterceptor { chain ->
                requests.add(chain.request())
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message("Fixture")
                    .body(body.toResponseBody())
                    .build()
            }
            .build()
        val network = mockk<NetworkHelper> { every { client } returns OkHttpClient() }
        val engine = CloudGeminiEngine(network, preferences, familyModeOff()).apply {
            apiFactory = { GeminiApi(transport) }
        }
        return AiMetadataFixer(engine)
    }

    /** A fixer whose transport takes the request and then never answers. */
    private fun blockingFixer(preferences: AiPreferences): AiMetadataFixer {
        val transport = OkHttpClient.Builder()
            .addInterceptor { chain ->
                requests.add(chain.request())
                // Holds the call open. Only the client's cancellation ends
                // it early; the latch wait is a backstop so a cancellation
                // regression fails the test instead of wedging the JVM.
                CountDownLatch(1).await(10, TimeUnit.SECONDS)
                throw IOException("blocked fixture released without answering")
            }
            .build()
        val network = mockk<NetworkHelper> { every { client } returns OkHttpClient() }
        val engine = CloudGeminiEngine(network, preferences, familyModeOff()).apply {
            apiFactory = { GeminiApi(transport) }
        }
        return AiMetadataFixer(engine)
    }

    private val approveAll: AuthorizeAiContext = { _, prompt -> prompt.categories }

    @Test
    fun `prompt sends the series details as a required, sanitized section`() {
        val aiFixer = fixer(preferences(enabled = true, key = "key"), "{}")
        val prompt = aiFixer.buildPrompt(
            current.copy(description = "A tale. password: hunter2"),
        )

        assertFalse(prompt.canSend(emptySet()))
        assertTrue(prompt.canSend(setOf(RemoteAiContext.SERIES_DETAILS)))

        val rendered = prompt.render(setOf(RemoteAiContext.SERIES_DETAILS))
        assertTrue(rendered.contains("Fixture Pirates"))
        assertFalse(rendered.contains("hunter2"), "credentials in the description must be redacted")
    }

    @Test
    fun `parseProposal keeps only real changes`() {
        val aiFixer = fixer(preferences(enabled = true, key = "key"), "{}")
        val proposal = aiFixer.parseProposal(
            """
            {
              "title": "Fixture Pirates",
              "author": "Right Author",
              "artist": "Some Artist",
              "description": "A short wrong summary.",
              "genres": ["Action", "Adventure"],
              "status": "COMPLETED"
            }
            """.trimIndent(),
            current,
        )

        assertNull(proposal.title, "unchanged title must be dropped")
        assertEquals("Right Author", proposal.author)
        assertEquals("Some Artist", proposal.artist)
        assertNull(proposal.description, "unchanged description must be dropped")
        assertEquals(listOf("Action", "Adventure"), proposal.genres)
        assertEquals(SManga.COMPLETED.toLong(), proposal.status)
        assertEquals(
            setOf(MetadataField.AUTHOR, MetadataField.ARTIST, MetadataField.GENRE, MetadataField.STATUS),
            proposal.fields(),
        )
    }

    @Test
    fun `parseProposal degrades malformed answers to an empty proposal`() {
        val aiFixer = fixer(preferences(enabled = true, key = "key"), "{}")
        assertTrue(aiFixer.parseProposal("no JSON here", current).isEmpty)
        assertTrue(aiFixer.parseProposal("""["not", "an", "object"]""", current).isEmpty)
        assertTrue(aiFixer.parseProposal("""{"author": 42}""", current).isEmpty)
        assertTrue(aiFixer.parseProposal("", current).isEmpty)
    }

    @Test
    fun `parseProposal drops blank fields and unknown status words`() {
        val aiFixer = fixer(preferences(enabled = true, key = "key"), "{}")
        val proposal = aiFixer.parseProposal(
            """{"author": "  ", "genres": [], "status": "whenever"}""",
            current,
        )
        assertTrue(proposal.isEmpty)
    }

    @Test
    fun `parseProposal normalizes genres and accepts status synonyms`() {
        val aiFixer = fixer(preferences(enabled = true, key = "key"), "{}")
        val proposal = aiFixer.parseProposal(
            """{"genres": [" Drama ", "Drama", ""], "status": "hiatus"}""",
            current,
        )
        assertEquals(listOf("Drama"), proposal.genres)
        assertEquals(SManga.ON_HIATUS.toLong(), proposal.status)
    }

    @Test
    fun `declining consent throws and makes zero network calls`() = runTest {
        val aiFixer = fixer(preferences(enabled = true, key = "key"), """{"author": "X"}""")
        try {
            aiFixer.propose(current) { _, _ -> null }
            error("Declining should cancel the request")
        } catch (e: AiConsentDeclined) {
            assertTrue(requests.isEmpty(), "a declined fix must not touch the network")
        }
    }

    // runBlocking, not runTest: the fixture answers on real OkHttp threads,
    // and runTest's virtual clock would fire the fix deadline before the
    // real answer lands.
    @Test
    fun `an approved request returns the proposal`() = runBlocking {
        val aiFixer = fixer(
            preferences(enabled = true, key = "key"),
            """{"author": "Right Author", "status": "COMPLETED"}""",
        )
        val result = aiFixer.propose(current, approveAll)
        val proposal = (result as? MetadataFixResult.Success)?.proposal
        assertEquals("Right Author", proposal?.author)
        assertEquals(SManga.COMPLETED.toLong(), proposal?.status)
        assertEquals(1, requests.size)
        assertEquals("generativelanguage.googleapis.com", requests.single().url.host)
    }

    @Test
    fun `AI off returns Failed without prompting or sending`() = runTest {
        val aiFixer = fixer(preferences(enabled = false, key = ""), """{"author": "X"}""")
        var authorizeCalled = false
        val result = aiFixer.propose(current) { _, _ ->
            authorizeCalled = true
            null
        }
        assertEquals(MetadataFixResult.Failed(null), result)
        assertFalse(authorizeCalled)
        assertTrue(requests.isEmpty())
    }

    // runBlocking for the same reason as the approved-request test: the
    // fixture answers on real OkHttp threads.
    @Test
    fun `a Gemini error surfaces as Failed carrying its message`() = runBlocking {
        val aiFixer = failingFixer(
            preferences(enabled = true, key = "bad-key"),
            code = 401,
            body = """{"error":{"code":401,"status":"UNAUTHENTICATED","message":"API key not valid"}}""",
        )
        val result = aiFixer.propose(current, approveAll)
        val failed = result as? MetadataFixResult.Failed
        assertTrue(failed != null, "an HTTP 401 must be a failure, not a no-suggestions result: $result")
        assertTrue(
            failed!!.message.orEmpty().contains("Gemini did not accept this API key"),
            "the failure must keep the API error's own message, was: ${failed.message}",
        )
    }

    @Test
    fun `an answer with no usable changes is a Success with an empty proposal`() = runBlocking {
        val aiFixer = fixer(preferences(enabled = true, key = "key"), "{}")
        val result = aiFixer.propose(current, approveAll)
        val success = result as? MetadataFixResult.Success
        assertTrue(success != null, "a healthy empty answer is a success, not a failure: $result")
        assertTrue(success!!.proposal.isEmpty)
    }

    @Test
    fun `a request that never answers times out instead of spinning forever`() = runTest {
        val aiFixer = blockingFixer(preferences(enabled = true, key = "key"))
        val result = aiFixer.propose(current, approveAll)
        assertEquals(MetadataFixResult.TimedOut, result)
    }
}
