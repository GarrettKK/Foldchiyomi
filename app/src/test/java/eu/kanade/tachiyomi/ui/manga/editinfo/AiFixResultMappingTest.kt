package eu.kanade.tachiyomi.ui.manga.editinfo

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.ai.MangaMetadataProposal
import tachiyomi.domain.ai.MetadataFixResult
import tachiyomi.domain.manga.model.MetadataField

/**
 * The fix-result → UI-state mapping. Its one job is honesty: a failure
 * must land on the failure state with its reason intact, and only a
 * genuinely empty proposal may land on "no suggestions".
 */
class AiFixResultMappingTest {

    @Test
    fun `a failure keeps its reason`() {
        val state = MetadataFixResult.Failed("Gemini did not accept this API key").toAiFixUiState()
        state shouldBe MangaEditInfoScreen.AiFixUiState.Failed("Gemini did not accept this API key")
    }

    @Test
    fun `a failure without a reason still lands on the failure state`() {
        val state = MetadataFixResult.Failed(null).toAiFixUiState()
        state shouldBe MangaEditInfoScreen.AiFixUiState.Failed(null)
    }

    @Test
    fun `an empty proposal is no suggestions`() {
        val state = MetadataFixResult.Success(MangaMetadataProposal()).toAiFixUiState()
        state shouldBe MangaEditInfoScreen.AiFixUiState.NoSuggestions
    }

    @Test
    fun `a real proposal goes to review with every field selected`() {
        val proposal = MangaMetadataProposal(author = "Right Author")
        val state = MetadataFixResult.Success(proposal).toAiFixUiState()
        state shouldBe MangaEditInfoScreen.AiFixUiState.Review(
            proposal,
            setOf(MetadataField.AUTHOR),
        )
    }

    @Test
    fun `a timeout stays a timeout`() {
        MetadataFixResult.TimedOut.toAiFixUiState() shouldBe
            MangaEditInfoScreen.AiFixUiState.TimedOut
    }
}
