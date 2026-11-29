package org.embeddedt.embeddium.impl.render.chunk.region;

import it.unimi.dsi.fastutil.objects.Object2ReferenceOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.Reference2ReferenceOpenHashMap;
import lombok.Getter;
import org.embeddedt.embeddium.impl.gl.arena.GlBufferArena;
import org.embeddedt.embeddium.impl.gl.arena.PendingUpload;
import org.embeddedt.embeddium.impl.gl.arena.staging.StagingBuffer;
import org.embeddedt.embeddium.impl.gl.buffer.GlBuffer;
import org.embeddedt.embeddium.impl.gl.buffer.GlBufferTarget;
import org.embeddedt.embeddium.impl.gl.device.CommandList;
import org.embeddedt.embeddium.impl.gl.functions.DeviceFunctions;
import org.embeddedt.embeddium.impl.gl.tessellation.GlTessellation;
import org.embeddedt.embeddium.impl.gl.texture.GlBufferTexture;
import org.embeddedt.embeddium.impl.render.chunk.RenderPassConfiguration;
import org.embeddedt.embeddium.impl.render.chunk.RenderSection;
import org.embeddedt.embeddium.impl.render.chunk.data.SectionRenderDataStorage;
import org.embeddedt.embeddium.impl.render.chunk.terrain.TerrainRenderPass;
import org.embeddedt.embeddium.impl.common.util.MathUtil;
import org.embeddedt.embeddium.impl.util.PositionUtil;
import org.embeddedt.embeddium.impl.render.chunk.vertex.format.VertexFetchGenerator;
import org.jetbrains.annotations.Nullable;
import org.taumc.celeritas.lwjgl.GL43;

import java.util.*;

import static org.taumc.celeritas.lwjgl.LWJGLServiceProvider.LWJGL;

public class RenderRegion {
    public static final int REGION_WIDTH = 8;
    public static final int REGION_HEIGHT = 4;
    public static final int REGION_LENGTH = 8;

    public static final int REGION_BLOCK_WIDTH = REGION_WIDTH * 16;
    public static final int REGION_BLOCK_HEIGHT = REGION_HEIGHT * 16;
    public static final int REGION_BLOCK_LENGTH = REGION_LENGTH * 16;

    private static final int REGION_WIDTH_M = RenderRegion.REGION_WIDTH - 1;
    private static final int REGION_HEIGHT_M = RenderRegion.REGION_HEIGHT - 1;
    private static final int REGION_LENGTH_M = RenderRegion.REGION_LENGTH - 1;

    public static final int REGION_WIDTH_SH = Integer.bitCount(REGION_WIDTH_M);
    public static final int REGION_HEIGHT_SH = Integer.bitCount(REGION_HEIGHT_M);
    public static final int REGION_LENGTH_SH = Integer.bitCount(REGION_LENGTH_M);

    public static final int REGION_SIZE = REGION_WIDTH * REGION_HEIGHT * REGION_LENGTH;

    static {
        if(!MathUtil.isPowerOfTwo(REGION_WIDTH) || !MathUtil.isPowerOfTwo(REGION_HEIGHT) || !MathUtil.isPowerOfTwo(REGION_LENGTH)) {
            throw new IllegalStateException("Region width/height/length are not powers of two");
        }
    }

    private static final int MINIMUM_GEOMETRY_ARENA_BYTES = 512 * 1024;
    private static final int MINIMUM_INDEX_ARENA_BYTES = 64 * 1024;

    private final StagingBuffer stagingBuffer;
    private final GeometryLayout geometryLayout;
    private final int x, y, z;

    @Getter
    private final int id;

    private final RenderSection[] sections = new RenderSection[RenderRegion.REGION_SIZE];
    @Getter
    private final long[] sectionLoadTimes = new long[RenderRegion.REGION_SIZE];
    @Getter
    private long newestSectionLoadTime;

    private int sectionCount;

    private final Map<TerrainRenderPass, SectionRenderDataStorage> sectionRenderData = new Reference2ReferenceOpenHashMap<>();

    @Nullable
    private DeviceResources resources;

    /**
     * Incremented each time the set of render passes in the region is changed.
     */
    @Getter
    private int passSetUpdateCount = 0;

    /**
     * Incremented each time the built data of any section in this region changes, or a section is added to or
     * removed from the region. Consumers that derive per-region state from section data can compare this against a
     * cached value to skip recomputation.
     */
    @Getter
    private int dataRevision = 0;

    RenderRegion(int x, int y, int z, int id, StagingBuffer stagingBuffer, GeometryLayout geometryLayout) {
        this.x = x;
        this.y = y;
        this.z = z;

        this.id = id;
        this.stagingBuffer = stagingBuffer;
        this.geometryLayout = geometryLayout;
    }

    public static long key(int x, int y, int z) {
        return PositionUtil.packSection(x, y, z);
    }

    public int getChunkX() {
        return this.x << REGION_WIDTH_SH;
    }

    public int getChunkY() {
        return this.y << REGION_HEIGHT_SH;
    }

    public int getChunkZ() {
        return this.z << REGION_LENGTH_SH;
    }

    public int getOriginX() {
        return this.getChunkX() << 4;
    }

    public int getOriginY() {
        return this.getChunkY() << 4;
    }

    public int getOriginZ() {
        return this.getChunkZ() << 4;
    }

    public int getCenterX() {
        return (this.getChunkX() + REGION_WIDTH / 2) << 4;
    }

    public int getCenterY() {
        return (this.getChunkY() + REGION_HEIGHT / 2) << 4;
    }

    public int getCenterZ() {
        return (this.getChunkZ() + REGION_LENGTH / 2) << 4;
    }

    public void delete(CommandList commandList) {
        for (var storage : this.sectionRenderData.values()) {
            storage.delete(commandList);
        }

        this.sectionRenderData.clear();

        if (this.resources != null) {
            this.resources.delete(commandList);
            this.resources = null;
        }

        Arrays.fill(this.sections, null);
        Arrays.fill(this.sectionLoadTimes, 0);
    }

    public boolean isEmpty() {
        return this.sectionCount == 0;
    }

    public void onSectionDataChanged() {
        this.dataRevision++;
    }

    public SectionRenderDataStorage getStorage(TerrainRenderPass pass) {
        return this.sectionRenderData.get(pass);
    }

    public SectionRenderDataStorage createStorage(TerrainRenderPass pass, RenderPassConfiguration<?> renderPassConfiguration) {
        var storage = this.sectionRenderData.get(pass);

        if (storage == null) {
            var primitiveType = renderPassConfiguration.getPrimitiveTypeForPass(pass);
            int bytesPerPrimitive = renderPassConfiguration.getVertexTypeForPass(pass).getLayout().bytesPerPrimitive(primitiveType);

            if (this.geometryLayout.stride() % bytesPerPrimitive != 0) {
                throw new IllegalStateException("Pass " + pass + " uses " + bytesPerPrimitive + " bytes per primitive"
                        + ", which does not divide the region's common vertex stride of " + this.geometryLayout.stride()
                        + "; its vertex format was not declared by the render pass configuration");
            }

            int verticesPerArenaElement = (this.geometryLayout.stride() / bytesPerPrimitive) * primitiveType.getVerticesPerPrimitive();
            this.sectionRenderData.put(pass, storage = new SectionRenderDataStorage(primitiveType, pass.isSorted(), verticesPerArenaElement));
            this.passSetUpdateCount++;
        }

        return storage;
    }

    public void removeEmptyStorages(CommandList commandList) {
        if (this.sectionRenderData.isEmpty()) {
            return;
        }

        boolean anyRemoved = this.sectionRenderData.values().removeIf(s -> {
            if (s.isEmpty()) {
                s.delete(commandList);
                return true;
            } else {
                return false;
            }
        });

        if (anyRemoved) {
            this.passSetUpdateCount++;
        }
    }

    public void removeMeshes(int sectionIndex) {
        if (this.sectionRenderData.isEmpty()) {
            return;
        }
        for (var storage : this.sectionRenderData.values()) {
            storage.removeMeshes(sectionIndex);
        }
    }

    public boolean hasSectionsInPass(TerrainRenderPass pass) {
        return this.sectionRenderData.containsKey(pass);
    }

    public Set<TerrainRenderPass> getPasses() {
        return this.sectionRenderData.keySet();
    }

    public void refresh(CommandList commandList) {
        if (this.resources != null) {
            this.resources.deleteTessellations(commandList);
        }

        for (var storage : this.sectionRenderData.values()) {
            storage.onBufferResized();
        }
    }

    private void invalidateCachedBatches() {
        for (var storage : this.sectionRenderData.values()) {
            storage.invalidateCachedBatches();
        }
    }

    public void addSection(RenderSection section) {
        var sectionIndex = section.getSectionIndex();
        var prev = this.sections[sectionIndex];

        if (prev != null) {
            throw new IllegalStateException("Section has already been added to the region");
        }

        this.sections[sectionIndex] = section;
        this.sectionLoadTimes[sectionIndex] = 0;
        this.sectionCount++;
        this.dataRevision++;
    }

    public void removeSection(RenderSection section) {
        var sectionIndex = section.getSectionIndex();
        var prev = this.sections[sectionIndex];

        if (prev == null) {
            throw new IllegalStateException("Section was not loaded within the region");
        } else if (prev != section) {
            throw new IllegalStateException("Tried to remove the wrong section");
        }

        for (var storage : this.sectionRenderData.values()) {
            storage.removeMeshes(sectionIndex);
        }

        this.sections[sectionIndex] = null;
        this.sectionLoadTimes[sectionIndex] = 0;
        this.sectionCount--;
        this.dataRevision++;
    }

    public void updateSectionLoadTime(RenderSection section) {
        long timestamp = System.nanoTime();
        this.sectionLoadTimes[section.getSectionIndex()] = timestamp;
        this.newestSectionLoadTime = timestamp;
    }

    @Nullable
    public RenderSection getSection(int id) {
        return this.sections[id];
    }

    @Nullable
    public DeviceResources getResources() {
        return this.resources;
    }

    public DeviceResources createResources(CommandList commandList) {
        if (this.resources == null) {
            this.resources = new DeviceResources(commandList, this.stagingBuffer, this.geometryLayout);
        }

        return this.resources;
    }

    public void update(CommandList commandList) {
        var resources = this.resources;

        if (resources == null) {
            return;
        }

        boolean pagesDeleted = resources.deleteEmptyTrailingPages(commandList);

        if (resources.shouldDelete()) {
            resources.delete(commandList);
            this.resources = null;
            this.invalidateCachedBatches();
        } else if (resources.deleteIndexArenaIfPossible(commandList) || pagesDeleted) {
            this.invalidateCachedBatches();
        }
    }

    record GeometryLayout(int stride, long maximumBytes, GlBufferTarget target) {}

    private static final class GeometryPage {
        private final GlBufferArena arena;
        private final Map<TerrainRenderPass.TessellationKey, GlTessellation> tessellations = new Object2ReferenceOpenHashMap<>();
        private GlBufferTexture vertexDataTexture;

        private GeometryPage(GlBufferArena arena) {
            this.arena = arena;
        }

        private void deleteTessellations(CommandList commandList) {
            for (var tessellation : this.tessellations.values()) {
                tessellation.delete(commandList);
            }

            this.tessellations.clear();
        }

        private void deleteVertexDataTexture() {
            if (this.vertexDataTexture != null) {
                this.vertexDataTexture.delete();
                this.vertexDataTexture = null;
            }
        }

        private void delete(CommandList commandList) {
            this.deleteTessellations(commandList);
            this.deleteVertexDataTexture();
            this.arena.delete(commandList);
        }
    }

    public static class DeviceResources {
        // Cached batches refer to pages by index, so only trailing pages may be removed.
        private final ObjectArrayList<GeometryPage> geometryPages = new ObjectArrayList<>(1);
        private final StagingBuffer stagingBuffer;
        private final GeometryLayout geometryLayout;
        private GlBufferArena indexArena;

        public DeviceResources(CommandList commandList, StagingBuffer stagingBuffer, GeometryLayout geometryLayout) {
            this.stagingBuffer = stagingBuffer;
            this.geometryLayout = geometryLayout;
            this.addGeometryPage(commandList);
        }

        private void addGeometryPage(CommandList commandList) {
            this.geometryPages.add(new GeometryPage(new GlBufferArena(commandList, this.geometryLayout.target(), this.geometryLayout.stride(), MINIMUM_GEOMETRY_ARENA_BYTES,
                    this.geometryLayout.maximumBytes(), this.stagingBuffer)));
        }

        public boolean uploadGeometry(CommandList commandList, List<PendingUpload> queue) {
            boolean bufferChanged = false;

            for (int page = 0; !queue.isEmpty(); page++) {
                if (page == this.geometryPages.size()) {
                    this.addGeometryPage(commandList);
                }

                var geometryPage = this.geometryPages.get(page);

                if (geometryPage.arena.upload(commandList, queue)) {
                    geometryPage.deleteVertexDataTexture();
                    bufferChanged = true;
                }

                if (geometryPage.arena.isEmpty()) {
                    throw new IllegalStateException("Section mesh of " + queue.get(0).getLength()
                            + " bytes exceeds the vertex data limit of " + this.geometryLayout.maximumBytes());
                }
            }

            return bufferChanged;
        }

        public GlTessellation getTessellation(TerrainRenderPass.TessellationKey key, int page) {
            return this.geometryPages.get(page).tessellations.get(key);
        }

        public void updateTessellation(CommandList commandList, TerrainRenderPass.TessellationKey key, int page, GlTessellation tessellation) {
            var previous = this.geometryPages.get(page).tessellations.put(key, tessellation);

            if (previous != null) {
                previous.delete(commandList);
            }
        }

        public void deleteTessellations(CommandList commandList) {
            for (var page : this.geometryPages) {
                page.deleteTessellations(commandList);
            }
        }

        public GlBuffer getVertexBuffer(int page) {
            return this.getGeometryArena(page).getBufferObject();
        }

        /**
         * Binds a texture buffer over the geometry arena to the active texture unit, for passes that pull vertex data.
         */
        public void bindVertexDataTexture(DeviceFunctions functions, int pageIndex) {
            var page = this.geometryPages.get(pageIndex);

            if (page.vertexDataTexture == null) {
                page.vertexDataTexture = new GlBufferTexture();
            }

            page.vertexDataTexture.bind(functions.textureBufferFunctions(), page.arena.getBufferObject());
        }

        public void bindVertexDataStorage(int page) {
            LWJGL.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, VertexFetchGenerator.VERTEX_DATA_STORAGE_BINDING,
                    this.getVertexBuffer(page).handle());
        }

        public GlBuffer getIndexBuffer() {
            if (this.indexArena == null) {
                throw new IllegalStateException("Attempted to retrieve index buffer for a non-indexed region");
            }
            return this.indexArena.getBufferObject();
        }

        public void delete(CommandList commandList) {
            for (var page : this.geometryPages) {
                page.delete(commandList);
            }
            if (this.indexArena != null) {
                this.indexArena.delete(commandList);
            }
        }

        public GlBufferArena getGeometryArena(int page) {
            return this.geometryPages.get(page).arena;
        }

        public int getGeometryPageCount() {
            return this.geometryPages.size();
        }

        public int getGeometryPage(GlBufferArena arena) {
            for (int page = 0; page < this.geometryPages.size(); page++) {
                if (this.geometryPages.get(page).arena == arena) {
                    return page;
                }
            }

            throw new IllegalArgumentException("Arena is not a geometry page of this region");
        }

        public GlBufferArena getIndexArena() {
            return this.indexArena;
        }

        public GlBufferArena getOrCreateIndexArena(CommandList commandList) {
            if (this.indexArena == null) {
                this.indexArena = new GlBufferArena(commandList, 4, MINIMUM_INDEX_ARENA_BYTES, this.stagingBuffer);
            }
            return this.indexArena;
        }

        public boolean shouldDelete() {
            return this.geometryPages.size() == 1 && this.getGeometryArena(0).isEmpty();
        }

        public boolean deleteEmptyTrailingPages(CommandList commandList) {
            boolean deleted = false;

            while (this.geometryPages.size() > 1 && this.geometryPages.top().arena.isEmpty()) {
                this.geometryPages.pop().delete(commandList);
                deleted = true;
            }

            return deleted;
        }

        public boolean deleteIndexArenaIfPossible(CommandList commandList) {
            if (this.indexArena == null || !this.indexArena.isEmpty()) {
                return false;
            }

            this.deleteTessellations(commandList);
            this.indexArena.delete(commandList);
            this.indexArena = null;

            return true;
        }
    }
}
