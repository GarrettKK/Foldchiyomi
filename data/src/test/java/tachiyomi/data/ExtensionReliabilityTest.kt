package tachiyomi.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import mihon.data.extension.repository.ExtensionStoreRepositoryImpl
import mihon.data.extension.service.MAX_INDEX_BYTES
import mihon.data.extension.service.useIndex
import mihon.domain.extension.model.ExtensionStore
import okio.Buffer
import okio.Source
import okio.buffer
import okio.gzip
import org.junit.jupiter.api.Test

class ExtensionReliabilityTest {
    @Test
    fun `index accepts exactly the limit and rejects overflow before parsing`() {
        val bytes = ByteArray(MAX_INDEX_BYTES.toInt())
        Buffer().write(bytes).useIndex { it.readByteArray().size.toLong() } shouldBe MAX_INDEX_BYTES
        val compressed = Buffer()
        java.util.zip.GZIPOutputStream(compressed.outputStream()).use {
            it.write(bytes)
            it.write(1)
        }
        shouldThrow<IllegalArgumentException> {
            (compressed as Source).gzip().buffer().useIndex { error("Parser should never run") }
        }
    }

    @Test
    fun `restore accepts new and matching stores and preserves existing key on conflict`(): Unit = runBlocking {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            Database.Schema.create(driver).await()
            val repository = ExtensionStoreRepositoryImpl(mockk(), DatabaseBindings.providesDatabase(driver))
            val original = ExtensionStore("url", "old", "badge", "key", ExtensionStore.Contact("site", null), true, null)
            repository.restore(original)
            val updated = original.copy(name = "updated")
            repository.restore(updated)
            shouldThrow<IllegalArgumentException> {
                repository.restore(original.copy(signingKey = "different"))
            }
            repository.getAll() shouldBe listOf(updated)
        } finally {
            driver.close()
        }
    }
}
