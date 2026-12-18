package eu.kanade.presentation.components

import dev.icerock.moko.resources.StringResource
import io.kotest.matchers.shouldBe
import io.mockk.mockk
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.domain.ai.RemoteAiContext
import tachiyomi.domain.ai.RemoteAiPrompt

/**
 * The consent broker's contract with its callers: a decision comes back,
 * a busy broker declines at once, and — the regression this guards — a
 * request nobody answers resolves as a decline within the consent
 * timeout instead of suspending the caller forever (runTest's virtual
 * clock makes the two-minute ceiling instant here).
 */
class RemoteAiConsentTest {

    private val prompt = RemoteAiPrompt(
        instructions = "Fix the metadata.",
        sections = mapOf(RemoteAiContext.SERIES_DETAILS to "Title: Fixture Pirates"),
        required = setOf(RemoteAiContext.SERIES_DETAILS),
    )

    @Test
    fun `authorize returns the dialog decision and frees the broker`() = runTest {
        val consent = RemoteAiConsent()
        val result = async { consent.authorize("Google Gemini", prompt, mockk<StringResource>()) }
        runCurrent()

        val request = consent.pending.value as RemoteAiConsent.ContextRequest
        request.decision.complete(setOf(RemoteAiContext.SERIES_DETAILS))

        result.await() shouldBe setOf(RemoteAiContext.SERIES_DETAILS)
        consent.pending.value shouldBe null
    }

    @Test
    fun `a second request is declined while one is pending`() = runTest {
        val consent = RemoteAiConsent()
        val first = async { consent.authorize("Google Gemini", prompt, mockk<StringResource>()) }
        runCurrent()

        consent.authorize("Google Gemini", prompt, mockk<StringResource>()) shouldBe null

        (consent.pending.value as RemoteAiConsent.ContextRequest).decision.complete(null)
        first.await() shouldBe null
    }

    @Test
    fun `authorize left unanswered resolves as a decline instead of hanging`() = runTest {
        val consent = RemoteAiConsent()

        consent.authorize("Google Gemini", prompt, mockk<StringResource>()) shouldBe null
        consent.pending.value shouldBe null
    }

    @Test
    fun `authorizeSimple left unanswered resolves as a decline instead of hanging`() = runTest {
        val consent = RemoteAiConsent()

        consent.authorizeSimple("Google Gemini", "Respond with 'OK'", mockk<StringResource>()) shouldBe false
        consent.pending.value shouldBe null
    }
}
