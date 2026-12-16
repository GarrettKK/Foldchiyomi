package tachiyomi.domain.release.interactor

import dev.zacsweers.metro.Inject
import tachiyomi.domain.release.model.Release
import tachiyomi.domain.release.service.ReleaseService

@Inject
class GetApplicationRelease(
    private val service: ReleaseService,
) {
    suspend fun await(arguments: Arguments): Result {
        val release = service.latest(arguments) ?: return Result.NoNewUpdate

        // Check if latest version is different from current version
        val isNewVersion = isNewVersion(
            arguments.isNightly,
            arguments.commitCount,
            arguments.versionName,
            release.version,
        )
        return when {
            isNewVersion -> Result.NewUpdate(release)
            else -> Result.NoNewUpdate
        }
    }

    private fun isNewVersion(
        isNightly: Boolean,
        commitCount: Int,
        versionName: String,
        versionTag: String,
    ): Boolean {
        if (isNightly) {
            return versionTag.removePrefix("r").toIntOrNull()?.let { it > commitCount } ?: false
        }
        return newerStableTag(versionName, versionTag)
    }

    data class Arguments(
        val isFoss: Boolean,
        val isNightly: Boolean,
        val commitCount: Int,
        val versionName: String,
        val repository: String,
        val forceCheck: Boolean = false,
    )

    sealed interface Result {
        data class NewUpdate(val release: Release) : Result
        data object NoNewUpdate : Result
        data object OsTooOld : Result
    }
}

private val stableVersion = Regex("""(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)""")

fun newerStableTag(installed: String, tag: String): Boolean {
    if (!tag.startsWith("v")) return false
    val current = stableVersion.matchEntire(installed.removePrefix("v"))?.groupValues ?: return false
    val candidate = stableVersion.matchEntire(tag.drop(1))?.groupValues ?: return false
    val old = current.drop(1).map { it.toIntOrNull() ?: return false }
    val next = candidate.drop(1).map { it.toIntOrNull() ?: return false }
    val changed = old.indices.firstOrNull { old[it] != next[it] } ?: return false
    return next[changed] > old[changed]
}
