package com.github.gabert.arachna.trace.agent.recording;

import com.github.gabert.arachna.trace.codec.Codec;

import java.io.IOException;
import java.util.Map;

/**
 * Encodes captured values to CBOR with an optional size cap.
 *
 * <p>When {@code maxValueSize > 0} and the encoded payload exceeds it, the
 * value is replaced by a fixed-shape <i>truncation marker</i>:
 *
 * <pre>{ "__truncated": true, "original_size": &lt;encoded length in bytes&gt; }</pre>
 *
 * This shape is part of the wire contract with the Python formatter. Do not
 * change keys or types without updating
 * {@code arachna-trace-formater/arachna-trace/agent_dump_processor.py}.</p>
 *
 * <p>An unreadable value (a getter that throws, for example) becomes
 * {@code {"__unreadable": true, "reason": "<exception class>"}}, so the call itself
 * is still recorded. See arachna-trace-docs/spec/CBOR-ENVELOPE.md section 5c.</p>
 */
public final class ValueEncoder {
    private final int maxValueSize;

    public ValueEncoder(int maxValueSize) {
        this.maxValueSize = maxValueSize;
    }

    public byte[] encode(Object value) throws IOException {
        byte[] encoded;
        try {
            encoded = Codec.encode(value);
        } catch (IOException | RuntimeException | StackOverflowError e) {
            // Losing one value must not lose the whole call.
            return Codec.encode(Map.of("__unreadable", true, "reason", e.getClass().getName()));
        }
        if (maxValueSize > 0 && encoded.length > maxValueSize) {
            return Codec.encode(truncationMarker(encoded.length));
        }
        return encoded;
    }

    private static Map<String, Object> truncationMarker(int originalSize) {
        return Map.of("__truncated", true, "original_size", originalSize);
    }
}
