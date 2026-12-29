package com.github.gabert.arachna.trace.agent.recording;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.gabert.arachna.trace.codec.Codec;
import java.io.IOException;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ValueEncoderTest {

    public static class Broken {
        public String getName() {
            throw new IllegalStateException("not loaded");
        }
    }

    // B-11: a value that cannot be read must not lose the call.
    @Test
    void unreadableValueBecomesMarker() throws IOException {
        Map<?, ?> decoded = (Map<?, ?>) Codec.decode(new ValueEncoder(0).encode(new Broken()));
        assertEquals(true, unwrap(decoded).get("__unreadable"));
    }

    private static Map<?, ?> unwrap(Map<?, ?> decoded) {
        for (Object value : decoded.values()) {
            if (value instanceof Map<?, ?> inner) return inner;
        }
        return decoded;
    }
}
