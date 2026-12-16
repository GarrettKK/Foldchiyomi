package eu.kanade.tachiyomi.ui.more

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactoryKey
import eu.kanade.tachiyomi.extension.util.ExtensionInstaller
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.ProgressListener
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.network.newCachelessCallWithProgress
import eu.kanade.tachiyomi.util.storage.getUriCompat
import eu.kanade.tachiyomi.util.storage.saveTo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.app.di.appGraph
import tachiyomi.domain.release.interactor.GetApplicationRelease
import tachiyomi.core.common.util.system.logcat
import java.io.File

@AssistedInject
class NewUpdateScreenModel(
    @Assisted changelogInfo: String,
    @Assisted private val downloadLink: String,
    private val context: Context,
    private val network: NetworkHelper,
) : ViewModel() {

    val state: StateFlow<NewUpdateScreenModel.State>
        field = MutableStateFlow<NewUpdateScreenModel.State>(State(changelogInfo = changelogInfo))

    @AssistedFactory
    @ManualViewModelAssistedFactoryKey
    @ContributesIntoMap(AppScope::class)
    interface Factory : ManualViewModelAssistedFactory {
        fun create(changelogInfo: String, downloadLink: String): NewUpdateScreenModel
    }

    private val apkFile = File(context.externalCacheDir, "update-${java.util.UUID.randomUUID()}.apk")

    private var downloadJob: Job? = null

    fun startDownload(digest: String? = null) {
        if (downloadJob?.isActive == true) return

        downloadJob = viewModelScope.launch {
            state.update { it.copy(downloadProgress = 0, stage = Stage.Downloading) }
            try {
                withContext(Dispatchers.IO) {
                    // Each screen instance downloads to a unique file, so
                    // drop APKs left behind by earlier update screens (and
                    // the old fixed-name file) before fetching a new one;
                    // otherwise every abandoned download keeps a full APK
                    // in external cache forever. This instance's own file
                    // does not exist yet, so nothing in use is removed.
                    context.externalCacheDir?.listFiles()?.forEach { file ->
                        if ((file.name.startsWith("update") && file.name.endsWith(".apk")) ||
                            (file.name.startsWith("inkcurl") && file.name.endsWith(".part.apk"))
                        ) {
                            file.delete()
                        }
                    }
                    val checksum = digest ?: run {
                        val latest = context.appGraph.updateChecker.checkForUpdate(forceCheck = true)
                        check(latest is GetApplicationRelease.Result.NewUpdate)
                        check(latest.release.downloadLink == downloadLink)
                        latest.release.digest
                    }
                    val expected = checksum?.takeIf { it.matches(Regex("sha256:[0-9a-f]{64}")) }
                        ?: error("No verified release digest")
                    downloadApk(expected)
                }
                state.update { it.copy(downloadProgress = 100, stage = Stage.Downloaded) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e)
                apkFile.delete()
                state.update { it.copy(stage = Stage.Failed) }
            }
        }
    }

    private suspend fun downloadApk(expected: String) {
        val progressListener = object : ProgressListener {
            // Progress of the download
            var savedProgress = 0

            // Keep track of the last update sent to avoid updating the state too often.
            var lastTick = 0L

            override fun update(bytesRead: Long, contentLength: Long, done: Boolean) {
                val progress = (100 * (bytesRead.toFloat() / contentLength)).toInt()
                val currentTime = System.currentTimeMillis()
                if (progress > savedProgress && currentTime - 200 > lastTick) {
                    savedProgress = progress
                    lastTick = currentTime
                    state.update { it.copy(downloadProgress = progress) }
                }
            }
        }

        val response = network.client.newCachelessCallWithProgress(GET(downloadLink), progressListener).awaitSuccess()
        response.use {
            val partial = File.createTempFile("inkcurl", ".part.apk", apkFile.parentFile)
            try {
                it.body.source().saveTo(partial)
                verifyApk(partial, expected)
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                check(partial.renameTo(apkFile))
            } finally {
                partial.delete()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun verifyApk(file: File, expected: String) {
        val hash = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            java.security.DigestInputStream(input, hash).use { stream ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (stream.read(buffer) != -1) {
                    // Stream the APK through the digest without buffering it in memory.
                }
            }
        }
        check("sha256:" + hash.digest().joinToString("") { "%02x".format(it) } == expected)
        val manager = context.packageManager
        val flags = android.content.pm.PackageManager.GET_SIGNATURES
        val installed = manager.getPackageInfo(context.packageName, flags)
        val candidate = checkNotNull(manager.getPackageArchiveInfo(file.absolutePath, flags))
        check(candidate.packageName == context.packageName)
        val signers = installed.signatures?.toSet().orEmpty()
        check(signers.isNotEmpty() && candidate.signatures?.toSet() == signers)
        check(androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(candidate) >
            androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(installed))
    }

    fun installUpdate() {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkFile.getUriCompat(context), ExtensionInstaller.APK_MIME)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION
        }
        context.startActivity(intent)
    }

    @Immutable
    data class State(
        val changelogInfo: String,
        val downloadProgress: Int = 0,
        val stage: Stage = Stage.Available,
    )

    enum class Stage {
        Available,
        Downloading,
        Downloaded,
        Failed,
    }
}
