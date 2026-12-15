package eu.kanade.tachiyomi.data.sync

import android.content.Context
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat

/**
 * Persists [SyncPublishedState] as one small JSON file in private storage.
 *
 * Deliberately not a database table (the same call the download health
 * store made): the record is a per-device cache about what this device
 * last wrote to the sync file, and losing it only degrades the next pass
 * to an additive first sync — the safe direction.
 */
@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class FileSyncPublishedStore(
    private val context: Context,
) : SyncPublishedStore {

    private val json = Json { ignoreUnknownKeys = true }
    private val file: File
        get() = File(context.filesDir, FILE_NAME)
    private val tempFile: File
        get() = File(context.filesDir, TEMP_FILE_NAME)

    private val mutex = Mutex()
    private var cached: SyncPublishedState? = null

    override suspend fun load(): SyncPublishedState = mutex.withLock {
        cached?.let { return@withLock it }
        val loaded = withContext(Dispatchers.IO) {
            try {
                val storeFile = file
                if (!storeFile.exists()) return@withContext SyncPublishedState()
                json.decodeFromString<SyncPublishedState>(storeFile.readText())
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Failed to load sync published state" }
                SyncPublishedState()
            }
        }
        cached = loaded
        loaded
    }

    override suspend fun save(state: SyncPublishedState) {
        mutex.withLock {
            cached = state
            withContext(Dispatchers.IO) {
                val target = file
                val tmp = tempFile
                try {
                    target.parentFile?.mkdirs()
                    val encoded = json.encodeToString(state).encodeToByteArray()
                    FileOutputStream(tmp).use { out ->
                        out.write(encoded)
                        out.flush()
                        out.fd.sync()
                    }
                    try {
                        Files.move(
                            tmp.toPath(),
                            target.toPath(),
                            StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING,
                        )
                    } catch (_: AtomicMoveNotSupportedException) {
                        Files.move(
                            tmp.toPath(),
                            target.toPath(),
                            StandardCopyOption.REPLACE_EXISTING,
                        )
                    }
                } catch (e: Exception) {
                    tmp.delete()
                    logcat(LogPriority.ERROR, e) { "Failed to save sync published state" }
                }
            }
        }
    }

    override suspend fun clear() {
        mutex.withLock {
            cached = SyncPublishedState()
            withContext(Dispatchers.IO) {
                try {
                    file.delete()
                    tempFile.delete()
                } catch (e: Exception) {
                    logcat(LogPriority.ERROR, e) { "Failed to clear sync published state" }
                }
            }
        }
    }

    private companion object {
        const val FILE_NAME = "inkcurl-sync-published.json"
        const val TEMP_FILE_NAME = "inkcurl-sync-published.json.tmp"
    }
}
