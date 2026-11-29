package org.embeddedt.embeddium.impl.gl.functions;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DeviceFunctionsTest {
    @ParameterizedTest(name = "texels={0} storageBytes={1}")
    @CsvSource({
            "268435455, 2147483647, true",
            "268435455, 134217728, false",
            "0, 134217728, true",
            "65536, 0, false"
    })
    void storageIsPickedOnlyWhenItAddressesAsMuchAsATextureBuffer(int texels, int storageBytes, boolean expected) {
        assertEquals(expected, new DeviceFunctions(null, null, null, null, texels, storageBytes).supportsStorageVertexFetch());
    }

    @ParameterizedTest(name = "texels={0} storageBytes={1}")
    @CsvSource({
            "8388608, 0, true",
            "8388607, 0, false",
            "0, 33554432, true",
            "0, 33554431, false"
    })
    void pullingNeedsRoomForTheLargestSection(int texels, int storageBytes, boolean expected) {
        assertEquals(expected, new DeviceFunctions(null, null, null, null, texels, storageBytes).supportsVertexPulling());
    }
}
