package ca.mpreg.webgpuviewer.draw

import androidx.webgpu.BlendFactor
import androidx.webgpu.BlendOperation
import androidx.webgpu.BufferUsage
import androidx.webgpu.GPUBindGroupDescriptor
import androidx.webgpu.GPUBindGroupEntry
import androidx.webgpu.GPUBlendComponent
import androidx.webgpu.GPUBlendState
import androidx.webgpu.GPUBufferDescriptor
import androidx.webgpu.GPUColorTargetState
import androidx.webgpu.GPUFragmentState
import androidx.webgpu.GPUPrimitiveState
import androidx.webgpu.GPURenderPassEncoder
import androidx.webgpu.GPURenderPipelineDescriptor
import androidx.webgpu.GPUShaderModuleDescriptor
import androidx.webgpu.GPUShaderSourceWGSL
import androidx.webgpu.GPUVertexState
import androidx.webgpu.PrimitiveTopology
import ca.mpreg.webgpuviewer.renderer.FormatKeyed
import ca.mpreg.webgpuviewer.renderer.WebGpuRenderer
import ca.mpreg.webgpuviewer.renderer.groupLayout
import ca.mpreg.webgpuviewer.renderer.setTransientBindGroup
import java.nio.ByteBuffer
import java.nio.ByteOrder

private val device get() = WebGpuRenderer.device

private val pipelines = FormatKeyed { format ->
    val shaderModule = device.createShaderModule(
        GPUShaderModuleDescriptor(
            shaderSourceWGSL = GPUShaderSourceWGSL(SHADE_SHADER)
        )
    )
    device.createRenderPipeline(
        GPURenderPipelineDescriptor(
            vertex = GPUVertexState(module = shaderModule, entryPoint = "vs_main"),
            fragment = GPUFragmentState(
                module = shaderModule, entryPoint = "fs_main", targets = arrayOf(
                    GPUColorTargetState(
                        format = format, blend = GPUBlendState(
                            color = GPUBlendComponent(
                                srcFactor = BlendFactor.SrcAlpha,
                                dstFactor = BlendFactor.OneMinusSrcAlpha,
                                operation = BlendOperation.Add
                            ), alpha = GPUBlendComponent(
                                srcFactor = BlendFactor.Zero,
                                dstFactor = BlendFactor.One,
                                operation = BlendOperation.Add
                            )
                        )
                    )
                )
            ),
            primitive = GPUPrimitiveState(topology = PrimitiveTopology.TriangleList)
        )
    )
}

private const val SHADE_SHADER = """
struct Params {
    rect: vec4<f32>,  // left, top, right, bottom, normalised 0-1
    color: vec4<f32>, // rgb, and the alpha at the dark edge
    edge: vec4<f32>,  // x: 1 when the right edge is the dark one, 0 for the left
}

@group(0) @binding(0) var<uniform> params: Params;

struct VertexOutput {
    @builtin(position) position: vec4<f32>,
    @location(0) across: f32,
}

@vertex
fn vs_main(@builtin(vertex_index) vertex_index: u32) -> VertexOutput {
    var positions = array<vec2<f32>, 6>(
        vec2<f32>(0.0, 0.0),
        vec2<f32>(0.0, 1.0),
        vec2<f32>(1.0, 0.0),
        vec2<f32>(1.0, 0.0),
        vec2<f32>(0.0, 1.0),
        vec2<f32>(1.0, 1.0)
    );

    let pos = positions[vertex_index];

    let x = mix(params.rect.x, params.rect.z, pos.x);
    let y = mix(params.rect.y, params.rect.w, pos.y);

    var out: VertexOutput;
    out.position = vec4<f32>(x * 2.0 - 1.0, 1.0 - y * 2.0, 0.0, 1.0);
    out.across = pos.x;
    return out;
}

@fragment
fn fs_main(in: VertexOutput) -> @location(0) vec4<f32> {
    // 0 at the light edge, 1 at the dark one; squared, so it falls off as a shadow does
    // rather than as a ramp.
    let depth = mix(1.0 - in.across, in.across, params.edge.x);
    return vec4<f32>(params.color.rgb, params.color.a * depth * depth);
}
"""

private val byteBufferLocal = ThreadLocal.withInitial {
    ByteBuffer.allocateDirect(48).order(ByteOrder.nativeOrder())
}

/**
 * Shades a rectangle from nothing at one vertical edge to [color] - at its own alpha - at the
 * other: the right one where [darkRight], else the left. Coordinates are normalised to [0, 1].
 *
 * Into an existing pass, as [rect] is, and with a uniform buffer of its own for the same reason.
 * The target's alpha is left as it was: this only darkens what is already there.
 */
fun Draw.shade(
    pass: GPURenderPassEncoder,
    /** Format of [pass]'s colour attachment - see [FormatKeyed]. */
    format: Int,
    x1: Float,
    y1: Float,
    x2: Float,
    y2: Float,
    color: Int,
    darkRight: Boolean,
) {
    val byteBuffer = byteBufferLocal.get()
    byteBuffer.clear()
    byteBuffer.putFloat(x1)
    byteBuffer.putFloat(y1)
    byteBuffer.putFloat(x2)
    byteBuffer.putFloat(y2)
    byteBuffer.putFloat(((color shr 16) and 0xFF) / 255f)
    byteBuffer.putFloat(((color shr 8) and 0xFF) / 255f)
    byteBuffer.putFloat((color and 0xFF) / 255f)
    byteBuffer.putFloat(((color ushr 24) and 0xFF) / 255f)
    byteBuffer.putFloat(if (darkRight) 1f else 0f)
    byteBuffer.putFloat(0f)
    byteBuffer.putFloat(0f)
    byteBuffer.putFloat(0f)
    byteBuffer.flip()

    val uniformBuffer = device.createBuffer(
        GPUBufferDescriptor(size = 48L, usage = BufferUsage.Uniform or BufferUsage.CopyDst)
    )
    device.queue.writeBuffer(uniformBuffer, 0, byteBuffer)

    val pipeline = pipelines[format]
    pass.setPipeline(pipeline)
    pass.setTransientBindGroup(
        0, device.createBindGroup(
            GPUBindGroupDescriptor(
                layout = pipeline.groupLayout(), entries = arrayOf(
                    GPUBindGroupEntry(0, buffer = uniformBuffer)
                )
            )
        )
    )
    pass.draw(6)
    uniformBuffer.close()
}
