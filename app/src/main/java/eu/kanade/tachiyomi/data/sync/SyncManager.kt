package eu.kanade.tachiyomi.data.sync

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.data.library.LayoutPreferenceStore
import eu.kanade.tachiyomi.data.library.LayoutPreferenceTransfer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import logcat.LogPriority
import mihon.core.metro.AppCoroutineScope
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.model.NewCategory
import tachiyomi.domain.category.repository.CategoryRepository
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.model.StubSource
import tachiyomi.domain.source.repository.StubSourceRepository
import tachiyomi.domain.source.service.SourceManager
import java.time.Instant
import java.util.Collections
import java.util.Date
import java.util.concurrent.atomic.AtomicLong

/**
 * Drive sync through a single JSON file in a user-picked folder (SAF — no
 * sign-in, no Drive API). Slice 1: reading position + read state. Slice 2:
 * library membership, categories and the reader's locked metadata, riding
 * in the same file (format version 2; the S1 chapter data is untouched).
 *
 * One sync pass:
 * 1. Snapshot this device's progress and library from the database.
 * 2. Read the sync file and merge it with the snapshot ([SyncMerger] rules).
 * 3. Apply any differences to the local database.
 * 4. Write the merged state back, so the other device picks it up next open.
 *
 * Every failure degrades to local-only: nothing here may crash, block the UI,
 * delete local progress, or overwrite a file it could not parse.
 */
@Inject
@SingleIn(AppScope::class)
class SyncManager(
    private val chapterRepository: ChapterRepository,
    private val historyRepository: HistoryRepository,
    private val mangaRepository: MangaRepository,
    private val categoryRepository: CategoryRepository,
    private val sourceManager: SourceManager,
    private val stubSourceRepository: StubSourceRepository,
    private val publishedStore: SyncPublishedStore,
    private val fileStore: SyncFileStore,
    private val preferences: SyncPreferences,
    @AppCoroutineScope private val appScope: CoroutineScope,
    private val layoutPreferences: LayoutPreferenceStore,
) {

    enum class Outcome {
        /** No sync folder picked yet — sync is not set up, nothing to do. */
        NOT_CONFIGURED,

        /** Merged and written back (or nothing needed merging). */
        SUCCESS,

        /** Folder was picked but can't be opened. Local data untouched. */
        FOLDER_UNAVAILABLE,

        /** Sync file exists but doesn't parse. Local data untouched, file not overwritten. */
        FILE_CORRUPT,

        /** Anything else went wrong (database or write failure). Local progress is never deleted. */
        FAILED,
    }

    private val mutex = Mutex()

    /**
     * Monotonic counter incremented synchronously in [onFolderChanged] (H2/T2).
     * Any pass or restore reseed that started at an earlier epoch must not
     * leave its published record behind after a folder-change clear.
     */
    private val folderEpoch = AtomicLong(0L)

    /**
     * Every folder-clear job not yet known complete. A single tracked job is
     * not enough: replacing it would hide an earlier clear, which could then
     * land after a later reseed and erase it. Clears remove themselves on
     * completion; [awaitPendingClears] joins the whole set.
     */
    private val pendingClearJobs = Collections.synchronizedList(mutableListOf<Job>())

    private suspend fun awaitPendingClears() {
        while (true) {
            val jobs = synchronized(pendingClearJobs) { pendingClearJobs.toList() }
            if (jobs.isEmpty()) return
            jobs.forEach { it.join() }
        }
    }

    /** Wall clock, behind a var so tests can drive the backoff window. */
    internal var nowMillis: () -> Long = System::currentTimeMillis

    /** Set when the reader saved progress that hasn't been published yet. */
    @Volatile
    private var dirty = false

    /**
     * Bumped by every reader save. A pass captures it at start and may only
     * clear [dirty] on success when it is unchanged — a save that landed
     * during the pass was never in its snapshot and must stay pending, so
     * the debounce/background guards still publish it in a later pass.
     */
    @Volatile
    private var changeGeneration = 0L

    @Volatile
    private var lastSyncFinishedAt = 0L

    /**
     * Automatic passes are suppressed until this time after a provider
     * failure. A permanently failing folder (the Drive bug: every write
     * fails) otherwise gets a full pass at every launch, resume, background
     * flush and reader debounce — churning the foreground path and, through
     * the provider, minting litter. Explicit [syncNow] calls ignore the
     * backoff, so a success (or a folder re-pick, via [onFolderChanged])
     * can always reset it.
     */
    @Volatile
    private var backoffUntilMillis = 0L

    private var debounceJob: Job? = null

    // "Say so once" bookkeeping for degraded states: a notice becomes ready
    // when a degraded outcome first occurs, and the slate is wiped by the
    // next success so a later, separate incident notifies again.
    private var degradedNoticeReady = false
    private var degradedNotified = false

    /**
     * Runs a full sync pass now. Safe to call concurrently; passes are
     * serialized. Explicit calls (app launch) ignore the failure backoff —
     * they are how a recovered folder proves itself and resets it.
     */
    suspend fun syncNow(): Outcome = mutex.withLock { runPassUnderLock() }

    /** One pass and its bookkeeping; the caller must hold [mutex]. */
    private suspend fun runPassUnderLock(): Outcome {
        awaitPendingClears()
        val passEpoch = folderEpoch.get()
        val generationAtStart = changeGeneration
        val outcome = try {
            doSync(passEpoch)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logcat(LogPriority.ERROR, e) { "Sync failed" }
            Outcome.FAILED
        }
        // If the folder changed while this pass was running, do not stamp
        // the old folder's outcome or backoff onto the new folder.
        if (folderEpoch.get() != passEpoch) {
            return outcome
        }
        val now = nowMillis()
        lastSyncFinishedAt = now
        // Persisted for the Settings → Sync status line: the durable signal
        // that sync is (or isn't) actually working.
        preferences.lastSyncOutcome.set(outcome.name)
        preferences.lastSyncAt.set(now)
        when (outcome) {
            Outcome.SUCCESS -> {
                // Acknowledge only the edits this pass covered: a save that
                // advanced the generation mid-pass keeps the dirty flag, so
                // its scheduled debounce / a later automatic pass still runs.
                if (changeGeneration == generationAtStart) dirty = false
                degradedNoticeReady = false
                degradedNotified = false
                backoffUntilMillis = 0L
            }
            Outcome.FOLDER_UNAVAILABLE, Outcome.FILE_CORRUPT, Outcome.FAILED -> {
                if (!degradedNotified) degradedNoticeReady = true
                if (outcome != Outcome.FILE_CORRUPT) {
                    backoffUntilMillis = now + FAILURE_BACKOFF_MS
                }
            }
            else -> Unit
        }
        return outcome
    }

    /**
     * Sync for app open / return to the foreground. Skips (returns null)
     * during the failure backoff, and when a pass ran very recently with
     * nothing new to publish, so resuming the app doesn't hammer the folder.
     */
    suspend fun syncOnOpen(): Outcome? {
        val now = nowMillis()
        if (now < backoffUntilMillis) return null
        val recentlySynced = now - lastSyncFinishedAt < MIN_OPEN_INTERVAL_MS
        if (recentlySynced && !dirty) return null
        // Re-check under the mutex: a pass that finished while this call
        // waited for the lock already covered the open, so don't run again.
        return mutex.withLock {
            if (!dirty && nowMillis() - lastSyncFinishedAt < MIN_OPEN_INTERVAL_MS) {
                null
            } else {
                runPassUnderLock()
            }
        }
    }

    /** The user picked a new sync folder or turned sync off: forget backoff and notice state. */
    fun onFolderChanged() {
        folderEpoch.incrementAndGet()
        backoffUntilMillis = 0L
        degradedNoticeReady = false
        degradedNotified = false
        lastSyncFinishedAt = 0L
        // The published record describes the OLD folder's file. Against a
        // new folder the next pass must be a first sync — additive, minting
        // no tombstones from a record that belongs to another file.
        val clearJob = appScope.launch { publishedStore.clear() }
        pendingClearJobs += clearJob
        clearJob.invokeOnCompletion { pendingClearJobs.remove(clearJob) }
    }

    /**
     * Post-restore reseed, called by the backup restorer after a successful
     * restore: the restored library is authoritative on this device.
     *
     * Re-baselines the published record onto the restored library and stamps
     * it with the reseed instant ([SyncPublishedState.authoritativeAt]). On
     * the next pass, a deletion recorded before the restore — a tombstone in
     * the sync file, minted by the other device — is treated as superseded
     * wherever the restored library contradicts it, instead of silently
     * re-deleting what the restore just brought back; the merger drops
     * those tombstones from the file, so the restored state republishes
     * cleanly. Deliberately a re-baseline, not a record-by-record
     * reconciliation — and the restore's own removals are not propagated
     * as deletions either (nothing is tombstoned from the old record,
     * because the record is replaced, not diffed).
     */
    suspend fun reseedAfterRestore() {
        mutex.withLock {
            awaitPendingClears()
            val passEpoch = folderEpoch.get()
            val sessionFolderUri = preferences.syncFolderUri.get()
            val nowIso = Instant.ofEpochMilli(nowMillis()).toString()
            val library = loadLocalLibrarySnapshot()
            if (folderEpoch.get() != passEpoch || preferences.syncFolderUri.get() != sessionFolderUri) {
                publishedStore.clear()
                return@withLock
            }
            publishedStore.save(
                SyncPublishedState(
                    mangaKeys = library.entries.map { it.key() }.toSet(),
                    categories = library.categoryEntries.associate { entry ->
                        entry.name to entry.copy(updatedAt = nowIso)
                    },
                    // Baseline the per-book category sets unstamped: the
                    // first pass after a restore merges additively, the same
                    // as before the clocks existed.
                    bookCategories = library.entries.map {
                        PublishedBookCategories(it.sourceId, it.url, it.categories, null)
                    },
                    authoritativeAt = nowIso,
                    folderUri = sessionFolderUri,
                ),
            )
            if (folderEpoch.get() != passEpoch || preferences.syncFolderUri.get() != sessionFolderUri) {
                publishedStore.clear()
                return@withLock
            }
            // A restored device should sync promptly on next open, not sit
            // out a failure backoff earned by the pre-restore state.
            backoffUntilMillis = 0L
        }
    }

    /** True at most once per degraded incident; the caller shows the quiet toast. */
    fun consumeDegradedNotice(): Boolean {
        if (!degradedNoticeReady) return false
        degradedNoticeReady = false
        degradedNotified = true
        return true
    }

    /** Called after the reader saves a page: publish soon, but never per page turn. */
    fun onReaderProgressSaved() {
        changeGeneration++
        dirty = true
        debounceJob?.cancel()
        debounceJob = appScope.launch {
            delay(PROGRESS_DEBOUNCE_MS)
            syncAutomatic()
        }
    }

    /** Called when the app goes to background: flush pending progress promptly. */
    fun onAppBackground() {
        if (!dirty) return
        debounceJob?.cancel()
        appScope.launch { syncAutomatic() }
    }

    /** Automatic (non-explicit) passes honour the failure backoff and skip if already flushed. */
    private suspend fun syncAutomatic() {
        if (nowMillis() < backoffUntilMillis || !dirty) return
        // Re-check dirty under the mutex: a queued trigger whose save was
        // already flushed by the pass it waited behind must not run again.
        mutex.withLock {
            if (dirty) runPassUnderLock()
        }
    }

    /**
     * One sync pass, retried when the file changes under it. The write is
     * conditional on the file still reading as this pass read it; a
     * [SyncFileStore.WriteResult.Conflict] means another device wrote in
     * between, so the pass starts over — re-read, re-merge, write — rather
     * than overwrite that write with a merge of older data (H3). Bounded:
     * a file that keeps changing ends as FAILED, with the published record
     * untouched, and the next pass tries again.
     *
     * The whole retry session is bound to the folder picked when it
     * started (H2): the identity is re-checked before every attempt, and
     * a folder picked mid-session aborts the retries instead of letting
     * them re-read the new folder and write this session's merge into it.
     * The next [syncNow] re-binds to the new folder.
     */
    private suspend fun doSync(passEpoch: Long): Outcome {
        val sessionFolderUri = preferences.syncFolderUri.get()
        repeat(MAX_WRITE_ATTEMPTS) { attempt ->
            if (folderEpoch.get() != passEpoch || preferences.syncFolderUri.get() != sessionFolderUri) {
                logcat(LogPriority.WARN) { "Sync folder changed during the pass; aborting retries" }
                return Outcome.FAILED
            }
            val outcome = syncPass(sessionFolderUri, passEpoch)
            if (outcome != null) return outcome
            logcat(LogPriority.WARN) { "Sync file changed during the pass (attempt ${attempt + 1}); retrying" }
        }
        logcat(LogPriority.WARN) { "Sync file kept changing; giving up for this pass" }
        return Outcome.FAILED
    }

    /**
     * Returns the pass's outcome, or null when the write found the file
     * changed since the read and nothing was written (the caller retries).
     */
    private suspend fun syncPass(sessionFolderUri: String, passEpoch: Long): Outcome? {
        val rawPublished = publishedStore.load()
        // H2/T4: only trust a published record explicitly bound to this
        // folder. An unbound legacy record (folderUri == null) or a record
        // from another folder degrades to an additive first sync so neither
        // tombstones nor restore reseed authority can cross folders.
        val published = if (rawPublished.folderUri == sessionFolderUri) {
            rawPublished
        } else {
            SyncPublishedState()
        }
        // One instant per pass: the clocks minted for bookmark and
        // category changes, and the library merge's own `now`, agree.
        val now = Instant.ofEpochMilli(nowMillis())
        val localLibrary = loadLocalLibrarySnapshot()
        val local = loadLocalSnapshot(published, now, localLibrary.libraryManga)

        val remote: SyncFileData
        val read = fileStore.read()
        when (read) {
            SyncFileStore.ReadResult.NoFolder -> return Outcome.NOT_CONFIGURED
            SyncFileStore.ReadResult.Unavailable -> return Outcome.FOLDER_UNAVAILABLE
            SyncFileStore.ReadResult.NotFound -> {
                remote = SyncFileData()
            }
            is SyncFileStore.ReadResult.Content -> {
                when (val parse = SyncFileCodec.decode(read.text)) {
                    SyncFileCodec.ParseResult.Corrupt -> return Outcome.FILE_CORRUPT
                    SyncFileCodec.ParseResult.Empty -> {
                        remote = SyncFileData()
                    }
                    is SyncFileCodec.ParseResult.Ok -> {
                        remote = parse.data
                    }
                }
            }
        }

        val mergedChapters = mergeWithLocalKeys(local, remote.chapters)
        val mergedLibrary = SyncMerger.mergeLibrary(
            localManga = localLibrary.entries,
            localCategories = localLibrary.categoryEntries,
            remoteManga = remote.manga,
            remoteCategories = remote.categories,
            remoteTombstones = remote.tombstones,
            published = published,
            now = now,
        )

        val layoutKey = LayoutPreferenceTransfer.BLOCK
        val remoteBlock = remote.unknownFields[layoutKey]
        val localLayout = layoutPreferences.exportLayout()
        val remoteLayout = (remoteBlock as? JsonObject)?.takeIf { layoutPreferences.acceptsPortable(it) }
        val mergedLayout = when {
            remoteBlock == null -> localLayout
            remoteLayout == null -> null // Preserve an unreadable or newer block as received.
            localLayout == null -> remoteLayout
            else -> LayoutPreferenceTransfer.merge(localLayout, remoteLayout)
        }
        val mergedData = SyncFileData(
            chapters = mergedChapters,
            manga = mergedLibrary.manga,
            categories = mergedLibrary.categories,
            tombstones = mergedLibrary.tombstones,
            unknownFields = if (mergedLayout != null) {
                remote.unknownFields + (layoutKey to mergedLayout)
            } else {
                remote.unknownFields
            },
        )

        when (fileStore.writeIfUnchanged(SyncFileCodec.encode(mergedData), read)) {
            SyncFileStore.WriteResult.Written -> Unit
            SyncFileStore.WriteResult.Conflict -> return null
            SyncFileStore.WriteResult.Failed -> return Outcome.FAILED
        }
        // Apply merged chapter, library, layout, and published state only after
        // conditional publication succeeds so a conflict retry or failed write
        // never leaves local DB state diverged from the published record.
        applyMerged(local, mergedChapters)
        applyLibrary(localLibrary, mergedLibrary)
        // Reconcile against the current store after publication, including edits during the write.
        if (remoteLayout != null && mergedLayout != null) {
            layoutPreferences.importLayout(mergedLayout)
        }
        // H2/T2: if the user switched folders before we save, do not write
        // the old folder's published record over the new folder's clean slate.
        if (folderEpoch.get() != passEpoch || preferences.syncFolderUri.get() != sessionFolderUri) {
            publishedStore.clear()
            return Outcome.SUCCESS
        }
        // The published record advances only on a successful write: it is
        // the authority for minting tombstones on the next pass, and a pass
        // whose file never landed must not authorize deletions against it.
        publishedStore.save(
            SyncPublishedState(
                mangaKeys = mergedLibrary.manga.map { it.key() }.toSet(),
                categories = mergedLibrary.categories.associateBy { it.name },
                // What this device now holds for each bookmark and category
                // set, with the clocks that travelled: the next pass diffs
                // against this to tell its own changes from received ones.
                bookmarks = mergedChapters
                    .filter { SyncKey(it.mangaId, it.url) in local.chapterByKey }
                    .filter { it.bookmark || it.bookmarkUpdatedAt != null }
                    .map { PublishedBookmark(it.mangaId, it.url, it.bookmark, it.bookmarkUpdatedAt) },
                bookCategories = mergedLibrary.manga.map {
                    PublishedBookCategories(it.sourceId, it.url, it.categories, it.categoriesUpdatedAt)
                },
                folderUri = sessionFolderUri,
            ),
        )
        // H2/T2: if onFolderChanged() ran while publishedStore.save() was
        // suspended, our save may have landed after clear() and resurrected
        // the old folder's record. Wipe it immediately.
        if (folderEpoch.get() != passEpoch || preferences.syncFolderUri.get() != sessionFolderUri) {
            publishedStore.clear()
        }
        return Outcome.SUCCESS
    }

    /**
     * Merges the file's entries with the local snapshot. File entries are
     * first re-keyed onto this device's manga ids where a chapter can be
     * identified with certainty: an exact (mangaId, url) match, or — when the
     * manga id differs between devices, e.g. the library was built rather
     * than restored — a url that matches exactly one local chapter and isn't
     * already claimed by an exact match. Entries that match nothing here are
     * carried as-is (they belong to manga this device may not have yet).
     */
    private fun mergeWithLocalKeys(
        local: LocalSnapshot,
        remote: List<SyncChapterEntry>,
    ): List<SyncChapterEntry> {
        val claimed = mutableSetOf<SyncKey>()
        val rekeyed = remote.map { entry ->
            val key = entry.key()
            when {
                key in local.chapterByKey -> {
                    claimed += key
                    entry
                }
                else -> {
                    val candidate = local.chaptersByUrl[entry.url].orEmpty().singleOrNull()
                    val candidateKey = candidate?.let { SyncKey(it.mangaId, it.url) }
                    if (candidate != null && candidateKey != null && candidateKey !in claimed) {
                        claimed += candidateKey
                        entry.copy(mangaId = candidate.mangaId)
                    } else {
                        entry
                    }
                }
            }
        }
        return SyncMerger.merge(local.entries, rekeyed)
    }

    /** Writes merged state into the local database where it differs. Never deletes anything. */
    private suspend fun applyMerged(local: LocalSnapshot, merged: List<SyncChapterEntry>) {
        val updates = merged.mapNotNull { entry ->
            val chapter = local.chapterByKey[entry.key()] ?: return@mapNotNull null
            if (chapter.read == entry.read &&
                chapter.lastPageRead == entry.lastPageRead &&
                chapter.bookmark == entry.bookmark
            ) {
                return@mapNotNull null
            }
            // Publication happens between the snapshot and this apply, and
            // the sync mutex does not exclude reader writes: if the row no
            // longer matches the snapshot, a save landed during the write
            // and wins locally. The next pass merges it against the file.
            val current = chapterRepository.getChapterById(chapter.id) ?: return@mapNotNull null
            if (current.read != chapter.read ||
                current.lastPageRead != chapter.lastPageRead ||
                current.bookmark != chapter.bookmark
            ) {
                return@mapNotNull null
            }
            ChapterUpdate(chapter.id) {
                read = entry.read
                lastPageRead = entry.lastPageRead
                // The merged bookmark follows its own clock (OR only
                // where no clock exists), so applying it can clear a
                // bookmark the other device removed as well as set one.
                bookmark = entry.bookmark
            }
        }
        if (updates.isNotEmpty()) {
            chapterRepository.updateAll(updates)
        }
    }

    /**
     * This device's syncable state: every chapter with any progress (read,
     * a saved page, a history row, or a bookmark) across the library and
     * read-but-not-in-library manga. Untouched chapters carry no information
     * and are left out of the file. A bookmark counts as state on its own:
     * a bookmarked chapter with no reading progress must still publish, or
     * the bookmark could never reach the other device.
     */
    private suspend fun loadLocalSnapshot(
        published: SyncPublishedState,
        now: Instant,
        libraryManga: List<Manga>,
    ): LocalSnapshot {
        // A chapter this device last published with a bookmark (or a clocked
        // un-bookmark) must stay in the snapshot even with no other progress:
        // the cleared bookmark and its clock are what beat stale remote copies.
        val publishedBookmarked = published.bookmarks
            .filter { it.bookmark || it.updatedAt != null }
            .map { SyncKey(it.mangaId, it.url) }
            .toSet()
        val readOutsideLibrary = mangaRepository.getReadMangaNotInLibrary()
        val allManga = (libraryManga + readOutsideLibrary).distinctBy { it.id }
        val mangaIds = allManga.map { it.id }

        val entries = mutableListOf<SyncChapterEntry>()
        val chapterByKey = mutableMapOf<SyncKey, Chapter>()
        val chaptersByUrl = mutableMapOf<String, MutableList<Chapter>>()

        if (mangaIds.isNotEmpty()) {
            val allChapters = chapterRepository.getChaptersByMangaIds(mangaIds)
            val readAtByChapterId = historyRepository.getHistoryByMangaIds(mangaIds)
                .mapNotNull { history -> history.readAt?.let { history.chapterId to it } }
                .groupBy({ it.first }, { it.second })
                .mapValues { (_, dates) -> dates.max() }

            for (chapter in allChapters) {
                val key = SyncKey(chapter.mangaId, chapter.url)
                chapterByKey[key] = chapter
                chaptersByUrl.getOrPut(chapter.url) { mutableListOf() } += chapter

                val readAt = readAtByChapterId[chapter.id]
                if (chapter.read || chapter.lastPageRead > 0 || readAt != null || chapter.bookmark ||
                    key in publishedBookmarked
                ) {
                    entries += SyncChapterEntry(
                        mangaId = chapter.mangaId,
                        url = chapter.url,
                        read = chapter.read,
                        lastPageRead = chapter.lastPageRead,
                        readAt = readAt?.toIsoString(),
                        bookmark = chapter.bookmark,
                    )
                }
            }
        }

        return LocalSnapshot(
            SyncMerger.stampBookmarks(entries, published, now),
            chapterByKey,
            chaptersByUrl,
        )
    }

    private class LocalSnapshot(
        val entries: List<SyncChapterEntry>,
        val chapterByKey: Map<SyncKey, Chapter>,
        val chaptersByUrl: Map<String, List<Chapter>>,
    )

    // region S2 library pass

    /**
     * This device's library, in file terms: one entry per in-library book
     * (keyed by source + url, categories by name, the locked metadata layer
     * whole) and one entry per category (its `updatedAt` is stamped later,
     * by the merger, against the published record).
     */
    private suspend fun loadLocalLibrarySnapshot(): LocalLibrarySnapshot {
        val library = mangaRepository.getLibraryManga()
        val allCategories = categoryRepository.getAll()
        val categoryNameById = allCategories.associate { it.id to it.name }

        // Source names/langs, resolved once per distinct source. An
        // installed source reports its real name; a source this device has
        // never seen resolves to a stub with a blank name — and the merge
        // prefers a non-blank name, so a name learned from the file is
        // never overwritten by a stub.
        val sourceInfo = mutableMapOf<Long, Pair<String, String>>()
        for (libraryManga in library) {
            val sourceId = libraryManga.manga.source
            if (sourceId !in sourceInfo) {
                val source = sourceManager.getOrStub(sourceId)
                sourceInfo[sourceId] = source.name to source.lang
            }
        }

        val entries = library.mapNotNull { libraryManga ->
            val manga = libraryManga.manga
            // getLibraryManga returns favourites; the guard keeps a row
            // without a membership clock out of the file regardless.
            val favoriteAt = manga.favoriteAt ?: return@mapNotNull null
            val (sourceName, sourceLang) = sourceInfo[manga.source] ?: ("" to "")
            SyncLibraryEntry(
                sourceId = manga.source,
                sourceName = sourceName,
                sourceLang = sourceLang,
                url = manga.url,
                title = manga.title,
                thumbnailUrl = manga.thumbnailUrl,
                favoriteAt = favoriteAt,
                categories = libraryManga.categories.mapNotNull { categoryNameById[it] }.sorted(),
                userEdits = manga.userEdits,
            )
        }

        return LocalLibrarySnapshot(
            entries = entries,
            categoryEntries = allCategories.map { SyncCategoryEntry(it.name, it.order, it.flags) },
            libraryManga = library.map { it.manga },
        )
    }

    /** Applies the merged library state to the local database. */
    private suspend fun applyLibrary(
        localLibrary: LocalLibrarySnapshot,
        merged: SyncMerger.LibraryMergeResult,
    ) {
        applyCategories(merged)

        // Local rows by identity: exact (source, url), plus url groups for
        // the unique-url fallback — S1's re-keying rule, applied to books.
        val localByKey = localLibrary.libraryManga.associateBy { SyncMangaKey(it.source, it.url) }
        val localByUrl = localLibrary.libraryManga.groupBy { it.url }
        fun resolveRow(key: SyncMangaKey): Manga? {
            localByKey[key]?.let { return it }
            return localByUrl[key.url].orEmpty().singleOrNull()
        }

        // Removals: a winning manga tombstone takes the book out of the
        // local library. The row itself stays — leaving the library is
        // favoriteAt null, exactly as the app's own remove does.
        val survivingKeys = merged.manga.map { it.key() }.toSet()
        val removalUpdates = mutableListOf<MangaUpdate>()
        merged.tombstones.filter { it.kind == SyncTombstone.Kind.MANGA }.forEach { tombstone ->
            val key = SyncMangaKey(tombstone.sourceId, tombstone.url)
            if (key in survivingKeys) return@forEach
            val row = resolveRow(key) ?: return@forEach
            if (row.favoriteAt != null) {
                removalUpdates += MangaUpdate(row.id) { favoriteAt = null }
            }
        }
        if (removalUpdates.isNotEmpty()) {
            mangaRepository.updateAll(removalUpdates)
        }

        val categoryIdByName = categoryRepository.getAll().associate { it.name to it.id }
        val sourceInstalled = mutableMapOf<Long, Boolean>()
        val stubBySourceId = mutableMapOf<Long, StubSource?>()

        // Pre-fetch current category assignments for all existing rows in one
        // batched query instead of querying per book inside the loop.
        val existingMangaIds = merged.manga
            .mapNotNull { resolveRow(it.key())?.id }
            .distinct()
        val currentCategoryIdsByMangaId = if (existingMangaIds.isEmpty()) {
            emptyMap()
        } else {
            categoryRepository.getCategoryIdsByMangaIds(existingMangaIds)
        }
        val localEntryByKey = localLibrary.entries.associateBy { it.key() }
        val localEntriesByUrl = localLibrary.entries.groupBy { it.url }

        merged.manga.forEach { entry ->
            val snapshotRow = resolveRow(entry.key())
            val row = snapshotRow ?: insertFromEntry(entry) ?: return@forEach
            // Re-read the row: publication happened between the snapshot and
            // this apply, and library edits are not excluded by the sync
            // mutex. Fields the user changed during the write keep their
            // current values; the next pass merges them against the file.
            val currentRow = if (snapshotRow != null) {
                runCatching { mangaRepository.getMangaById(row.id) }.getOrNull() ?: row
            } else {
                row
            }

            if (entry.favoriteAt != null && row.favoriteAt != entry.favoriteAt &&
                currentRow.favoriteAt == row.favoriteAt
            ) {
                // Apply immediately after the freshness check so a concurrent
                // removal later in this loop cannot be overwritten by a deferred batch.
                mangaRepository.update(MangaUpdate(row.id) { favoriteAt = entry.favoriteAt })
            }
            // The reader's layer merges per field, this device first — the
            // restore precedent, applied at the row so a book matched by
            // unique url (whose snapshot entry carries a different key)
            // still unions correctly. Merge against the current row, so an
            // edit made during publication is the "this device" side.
            val mergedEdits = currentRow.userEdits.mergedWith(entry.userEdits)
            if (mergedEdits != currentRow.userEdits) {
                mangaRepository.updateUserMetadata(row.id, mergedEdits)
            }
            val desiredCategoryIds = entry.categories.mapNotNull { categoryIdByName[it] }
            val desiredCategoryIdSet = desiredCategoryIds.toSet()
            // Skip the assignment only when it changed during publication:
            // the snapshot's assignment for this book is what the merge was
            // authorized to replace. A differing current set is a concurrent
            // library edit and survives; the next pass publishes it.
            val snapshotCategoryIds = (
                localEntryByKey[SyncMangaKey(row.source, row.url)]
                    ?: localEntriesByUrl[row.url].orEmpty().singleOrNull()
                )
                ?.categories
                ?.mapNotNull { categoryIdByName[it] }
                ?.toSet()
            val prefetchedCategoryIds = if (snapshotRow != null) {
                currentCategoryIdsByMangaId[row.id].orEmpty().toSet()
            } else {
                null
            }
            val needsCategoryWrite = when {
                snapshotRow == null -> true
                snapshotCategoryIds != null && prefetchedCategoryIds != snapshotCategoryIds -> false
                else -> prefetchedCategoryIds != desiredCategoryIdSet
            }
            if (needsCategoryWrite) {
                // Re-read right before writing so a concurrent UI category edit
                // that landed after the batch pre-fetch is never overwritten.
                val freshCategoryIds = categoryRepository.getCategoriesByMangaId(row.id)
                    .map { it.id }
                    .toSet()
                val editedConcurrently = snapshotRow != null && snapshotCategoryIds != null &&
                    freshCategoryIds != snapshotCategoryIds
                if (!editedConcurrently && freshCategoryIds != desiredCategoryIdSet) {
                    mangaRepository.setMangaCategories(row.id, desiredCategoryIds)
                }
            }

            // Name the source for a device that doesn't have the extension,
            // so the book can say which source it needs (the app's existing
            // missing-source state shows the stub's name).
            val installed = sourceInstalled.getOrPut(entry.sourceId) {
                sourceManager.get(entry.sourceId) != null
            }
            if (!installed && entry.sourceName.isNotBlank()) {
                val stub = stubBySourceId.getOrPut(entry.sourceId) {
                    stubSourceRepository.getStubSource(entry.sourceId)
                }
                if (stub?.name != entry.sourceName) {
                    val lang = entry.sourceLang.ifBlank { stub?.lang ?: "" }
                    stubSourceRepository.upsertStubSource(
                        id = entry.sourceId,
                        lang = lang,
                        name = entry.sourceName,
                    )
                    stubBySourceId[entry.sourceId] = StubSource(
                        id = entry.sourceId,
                        lang = lang,
                        name = entry.sourceName,
                    )
                }
            }
        }
    }

    private suspend fun applyCategories(merged: SyncMerger.LibraryMergeResult) {
        val mergedByName = merged.categories.associateBy { it.name }
        var localByName = categoryRepository.getAll().associateBy { it.name }

        val missing = merged.categories.filter { it.name !in localByName }
        if (missing.isNotEmpty()) {
            categoryRepository.insertAll(missing.map { NewCategory(it.name, it.flags) })
            localByName = categoryRepository.getAll().associateBy { it.name }
        }

        // Flags (including the hidden bit) follow the winning entry.
        merged.categories.forEach { entry ->
            val local = localByName[entry.name] ?: return@forEach
            if (local.flags != entry.flags) {
                categoryRepository.updateFlags(local.id, entry.flags)
            }
        }

        // Deletions: a local category the merge dropped carries a winning
        // tombstone by construction; require it explicitly anyway.
        val categoryTombstoneNames = merged.tombstones
            .filter { it.kind == SyncTombstone.Kind.CATEGORY }
            .map { it.name }
            .toSet()
        localByName.values.forEach { local ->
            if (local.name !in mergedByName && local.name in categoryTombstoneNames) {
                categoryRepository.delete(local.id)
            }
        }

        // Order: the merged list is sorted by (order, name); make the local
        // order match it in one call.
        val desiredIds = merged.categories.mapNotNull { localByName[it.name]?.id }
        val currentIds = categoryRepository.getAll()
            .sortedBy { it.order }
            .map { it.id }
        if (currentIds != desiredIds) {
            categoryRepository.updateAllOrders(desiredIds)
        }
    }

    /**
     * Creates a row for a book this device has never seen, from its file
     * entry — the backup restore's insert shape. The row is created even
     * when the source is not installed here: the book must be present, with
     * its source named, so the reader can see what to install. The next
     * library update fills in the rest from the source, as after a restore.
     */
    private suspend fun insertFromEntry(entry: SyncLibraryEntry): Manga? {
        val edits = entry.userEdits
        val manga = Manga.create().copy(
            source = entry.sourceId,
            url = entry.url,
            title = edits.title ?: entry.title,
            remoteTitle = entry.title,
            artist = edits.artist,
            author = edits.author,
            description = edits.description,
            genre = edits.genre,
            status = edits.status ?: 0L,
            thumbnailUrl = entry.thumbnailUrl,
            favoriteAt = entry.favoriteAt,
            initialized = false,
            userEdits = edits,
        )
        return mangaRepository.insertNetworkManga(listOf(manga)).firstOrNull()
    }

    private class LocalLibrarySnapshot(
        val entries: List<SyncLibraryEntry>,
        val categoryEntries: List<SyncCategoryEntry>,
        val libraryManga: List<Manga>,
    )

    // endregion

    companion object {
        private const val MIN_OPEN_INTERVAL_MS = 30_000L
        private const val PROGRESS_DEBOUNCE_MS = 10_000L
        private const val FAILURE_BACKOFF_MS = 5 * 60_000L

        /** Passes per sync when the file keeps changing under the write (H3). */
        private const val MAX_WRITE_ATTEMPTS = 3
    }
}

private fun Date.toIsoString(): String = Instant.ofEpochMilli(time).toString()
