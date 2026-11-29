package org.embeddedt.embeddium.impl.gl.functions;

import org.embeddedt.embeddium.impl.gl.device.RenderDevice;
import org.embeddedt.embeddium.impl.render.chunk.vertex.format.VertexFetchGenerator;
import org.embeddedt.embeddium.impl.render.chunk.vertex.format.VertexFetchMode;
import org.taumc.celeritas.lwjgl.GL43;
import org.taumc.celeritas.lwjgl.GLExtension;

import static org.taumc.celeritas.lwjgl.LWJGLServiceProvider.LWJGL;

/**
 * @param maxTextureBufferTexels the number of texels a texture buffer may address, or 0 if texture buffers are unsupported
 */
public record DeviceFunctions(BufferCopyFunctions bufferCopyFunctions,
                              BufferMapRangeFunctions bufferMapRangeFunctions,
                              TextureBufferFunctions textureBufferFunctions,
                              MultiDrawIndirectFunctions multiDrawIndirectFunctions,
                              int maxTextureBufferTexels,
                              int maxShaderStorageBlockSize) {
    private static final int MIN_PULLED_VERTEX_BYTES = 32 * 1024 * 1024;

    public DeviceFunctions(RenderDevice device) {
        this(
                BufferCopyFunctions.pickBest(device),
                BufferMapRangeFunctions.pickBest(device),
                TextureBufferFunctions.pickBest(device),
                MultiDrawIndirectFunctions.pickBest(device)
        );
    }

    private DeviceFunctions(BufferCopyFunctions bufferCopyFunctions,
                            BufferMapRangeFunctions bufferMapRangeFunctions,
                            TextureBufferFunctions textureBufferFunctions,
                            MultiDrawIndirectFunctions multiDrawIndirectFunctions) {
        this(bufferCopyFunctions, bufferMapRangeFunctions, textureBufferFunctions, multiDrawIndirectFunctions,
                textureBufferFunctions.queryMaxTexels(), queryMaxShaderStorageBlockSize());
    }

    public boolean supportsStorageVertexFetch() {
        return this.maxShaderStorageBlockSize > 0
                && this.maxShaderStorageBlockSize >= Math.min(4L * this.maxTextureBufferTexels, Integer.MAX_VALUE);
    }

    public boolean supportsVertexPulling() {
        return this.vertexDataLimit(this.supportsStorageVertexFetch() ? VertexFetchMode.PULLED_STORAGE : VertexFetchMode.PULLED) >= MIN_PULLED_VERTEX_BYTES;
    }

    public long vertexDataLimit(VertexFetchMode fetchMode) {
        return switch (fetchMode) {
            case ATTRIBUTES -> Long.MAX_VALUE;
            case PULLED -> 4L * this.maxTextureBufferTexels;
            case PULLED_STORAGE -> this.maxShaderStorageBlockSize;
        };
    }

    private static int queryMaxShaderStorageBlockSize() {
        if (!LWJGL.isOpenGLVersionSupported(4, 3) || !LWJGL.isExtensionSupported(GLExtension.ARB_shader_storage_buffer_object)) {
            return 0;
        }

        if (LWJGL.glGetInteger(GL43.GL_MAX_VERTEX_SHADER_STORAGE_BLOCKS) <= 0
                || LWJGL.glGetInteger(GL43.GL_MAX_SHADER_STORAGE_BUFFER_BINDINGS) <= VertexFetchGenerator.VERTEX_DATA_STORAGE_BINDING) {
            return 0;
        }

        return LWJGL.glGetInteger(GL43.GL_MAX_SHADER_STORAGE_BLOCK_SIZE);
    }
}
