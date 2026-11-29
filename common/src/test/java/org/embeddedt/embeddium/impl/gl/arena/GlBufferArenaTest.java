package org.embeddedt.embeddium.impl.gl.arena;

import org.embeddedt.embeddium.impl.common.util.NativeBuffer;
import org.embeddedt.embeddium.impl.gl.buffer.GlBufferTarget;
import org.embeddedt.embeddium.impl.gl.device.CommandList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.taumc.celeritas.lwjgl.FakeGlLWJGLService;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GlBufferArenaTest {
    private static final int STRIDE = 16;

    private final CommandList commandList = FakeGlLWJGLService.commandList();
    private final List<NativeBuffer> buffers = new ArrayList<>();

    @AfterEach
    void tearDown() {
        this.buffers.forEach(NativeBuffer::free);
    }

    @Test
    void growthStopsAtTheLimit() {
        GlBufferArena arena = this.arenaOfBytes(101 * STRIDE - 1);
        LinkedList<PendingUpload> queue = new LinkedList<>();

        for (int i = 0; i < 25; i++) {
            queue.add(this.upload(4));
            arena.upload(this.commandList, queue);

            assertTrue(queue.isEmpty(), "upload " + i);
            assertTrue(arena.getDeviceAllocatedMemoryL() <= 100 * STRIDE, "upload " + i);
        }

        assertEquals(100 * STRIDE, arena.getDeviceUsedMemoryL());
    }

    @Test
    void everyAllocationUsesTheTarget() {
        FakeGlLWJGLService.reset();
        GlBufferArena arena = this.arena(100);

        assertTrue(arena.upload(this.commandList, new LinkedList<>(List.of(this.upload(1)))));
        assertTrue(arena.upload(this.commandList, new LinkedList<>(List.of(this.upload(50)))));

        assertEquals(Collections.nCopies(3, GlBufferTarget.TEXTURE_BUFFER), FakeGlLWJGLService.ALLOCATION_TARGETS);
    }

    @Test
    void uploadsThatDoNotFitAreLeftInTheQueue() {
        GlBufferArena arena = this.arena(10);
        PendingUpload first = this.upload(4), tooLarge = this.upload(11), second = this.upload(5);
        LinkedList<PendingUpload> queue = new LinkedList<>(List.of(first, tooLarge, second));

        arena.upload(this.commandList, queue);

        assertEquals(List.of(tooLarge), queue);
        assertSame(arena, first.getResult().getArena());
        assertSame(arena, second.getResult().getArena());
        assertThrows(IllegalStateException.class, tooLarge::getResult);
    }

    @ParameterizedTest(name = "capacity={0} holes={1} upload={2}")
    @CsvSource({
            "16, 3, 4",
            "64, 2, 2"
    })
    void fullArenaIsNotCompactedForTooLittleSpace(int capacity, int holes, int elements) {
        GlBufferArena arena = this.arena(capacity);
        List<PendingUpload> filled = this.fill(arena, capacity, 1);

        for (int i = 0; i < holes; i++) {
            filled.get(2 * i + 1).getResult().delete();
        }

        LinkedList<PendingUpload> queue = new LinkedList<>(List.of(this.upload(elements)));

        assertFalse(arena.upload(this.commandList, queue));
        assertEquals(1, queue.size());
    }

    @Test
    void fullArenaIsCompactedWhenItGetsBackEnoughSpace() {
        GlBufferArena arena = this.arena(16);
        List<PendingUpload> filled = this.fill(arena, 16, 1);
        List<PendingUpload> kept = new ArrayList<>(filled);

        for (int i : new int[] { 12, 9, 6, 3 }) {
            kept.remove(i).getResult().delete();
        }

        PendingUpload added = this.upload(4);
        LinkedList<PendingUpload> queue = new LinkedList<>(List.of(added));
        boolean bufferChanged = arena.upload(this.commandList, queue);

        assertTrue(bufferChanged);
        assertTrue(queue.isEmpty());
        assertEquals(16 * STRIDE, arena.getDeviceAllocatedMemoryL());

        kept.add(added);
        kept.forEach(upload -> assertSame(arena, upload.getResult().getArena()));
        assertDisjoint(kept);
    }

    private GlBufferArena arena(int maximumCapacity) {
        return this.arenaOfBytes((long) maximumCapacity * STRIDE);
    }

    private GlBufferArena arenaOfBytes(long maximumCapacityBytes) {
        return new GlBufferArena(this.commandList, GlBufferTarget.TEXTURE_BUFFER, STRIDE, STRIDE, maximumCapacityBytes, FakeGlLWJGLService.stagingBuffer());
    }

    private PendingUpload upload(int elements) {
        NativeBuffer buffer = new NativeBuffer(elements * STRIDE);
        this.buffers.add(buffer);
        return PendingUpload.of(buffer);
    }

    private List<PendingUpload> fill(GlBufferArena arena, int count, int elements) {
        List<PendingUpload> uploads = Stream.generate(() -> this.upload(elements)).limit(count).toList();
        LinkedList<PendingUpload> queue = new LinkedList<>(uploads);
        arena.upload(this.commandList, queue);
        assertTrue(queue.isEmpty());
        return uploads;
    }

    private static void assertDisjoint(List<PendingUpload> uploads) {
        List<GlBufferSegment> segments = uploads.stream().map(PendingUpload::getResult)
                .sorted(Comparator.comparingInt(GlBufferSegment::getOffset)).toList();

        for (int i = 1; i < segments.size(); i++) {
            assertTrue(segments.get(i - 1).getEnd() <= segments.get(i).getOffset(), "segments " + (i - 1) + " and " + i);
        }
    }
}
