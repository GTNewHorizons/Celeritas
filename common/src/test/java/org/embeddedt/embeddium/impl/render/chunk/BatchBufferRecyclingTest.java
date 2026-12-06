package org.embeddedt.embeddium.impl.render.chunk;

import org.embeddedt.embeddium.impl.common.util.NativeBuffer;
import org.embeddedt.embeddium.impl.gl.arena.PendingUpload;
import org.embeddedt.embeddium.impl.gl.device.CommandList;
import org.embeddedt.embeddium.impl.gl.device.DirectMultiDrawBatch;
import org.embeddedt.embeddium.impl.gl.device.MultiDrawBatch;
import org.embeddedt.embeddium.impl.gl.functions.DeviceFunctions;
import org.embeddedt.embeddium.impl.gl.functions.TextureBufferFunctions;
import org.embeddedt.embeddium.impl.gl.state.GlStateService;
import org.embeddedt.embeddium.impl.gl.shader.GlProgram;
import org.embeddedt.embeddium.impl.gl.tessellation.GlPrimitiveType;
import org.embeddedt.embeddium.impl.gl.tessellation.GlTessellation;
import org.embeddedt.embeddium.impl.gl.util.VertexRange;
import org.embeddedt.embeddium.impl.model.quad.properties.ModelQuadFacing;
import org.embeddedt.embeddium.impl.render.chunk.compile.sorting.ChunkPrimitiveType;
import org.embeddedt.embeddium.impl.render.chunk.data.SectionRenderDataStorage;
import org.embeddedt.embeddium.impl.render.chunk.fog.FogService;
import org.embeddedt.embeddium.impl.render.chunk.lists.ChunkRenderList;
import org.embeddedt.embeddium.impl.render.chunk.lists.ChunkRenderListIterable;
import org.embeddedt.embeddium.impl.render.chunk.lists.RenderVisualsService;
import org.embeddedt.embeddium.impl.render.chunk.multidraw.BatchAssembler;
import org.embeddedt.embeddium.impl.render.chunk.multidraw.CachedBatch;
import org.embeddedt.embeddium.impl.render.chunk.region.RenderRegion;
import org.embeddedt.embeddium.impl.render.chunk.region.TestRegions;
import org.embeddedt.embeddium.impl.render.chunk.shader.ChunkShaderInterface;
import org.embeddedt.embeddium.impl.render.chunk.sorting.SortState;
import org.embeddedt.embeddium.impl.render.chunk.terrain.TerrainRenderPass;
import org.embeddedt.embeddium.impl.render.chunk.vertex.format.VertexFetchMode;
import org.embeddedt.embeddium.impl.render.viewport.CameraTransform;
import org.joml.Matrix4f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.taumc.celeritas.lwjgl.FakeGlLWJGLService;
import sun.misc.Unsafe;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.taumc.celeritas.lwjgl.LWJGLServiceProvider.LWJGL;

class BatchBufferRecyclingTest {
    private static final ChunkPrimitiveType QUADS = new ChunkPrimitiveType() {
        @Override
        public int getVerticesPerPrimitive() {
            return 4;
        }

        @Override
        public int getIndexBufferElementsPerPrimitive() {
            return 6;
        }

        @Override
        public void generateSimpleIndexBuffer(ByteBuffer indexBuffer, int numPrimitives) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void generateSortedIndexBuffer(ByteBuffer indexBuffer, int numPrimitives, SortState chunkData, float x, float y, float z) {
            throw new UnsupportedOperationException();
        }
    };

    private static final int QUAD_BYTES = 64;

    private static final Object VIEW_A = new Object();
    private static final Object VIEW_B = new Object();

    private SectionRenderDataStorage storage;
    private RenderRegion region;
    private ChunkRenderList renderList;
    private TerrainRenderPass pass;
    private TestRenderer renderer;
    private CameraTransform camera = new CameraTransform(0, 0, 0);
    private ModelQuadFacing pageOneFacing = ModelQuadFacing.UNASSIGNED;

    @BeforeEach
    void setUp() throws Exception {
        // The sections have no meshes, so every command is dropped, but the batch is still created and uploaded.
        this.storage = new SectionRenderDataStorage(QUADS, false, 1);
        this.region = TestRegions.create(0, 0, 0, 0);
        this.pass = (TerrainRenderPass) unsafe().allocateInstance(TerrainRenderPass.class);
        set(this.pass, "vertexFetchMode", VertexFetchMode.ATTRIBUTES);
        this.renderList = new ChunkRenderList(this.region);
        this.renderList.add(0, 1 << RenderVisualsService.HAS_BLOCK_GEOMETRY);

        this.renderer = new TestRenderer(new BatchAssembler(true));
        FakeGlLWJGLService.reset();
    }

    @AfterEach
    void tearDown() {
        this.storage.delete(this.commandList());
    }

    @Test
    void invalidatedBatchHandsItsBufferToTheRebuild() {
        this.batch();
        this.storage.invalidateCachedBatches();
        this.batch();

        assertEquals(List.of("gen 1", "data 1", "data 1"), FakeGlLWJGLService.LOG);
    }

    @Test
    void staleBatchIsRetiredBeforeTheRebuildCreatesAName() {
        this.batch();
        this.renderList.add(1, 1 << RenderVisualsService.HAS_BLOCK_GEOMETRY);
        this.batch();

        assertEquals(List.of("gen 1", "data 1", "data 1"), FakeGlLWJGLService.LOG);
    }

    @Test
    void deletingTheStorageDeletesTheSpareBuffer() {
        this.batch();
        this.storage.invalidateCachedBatches();
        this.storage.delete(this.commandList());
        this.storage = new SectionRenderDataStorage(QUADS, false, 1);

        assertEquals(List.of("gen 1", "data 1", "del 1"), FakeGlLWJGLService.LOG);
        assertEquals(List.of(1), FakeGlLWJGLService.COMMAND_LIST_DELETES);
    }

    @Test
    void viewsKeepTheirOwnBatchWhenTheyAlternate() {
        ChunkRenderList otherList = this.otherRenderList();

        for (int round = 0; round < 4; round++) {
            this.renderer.view = VIEW_A;
            this.batch(this.renderList);
            this.renderer.view = VIEW_B;
            this.batch(otherList);
        }

        assertEquals(List.of("gen 1", "data 1", "gen 2", "data 2"), FakeGlLWJGLService.LOG);
    }

    @Test
    void oneViewRebuildsOnEveryAlternation() {
        ChunkRenderList otherList = this.otherRenderList();

        for (int round = 0; round < 2; round++) {
            this.batch(this.renderList);
            this.batch(otherList);
        }

        assertEquals(List.of("gen 1", "data 1", "data 1", "data 1", "data 1"), FakeGlLWJGLService.LOG);
    }

    @Test
    void unsortedCommandsAreGroupedByPage() {
        this.uploadSections(false, false, 5 * QUAD_BYTES);

        assertEquals(List.of("page 0: 1@16 4@0", "page 1: 2@12 3@0"), this.drawnPages());
    }

    @ParameterizedTest(name = "sorted={0}")
    @ValueSource(booleans = { true, false })
    void reverseOrderCommandsKeepTheirOrderAcrossPages(boolean sorted) {
        this.uploadSections(sorted, true, 5 * QUAD_BYTES);

        assertEquals(List.of("page 0: 4@0", "page 1: 3@0 2@12", "page 0: 1@16"), this.drawnPages());
    }

    @Test
    void sortedCommandsKeepTheirOrderAcrossPages() {
        this.uploadSections(true, false, 5 * QUAD_BYTES);

        assertEquals(List.of("page 0: 1@16", "page 1: 2@12 3@0", "page 0: 4@0"), this.drawnPages());
    }

    @Test
    void singlePageRegionHasNoFurtherBatch() {
        this.uploadSections(false, false, Long.MAX_VALUE);

        CachedBatch cached = this.batch();

        assertNotNull(cached.getBatch());
        assertNull(cached.getNext());
    }

    @Test
    void fullyCulledPageIsNotDrawn() {
        this.pageOneFacing = ModelQuadFacing.NEG_Y;
        this.uploadSections(false, false, 5 * QUAD_BYTES);
        this.camera = new CameraTransform(0, 1000, 0);

        assertEquals(List.of("page 0: 1@16 4@0"), this.drawnPages());
    }

    @Test
    @SuppressWarnings("unchecked")
    void everyPageIsDrawnWithItsOwnBuffer() throws ReflectiveOperationException {
        this.uploadSections(true, false, 5 * QUAD_BYTES);
        set(this.pass, "vertexFetchMode", VertexFetchMode.PULLED_STORAGE);
        this.renderer = new TestRenderer(new BatchAssembler(false));
        var resources = this.region.getResources();
        String first = "base " + resources.getVertexBuffer(0).handle(), second = "base " + resources.getVertexBuffer(1).handle();
        Field storages = RenderRegion.class.getDeclaredField("sectionRenderData");
        storages.setAccessible(true);
        ((Map<TerrainRenderPass, SectionRenderDataStorage>) storages.get(this.region)).put(this.pass, this.storage);
        FakeGlLWJGLService.reset();

        this.renderer.render(new ChunkRenderMatrices(new Matrix4f(), new Matrix4f()), this.commandList(), this.renderLists(), this.pass, this.camera, this.camera);

        assertEquals(List.of(first, "draw 1", second, "draw 2", first, "draw 1"), FakeGlLWJGLService.LOG);
    }

    @Test
    void eachPageHasItsOwnTessellation() {
        this.uploadSections(false, false, 5 * QUAD_BYTES);

        var pages = new ArrayList<GlTessellation>();
        for (var cached = this.batch().getNext(); cached != null; cached = cached.getNext()) {
            assertSame(this.region.getResources().getTessellation(null, cached.getPage()), cached.getTessellation());
            pages.add(cached.getTessellation());
        }

        assertEquals(2, pages.size());
        assertNotSame(pages.get(0), pages.get(1));
    }

    @Test
    void everyPageBatchHandsItsBufferToTheRebuild() {
        this.uploadSections(false, false, 5 * QUAD_BYTES);
        FakeGlLWJGLService.reset();

        this.batch();
        this.storage.invalidateCachedBatches();
        this.batch();

        assertEquals(List.of("gen 1", "data 1", "gen 2", "data 2", "data 2", "data 1"), FakeGlLWJGLService.LOG);
    }

    @Test
    void sectionLargerThanAPageIsRejected() {
        assertThrows(IllegalStateException.class, () -> this.uploadSections(false, false, 3 * QUAD_BYTES));
    }

    @ParameterizedTest(name = "removed={0},{1}")
    @CsvSource({ "0, 3, 2", "1, 2, 1" })
    void onlyEmptyTrailingPagesAreDeleted(int firstRemoved, int secondRemoved, int expectedPages) {
        this.uploadSections(false, false, 5 * QUAD_BYTES);
        var resources = this.region.getResources();

        this.storage.removeMeshes(firstRemoved);
        this.storage.removeMeshes(secondRemoved);
        this.region.update(this.commandList());

        assertSame(resources, this.region.getResources());
        assertEquals(expectedPages, resources.getGeometryPageCount());

        this.upload(resources, QUAD_BYTES);
        assertFalse(resources.getGeometryArena(0).isEmpty());
    }

    @Test
    void regionWithoutMeshesDeletesItsPages() {
        this.uploadSections(false, false, 5 * QUAD_BYTES);

        for (int section = 0; section < 4; section++) {
            this.storage.removeMeshes(section);
        }
        this.region.update(this.commandList());

        assertNull(this.region.getResources());
    }

    @Test
    void replacedPageBufferIsReleasedByItsTexture() {
        this.region = TestRegions.create(0, 0, 0, 0, QUAD_BYTES, Long.MAX_VALUE);
        var resources = this.region.createResources(this.commandList());
        var functions = new DeviceFunctions(null, null, TextureBufferFunctions.CORE, null, 0, 0);

        assertTrue(this.upload(resources, QUAD_BYTES));
        resources.bindVertexDataTexture(functions, 0);
        assertFalse(this.upload(resources, QUAD_BYTES));
        assertEquals(List.of("gen texture 1"), textureCalls());

        assertTrue(this.upload(resources, (int) resources.getGeometryArena(0).getDeviceAllocatedMemoryL()));
        assertEquals(List.of("gen texture 1", "del texture 1"), textureCalls());

        resources.bindVertexDataTexture(functions, 0);
        assertEquals(List.of("gen texture 1", "del texture 1", "gen texture 2"), textureCalls());
    }

    private boolean upload(RenderRegion.DeviceResources resources, int bytes) {
        var data = new NativeBuffer(bytes);
        boolean bufferChanged = resources.uploadGeometry(this.commandList(), new LinkedList<>(List.of(PendingUpload.of(data))));
        data.free();
        return bufferChanged;
    }

    private static List<String> textureCalls() {
        return FakeGlLWJGLService.LOG.stream().filter(call -> call.contains("texture")).toList();
    }

    private void uploadSections(boolean sorted, boolean reverse, long vertexDataLimit) {
        this.storage.delete(this.commandList());
        this.storage = new SectionRenderDataStorage(QUADS, sorted, 4);
        this.region = TestRegions.create(0, 0, 0, 0, QUAD_BYTES, vertexDataLimit);
        set(this.pass, "useTranslucencySorting", sorted);
        set(this.pass, "useReverseOrder", reverse);

        this.renderList = new ChunkRenderList(this.region);
        var uploads = new PendingUpload[4];

        for (int section = 0; section < uploads.length; section++) {
            this.renderList.add(section, 1 << RenderVisualsService.HAS_BLOCK_GEOMETRY);
            uploads[section] = PendingUpload.of(new NativeBuffer((section + 1) * QUAD_BYTES));
        }

        this.renderList.add(uploads.length, 1 << RenderVisualsService.HAS_BLOCK_GEOMETRY);

        this.region.createResources(this.commandList()).uploadGeometry(this.commandList(),
                new LinkedList<>(List.of(uploads[0], uploads[3], uploads[1], uploads[2])));

        for (int section = 0; section < uploads.length; section++) {
            this.storage.setMeshes(section, uploads[section].getResult(), null,
                    Map.of(section == 1 || section == 2 ? this.pageOneFacing : ModelQuadFacing.UNASSIGNED, new VertexRange(0, (section + 1) * 4)));
            uploads[section].getDataBuffer().free();
        }
    }

    private List<String> drawnPages() {
        this.renderer = new TestRenderer(new BatchAssembler(false));

        List<String> lines = new ArrayList<>();

        for (var cached = this.batch(); cached != null; cached = cached.getNext()) {
            if (cached.getBatch() != null && !cached.getBatch().isEmpty()) {
                lines.add(describe(cached.getPage(), cached.getBatch()));
            }
        }

        return lines;
    }

    private static String describe(int page, MultiDrawBatch batch) {
        var direct = (DirectMultiDrawBatch) batch;
        var line = new StringBuilder("page " + page + ":");

        for (int i = 0; i < direct.size(); i++) {
            line.append(' ').append(LWJGL.memGetInt(direct.pElementCount + i * 4L) / QUADS.getIndexBufferElementsPerPrimitive())
                    .append('@').append(LWJGL.memGetInt(direct.pBaseVertex + i * 4L));
        }

        return line.toString();
    }

    private static void set(TerrainRenderPass pass, String name, Object value) {
        try {
            long offset = unsafe().objectFieldOffset(TerrainRenderPass.class.getDeclaredField(name));
            if (value instanceof Boolean flag) {
                unsafe().putBoolean(pass, offset, flag);
            } else {
                unsafe().putObject(pass, offset, value);
            }
        } catch (NoSuchFieldException e) {
            throw new AssertionError(e);
        }
    }

    private ChunkRenderList otherRenderList() {
        ChunkRenderList list = new ChunkRenderList(this.region);
        list.add(0, 1 << RenderVisualsService.HAS_BLOCK_GEOMETRY);
        list.add(1, 1 << RenderVisualsService.HAS_BLOCK_GEOMETRY);
        return list;
    }

    private CachedBatch batch() {
        return this.batch(this.renderList);
    }

    private CachedBatch batch(ChunkRenderList list) {
        CachedBatch cached = this.renderer.getRegionBatch(this.commandList(), this.region, this.storage, list,
                this.camera, this.pass, !this.pass.isSorted(), new SectionRenderDataStorage.BatchCacheParams(!this.pass.isSorted(), this.renderer.getRenderView()));
        assertNotNull(cached);
        return cached;
    }

    private ChunkRenderListIterable renderLists() {
        return new ChunkRenderListIterable() {
            @Override
            public Iterator<ChunkRenderList> iterator(boolean reverse) {
                return List.of(BatchBufferRecyclingTest.this.renderList).iterator();
            }

            @Override
            public int getNumRegions() {
                return 1;
            }

            @Override
            public ChunkRenderList getRegion(int index) {
                return BatchBufferRecyclingTest.this.renderList;
            }
        };
    }

    private static <T> T stub(Class<T> type) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, (proxy, method, args) -> switch (method.getName()) {
            case "getSkyTexture" -> 0;
            case "equals" -> proxy == args[0];
            case "hashCode" -> System.identityHashCode(proxy);
            default -> null;
        }));
    }

    private CommandList commandList() {
        return FakeGlLWJGLService.commandList();
    }

    private static final class TestRenderer extends DefaultChunkRenderer {
        Object view = VIEW_A;

        TestRenderer(BatchAssembler batchAssembler) {
            super(null, null, stub(FogService.class), GlStateService.UNCACHED, batchAssembler);
        }

        @Override
        protected Object getRenderView() {
            return this.view;
        }

        @Override
        protected GlTessellation createRegionTessellation(CommandList commandList, RenderRegion.DeviceResources resources, int page) {
            return stub(GlTessellation.class);
        }

        @Override
        @SuppressWarnings("unchecked")
        protected void begin(TerrainRenderPass pass) {
            try {
                this.activeProgram = (GlProgram<ChunkShaderInterface>) unsafe().allocateInstance(GlProgram.class);
                unsafe().putObject(this.activeProgram, unsafe().objectFieldOffset(GlProgram.class.getDeclaredField("shaderInterface")), stub(ChunkShaderInterface.class));
            } catch (ReflectiveOperationException e) {
                throw new AssertionError(e);
            }
        }

        @Override
        protected void end(TerrainRenderPass pass) {
            this.activeProgram = null;
        }

        @Override
        protected void executeBatch(CommandList commandList, MultiDrawBatch batch, GlTessellation tessellation, GlPrimitiveType primitiveType) {
            FakeGlLWJGLService.LOG.add("draw " + batch.size());
        }

        @Override
        protected void configureShaderInterface(ChunkShaderInterface shader) {
        }
    }

    private static Unsafe unsafe() {
        try {
            Field field = Unsafe.class.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            return (Unsafe) field.get(null);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }
}
