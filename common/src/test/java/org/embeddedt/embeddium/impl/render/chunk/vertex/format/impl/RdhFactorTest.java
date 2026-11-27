package org.embeddedt.embeddium.impl.render.chunk.vertex.format.impl;

import org.embeddedt.embeddium.impl.render.chunk.vertex.format.ChunkVertexEncoder;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RdhFactorTest {
    @Test
    void repeatedVertexGivesNoCorrection() {
        ChunkVertexEncoder.Vertex[] quad = quad(0, 0, 0, 1, 0, 0, 1, 1, 0, 1, 1, 0);

        assertEquals(0, RdhFactor.encode(quad));
        assertEquals(0, RdhFactor.encode(quad, 7));
    }

    @Test
    void distinctParallelogramKeepsItsFactor() {
        ChunkVertexEncoder.Vertex[] quad = quad(0, 0, 0, 1, 0, 0, 1, 1, 0, 0, 1, 0);

        assertEquals(0x40, RdhFactor.encode(quad));
        assertEquals(0x20, RdhFactor.encode(quad, 7));
    }

    @Test
    void negativeFactorsWrapWithinTheirChannel() {
        ChunkVertexEncoder.Vertex[] quad = quad(0, 0, 0, 1, 0, 0, 1, 1, 0, 0, 1, 0);
        quad[1].color = 0;
        quad[0].color = 0xFF << 8;

        assertEquals(-31 & 0x7F, (RdhFactor.encode(quad, 7) >> 7) & 0x7F);
        assertEquals(0, RdhFactor.encode(quad, 7) & 0x7F);
    }

    private static ChunkVertexEncoder.Vertex[] quad(float... positions) {
        ChunkVertexEncoder.Vertex[] vertices = ChunkVertexEncoder.Vertex.uninitializedQuad();

        for (int i = 0; i < 4; i++) {
            vertices[i].x = positions[i * 3];
            vertices[i].y = positions[i * 3 + 1];
            vertices[i].z = positions[i * 3 + 2];
        }

        vertices[1].color = 0xFF;
        return vertices;
    }
}
