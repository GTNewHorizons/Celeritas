package org.embeddedt.embeddium.impl.render.chunk.vertex.format.impl;

import org.embeddedt.embeddium.impl.common.util.MathUtil;
import org.embeddedt.embeddium.impl.render.chunk.vertex.format.ChunkVertexEncoder;

/**
 * The per-quad color correction the chunk vertex formats precompute, which makes the colors of a quad
 * split along its 0-2 diagonal vary close to bilinearly across it.
 */
final class RdhFactor {
    private RdhFactor() {}

    /**
     * {@return the factor of the given primitive as four signed bytes in ABGR order, or 0 if it is not a quad or repeats a vertex}
     */
    static int encode(ChunkVertexEncoder.Vertex[] vertices) {
        return encode(vertices, 8);
    }

    /**
     * {@return the factor as four signed channels of the given width, R in the lowest bits, or 0 as for {@link #encode(ChunkVertexEncoder.Vertex[])}}
     */
    static int encode(ChunkVertexEncoder.Vertex[] vertices, int bits) {
        if (vertices.length != 4) {
            return 0;
        }

        int color0 = vertices[0].color;
        int color1 = vertices[1].color;
        int color2 = vertices[2].color;
        int color3 = vertices[3].color;
        float scale = ((1 << (bits - 1)) - 1) / 510.0F;
        int mask = (1 << bits) - 1;
        // TODO can likely do SWAR tricks if performance is an issue
        int factor = (encodeChannel(color3, color1, color0, color2, 0, scale) & mask)
                | (encodeChannel(color3, color1, color0, color2, 8, scale) & mask) << bits
                | (encodeChannel(color3, color1, color0, color2, 16, scale) & mask) << (bits * 2)
                | (encodeChannel(color3, color1, color0, color2, 24, scale) & mask) << (bits * 3);

        return factor != 0 && hasRepeatedVertex(vertices) ? 0 : factor;
    }

    private static boolean hasRepeatedVertex(ChunkVertexEncoder.Vertex[] vertices) {
        for (int i = 0; i < 3; i++) {
            for (int j = i + 1; j < 4; j++) {
                if (MathUtil.roughlyEqual(vertices[i].x, vertices[j].x) && MathUtil.roughlyEqual(vertices[i].y, vertices[j].y)
                        && MathUtil.roughlyEqual(vertices[i].z, vertices[j].z)) {
                    return true;
                }
            }
        }

        return false;
    }

    private static int encodeChannel(int positive0, int positive1, int negative0, int negative1, int shift, float scale) {
        int factor = ((positive0 >> shift) & 0xFF) + ((positive1 >> shift) & 0xFF)
                - ((negative0 >> shift) & 0xFF) - ((negative1 >> shift) & 0xFF);
        return Math.round(factor * scale);
    }
}
