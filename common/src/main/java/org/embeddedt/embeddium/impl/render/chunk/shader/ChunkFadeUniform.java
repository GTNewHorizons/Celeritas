package org.embeddedt.embeddium.impl.render.chunk.shader;

import org.embeddedt.embeddium.impl.gl.shader.ShaderBindingContext;
import org.embeddedt.embeddium.impl.gl.shader.uniform.GlUniformFloat4v;
import org.jetbrains.annotations.Nullable;
import org.taumc.celeritas.lwjgl.MemoryStack;
import static org.taumc.celeritas.lwjgl.LWJGLServiceProvider.LWJGL;

import java.nio.FloatBuffer;

public final class ChunkFadeUniform {
    private final @Nullable GlUniformFloat4v uniform;

    // Whether the uniform currently holds 1.0 for every section, which every fully faded region can reuse.
    private boolean uploadedFullyFaded;

    public ChunkFadeUniform(ShaderBindingContext context, String name) {
        this.uniform = context.bindUniformIfPresent(name, GlUniformFloat4v::new);
    }

    public void set(long timestamp, long[] loadTimes, long newestLoadTime, long durationNanos) {
        var uniform = this.uniform;

        if (uniform == null) {
            return;
        }

        boolean fullyFaded = timestamp - newestLoadTime >= durationNanos;

        if (fullyFaded && this.uploadedFullyFaded) {
            return;
        }

        try (MemoryStack stack = LWJGL.stackPush()) {
            FloatBuffer buf = stack.mallocFloat(loadTimes.length);
            long ptr = LWJGL.memAddress(buf);

            if (fullyFaded) {
                for (int i = 0; i < loadTimes.length; i++) {
                    LWJGL.memPutFloat(ptr + ((long) i << 2), 1.0f);
                }
            } else {
                float invDuration = 1.0f / durationNanos;

                for (int i = 0; i < loadTimes.length; i++) {
                    long loadTime = loadTimes[i];
                    float progress = loadTime == 0 ? 1.0f : Math.max(0.0f, Math.min(1.0f, (timestamp - loadTime) * invDuration));
                    LWJGL.memPutFloat(ptr + ((long) i << 2), progress);
                }
            }

            uniform.set(buf);
        }

        this.uploadedFullyFaded = fullyFaded;
    }
}
