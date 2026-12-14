package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.backup.create.BackupCreator
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class BackupFilenameTest {
    @Test
    fun `retention accepts both minute and second timestamps`() {
        val name = BackupCreator.getFilename()
        name.substringAfterLast('_').length shouldBe "12-34-56.tachibk".length
        BackupCreator.FILENAME_REGEX.matches(name) shouldBe true
        BackupCreator.FILENAME_REGEX.matches(name.dropLast("-56.tachibk".length) + ".tachibk") shouldBe true
    }
}
