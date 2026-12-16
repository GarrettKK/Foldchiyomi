package eu.kanade.tachiyomi.data.library

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class HomeColumnsTest {
    @Test
    fun `home density follows posture and remains stable on tablet rotation`() {
        LibraryPosture.CoverNarrow.defaultHomeColumns shouldBe 2
        LibraryPosture.StandardPhone.defaultHomeColumns shouldBe 2
        LibraryPosture.InnerSquare.defaultHomeColumns shouldBe 3
        LibraryPosture.TabletPortrait.defaultHomeColumns shouldBe 4
        LibraryPosture.TabletLandscape.defaultHomeColumns shouldBe 4
    }
}
