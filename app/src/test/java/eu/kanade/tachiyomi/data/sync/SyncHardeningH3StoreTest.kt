package eu.kanade.tachiyomi.data.sync

import io.kotest.matchers.shouldBe
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

/**
 * Sync-hardening slice, H3 (Claude): the conditional write.
 *
 * [SyncFileStore.writeIfUnchanged] writes only if the file still reads as the
 * pass read it, so a stale pass cannot overwrite another device's newer
 * write. These tests pin it on [SafSyncFileStore] against a minimal
 * one-folder provider, and pin the interface default for stores that only
 * implement [SyncFileStore.write].
 *
 * Verified in a standalone Kotlin harness (stubbed preferences, kotest and
 * test dispatcher); NOT yet run under Gradle.
 */
class SyncHardeningH3StoreTest {

    @Test
    fun `writeIfUnchanged writes when the file is exactly as the pass read it`() = runTest {
        val provider = OneFolderProvider()
        provider.seed("old")
        val store = SafSyncFileStore(syncPreferences(), provider)
        val expected = store.read()

        store.writeIfUnchanged("new", expected) shouldBe
            SyncFileStore.WriteResult.Written

        provider.bytes() shouldBe "new"
    }

    @Test
    fun `writeIfUnchanged creates the file when the pass read none and none appeared`() = runTest {
        val provider = OneFolderProvider()
        val store = SafSyncFileStore(syncPreferences(), provider)
        val expected = store.read()
        expected shouldBe SyncFileStore.ReadResult.NotFound

        store.writeIfUnchanged("first", expected) shouldBe
            SyncFileStore.WriteResult.Written

        provider.bytes() shouldBe "first"
    }

    @Test
    fun `writeIfUnchanged reports a conflict and writes nothing when the file changed after the read`() = runTest {
        val provider = OneFolderProvider()
        provider.seed("old")
        val store = SafSyncFileStore(syncPreferences(), provider)
        val expected = store.read()

        // Another device writes between this pass's read and its write.
        provider.seed("theirs")

        store.writeIfUnchanged("mine", expected) shouldBe
            SyncFileStore.WriteResult.Conflict

        provider.bytes() shouldBe "theirs"
    }

    @Test
    fun `writeIfUnchanged reports a conflict when a file appeared after a read that found none`() = runTest {
        val provider = OneFolderProvider()
        val store = SafSyncFileStore(syncPreferences(), provider)
        val expected = store.read()

        provider.seed("theirs")

        store.writeIfUnchanged("mine", expected) shouldBe
            SyncFileStore.WriteResult.Conflict

        provider.bytes() shouldBe "theirs"
    }

    @Test
    fun `writeIfUnchanged reports a failure, not a conflict, when the folder is unreachable`() = runTest {
        val provider = OneFolderProvider()
        provider.seed("old")
        val store = SafSyncFileStore(syncPreferences(), provider)
        val expected = store.read()

        provider.reachable = false

        store.writeIfUnchanged("mine", expected) shouldBe
            SyncFileStore.WriteResult.Failed
    }

    @Test
    fun `the interface default writes unconditionally for a store that only implements write`() = runTest {
        val written = mutableListOf<String>()
        val store = object : SyncFileStore {
            override suspend fun read(): SyncFileStore.ReadResult =
                SyncFileStore.ReadResult.NotFound

            override suspend fun write(text: String): Boolean {
                written += text
                return text != "refuse"
            }
        }

        store.writeIfUnchanged("a", SyncFileStore.ReadResult.Content("anything")) shouldBe
            SyncFileStore.WriteResult.Written
        store.writeIfUnchanged("refuse", SyncFileStore.ReadResult.NotFound) shouldBe
            SyncFileStore.WriteResult.Failed
        written shouldBe listOf("a", "refuse")
    }

    // region Fixtures

    private fun syncPreferences(): SyncPreferences =
        SyncPreferences(InMemoryPreferenceStore()).also {
            it.syncFolderUri.set(TREE)
        }

    /** One folder holding at most one sync file; the file's bytes are replaceable from outside. */
    private class OneFolderProvider : SyncDocumentProvider {
        var reachable = true
        private var content: ByteArray? = null
        private var lastModified = 0L

        fun seed(text: String) {
            content = text.encodeToByteArray()
            lastModified += 1
        }

        fun bytes(): String? = content?.decodeToString()

        private fun document() = SyncDocumentProvider.Document(
            uri = FILE,
            displayName = SyncFileStore.FILE_NAME,
            mimeType = "application/json",
            lastModified = lastModified,
        )

        override fun queryTreeRoot(treeUri: String): SyncDocumentProvider.Document? =
            if (reachable) {
                SyncDocumentProvider.Document(treeUri, "root", SyncDocumentProvider.MIME_TYPE_DIR, 0)
            } else {
                null
            }

        override fun listChildren(treeUri: String): List<SyncDocumentProvider.Document> =
            if (content != null) listOf(document()) else emptyList()

        override fun createDocument(treeUri: String, mimeType: String, displayName: String): String? {
            if (content == null) seed("")
            return FILE
        }

        override fun queryDocument(documentUri: String): SyncDocumentProvider.Document? =
            if (documentUri == FILE && content != null) document() else null

        override fun isDocumentInTree(treeUri: String, documentUri: String): Boolean =
            documentUri == FILE && content != null

        override fun openInputStream(documentUri: String): InputStream? =
            content?.let { ByteArrayInputStream(it) }

        override fun openOutputStream(documentUri: String): OutputStream? =
            object : ByteArrayOutputStream() {
                override fun close() {
                    super.close()
                    content = toByteArray()
                    lastModified += 1
                }
            }

        override fun deleteDocument(documentUri: String): Boolean {
            content = null
            return true
        }
    }

    private companion object {
        const val TREE = "content://tree/sync"
        const val FILE = "content://tree/sync/document/1"
    }

    // endregion
}
