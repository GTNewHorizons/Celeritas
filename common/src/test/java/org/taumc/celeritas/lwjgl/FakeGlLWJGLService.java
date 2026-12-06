package org.taumc.celeritas.lwjgl;

import org.embeddedt.embeddium.impl.gl.arena.staging.StagingBuffer;
import org.embeddedt.embeddium.impl.gl.buffer.GlBufferTarget;
import org.embeddedt.embeddium.impl.gl.buffer.GlMutableBuffer;
import org.embeddedt.embeddium.impl.gl.device.CommandList;
import sun.misc.Unsafe;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

import static org.taumc.celeritas.lwjgl.LWJGLServiceProvider.LWJGL;

/**
 * LWJGLService for tests without a GL context: real memory through Unsafe, and buffer calls recorded in
 * {@link #LOG} instead of reaching GL. Any other GL call throws.
 */
public final class FakeGlLWJGLService {
    private static final Unsafe UNSAFE = unsafe();

    /** Buffer calls as "gen 1", "data 1", "del 1". */
    public static final List<String> LOG = new ArrayList<>();

    public static final List<GlBufferTarget> ALLOCATION_TARGETS = new ArrayList<>();

    public static final List<Integer> COMMAND_LIST_DELETES = new ArrayList<>();

    private static int nextName = 1;
    private static int nextTextureName = 1;
    private static int boundBuffer;

    private FakeGlLWJGLService() {
    }

    public static void reset() {
        LOG.clear();
        ALLOCATION_TARGETS.clear();
        COMMAND_LIST_DELETES.clear();
        nextName = 1;
        nextTextureName = 1;
    }

    public static CommandList commandList() {
        return (CommandList) Proxy.newProxyInstance(CommandList.class.getClassLoader(), new Class<?>[] { CommandList.class },
                (proxy, method, args) -> switch (method.getName()) {
                    case "uploadData" -> {
                        GlMutableBuffer buffer = (GlMutableBuffer) args[0];
                        LWJGL.glBindBuffer(((GlBufferTarget) args[4]).getTargetParameter(), buffer.handle());
                        LWJGL.glBufferData(((GlBufferTarget) args[4]).getTargetParameter(), (long) args[2], (long) args[1], 0);
                        yield null;
                    }
                    case "createMutableBuffer" -> new GlMutableBuffer();
                    case "allocateStorage" -> {
                        ((GlMutableBuffer) args[0]).setSize((long) args[1]);
                        ALLOCATION_TARGETS.add((GlBufferTarget) args[3]);
                        yield null;
                    }
                    case "deleteBuffer" -> {
                        COMMAND_LIST_DELETES.add(((GlMutableBuffer) args[0]).handle());
                        ((GlMutableBuffer) args[0]).delete();
                        yield null;
                    }
                    case "copyBufferSubData", "bindBuffer", "unbindVertexArray" -> null;
                    default -> throw new UnsupportedOperationException("CommandList." + method.getName());
                });
    }

    public static StagingBuffer stagingBuffer() {
        return (StagingBuffer) Proxy.newProxyInstance(StagingBuffer.class.getClassLoader(), new Class<?>[] { StagingBuffer.class },
                (proxy, method, args) -> null);
    }

    public static LWJGLService create() {
        return (LWJGLService) Proxy.newProxyInstance(LWJGLService.class.getClassLoader(),
                new Class<?>[] { LWJGLService.class }, (proxy, method, args) -> switch (method.getName()) {
                    case "isOpenGLVersionSupported" -> true;
                    case "getPointerSize" -> 8;
                    case "nmemAlloc", "nmemAlignedAlloc" -> UNSAFE.allocateMemory((long) args[args.length - 1]);
                    case "nmemFree", "nmemAlignedFree" -> {
                        UNSAFE.freeMemory((long) args[0]);
                        yield null;
                    }
                    case "memByteBuffer" -> ByteBuffer.allocateDirect((int) args[1]);
                    case "memSet" -> {
                        UNSAFE.setMemory((long) args[0], (long) args[2], (byte) (int) args[1]);
                        yield null;
                    }
                    case "memPutByte" -> {
                        UNSAFE.putByte((long) args[0], (byte) args[1]);
                        yield null;
                    }
                    case "memPutShort" -> {
                        UNSAFE.putShort((long) args[0], (short) args[1]);
                        yield null;
                    }
                    case "memPutInt" -> {
                        UNSAFE.putInt((long) args[0], (int) args[1]);
                        yield null;
                    }
                    case "memPutLong", "memPutAddress" -> {
                        UNSAFE.putLong((long) args[0], (long) args[1]);
                        yield null;
                    }
                    case "memGetByte" -> UNSAFE.getByte((long) args[0]);
                    case "memGetInt" -> UNSAFE.getInt((long) args[0]);
                    case "memGetLong", "memGetAddress" -> UNSAFE.getLong((long) args[0]);
                    case "glGenBuffers" -> {
                        int name = nextName++;
                        LOG.add("gen " + name);
                        yield name;
                    }
                    case "glDeleteBuffers" -> {
                        LOG.add("del " + args[0]);
                        yield null;
                    }
                    case "glBindBuffer" -> {
                        boundBuffer = (int) args[1];
                        yield null;
                    }
                    case "glBufferData" -> {
                        LOG.add("data " + boundBuffer);
                        yield null;
                    }
                    case "glGenTextures" -> {
                        int name = nextTextureName++;
                        LOG.add("gen texture " + name);
                        yield name;
                    }
                    case "glDeleteTextures" -> {
                        LOG.add("del texture " + args[0]);
                        yield null;
                    }
                    case "glBindBufferBase" -> {
                        LOG.add("base " + args[2]);
                        yield null;
                    }
                    case "glBindTexture", "glTexBuffer" -> null;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "FakeGlLWJGLService";
                    default -> throw new UnsupportedOperationException("FakeGlLWJGLService: " + method.getName());
                });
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
