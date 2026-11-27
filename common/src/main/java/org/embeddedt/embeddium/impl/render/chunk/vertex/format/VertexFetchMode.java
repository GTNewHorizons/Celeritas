package org.embeddedt.embeddium.impl.render.chunk.vertex.format;

import org.embeddedt.embeddium.impl.gl.device.RenderDevice;

/**
 * How the vertex shader obtains vertex data.
 */
public enum VertexFetchMode {
    /**
     * Vertex data is bound as vertex attributes.
     */
    ATTRIBUTES,
    /**
     * The vertex shader reads vertex data from a texture buffer over the region's geometry buffer.
     */
    PULLED,
    /**
     * The vertex shader reads vertex data from a shader storage buffer over the region's geometry buffer.
     */
    PULLED_STORAGE;

    private static final boolean PREFER_PULLING = Boolean.getBoolean("celeritas.preferVertexPulling");

    public boolean isPulled() {
        return this == PULLED || this == PULLED_STORAGE;
    }

    public static VertexFetchMode select(ChunkVertexLayout layout) {
        if (!layout.supportsAttributeFetch()) {
            if (!isPullingSupported()) {
                throw new UnsupportedOperationException("Layout must be pulled by the vertex shader, which this device does not support: " + layout);
            }

            return pulledMode();
        }

        return PREFER_PULLING && isPullingSupported() ? pulledMode() : ATTRIBUTES;
    }

    private static VertexFetchMode pulledMode() {
        return isStoragePullingSupported() ? PULLED_STORAGE : PULLED;
    }

    public static boolean isPullingSupported() {
        return isStoragePullingSupported() || RenderDevice.INSTANCE.getDeviceFunctions().textureBufferFunctions().isSupported();
    }

    private static boolean isStoragePullingSupported() {
        return RenderDevice.INSTANCE.getDeviceFunctions().supportsStorageVertexFetch();
    }
}
