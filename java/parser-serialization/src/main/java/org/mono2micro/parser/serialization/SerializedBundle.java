package org.mono2micro.parser.serialization;

import java.util.Arrays;

public record SerializedBundle(byte[] bytes, String resultHash) {
    public SerializedBundle { bytes = Arrays.copyOf(bytes, bytes.length); }
    @Override public byte[] bytes() { return Arrays.copyOf(bytes, bytes.length); }
}
