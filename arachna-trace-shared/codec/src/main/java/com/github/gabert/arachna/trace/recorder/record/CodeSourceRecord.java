package com.github.gabert.arachna.trace.recorder.record;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * Where the class of a call was loaded from, as the runtime reports it: a
 * folder with classes or an archive, for example
 * {@code file:/work/shop/rating-core/target/classes/}. Which module that is,
 * is worked out later by whoever reads the recording.
 *
 * <p>Emitted after the {@link MethodStartRecord} when {@code emit_tags}
 * includes {@code CS}, and left out when the runtime does not know the place.</p>
 *
 * <p>Payload layout: {@code [callId:16][location:N]}, UTF-8 up to the end of the payload.</p>
 */
public record CodeSourceRecord(UUID callId, String location) implements TraceRecord {

    public static final byte TYPE = RecordType.CODE_SOURCE;

    @Override
    public byte typeByte() {
        return TYPE;
    }

    @Override
    public byte[] payloadBytes() {
        return payloadFrom(callId, location.getBytes(StandardCharsets.UTF_8));
    }

    /** For the agent, which keeps the encoded location of each class. */
    public static byte[] payloadFrom(UUID callId, byte[] locationUtf8) {
        byte[] payload = new byte[RecordType.UUID_SIZE + locationUtf8.length];
        int pos = BinaryUtil.putUuid(payload, 0, callId);
        System.arraycopy(locationUtf8, 0, payload, pos, locationUtf8.length);
        return payload;
    }

    public static CodeSourceRecord parse(byte[] payload) {
        return new CodeSourceRecord(BinaryUtil.getNullableUuid(payload, 0),
                new String(payload, RecordType.UUID_SIZE, payload.length - RecordType.UUID_SIZE, StandardCharsets.UTF_8));
    }
}
