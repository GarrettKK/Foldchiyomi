package eu.kanade.tachiyomi.data.sync

import android.content.Context
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.time.Instant
import java.util.Date
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.Preference
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.model.NewCategory
import tachiyomi.domain.category.repository.CategoryRepository
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterRemoteUpdate
import tachiyomi.domain.chapter.model.ChapterSummary
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.family.FamilyModePreferences
import tachiyomi.domain.history.model.History
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.history.model.HistoryWithRelations
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaRemoteUpdate
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.model.MangaUserEdits
import tachiyomi.domain.manga.model.MangaWithChapterCount
import tachiyomi.domain.manga.repository.MangaRepository

/**
 * Phase 2 — Backend Data Integrity regression suite covering:
 * - Duplicate synchronization events (cold launch onCreate + onResume, background + debounce)
 * - Concurrent phone and tablet updates & conflict-retry DB consistency
 * - Offline reading followed by reconnection
 * - Stale bookmark updates across multiple passes on progress-free chapters
 * - Revoked storage permissions (initial read and mid-pass write)
 * - Partial and corrupted sync files
 * - Process death resilience in [FileSyncPublishedStore] atomic persistence
 * - Family profile / preferences isolation from backups and sync payloads
 */
class SyncDataIntegrityTest {

    // region 1. Duplicate synchronization events

    @Test
    fun `duplicate cold-launch syncNow and syncOnOpen execute only one sync pass`() = runTest {
        val store = GatedSyncStore()
        val device = TestDevice(
            store = store,
            books = listOf(book(id = 1, url = "book-1", favoriteAt = FAV)),
            appScope = backgroundScope,
        )
        device.manager.nowMillis = { T_BASE }

        // Park the first syncNow() (MainActivity.onCreate) mid-read.
        val readGate = CompletableDeferred<Unit>()
        store.nextReadGate = readGate
        store.nextReadEntered = CompletableDeferred()

        val launchSync = async { device.manager.syncNow() }
        store.nextReadEntered!!.await()

        // MainActivity.onResume fires syncOnOpen() while launchSync is still in flight.
        val resumeSync = async { device.manager.syncOnOpen() }
        runCurrent()

        readGate.complete(Unit)
        launchSync.await() shouldBe SyncManager.Outcome.SUCCESS
        // Inside the mutex, syncOnOpen() sees the fresh lastSyncFinishedAt and !dirty, so it skips.
        resumeSync.await() shouldBe null
        store.readCount shouldBe 1
        store.writeCount shouldBe 1
    }

    @Test
    fun `duplicate background and debounce triggers execute only one sync pass once dirty clears`() = runTest {
        val store = GatedSyncStore()
        val device = TestDevice(
            store = store,
            books = listOf(book(id = 1, url = "book-1", favoriteAt = FAV)),
            appScope = backgroundScope,
        )
        device.manager.nowMillis = { T_BASE }

        val readGate = CompletableDeferred<Unit>()
        store.nextReadGate = readGate
        store.nextReadEntered = CompletableDeferred()

        device.manager.onReaderProgressSaved()
        device.manager.onAppBackground()
        store.nextReadEntered!!.await()

        // Second background flush queued while the first is still running.
        device.manager.onAppBackground()
        runCurrent()

        readGate.complete(Unit)
        runCurrent()

        store.readCount shouldBe 1
        store.writeCount shouldBe 1
    }

    // endregion

    // region 2. Concurrent phone & tablet updates + conflict-retry DB consistency

    @Test
    fun `conflict retry does not apply stale tombstone before write or destroy a concurrent remote re-add`() = runTest {
        val store = GatedSyncStore()
        val phone = TestDevice(
            store = store,
            books = listOf(book(id = 1, url = "series-x", favoriteAt = FAV)),
            appScope = backgroundScope,
        )
        val tablet = TestDevice(
            store = store,
            books = listOf(book(id = 1, url = "series-x", favoriteAt = FAV)),
            appScope = backgroundScope,
        )
        phone.manager.nowMillis = { T_BASE }
        tablet.manager.nowMillis = { T_BASE }

        // Converge both devices so phone's published record contains series-x.
        phone.manager.syncNow() shouldBe SyncManager.Outcome.SUCCESS
        tablet.manager.syncNow() shouldBe SyncManager.Outcome.SUCCESS

        // Tablet deletes series-x at T1.
        tablet.manager.nowMillis = { T_DELETE }
        tablet.mangaRepo.books[1] = tablet.mangaRepo.books.getValue(1).copy(favoriteAt = null)
        tablet.manager.syncNow() shouldBe SyncManager.Outcome.SUCCESS

        // Phone starts syncing at T2, reads the tombstone, and parks right before writeIfUnchanged.
        phone.manager.nowMillis = { T_CONFLICT_RETRY }
        val writeGate = CompletableDeferred<Unit>()
        store.nextWriteGate = writeGate
        store.nextWriteEntered = CompletableDeferred()
        val phonePass = async { phone.manager.syncNow() }
        store.nextWriteEntered!!.await()

        // Before phone's write lands, tablet RE-ADDS series-x at T_READD (after T_DELETE) and syncs.
        tablet.manager.nowMillis = { T_READD }
        tablet.mangaRepo.books[1] = tablet.mangaRepo.books.getValue(1).copy(favoriteAt = T_READD)
        tablet.manager.syncNow() shouldBe SyncManager.Outcome.SUCCESS

        // Release phone's write: attempt 1 hits Conflict and retries. Because attempt 1 did NOT
        // mutate phone's local DB before writeIfUnchanged succeeded, attempt 2 does not mint a
        // fresh T_CONFLICT_RETRY tombstone that would kill tablet's re-add.
        writeGate.complete(Unit)
        phonePass.await() shouldBe SyncManager.Outcome.SUCCESS

        val finalFile = store.decoded()
        finalFile.manga.map { it.url } shouldContain "series-x"
        finalFile.manga.single { it.url == "series-x" }.favoriteAt shouldBe T_READD
        phone.mangaRepo.books.getValue(1).favoriteAt shouldBe T_READD
    }

    @Test
    fun `concurrent phone and tablet chapter progress preserves read state and newer page`() = runTest {
        val store = GatedSyncStore()
        val phone = TestDevice(
            store = store,
            books = listOf(book(id = 1, url = "manga-1", favoriteAt = FAV)),
            chapters = listOf(
                chapter(id = 11, mangaId = 1, url = "c1", read = true, page = 18),
                chapter(id = 12, mangaId = 1, url = "c2", read = false, page = 4),
            ),
            histories = listOf(
                history(11, Instant.ofEpochMilli(T_BASE)),
                history(12, Instant.ofEpochMilli(T_BASE + 10_000)),
            ),
            appScope = backgroundScope,
        )
        val tablet = TestDevice(
            store = store,
            books = listOf(book(id = 1, url = "manga-1", favoriteAt = FAV)),
            chapters = listOf(
                chapter(id = 21, mangaId = 1, url = "c1", read = false, page = 6),
                chapter(id = 22, mangaId = 1, url = "c2", read = true, page = 25),
            ),
            histories = listOf(
                history(21, Instant.ofEpochMilli(T_BASE + 20_000)),
                history(22, Instant.ofEpochMilli(T_BASE)),
            ),
            appScope = backgroundScope,
        )

        phone.manager.syncNow() shouldBe SyncManager.Outcome.SUCCESS
        tablet.manager.syncNow() shouldBe SyncManager.Outcome.SUCCESS
        phone.manager.syncNow() shouldBe SyncManager.Outcome.SUCCESS

        // c1: tablet's readAt is newer (page 6), but phone's read=true never regresses.
        phone.chapterRepo.chapters.getValue(11).read shouldBe true
        tablet.chapterRepo.chapters.getValue(21).read shouldBe true
        phone.chapterRepo.chapters.getValue(11).lastPageRead shouldBe 6L
        tablet.chapterRepo.chapters.getValue(21).lastPageRead shouldBe 6L

        // c2: phone's readAt is newer (page 4), tablet's read=true never regresses.
        phone.chapterRepo.chapters.getValue(12).read shouldBe true
        tablet.chapterRepo.chapters.getValue(22).read shouldBe true
        phone.chapterRepo.chapters.getValue(12).lastPageRead shouldBe 4L
        tablet.chapterRepo.chapters.getValue(22).lastPageRead shouldBe 4L
    }

    @Test
    fun `reader save during publication survives applyMerged and is published by a later pass`() = runTest {
        val store = GatedSyncStore(
            content = SyncFileCodec.encode(
                SyncFileData(
                    chapters = listOf(
                        SyncChapterEntry(
                            mangaId = 1,
                            url = "c1",
                            read = false,
                            lastPageRead = 5,
                            readAt = Instant.ofEpochMilli(T_BASE + 20_000).toString(),
                            bookmark = true,
                        ),
                    ),
                ),
            ),
        )
        val device = TestDevice(
            store = store,
            books = listOf(book(id = 1, url = "manga-1", favoriteAt = FAV)),
            chapters = listOf(chapter(id = 11, mangaId = 1, url = "c1", read = false, page = 1)),
            histories = listOf(history(11, Instant.ofEpochMilli(T_BASE))),
            appScope = backgroundScope,
        )
        device.manager.nowMillis = { T_BASE + 30_000 }

        // Park the pass right before its conditional write.
        val writeGate = CompletableDeferred<Unit>()
        store.nextWriteGate = writeGate
        store.nextWriteEntered = CompletableDeferred()
        val pass = async { device.manager.syncNow() }
        store.nextWriteEntered!!.await()

        // Reader commits a newer save while publication is in flight.
        device.chapterRepo.chapters[11] = device.chapterRepo.chapters.getValue(11)
            .copy(read = true, lastPageRead = 20)
        device.manager.onReaderProgressSaved()

        writeGate.complete(Unit)
        pass.await() shouldBe SyncManager.Outcome.SUCCESS

        // The pre-write merged snapshot (page 5) must not clobber the save.
        device.chapterRepo.chapters.getValue(11).lastPageRead shouldBe 20L
        device.chapterRepo.chapters.getValue(11).read shouldBe true

        // The save stayed dirty (generation advanced mid-pass), so the
        // scheduled debounce runs a second pass instead of being
        // suppressed by the first pass's success clearing the flag.
        store.readCount shouldBe 1
        advanceTimeBy(10_001L)
        runCurrent()
        store.readCount shouldBe 2
    }

    // endregion

    // region 3. Offline reading followed by reconnection

    @Test
    fun `offline reading stays dirty across backoff failures and syncs cleanly on reconnection`() = runTest {
        var now = T_BASE
        val store = GatedSyncStore(unavailable = true)
        val device = TestDevice(
            store = store,
            books = listOf(book(id = 1, url = "offline-book", favoriteAt = FAV)),
            chapters = listOf(chapter(id = 11, mangaId = 1, url = "c1", read = false, page = 7)),
            histories = listOf(history(11, Instant.ofEpochMilli(T_BASE))),
            appScope = backgroundScope,
        )
        device.manager.nowMillis = { now }

        // User reads offline; debounce fires and hits FOLDER_UNAVAILABLE.
        device.manager.onReaderProgressSaved()
        advanceTimeBy(10_001L)
        runCurrent()
        store.readCount shouldBe 1
        store.content shouldBe null

        // Still inside 5-minute backoff: automatic resume does not hammer provider.
        now += 60_000L
        device.manager.syncOnOpen() shouldBe null
        store.readCount shouldBe 1

        // User reads further offline (page 15) and reconnects after backoff expires.
        device.chapterRepo.chapters[11] = device.chapterRepo.chapters.getValue(11).copy(lastPageRead = 15)
        store.unavailable = false
        now += 5 * 60_000L
        device.manager.syncOnOpen() shouldBe SyncManager.Outcome.SUCCESS

        store.decoded().chapters.single { it.url == "c1" }.lastPageRead shouldBe 15L
        device.chapterRepo.chapters.getValue(11).lastPageRead shouldBe 15L
    }

    // endregion

    // region 4. Stale bookmark updates

    @Test
    fun `un-bookmarked progress-free chapter keeps its clock across passes and beats stale remote bookmark`() =
        runTest {
            var now = T_BASE
            val store = GatedSyncStore()
            val deviceA = TestDevice(
                store = store,
                books = listOf(book(id = 1, url = "book-1", favoriteAt = FAV)),
                chapters = listOf(chapter(id = 11, mangaId = 1, url = "c1", bookmark = true)),
                appScope = backgroundScope,
            )
            deviceA.manager.nowMillis = { now }

            // Pass 1: publish bookmark=true at T_BASE.
            deviceA.manager.syncNow() shouldBe SyncManager.Outcome.SUCCESS
            val staleSnapshotWithBookmark = store.content!!

            // Pass 2: un-bookmark at T_BASE + 10s (chapter has zero reading progress).
            now += 10_000L
            deviceA.chapterRepo.chapters[11] = deviceA.chapterRepo.chapters.getValue(11).copy(bookmark = false)
            deviceA.manager.syncNow() shouldBe SyncManager.Outcome.SUCCESS
            store.decoded().chapters.single { it.url == "c1" }.bookmark shouldBe false

            // Pass 3: another clean pass while still un-bookmarked.
            now += 10_000L
            deviceA.manager.syncNow() shouldBe SyncManager.Outcome.SUCCESS

            // Now a stale offline device overwrites the file with the older T_BASE bookmark=true copy.
            store.content = staleSnapshotWithBookmark

            // Pass 4: deviceA still holds the newer bookmark=false clock and defeats the stale bookmark.
            now += 10_000L
            deviceA.manager.syncNow() shouldBe SyncManager.Outcome.SUCCESS
            deviceA.chapterRepo.chapters.getValue(11).bookmark shouldBe false
            store.decoded().chapters.single { it.url == "c1" }.bookmark shouldBe false
        }

    // endregion

    // region 5. Revoked storage permissions

    @Test
    fun `revoked SAF permission degrades cleanly on read and mid-pass write without mutating local DB`() = runTest {
        val provider = RevocableDocumentProvider()
        provider.seed(
            SyncFileCodec.encode(
                SyncFileData(
                    manga = listOf(
                        SyncLibraryEntry(
                            sourceId = 5L,
                            sourceName = "MangaDex",
                            sourceLang = "en",
                            url = "remote-only",
                            title = "Remote Only",
                            favoriteAt = FAV,
                        ),
                    ),
                ),
            ),
        )
        val prefs = SyncPreferences(InMemoryPreferenceStore()).apply {
            syncFolderUri.set("content://tree/sync")
        }
        val safStore = SafSyncFileStore(prefs, provider)
        val device = TestDevice(
            store = safStore,
            books = listOf(book(id = 1, url = "local-book", favoriteAt = FAV)),
            preferences = prefs,
            appScope = backgroundScope,
        )

        // Revoke permission mid-pass (after read succeeds, before writeIfUnchanged runs).
        provider.revokeAfterNextRead = true
        device.manager.syncNow() shouldBe SyncManager.Outcome.FAILED

        // Local DB was NOT partially mutated with remote-only because write failed.
        device.mangaRepo.books.values.map { it.url } shouldBe listOf("local-book")

        // Subsequent explicit sync sees FOLDER_UNAVAILABLE and preserves local data.
        device.manager.syncNow() shouldBe SyncManager.Outcome.FOLDER_UNAVAILABLE
        device.mangaRepo.books.values.map { it.url } shouldBe listOf("local-book")
    }

    // endregion

    // region 6. Partial and corrupted sync files

    @Test
    fun `partial and corrupted sync files never overwrite remote content or alter local progress`() = runTest {
        val corruptPayloads = listOf(
            "{\"version\": 2, \"chapters\": [{\"mangaId\": 1, \"url\": \"c1\"", // truncated mid-write
            "[]", // non-object root
            "\"just a string\"",
            "{\"version\": 2, \"chapters\": [{\"mangaId\": \"bad\", \"url\": \"c1\"}]}", // malformed field type
            "\u0000\u0000corrupt", // NUL bytes
        )

        for (payload in corruptPayloads) {
            val store = GatedSyncStore(content = payload)
            val device = TestDevice(
                store = store,
                books = listOf(book(id = 1, url = "book-1", favoriteAt = FAV)),
                chapters = listOf(chapter(id = 11, mangaId = 1, url = "c1", read = true, page = 9)),
                appScope = backgroundScope,
            )

            device.manager.syncNow() shouldBe SyncManager.Outcome.FILE_CORRUPT
            store.writeCount shouldBe 0
            store.content shouldBe payload
            device.chapterRepo.chapters.getValue(11).lastPageRead shouldBe 9L
        }
    }

    // endregion

    // region 7. Process death resilience in FileSyncPublishedStore

    @Test
    fun `FileSyncPublishedStore writes atomically and recovers cleanly from orphaned temp or corrupt files`() =
        runTest {
            val tempDir = Files.createTempDirectory("inkcurl-published-store-test").toFile()
            try {
                val context = mockk<Context> {
                    every { filesDir } returns tempDir
                }
                val store = FileSyncPublishedStore(context)
                val expected = SyncPublishedState(
                    mangaKeys = setOf(SyncMangaKey(5L, "book-1")),
                    bookmarks = listOf(PublishedBookmark(1L, "c1", true, "2026-12-01T10:00:00Z")),
                )

                // Simulate leftover .tmp file from an interrupted prior process death.
                File(tempDir, "inkcurl-sync-published.json.tmp").writeText("{truncated")

                store.save(expected)
                File(tempDir, "inkcurl-sync-published.json").exists() shouldBe true
                File(tempDir, "inkcurl-sync-published.json.tmp").exists() shouldBe false

                // Simulate cold restart with a fresh FileSyncPublishedStore instance.
                val restarted = FileSyncPublishedStore(context)
                restarted.load() shouldBe expected

                // Simulate corrupt on-disk JSON (e.g. external corruption): degrades safely to empty.
                File(tempDir, "inkcurl-sync-published.json").writeText("{corrupt")
                val afterCorrupt = FileSyncPublishedStore(context)
                afterCorrupt.load() shouldBe SyncPublishedState()

                // Clear removes both target and any leftover temp file.
                File(tempDir, "inkcurl-sync-published.json.tmp").writeText("leftover")
                afterCorrupt.clear()
                File(tempDir, "inkcurl-sync-published.json").exists() shouldBe false
                File(tempDir, "inkcurl-sync-published.json.tmp").exists() shouldBe false
            } finally {
                tempDir.deleteRecursively()
            }
        }

    // endregion

    // region 8. Family profile & preference isolation

    @Test
    fun `FamilyModePreferences keys are excluded from backups as app state and never travel in sync payload`() {
        val prefs = FamilyModePreferences(InMemoryPreferenceStore())
        val keys = listOf(
            prefs.enabled.key(),
            prefs.approvedSourceIds.key(),
            prefs.approvedLocalTitleIds.key(),
            prefs.blockedKeywords.key(),
            prefs.parentPinHash.key(),
        )
        keys.forEach { key ->
            FamilyModePreferences.isFamilyKey(key) shouldBe true
            Preference.isAppState(key) shouldBe true
        }

        // Encoded sync payload carries only chapter/library/category/tombstone fields, never family PIN/config.
        val encoded = SyncFileCodec.encode(SyncFileData())
        encoded.contains("family_") shouldBe false
        encoded.contains("parent_pin_hash") shouldBe false
    }

    // endregion

    // region Fixtures

    private fun book(id: Long, url: String, favoriteAt: Long? = null): Manga =
        Manga.create().copy(id = id, source = 5L, url = url, title = "Book $url", favoriteAt = favoriteAt)

    private fun chapter(
        id: Long,
        mangaId: Long,
        url: String,
        read: Boolean = false,
        page: Long = 0,
        bookmark: Boolean = false,
    ): Chapter = Chapter.create().copy(
        id = id,
        mangaId = mangaId,
        url = url,
        read = read,
        lastPageRead = page,
        bookmark = bookmark,
    )

    private fun history(chapterId: Long, at: Instant): History =
        History.create().copy(chapterId = chapterId, readAt = Date.from(at))

    private class TestDevice(
        store: SyncFileStore,
        books: List<Manga> = emptyList(),
        chapters: List<Chapter> = emptyList(),
        histories: List<History> = emptyList(),
        preferences: SyncPreferences = SyncPreferences(InMemoryPreferenceStore()),
        publishedStore: SyncPublishedStore = InMemoryPublishedStore(),
        appScope: CoroutineScope,
    ) {
        val membership = mutableMapOf<Long, MutableSet<Long>>()
        val mangaRepo = SimpleMangaRepository(books, membership)
        val categoryRepo = SimpleCategoryRepository(membership)
        val chapterRepo = SimpleChapterRepository(chapters)
        val historyRepo = SimpleHistoryRepository(histories, chapters.associate { it.id to it.mangaId })
        val manager = SyncManager(
            chapterRepository = chapterRepo,
            historyRepository = historyRepo,
            mangaRepository = mangaRepo,
            categoryRepository = categoryRepo,
            sourceManager = FakeSourceManager(),
            stubSourceRepository = FakeStubSourceRepository(),
            publishedStore = publishedStore,
            fileStore = store,
            preferences = preferences,
            appScope = appScope,
            layoutPreferences = emptyLayoutPreferences(),
        )
    }

    private class GatedSyncStore(
        var content: String? = null,
        var unavailable: Boolean = false,
    ) : SyncFileStore {
        var readCount = 0
            private set
        var writeCount = 0
            private set

        var nextReadGate: CompletableDeferred<Unit>? = null
        var nextReadEntered: CompletableDeferred<Unit>? = null
        var nextWriteGate: CompletableDeferred<Unit>? = null
        var nextWriteEntered: CompletableDeferred<Unit>? = null

        fun decoded(): SyncFileData {
            val res = SyncFileCodec.decode(content)
            check(res is SyncFileCodec.ParseResult.Ok) { "Expected Ok, got $res" }
            return res.data
        }

        override suspend fun read(): SyncFileStore.ReadResult {
            readCount++
            val gate = nextReadGate
            if (gate != null) {
                nextReadGate = null
                nextReadEntered?.complete(Unit)
                gate.await()
            }
            if (unavailable) return SyncFileStore.ReadResult.Unavailable
            return content?.let { SyncFileStore.ReadResult.Content(it) } ?: SyncFileStore.ReadResult.NotFound
        }

        override suspend fun write(text: String): Boolean {
            if (unavailable) return false
            writeCount++
            content = text
            return true
        }

        override suspend fun writeIfUnchanged(
            text: String,
            expected: SyncFileStore.ReadResult,
        ): SyncFileStore.WriteResult {
            val gate = nextWriteGate
            if (gate != null) {
                nextWriteGate = null
                nextWriteEntered?.complete(Unit)
                gate.await()
            }
            if (unavailable) return SyncFileStore.WriteResult.Failed
            val current = content?.let { SyncFileStore.ReadResult.Content(it) } ?: SyncFileStore.ReadResult.NotFound
            if (current != expected) return SyncFileStore.WriteResult.Conflict
            writeCount++
            content = text
            return SyncFileStore.WriteResult.Written
        }
    }

    private class RevocableDocumentProvider : SyncDocumentProvider {
        var revoked = false
        var revokeAfterNextRead = false
        private var bytes: ByteArray? = null

        fun seed(text: String) {
            bytes = text.encodeToByteArray()
        }

        private fun checkAccess() {
            if (revoked) throw SecurityException("SAF persistable URI permission revoked")
        }

        override fun queryTreeRoot(treeUri: String): SyncDocumentProvider.Document {
            checkAccess()
            return SyncDocumentProvider.Document(treeUri, "root", SyncDocumentProvider.MIME_TYPE_DIR, 0L)
        }

        override fun listChildren(treeUri: String): List<SyncDocumentProvider.Document> {
            checkAccess()
            return if (bytes != null) {
                listOf(
                    SyncDocumentProvider.Document("doc://1", SyncFileStore.FILE_NAME, "application/json", 1L),
                )
            } else {
                emptyList()
            }
        }

        override fun createDocument(treeUri: String, mimeType: String, displayName: String): String {
            checkAccess()
            bytes = ByteArray(0)
            return "doc://1"
        }

        override fun queryDocument(documentUri: String): SyncDocumentProvider.Document? {
            checkAccess()
            return if (bytes != null) {
                SyncDocumentProvider.Document(documentUri, SyncFileStore.FILE_NAME, "application/json", 1L)
            } else {
                null
            }
        }

        override fun isDocumentInTree(treeUri: String, documentUri: String): Boolean {
            checkAccess()
            return documentUri == "doc://1"
        }

        override fun openInputStream(documentUri: String): InputStream? {
            checkAccess()
            val data = bytes ?: return null
            if (revokeAfterNextRead) {
                revokeAfterNextRead = false
                revoked = true
            }
            return ByteArrayInputStream(data)
        }

        override fun openOutputStream(documentUri: String): OutputStream {
            checkAccess()
            return object : ByteArrayOutputStream() {
                override fun close() {
                    bytes = toByteArray()
                    super.close()
                }
            }
        }

        override fun deleteDocument(documentUri: String): Boolean {
            checkAccess()
            bytes = null
            return true
        }
    }

    private class SimpleMangaRepository(
        initialBooks: List<Manga>,
        private val membership: MutableMap<Long, MutableSet<Long>>,
    ) : MangaRepository {
        val books: MutableMap<Long, Manga> = initialBooks.associateBy { it.id }.toMutableMap()
        private var nextId = (initialBooks.maxOfOrNull { it.id } ?: 0L) + 1

        override suspend fun getLibraryManga(): List<LibraryManga> =
            books.values.filter { it.favoriteAt != null }.map { manga ->
                LibraryManga(
                    manga = manga,
                    categories = membership[manga.id].orEmpty().sorted(),
                    totalChapters = 0,
                    readCount = 0,
                    bookmarkCount = 0,
                    latestUpload = 0,
                    chapterFetchedAt = 0,
                    lastRead = 0,
                )
            }

        override suspend fun getReadMangaNotInLibrary(): List<Manga> = emptyList()
        override suspend fun getMangaById(id: Long): Manga = books.getValue(id)
        override fun getMangaByIdAsFlow(id: Long): Flow<Manga> = emptyFlow()
        override suspend fun getMangaByUrlAndSourceId(url: String, sourceId: Long): Manga? =
            books.values.firstOrNull { it.url == url && it.source == sourceId }
        override fun getMangaByUrlAndSourceIdAsFlow(url: String, sourceId: Long): Flow<Manga?> = emptyFlow()
        override suspend fun getFavorites(): List<Manga> = books.values.filter { it.favoriteAt != null }
        override fun getLibraryMangaAsFlow(): Flow<List<LibraryManga>> = emptyFlow()
        override fun getFavoritesBySourceId(sourceId: Long): Flow<List<Manga>> = emptyFlow()
        override suspend fun getDuplicateLibraryManga(id: Long, title: String): List<MangaWithChapterCount> =
            emptyList()
        override suspend fun getUpcomingManga(
            statuses: Set<Long>,
            excludedCategories: List<Long>,
            includedCategories: List<Long>,
        ): Flow<List<Manga>> = emptyFlow()
        override suspend fun resetViewerFlags(): Boolean = true
        override suspend fun deleteNonLibraryManga(sourceIds: List<Long>, keepReadManga: Boolean) = Unit
        override suspend fun setMangaCategories(mangaId: Long, categoryIds: List<Long>) {
            membership[mangaId] = categoryIds.toMutableSet()
        }
        override suspend fun getExcludedScanlators(mangaId: Long): Set<String> = emptySet()
        override fun getExcludedScanlatorsAsFlow(mangaId: Long): Flow<Set<String>> = emptyFlow()
        override suspend fun setExcludedScanlators(mangaId: Long, excludedScanlators: Set<String>) = Unit
        override suspend fun update(update: MangaUpdate): Boolean {
            val current = books[update.id] ?: return false
            if (update.isSet(MangaUpdate::favoriteAt)) {
                books[update.id] = current.copy(favoriteAt = update.favoriteAt)
            }
            return true
        }
        override suspend fun updateRemote(update: MangaRemoteUpdate): Boolean = true
        override suspend fun updateUserMetadata(id: Long, edits: MangaUserEdits): Boolean {
            val current = books[id] ?: return false
            books[id] = current.copy(userEdits = edits)
            return true
        }
        override suspend fun updateAll(mangaUpdates: List<MangaUpdate>): Boolean = mangaUpdates.all { update(it) }
        override suspend fun insertNetworkManga(manga: List<Manga>): List<Manga> = manga.map { entry ->
            val stored = if (entry.id == 0L) entry.copy(id = nextId++) else entry
            books[stored.id] = stored
            stored
        }
    }

    private class SimpleCategoryRepository(
        private val membership: MutableMap<Long, MutableSet<Long>>,
    ) : CategoryRepository {
        private val rows = mutableMapOf<Long, Category>()
        private var nextId = 1L

        override suspend fun get(id: Long): Category? = rows[id]
        override suspend fun getAll(): List<Category> = rows.values.sortedBy { it.order }
        override fun getAllAsFlow(): Flow<List<Category>> = emptyFlow()
        override suspend fun getCategoriesByMangaId(mangaId: Long): List<Category> =
            membership[mangaId].orEmpty().mapNotNull { rows[it] }
        override fun getCategoriesByMangaIdAsFlow(mangaId: Long): Flow<List<Category>> = emptyFlow()
        override suspend fun insert(category: NewCategory) {
            val id = nextId++
            rows[id] = Category(id, category.name, rows.size.toLong(), category.flags)
        }
        override suspend fun insertAll(categories: List<NewCategory>) = categories.forEach { insert(it) }
        override suspend fun updateName(categoryId: Long, name: String) = Unit
        override suspend fun updateFlags(categoryId: Long, flags: Long) = Unit
        override suspend fun updateAllFlags(flags: Long) = Unit
        override suspend fun updateAllOrders(orderedIds: List<Long>) = Unit
        override suspend fun delete(categoryId: Long) {
            rows.remove(categoryId)
        }
    }

    private class SimpleChapterRepository(chapters: List<Chapter>) : ChapterRepository {
        val chapters: MutableMap<Long, Chapter> = chapters.associateBy { it.id }.toMutableMap()

        override suspend fun update(chapterUpdate: ChapterUpdate) {
            val cur = chapters.getValue(chapterUpdate.id)
            chapters[chapterUpdate.id] = cur.copy(
                read = chapterUpdate.read ?: cur.read,
                bookmark = chapterUpdate.bookmark ?: cur.bookmark,
                lastPageRead = chapterUpdate.lastPageRead ?: cur.lastPageRead,
            )
        }
        override suspend fun updateAll(chapterUpdates: List<ChapterUpdate>) = chapterUpdates.forEach { update(it) }
        override suspend fun getChapterByMangaId(mangaId: Long, applyScanlatorFilter: Boolean): List<Chapter> =
            chapters.values.filter { it.mangaId == mangaId }
        override suspend fun getChapterById(id: Long): Chapter? = chapters[id]
        override suspend fun getChapterByUrlAndMangaId(url: String, mangaId: Long): Chapter? =
            chapters.values.firstOrNull { it.url == url && it.mangaId == mangaId }
        override suspend fun updateFromRemote(
            removedIds: List<Long>,
            added: List<Chapter>,
            updated: List<ChapterRemoteUpdate>,
        ): List<Chapter> = emptyList()
        override suspend fun getChapterSummaryByMangaId(mangaId: Long): ChapterSummary =
            throw UnsupportedOperationException()
        override suspend fun getScanlatorsByMangaId(mangaId: Long): List<String> = emptyList()
        override fun getScanlatorsByMangaIdAsFlow(mangaId: Long): Flow<List<String>> = emptyFlow()
        override suspend fun getBookmarkedChaptersByMangaId(mangaId: Long): List<Chapter> = emptyList()
        override suspend fun getChapterByMangaIdAsFlow(
            mangaId: Long,
            applyScanlatorFilter: Boolean,
        ): Flow<List<Chapter>> = emptyFlow()
    }

    private class SimpleHistoryRepository(
        private val histories: List<History>,
        private val mangaIdByChapterId: Map<Long, Long>,
    ) : HistoryRepository {
        override suspend fun getHistoryByMangaId(mangaId: Long): List<History> =
            histories.filter { mangaIdByChapterId[it.chapterId] == mangaId }
        override fun getHistory(query: String): Flow<List<HistoryWithRelations>> = emptyFlow()
        override suspend fun getLastHistory(): HistoryWithRelations? = null
        override suspend fun getTotalReadDuration(): Long = 0
        override suspend fun resetHistory(historyId: Long) = Unit
        override suspend fun resetHistoryByMangaId(mangaId: Long) = Unit
        override suspend fun deleteAllHistory(): Boolean = true
        override suspend fun deleteResetHistory() = Unit
        override suspend fun upsertHistory(historyUpdate: HistoryUpdate) = Unit
    }

    private companion object {
        const val FAV = 1_690_000_000_000L
        const val T_BASE = 1_700_000_000_000L
        const val T_DELETE = 1_700_000_100_000L
        const val T_READD = 1_700_000_200_000L
        const val T_CONFLICT_RETRY = 1_700_000_300_000L
    }
}
