package eu.kanade.tachiyomi.data.sync

import java.time.Instant
import kotlinx.serialization.json.JsonElement

/**
 * The S1 merge engine. Pure functions over [SyncChapterEntry] lists — no
 * Android, no database — so the merge rules can be unit-tested directly.
 *
 * The rules (Brief S1, do not improvise):
 * - Per chapter, compare `readAt`. The newer read wins: both `read` and
 *   `lastPageRead` come from the winner. A missing `readAt` counts as older
 *   than any real timestamp.
 * - On a tie (equal `readAt`, or both missing): the higher `lastPageRead` wins.
 * - Read state never regresses: if either side says read, the merged chapter
 *   is read — with the winner's page.
 * - Bookmarks merge by OR, exactly like read: if either side has the chapter
 *   bookmarked, the merged chapter is bookmarked. The stated trade-off:
 *   un-bookmarking on one device does NOT propagate — bookmarks are additive
 *   markers in this slice, mirroring the read-never-regresses rule, and no
 *   removal clock is invented for them.
 * - A chapter present on only one side is carried as-is.
 */
object SyncMerger {

    fun merge(local: List<SyncChapterEntry>, remote: List<SyncChapterEntry>): List<SyncChapterEntry> {
        val merged = LinkedHashMap<SyncKey, SyncChapterEntry>()
        local.forEach { merged[it.key()] = it }
        remote.forEach { entry ->
            val existing = merged[entry.key()]
            merged[entry.key()] = if (existing == null) entry else mergeEntry(existing, entry)
        }
        return merged.values.sortedWith(compareBy({ it.mangaId }, { it.url }))
    }

    fun mergeEntry(local: SyncChapterEntry, remote: SyncChapterEntry): SyncChapterEntry {
        require(local.key() == remote.key()) {
            "Cannot merge entries for different chapters: ${local.key()} vs ${remote.key()}"
        }
        val winner = pickWinner(local, remote)
        val loser = if (winner === local) remote else local
        val bookmark = mergeBookmark(local, remote)
        return winner.copy(
            read = winner.read || loser.read,
            bookmark = bookmark.first,
            bookmarkUpdatedAt = bookmark.second,
            unknownFields = mergeUnknownFields(winner.unknownFields, loser.unknownFields),
        )
    }

    /**
     * The bookmark merges on its own clock, independent of the read/page
     * winner. A real `bookmarkUpdatedAt` beats a missing one, newer beats
     * older, and a tie — or no clock on either side, the pre-clock files —
     * keeps the old additive OR, so nothing is lost where nobody can say
     * which change came last.
     */
    private fun mergeBookmark(local: SyncChapterEntry, remote: SyncChapterEntry): Pair<Boolean, String?> {
        val localTime = local.bookmarkUpdatedAt.toInstantOrNull()
        val remoteTime = remote.bookmarkUpdatedAt.toInstantOrNull()
        return when {
            localTime == null && remoteTime == null -> (local.bookmark || remote.bookmark) to null
            localTime == null -> remote.bookmark to remote.bookmarkUpdatedAt
            remoteTime == null -> local.bookmark to local.bookmarkUpdatedAt
            localTime > remoteTime -> local.bookmark to local.bookmarkUpdatedAt
            remoteTime > localTime -> remote.bookmark to remote.bookmarkUpdatedAt
            else -> (local.bookmark || remote.bookmark) to local.bookmarkUpdatedAt
        }
    }

    /**
     * Stamps this device's chapter entries against what it last published:
     * a bookmark that differs from the published one (set or cleared) gets
     * a fresh clock, strictly later than the one it supersedes; an
     * unchanged one keeps its published clock; a bookmark never published
     * here is stamped now, and a never-published non-bookmark stays
     * unstamped (the entry exists for its reading progress).
     */
    fun stampBookmarks(
        local: List<SyncChapterEntry>,
        published: SyncPublishedState,
        now: Instant,
    ): List<SyncChapterEntry> {
        val previousByKey = published.bookmarks.associateBy { SyncKey(it.mangaId, it.url) }
        return local.map { entry ->
            val previous = previousByKey[entry.key()]
            val stamp = when {
                previous == null -> if (entry.bookmark) nextStamp(now, null) else null
                previous.bookmark == entry.bookmark -> previous.updatedAt
                else -> nextStamp(now, previous.updatedAt)
            }
            entry.copy(bookmarkUpdatedAt = stamp)
        }
    }

    /** A clock value for a change made now, strictly later than [previous] on this device. */
    private fun nextStamp(now: Instant, previous: String?): String {
        val previousTime = previous.toInstantOrNull()
        val next = if (previousTime != null && !now.isAfter(previousTime)) previousTime.plusMillis(1) else now
        return next.toString()
    }

    private fun pickWinner(local: SyncChapterEntry, remote: SyncChapterEntry): SyncChapterEntry {
        val localTime = local.readAt.toInstantOrNull()
        val remoteTime = remote.readAt.toInstantOrNull()
        if (localTime != remoteTime) {
            // A real timestamp always beats a missing one; otherwise newer wins.
            if (localTime == null) return remote
            if (remoteTime == null) return local
            return if (localTime > remoteTime) local else remote
        }
        // Tie: higher page wins. On a full tie the entries agree on everything
        // the merge can see except possibly `read`, which mergeEntry ORs anyway.
        return if (local.lastPageRead >= remote.lastPageRead) local else remote
    }

    private fun String?.toInstantOrNull(): Instant? {
        if (this == null) return null
        return try {
            Instant.parse(this)
        } catch (e: Exception) {
            null
        }
    }

    // region S2 library merge

    /** The merged library state: what gets applied locally and written back. */
    data class LibraryMergeResult(
        val manga: List<SyncLibraryEntry>,
        val categories: List<SyncCategoryEntry>,
        val tombstones: List<SyncTombstone>,
    )

    /**
     * The S2 library merge. Pure, like the chapter merge: no Android, no
     * database. The rules (Brief S2, do not improvise):
     *
     * - Tombstones are minted here, and only here: a manga key or category
     *   name in [published] (what this device last wrote) that is no longer
     *   in this device's local state was removed *here*. Anything this
     *   device never published can never be tombstoned by it — first sync
     *   is additive.
     * - A manga tombstone beats a membership entry whose `favoriteAt` is
     *   older than the deletion; a re-add (newer `favoriteAt`) beats the
     *   tombstone. Merged membership takes the *earlier* `favoriteAt`
     *   (the backup restore's precedent).
     * - A category tombstone beats an entry for that name with an older
     *   `updatedAt`; a re-created category (newer `updatedAt`) beats it.
     *   Between two entries, newer `updatedAt` wins the whole entry.
     *   Category `updatedAt` values are assigned here: unchanged since
     *   [published] keeps the published stamp; changed or new gets [now].
     * - A book's merged categories are the union of both sides, minus any
     *   category that didn't survive the category merge.
     * - Locked metadata merges per field via `MangaUserEdits.mergedWith`,
     *   this device first — the restore precedent.
     * - Post-restore reseed (Dec 2 safeguard): while [published] carries an
     *   `authoritativeAt` instant, a tombstone recorded at or before it is
     *   superseded — and dropped from the file — wherever the restored
     *   local library contradicts it. A tombstone for something the
     *   restore did not bring back applies as usual.
     *
     * [localCategories] arrives with `updatedAt` unset; stamping it is part
     * of the merge because only the merge can see [published].
     */
    fun mergeLibrary(
        localManga: List<SyncLibraryEntry>,
        localCategories: List<SyncCategoryEntry>,
        remoteManga: List<SyncLibraryEntry>,
        remoteCategories: List<SyncCategoryEntry>,
        remoteTombstones: List<SyncTombstone>,
        published: SyncPublishedState,
        now: Instant,
    ): LibraryMergeResult {
        val nowIso = now.toString()
        // Per-book category clocks: unchanged since this device last
        // published keeps the published clock; a changed set is stamped now;
        // a book never published here stays unstamped, so its first merge is
        // additive. Local entries arrive with the clock unset.
        val publishedBooks = published.bookCategories.associateBy { SyncMangaKey(it.sourceId, it.url) }
        val stampedLocalManga = localManga.map { entry ->
            val previous = publishedBooks[entry.key()]
            val stamp = when {
                previous == null -> null
                previous.categories.sorted() == entry.categories.sorted() -> previous.updatedAt
                else -> nextStamp(now, previous.updatedAt)
            }
            entry.copy(categoriesUpdatedAt = stamp)
        }
        // Post-restore reseed: while the published record carries an
        // authoritative instant, tombstones recorded at or before it are
        // superseded by the restored library where the two contradict —
        // the thing is present locally — and drop out of the file.
        val reseedAt = published.authoritativeAt.toInstantOrNull()
        val supersededTombstones = mutableSetOf<String>()

        fun isSuperseded(tombstone: SyncTombstone, presentLocally: Boolean): Boolean {
            if (!presentLocally || reseedAt == null) return false
            val deletedAt = tombstone.deletedAt.toInstantOrNull() ?: return false
            return !deletedAt.isAfter(reseedAt)
        }

        // Stamp local category entries: unchanged since this device last
        // published them keeps the published clock (so the other side's
        // newer edit can still win); anything new or changed is minted now.
        val stampedLocalCategories = localCategories.map { entry ->
            val previous = published.categories[entry.name]
            if (previous != null && previous.order == entry.order && previous.flags == entry.flags) {
                entry.copy(updatedAt = previous.updatedAt)
            } else {
                entry.copy(updatedAt = nowIso)
            }
        }

        // Mint tombstones from the published record.
        val localMangaKeys = stampedLocalManga.map { it.key() }.toSet()
        val minted = mutableListOf<SyncTombstone>()
        published.mangaKeys.forEach { key ->
            if (key !in localMangaKeys) {
                minted += SyncTombstone(
                    kind = SyncTombstone.Kind.MANGA,
                    sourceId = key.sourceId,
                    url = key.url,
                    deletedAt = nowIso,
                )
            }
        }
        val localCategoryNames = localCategories.map { it.name }.toSet()
        published.categories.keys.forEach { name ->
            if (name !in localCategoryNames) {
                minted += SyncTombstone(
                    kind = SyncTombstone.Kind.CATEGORY,
                    name = name,
                    deletedAt = nowIso,
                )
            }
        }

        // All tombstones, one per identity, newest deletion wins.
        val tombstonesByIdentity = LinkedHashMap<String, SyncTombstone>()
        (remoteTombstones + minted).forEach { tombstone ->
            val existing = tombstonesByIdentity[tombstone.identity()]
            tombstonesByIdentity[tombstone.identity()] = if (existing == null) {
                tombstone
            } else {
                val tombstoneTime = tombstone.deletedAt.toInstantOrNull() ?: Instant.MIN
                val existingTime = existing.deletedAt.toInstantOrNull() ?: Instant.MIN
                val (winner, loser) = if (tombstoneTime > existingTime) {
                    tombstone to existing
                } else {
                    existing to tombstone
                }
                val mergedUnknown = mergeUnknownFields(winner.unknownFields, loser.unknownFields)
                if (mergedUnknown === winner.unknownFields) winner else winner.copy(unknownFields = mergedUnknown)
            }
        }
        val tombstones = tombstonesByIdentity.values.toList()
        val categoryTombstones = tombstones
            .filter { it.kind == SyncTombstone.Kind.CATEGORY }
            .associateBy { it.name }
        val mangaTombstones = tombstones
            .filter { it.kind == SyncTombstone.Kind.MANGA }
            .associateBy { SyncMangaKey(it.sourceId, it.url) }

        // Categories: newer updatedAt wins the whole entry; a tombstone
        // beats any entry not strictly newer than the deletion.
        val localCategoriesByName = stampedLocalCategories.associateBy { it.name }
        val remoteCategoriesByName = remoteCategories.associateBy { it.name }
        val mergedCategories = (localCategoriesByName.keys + remoteCategoriesByName.keys)
            .mapNotNull { name ->
                val local = localCategoriesByName[name]
                val remote = remoteCategoriesByName[name]
                val winner = when {
                    local == null -> remote
                    remote == null -> local
                    else -> {
                        val (primary, secondary) = if (
                            (remote.updatedAt.toInstantOrNull() ?: Instant.MIN) >
                            (local.updatedAt.toInstantOrNull() ?: Instant.MIN)
                        ) {
                            remote to local
                        } else {
                            local to remote
                        }
                        val mergedUnknown = mergeUnknownFields(primary.unknownFields, secondary.unknownFields)
                        if (mergedUnknown === primary.unknownFields) {
                            primary
                        } else {
                            primary.copy(unknownFields = mergedUnknown)
                        }
                    }
                } ?: return@mapNotNull null
                val tombstone = categoryTombstones[name]
                if (tombstone != null &&
                    (winner.updatedAt.toInstantOrNull() ?: Instant.MIN) <=
                    (tombstone.deletedAt.toInstantOrNull() ?: Instant.MIN)
                ) {
                    if (isSuperseded(tombstone, presentLocally = local != null)) {
                        supersededTombstones += tombstone.identity()
                        winner
                    } else {
                        null
                    }
                } else {
                    winner
                }
            }
            .sortedWith(compareBy({ it.order }, { it.name }))
        val survivingCategoryNames = mergedCategories.map { it.name }.toSet()

        // Manga: tombstones beat stale membership; membership merges take
        // the earlier favoriteAt; categories are the union, pruned to the
        // categories that survived; metadata merges local-first per field.
        val localMangaByKey = stampedLocalManga.associateBy { it.key() }
        val remoteMangaByKey = remoteManga.associateBy { it.key() }
        val mergedManga = (localMangaByKey.keys + remoteMangaByKey.keys)
            .mapNotNull { key ->
                val local = localMangaByKey[key]
                val remote = remoteMangaByKey[key]
                val candidate = when {
                    local == null -> remote
                    remote == null -> local
                    else -> mergeLibraryEntry(
                        local = local,
                        remote = remote,
                        additiveCategories = key !in publishedBooks,
                    )
                } ?: return@mapNotNull null
                var resolved = candidate
                val tombstone = mangaTombstones[key]
                if (tombstone != null) {
                    val deletedAt = tombstone.deletedAt.toInstantOrNull()
                    // Only (re-)adds strictly after the deletion count. Values
                    // from before it are stale copies of the removed
                    // membership: they must neither veto a re-add nor be
                    // stored back, or the next pass finds only the old clock
                    // and deletes the book again.
                    val reAddedAt = if (deletedAt == null) {
                        null
                    } else {
                        listOfNotNull(local?.favoriteAt, remote?.favoriteAt)
                            .filter { it > deletedAt.toEpochMilli() }
                            .minOrNull()
                    }
                    var survives = reAddedAt != null
                    if (!survives &&
                        isSuperseded(tombstone, presentLocally = local != null)
                    ) {
                        // The restore brought this book back after the
                        // deletion was recorded: the restored library wins
                        // and the tombstone is superseded.
                        supersededTombstones += tombstone.identity()
                        survives = true
                    }
                    if (!survives) return@mapNotNull null
                    if (reAddedAt != null) resolved = candidate.copy(favoriteAt = reAddedAt)
                }
                resolved.copy(
                    categories = resolved.categories
                        .filter { it in survivingCategoryNames }
                        .distinct()
                        .sorted(),
                )
            }
            .sortedWith(compareBy({ it.sourceId }, { it.url }))

        return LibraryMergeResult(
            manga = mergedManga,
            categories = mergedCategories,
            tombstones = tombstones
                .filter { it.identity() !in supersededTombstones }
                .sortedWith(
                    compareBy({ it.kind.name }, { it.sourceId }, { it.url }, { it.name }),
                ),
        )
    }

    private fun mergeLibraryEntry(
        local: SyncLibraryEntry,
        remote: SyncLibraryEntry,
        additiveCategories: Boolean,
    ): SyncLibraryEntry {
        require(local.key() == remote.key()) {
            "Cannot merge entries for different manga: ${local.key()} vs ${remote.key()}"
        }
        val categories = mergeCategories(local, remote, additiveCategories)
        return SyncLibraryEntry(
            sourceId = local.sourceId,
            sourceName = local.sourceName.ifBlank { remote.sourceName },
            sourceLang = local.sourceLang.ifBlank { remote.sourceLang },
            url = local.url,
            title = local.title.ifBlank { remote.title },
            thumbnailUrl = local.thumbnailUrl ?: remote.thumbnailUrl,
            favoriteAt = listOfNotNull(local.favoriteAt, remote.favoriteAt).minOrNull(),
            categories = categories.first,
            userEdits = local.userEdits.mergedWith(remote.userEdits),
            categoriesUpdatedAt = categories.second,
            unknownFields = mergeUnknownFields(local.unknownFields, remote.unknownFields),
        )
    }

    /**
     * Merges H1 forward-compatible unknown fields from two versions of the same
     * record: union of both maps with [primary] winning on key collision. Zero
     * allocation when either side has no unknown fields.
     */
    private fun mergeUnknownFields(
        primary: Map<String, JsonElement>,
        secondary: Map<String, JsonElement>,
    ): Map<String, JsonElement> = when {
        primary.isEmpty() -> secondary
        secondary.isEmpty() -> primary
        else -> secondary + primary
    }

    /**
     * A book's category set merges on its own clock, whole-set newer-wins,
     * so removing a book from a category can propagate. Union — the old
     * additive rule — applies when this device never published the book
     * ([additive]: a first merge must not drop anything), on a tie, and
     * when neither side has a clock (pre-clock files). A real clock beats a
     * missing one.
     */
    private fun mergeCategories(
        local: SyncLibraryEntry,
        remote: SyncLibraryEntry,
        additive: Boolean,
    ): Pair<List<String>, String?> {
        val union = (local.categories + remote.categories).distinct()
        val localTime = local.categoriesUpdatedAt.toInstantOrNull()
        val remoteTime = remote.categoriesUpdatedAt.toInstantOrNull()
        return when {
            additive -> union to listOfNotNull(localTime, remoteTime).maxOrNull()?.toString()
            localTime == null && remoteTime == null -> union to null
            localTime == null -> remote.categories to remote.categoriesUpdatedAt
            remoteTime == null -> local.categories to local.categoriesUpdatedAt
            localTime > remoteTime -> local.categories to local.categoriesUpdatedAt
            remoteTime > localTime -> remote.categories to remote.categoriesUpdatedAt
            else -> union to local.categoriesUpdatedAt
        }
    }

    // endregion
}
