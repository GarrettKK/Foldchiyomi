package ca.mpreg.webgpuviewer.renderer

import androidx.webgpu.AdapterType
import androidx.webgpu.GPUAdapter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Passive, process-local hardware signal. Reading it never initializes Dawn or creates an adapter.
 */
object WebGpuAdapterIdentity {
    private val mutableRenderer = MutableStateFlow<String?>(null)
    val renderer = mutableRenderer.asStateFlow()

    internal fun capture(adapter: GPUAdapter) {
        // An optional diagnostic must not turn a working renderer into an init failure.
        val renderer = runCatching {
            val info = adapter.getInfo()
            if (info.adapterType == AdapterType.CPU) return@runCatching null
            val label = sequenceOf(info.device, info.description)
                .map { value -> value.replace(Regex("\\s+"), " ").trim() }
                .filter { it.isNotEmpty() && !it.equals("unknown", ignoreCase = true) }
                .distinct()
                .joinToString(" · ")
                .take(200)
            label.takeIf { it.isNotBlank() && !SOFTWARE_RENDERER.containsMatchIn(it) }
        }.getOrNull()
        if (renderer != null) mutableRenderer.value = renderer
    }

    private val SOFTWARE_RENDERER = Regex("swiftshader|llvmpipe|lavapipe|software rasterizer", RegexOption.IGNORE_CASE)
}
