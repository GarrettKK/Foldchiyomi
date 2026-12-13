package tachiyomi.domain.ai

import eu.kanade.tachiyomi.network.NetworkHelper
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.Preference
import tachiyomi.domain.family.FamilyModePreferences
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class CloudGeminiEngineTest {

    private val requests = mutableListOf<Request>()

    private fun preferences(enabled: Boolean, key: String, model: String = "gemini-3.6-flash"): AiPreferences {
        fun <T> pref(value: T): Preference<T> = mockk { every { get() } returns value }
        return mockk {
            every { aiEnabled } returns pref(enabled)
            every { geminiApiKey } returns pref(key)
            every { geminiModel } returns pref(model)
        }
    }

    private fun familyPreferences(familyEnabled: Boolean): FamilyModePreferences {
        val pref = mockk<Preference<Boolean>> { every { get() } returns familyEnabled }
        return mockk { every { enabled } returns pref }
    }

    private fun engine(
        preferences: AiPreferences,
        transport: OkHttpClient,
        familyMode: Boolean = false,
    ): CloudGeminiEngine {
        val network = mockk<NetworkHelper> { every { client } returns OkHttpClient() }
        return CloudGeminiEngine(network, preferences, familyPreferences(familyMode)).apply {
            apiFactory = { GeminiApi(transport) }
        }
    }

    private fun fixtureClient(responder: (Request) -> Unit = {}): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor { chain ->
            requests.add(chain.request())
            responder(chain.request())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("Fixture")
                .body("""{"candidates":[{"content":{"parts":[{"text":"OK"}]}}]}""".toResponseBody())
                .build()
        }.build()

    @Test
    fun `engine is unavailable while disabled even with a key`() {
        assertFalse(engine(preferences(enabled = false, key = "fixture-key"), fixtureClient()).isAvailable)
    }

    @Test
    fun `engine is unavailable without a key even when enabled`() {
        assertFalse(engine(preferences(enabled = true, key = "  "), fixtureClient()).isAvailable)
    }

    @Test
    fun `engine is available when enabled with a key`() {
        assertTrue(engine(preferences(enabled = true, key = "fixture-key"), fixtureClient()).isAvailable)
    }

    @Test
    fun `engine is hard-off in family mode even when enabled with a key`() {
        val engine = engine(preferences(enabled = true, key = "fixture-key"), fixtureClient(), familyMode = true)
        assertFalse(engine.isAvailable)
        val result = runBlocking { engine.generateText("hello") }
        assertTrue(result.isFailure)
        assertTrue(requests.isEmpty())
    }

    @Test
    fun `cloud engine preserves cancellation rather than returning an ordinary error`() {
        // The transport takes the request and then never answers, so the
        // only way out is the caller's cancellation — which must surface
        // as CancellationException, not be swallowed into a Result failure.
        val started = CountDownLatch(1)
        val transport = OkHttpClient.Builder()
            .addInterceptor { chain ->
                requests.add(chain.request())
                started.countDown()
                CountDownLatch(1).await(10, TimeUnit.SECONDS)
                throw IOException("blocked fixture released")
            }
            .build()
        val engine = engine(preferences(enabled = true, key = "fixture-key"), transport)
        runBlocking {
            // On Dispatchers.IO: this thread blocks on the latch below, so
            // the request must run elsewhere.
            val job = async(Dispatchers.IO) { engine.generateText("Fixture") }
            assertTrue(started.await(10, TimeUnit.SECONDS), "the request should start")
            job.cancel()
            job.join()
            assertTrue(
                job.getCompletionExceptionOrNull() is CancellationException,
                "cancellation must be preserved, not returned as an ordinary error",
            )
        }
        assertEquals(1, requests.size)
    }

    @Test
    fun `stripped client drops interceptors cookies and cache`() {
        val base = OkHttpClient.Builder()
            .addInterceptor { chain -> chain.proceed(chain.request()) }
            .build()
        val stripped = base.forAiContext()
        assertTrue(stripped.interceptors.isEmpty())
        assertTrue(stripped.networkInterceptors.isEmpty())
        assertEquals(null, stripped.cache)
        assertFalse(stripped.followRedirects)
    }
}
