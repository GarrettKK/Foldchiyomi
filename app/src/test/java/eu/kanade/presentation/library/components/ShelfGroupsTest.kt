package eu.kanade.presentation.library.components

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class ShelfGroupsTest {
    private fun title(name: String) = ShelfTitle(1L, "en", name)

    @Test
    fun `preserves first occurrence and sorts volumes numerically`() {
        shelfGroups(
            listOf(title("Moon Vol. 10"), title("Other"), title("Moon Volume 2"), title("Moon vol 01")),
        ) shouldBe listOf(listOf(3, 2, 0), listOf(1))
    }

    @Test
    fun `keeps editions sources languages magazines and bare numbers independent`() {
        val first = title("Moon Vol. 1")
        val second = title("Moon Vol. 2")
        val titles = listOf(
            first, second, first, second.copy(source = 2L), second.copy(language = "fr"),
            title("Star 1"), title("Star 2"), title("Sun Vol 1"), title("Sun Vol 2").copy(magazine = true),
        )
        shelfGroups(titles) shouldBe titles.indices.map { listOf(it) }
        shelfGroups(emptyList()) shouldBe emptyList<List<Int>>()
    }
}
