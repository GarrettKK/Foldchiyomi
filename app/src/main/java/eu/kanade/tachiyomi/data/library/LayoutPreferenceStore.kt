package eu.kanade.tachiyomi.data.library

import android.content.Context
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.data.track.TrackerManager
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import logcat.LogPriority
import mihon.core.metro.AppCoroutineScope
import tachiyomi.core.common.preference.TriState
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.library.model.LibraryDisplayMode
import tachiyomi.domain.library.model.LibrarySort
import tachiyomi.domain.library.model.sort
import tachiyomi.domain.library.service.LibraryPreferences

enum class LibraryPosture {
    CoverNarrow,
    InnerSquare,
    TabletPortrait,
    TabletLandscape,
    StandardPhone,
}

internal val LibraryPosture.defaultHomeColumns: Int
    get() = when (this) {
        LibraryPosture.StandardPhone, LibraryPosture.CoverNarrow -> 2
        LibraryPosture.InnerSquare -> 3
        LibraryPosture.TabletPortrait, LibraryPosture.TabletLandscape -> 4
    }

data class LibraryDisplayProfile(
    val mode: LibraryDisplayMode,
    val columns: Int,
    val homeColumns: Int,
)

enum class LibraryFilter(val key: String, val legacy: (LibraryPreferences) -> TriState) {
    Downloaded("downloaded", { it.filterDownloaded.get() }),
    Unread("unread", { it.filterUnread.get() }),
    Started("started", { it.filterStarted.get() }),
    Bookmarked("bookmarked", { it.filterBookmarked.get() }),
    Completed("completed", { it.filterCompleted.get() }),
    CustomInterval("customInterval", { it.filterIntervalCustom.get() }),
}

data class CategoryLayoutPreferences(
    val sort: LibrarySort,
    val filters: Map<LibraryFilter, TriState>,
    val trackerFilters: Map<Long, TriState>,
    val randomSeed: Int,
)

@Inject
@SingleIn(AppScope::class)
class LayoutPreferenceStore(
    context: Context,
    @AppCoroutineScope private val scope: CoroutineScope,
    private val preferences: LibraryPreferences,
    private val getCategories: GetCategories,
    private val trackerManager: TrackerManager,
) {
    private val file = File(context.filesDir, "layout_prefs_v1.json")
    private val backup = File(context.filesDir, "layout_prefs_v1.pre_migration.bak.json")
    private val preMigration = File(context.filesDir, "layout_prefs.pre_migration.bak.json")
    private val mutex = Mutex()
    private val current = MutableStateFlow<JsonObject?>(null)
    val changes = current.asStateFlow()
    val categoryChanges = changes.map { it?.obj(CATEGORIES) }.distinctUntilChanged()

    enum class Problem { Recovered, Unreadable, NewerVersion, WriteFailed }

    private val currentProblem = MutableStateFlow<Problem?>(null)
    val problem = currentProblem.asStateFlow()

    private var readOnly = false

    init {
        scope.launch(Dispatchers.IO) {
            mutex.withLock { initialize() }
        }
    }

    fun category(snapshot: JsonObject?, category: Category?): CategoryLayoutPreferences {
        val entry = snapshot?.obj(category.key())
        val filters = entry?.obj(FILTERS)
        val trackers = entry?.obj(TRACKERS)
        return CategoryLayoutPreferences(
            sort = entry?.string(SORT)?.let(LibrarySort::deserialize)
                ?: category?.sort ?: preferences.sortingMode.get(),
            filters = LibraryFilter.entries.associateWith { filter ->
                filters?.triState(filter.key) ?: filter.legacy(preferences)
            },
            trackerFilters = trackerManager.trackers.associate { tracker ->
                val legacy = preferences.filterTracking(tracker.id.toInt())
                tracker.id to (trackers?.triState(tracker.id.toString()) ?: legacy.get())
            },
            randomSeed = entry?.int(RANDOM_SEED) ?: preferences.randomSortSeed.get(),
        )
    }

    fun display(snapshot: JsonObject?, posture: LibraryPosture, isLandscape: Boolean): LibraryDisplayProfile {
        val entry = snapshot?.obj(PROFILES)?.obj(posture.name)
        val legacyHome = if (isLandscape) preferences.homeLandscapeColumns else preferences.homePortraitColumns
        return LibraryDisplayProfile(
            mode = entry?.string(MODE)?.let(LibraryDisplayMode::deserialize) ?: preferences.displayMode.get(),
            columns = entry?.int(COLUMNS)?.takeIf { it in 0..10 }
                ?: (if (isLandscape) preferences.landscapeColumns else preferences.portraitColumns).get(),
            homeColumns = entry?.int(HOME_COLUMNS)?.takeIf { it in 0..10 }
                ?: if (legacyHome.isSet()) legacyHome.get() else posture.defaultHomeColumns,
        )
    }

    suspend fun toggleFilter(category: Category?, filter: LibraryFilter) {
        editCategory(category) { entry, values ->
            val filters = entry.obj(FILTERS).orEmptyObject()
            val value = JsonPrimitive(values.filters.getValue(filter).next().name)
            entry.with(FILTERS, filters.with(filter.key, value))
        }
    }

    suspend fun toggleTracker(category: Category?, id: Long) {
        editCategory(category) { entry, values ->
            val state = values.trackerFilters[id] ?: TriState.DISABLED
            entry.with(TRACKERS, entry.obj(TRACKERS).orEmptyObject().with(id.toString(), JsonPrimitive(state.next().name)))
        }
    }

    suspend fun setSort(category: Category?, sort: LibrarySort) {
        editCategory(category) { entry, _ ->
            val updated = entry.with(SORT, JsonPrimitive(sort.serialize()))
            if (sort.type == LibrarySort.Type.Random) {
                updated.with(RANDOM_SEED, JsonPrimitive(Random.nextInt()))
            } else {
                updated
            }
        }
    }

    suspend fun setMode(posture: LibraryPosture, isLandscape: Boolean, mode: LibraryDisplayMode) {
        editProfile(posture, isLandscape, MODE, JsonPrimitive(mode.serialize()))
    }

    suspend fun setColumns(posture: LibraryPosture, isLandscape: Boolean, columns: Int, home: Boolean) {
        val key = if (home) HOME_COLUMNS else COLUMNS
        editProfile(posture, isLandscape, key, JsonPrimitive(columns.coerceIn(0, 10)))
    }

    private suspend fun editCategory(
        category: Category?,
        transform: (JsonObject, CategoryLayoutPreferences) -> JsonObject,
    ) {
        update { root ->
            val categories = root.obj(CATEGORIES).orEmptyObject()
            val values = category(categories, category)
            val previous = categories.obj(category.key())
            val entry = previous ?: encode(values)
            val edited = LayoutPreferenceTransfer.stamp(
                previous.orEmptyObject(),
                transform(entry, values),
                System.currentTimeMillis(),
            )
            root.with(CATEGORIES, categories.with(category.key(), edited))
        }
    }

    private suspend fun editProfile(posture: LibraryPosture, isLandscape: Boolean, key: String, value: JsonPrimitive) {
        update { root ->
            val profiles = root.obj(PROFILES).orEmptyObject()
            val profile = profiles.obj(posture.name).orEmptyObject()
            val defaults = display(root, posture, isLandscape)
            val initialized = JsonObject(
                mapOf(
                    MODE to JsonPrimitive(defaults.mode.serialize()),
                    COLUMNS to JsonPrimitive(defaults.columns),
                    HOME_COLUMNS to JsonPrimitive(defaults.homeColumns),
                ) + profile,
            )
            val edited = LayoutPreferenceTransfer.stamp(
                profile,
                initialized.with(key, value),
                System.currentTimeMillis(),
            )
            root.with(PROFILES, profiles.with(posture.name, edited))
        }
    }

    internal suspend fun exportLayout(includeCategories: Boolean = true): JsonObject? = withContext(Dispatchers.IO) {
        mutex.withLock {
            initialize()
            current.value?.takeUnless { readOnly }?.let {
                LayoutPreferenceTransfer.export(it, categoryNamesById(), includeCategories)
            }
        }
    }

    internal suspend fun importLayout(portable: JsonObject, includeCategories: Boolean = true) {
        if (!acceptsPortable(portable)) return
        update { document ->
            LayoutPreferenceTransfer.import(document, portable, categoryNamesById(), includeCategories)
        }
    }

    internal fun acceptsPortable(document: JsonObject): Boolean =
        document.int("version") == VERSION && document.hasKnownStructure(portable = true)

    private suspend fun categoryNamesById(): Map<String, String> =
        getCategories.await().associate { it.id.toString() to it.name }

    private suspend fun update(transform: suspend (JsonObject) -> JsonObject) = withContext(Dispatchers.IO) {
        mutex.withLock {
            initialize()
            if (readOnly) return@withLock

            val previous = current.value ?: return@withLock
            val updated = transform(previous)
            if (previous == updated || !updated.hasKnownStructure()) return@withLock

            try {
                // Keep the exact original bytes independently of the rolling recovery copy.
                if (!preMigration.exists() && read(file).first != null) {
                    writeAtomically(preMigration, file.readBytes())
                }
                writeAtomically(backup, previous)
                writeAtomically(file, updated)
                current.value = updated
                currentProblem.value = null
            } catch (e: Exception) {
                currentProblem.value = Problem.WriteFailed
                logcat(LogPriority.ERROR, e)
            }
        }
    }

    private suspend fun initialize() {
        if (current.value != null || readOnly) return

        val filesExist = file.exists() || backup.exists() || preMigration.exists()
        val (primary, primaryIsNewer) = read(file)
        val (backupDocument, backupIsNewer) = read(backup)
        val recovery = backupDocument ?: read(preMigration).first
        if (primaryIsNewer || backupIsNewer) {
            readOnly = true
            current.value = primary ?: backupDocument
            currentProblem.value = Problem.NewerVersion
        } else if (primary != null) {
            current.value = primary
        } else if (recovery != null) {
            current.value = recovery
            currentProblem.value = Problem.Recovered
        } else if (filesExist) {
            readOnly = true
            currentProblem.value = Problem.Unreadable
        } else {
            try {
                val categories = (listOf(null) + getCategories.await()).associate { category ->
                    category.key() to encode(category(null, category))
                }
                val seed = JsonObject(
                    mapOf(
                        "version" to JsonPrimitive(VERSION),
                        CATEGORIES to JsonObject(categories),
                        PROFILES to JsonObject(emptyMap()),
                    ),
                )
                writeAtomically(backup, seed)
                writeAtomically(file, seed)
                current.value = seed
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                currentProblem.value = Problem.WriteFailed
                logcat(LogPriority.ERROR, e)
            }
        }
    }

    private fun read(path: File): Pair<JsonObject?, Boolean> {
        if (!path.exists()) return null to false
        return try {
            val root = Json.parseToJsonElement(path.readText()) as JsonObject
            val version = root.int("version")
            when {
                version == VERSION && root.hasKnownStructure() -> root to false
                version != null && version > VERSION -> null to true
                else -> null to false
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            null to false
        }
    }

    private fun JsonObject.hasKnownStructure(portable: Boolean = false): Boolean {
        val categories = obj(CATEGORIES) ?: return false
        val profiles = obj(PROFILES) ?: return false
        return categories.all { (key, value) ->
            val namedCategory = if (portable) key.startsWith("category:") else key.toLongOrNull() != null
            if (key != "default" && !namedCategory) return@all true
            val entry = value as? JsonObject ?: return@all false
            (FILTERS !in entry || entry.obj(FILTERS) != null) &&
                (TRACKERS !in entry || entry.obj(TRACKERS) != null) &&
                (SORT !in entry || (entry[SORT] as? JsonPrimitive)?.isString == true) &&
                (RANDOM_SEED !in entry || entry.int(RANDOM_SEED) != null)
        } && profiles.all { (key, value) ->
            if (LibraryPosture.entries.none { it.name == key }) return@all true
            val entry = value as? JsonObject ?: return@all false
            (MODE !in entry || (entry[MODE] as? JsonPrimitive)?.isString == true) &&
                (COLUMNS !in entry || (entry.int(COLUMNS) ?: -1) in 0..10) &&
                (HOME_COLUMNS !in entry || (entry.int(HOME_COLUMNS) ?: -1) in 0..10)
        }
    }

    private fun writeAtomically(target: File, document: JsonObject) =
        writeAtomically(target, document.toString().toByteArray(Charsets.UTF_8))

    private fun writeAtomically(target: File, bytes: ByteArray) {
        val temp = File.createTempFile(target.name, ".tmp", target.parentFile)
        try {
            temp.outputStream().use { stream ->
                stream.write(bytes)
                stream.flush()
                stream.fd.sync()
            }
            Files.move(
                temp.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } finally {
            temp.delete()
        }
    }

    private fun encode(values: CategoryLayoutPreferences): JsonObject = JsonObject(
        mapOf(
            SORT to JsonPrimitive(values.sort.serialize()),
            RANDOM_SEED to JsonPrimitive(values.randomSeed),
            FILTERS to JsonObject(values.filters.mapKeys { it.key.key }.mapValues { JsonPrimitive(it.value.name) }),
            TRACKERS to JsonObject(values.trackerFilters.mapKeys { it.key.toString() }.mapValues { JsonPrimitive(it.value.name) }),
        ),
    )

    private fun Category?.key(): String = this?.id?.toString() ?: "default"
    private fun JsonObject?.orEmptyObject() = this ?: JsonObject(emptyMap())
    private fun JsonObject.obj(key: String) = this[key] as? JsonObject
    private fun JsonObject.int(key: String) = (this[key] as? JsonPrimitive)?.intOrNull
    private fun JsonObject.string(key: String) = (this[key] as? JsonPrimitive)?.content
    private fun JsonObject.triState(key: String) = TriState.entries.find { it.name == string(key) }
    private fun JsonObject.with(key: String, value: JsonElement) = JsonObject(this + (key to value))

    private companion object {
        const val VERSION = 1
        const val CATEGORIES = "categories"
        const val PROFILES = "profiles"
        const val SORT = "sort"
        const val FILTERS = "filters"
        const val TRACKERS = "trackers"
        const val RANDOM_SEED = "randomSeed"
        const val MODE = "mode"
        const val COLUMNS = "columns"
        const val HOME_COLUMNS = "homeColumns"
    }
}
