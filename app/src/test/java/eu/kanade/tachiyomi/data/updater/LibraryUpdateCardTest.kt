package eu.kanade.tachiyomi.data.updater

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.release.interactor.newerStableTag

class LibraryUpdateCardTest {
    @Test
    fun strictStableUpgrade() {
        assertTrue(newerStableTag("1.8.37", "v1.8.38"))
        assertTrue(newerStableTag("1.8.37", "v1.10.0"))
        listOf("v1.8.37", "v1.7.99", "v0.99.99", "v1.9.0-rc1", "v2", "2.0.0", "v2.00.0").forEach {
            assertFalse(newerStableTag("1.8.37", it))
        }
    }

    @Test
    fun snoozeExpiresAtExactlyOneDay() {
        assertTrue(isSnoozed(SNOOZE_MS, 0))
        assertTrue(isSnoozed(SNOOZE_MS, SNOOZE_MS - 1))
        assertFalse(isSnoozed(SNOOZE_MS, SNOOZE_MS))
        assertFalse(isSnoozed(0, 1))
    }
}
