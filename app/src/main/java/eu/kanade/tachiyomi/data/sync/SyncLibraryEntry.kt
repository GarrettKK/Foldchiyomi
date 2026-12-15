package eu.kanade.tachiyomi.data.sync

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.JsonElement
import tachiyomi.domain.manga.model.MangaUserEdits

/**
 * The cross-device identity of a library book: its source id + url.
 *
 * Source ids are stable across devices (an MD5 hash of the extension's
 * name/language/version, `HttpSource.generateId`), and the url is the book's
 * address within that source. Local row ids never travel — they differ
 * between devices for the same book.
 */
@Serializable
data class SyncMangaKey(
    val sourceId: Long,
    val url: String,
)

/**
 * One library book, as stored in `inkcurl-sync.json` (format version 2).
 *
 * An entry exists only for a book that is in the library on at least one
 * device: [favoriteAt] is the membership clock (the first time the book was
 * added, following the backup restore's precedent). [categories] holds
 * category *names* — names are unique in the library and are the categories'
 * cross-device identity; local category ids never travel.
 *
 * [userEdits] is the reader's own locked metadata layer, carried whole: the
 * merge follows `MangaUserEdits.mergedWith`, per field, exactly as a backup
 * restore does. The source's raw values are never synced — each device
 * re-reads those from its own source refresh.
 *
 * [sourceName]/[sourceLang] name the source for a device that doesn't have
 * the extension installed, so the book can be created there with its source
 * named (the Lady Killer case) instead of arriving anonymous.
 */
@Serializable
data class SyncLibraryEntry(
    val sourceId: Long,
    val sourceName: String = "",
    val sourceLang: String = "",
    val url: String,
    val title: String,
    val thumbnailUrl: String? = null,
    val favoriteAt: Long? = null,
    val categories: List<String> = emptyList(),
    val userEdits: MangaUserEdits = MangaUserEdits(),
    /**
     * The clock for [categories] as a whole: an ISO-8601 instant minted by
     * the sync layer when this device changes the book's category set
     * relative to what it last published. Newer wins the whole set, so a
     * removal can propagate. Null when never changed here (or written
     * before the clock existed): the merge then keeps the old union rule.
     */
    val categoriesUpdatedAt: String? = null,
    /** Unknown keys carried through a decode→encode round trip (H1). */
    @Transient
    val unknownFields: Map<String, JsonElement> = emptyMap(),
)

fun SyncLibraryEntry.key(): SyncMangaKey = SyncMangaKey(sourceId, url)

/**
 * One library category, as stored in `inkcurl-sync.json`. Keyed by [name].
 *
 * [updatedAt] is the entry's merge clock, an ISO-8601 instant minted by the
 * sync layer when it first observes a change (the database keeps no
 * per-category modification timestamp). Newer wins the whole entry.
 */
@Serializable
data class SyncCategoryEntry(
    val name: String,
    val order: Long,
    val flags: Long,
    val updatedAt: String = "",
    /** Unknown keys carried through a decode→encode round trip (H1). */
    @Transient
    val unknownFields: Map<String, JsonElement> = emptyMap(),
)

/**
 * A deletion marker, kept in the sync file (never in the database).
 *
 * A manga tombstone beats any membership entry whose `favoriteAt` is older
 * than [deletedAt]; a book re-added after the removal (newer `favoriteAt`)
 * beats the tombstone. A category tombstone beats any entry for that name
 * with an older `updatedAt`. Tombstones are kept permanently in S2 — each
 * is ~100 bytes and pruning is a later slice's problem.
 *
 * Tombstones are minted only for things this device itself last published
 * (see [SyncPublishedState]): an absence in this device's library for
 * something it never published means "not here yet", never "deleted".
 */
@Serializable
data class SyncTombstone(
    val kind: Kind,
    val sourceId: Long = 0,
    val url: String = "",
    val name: String = "",
    val deletedAt: String,
    /** Unknown keys carried through a decode→encode round trip (H1). */
    @Transient
    val unknownFields: Map<String, JsonElement> = emptyMap(),
) {
    @Serializable
    enum class Kind {
        @SerialName("manga")
        MANGA,

        @SerialName("category")
        CATEGORY,
    }

    /** Identity within the tombstone list: one tombstone per deleted thing. */
    fun identity(): String = when (kind) {
        Kind.MANGA -> "manga:$sourceId:$url"
        Kind.CATEGORY -> "category:$name"
    }
}

/**
 * What this device last wrote to the sync file: the manga keys it published
 * as in-library, and the category entries it published.
 *
 * This small record is the only thing that lets the sync layer tell a
 * removal apart from a book that simply hasn't arrived yet, so it is what
 * makes deletions safe. It lives in private storage as JSON (the
 * [FileSyncPublishedStore] pattern follows the download health store); it
 * is not a database migration. Losing it degrades to "first sync" —
 * additive, nothing deleted — never to data loss.
 */
@Serializable
data class SyncPublishedState(
    val mangaKeys: Set<SyncMangaKey> = emptySet(),
    val categories: Map<String, SyncCategoryEntry> = emptyMap(),
    /**
     * Set only by a post-restore reseed: the instant the restored library
     * became authoritative on this device. While present, the merger
     * treats a tombstone recorded at or before this instant as superseded
     * when the restored library contradicts it (the book or category is
     * present locally), and drops that tombstone from the file — a stale
     * deletion must not silently re-delete what a restore brought back.
     * Cleared by the next successful pass, which saves a fresh record
     * without it; by then the superseded tombstones are already gone.
     */
    val authoritativeAt: String? = null,
    /**
     * Per-chapter bookmark state as last published, so the next pass can
     * tell a bookmark this device changed from one it merely received —
     * including an un-bookmark, which otherwise leaves no trace.
     */
    val bookmarks: List<PublishedBookmark> = emptyList(),
    /** Per-book category sets as last published; same purpose as [bookmarks]. */
    val bookCategories: List<PublishedBookCategories> = emptyList(),
    /**
     * Tree URI of the sync folder this published record belongs to (H2/T4).
     * Null on unbound legacy records written before folder binding existed;
     * a sync pass only trusts a record whose [folderUri] matches the pass's
     * folder, degrading any mismatch or legacy null to an additive first sync.
     */
    val folderUri: String? = null,
)

@Serializable
data class PublishedBookmark(
    val mangaId: Long,
    val url: String,
    val bookmark: Boolean,
    val updatedAt: String? = null,
)

@Serializable
data class PublishedBookCategories(
    val sourceId: Long,
    val url: String,
    val categories: List<String> = emptyList(),
    val updatedAt: String? = null,
)
