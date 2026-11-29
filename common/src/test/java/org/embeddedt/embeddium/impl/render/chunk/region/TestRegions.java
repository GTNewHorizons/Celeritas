package org.embeddedt.embeddium.impl.render.chunk.region;

import org.embeddedt.embeddium.impl.gl.buffer.GlBufferTarget;
import org.taumc.celeritas.lwjgl.FakeGlLWJGLService;

public final class TestRegions {
    private TestRegions() {
    }

    public static RenderRegion create(int x, int y, int z, int id) {
        return new RenderRegion(x, y, z, id, null, new RenderRegion.GeometryLayout(0, Long.MAX_VALUE, GlBufferTarget.ARRAY_BUFFER));
    }

    public static RenderRegion create(int x, int y, int z, int id, int commonVertexStride, long vertexDataLimit) {
        return new RenderRegion(x, y, z, id, FakeGlLWJGLService.stagingBuffer(), new RenderRegion.GeometryLayout(commonVertexStride, vertexDataLimit, GlBufferTarget.TEXTURE_BUFFER));
    }
}
