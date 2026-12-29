package com.github.gabert.arachna.trace.codec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** A captured value must keep its content: a lost value is a change nobody sees. */
class ValueFidelityTest {

    static class Holder {
        final Object value;

        Holder(Object value) {
            this.value = value;
        }
    }

    static class DeclaredDate {
        final LocalDate until;

        DeclaredDate(LocalDate until) {
            this.until = until;
        }
    }

    static class Stateless { }

    // B-10
    @Test
    void javaTimeValuesKeepTheirContent() throws IOException {
        assertTrue(json(new Holder(LocalDate.of(2026, 1, 31))).contains("\"value\":\"2026-01-31\""));
        assertTrue(json(new DeclaredDate(LocalDate.of(2026, 1, 31))).contains("\"until\":\"2026-01-31\""));
        assertTrue(json(new Holder(Instant.EPOCH)).contains("\"value\":\"1970-01-01T00:00:00Z\""));
    }

    @Test
    void equalDatesHashEqualAndDifferentDatesDoNot() throws IOException {
        String hash = rootHash(new Holder(LocalDate.of(2026, 1, 31)));
        assertEquals(hash, rootHash(new Holder(LocalDate.of(2026, 1, 31))));
        assertNotEquals(hash, rootHash(new Holder(LocalDate.of(2027, 1, 31))));
    }

    @Test
    void optionalKeepsItsContent() throws IOException {
        assertTrue(json(Optional.of("x")).contains("\"value\":\"x\""));
        assertNotEquals(rootHash(new Holder(Optional.of("x"))), rootHash(new Holder(Optional.of("y"))));
        assertNotEquals(rootHash(new Holder(Optional.of("x"))), rootHash(new Holder(Optional.empty())));
    }

    // B-11
    @Test
    void objectWithoutFieldsKeepsIdentityAndClass() throws IOException {
        for (Object value : new Object[] {new Stateless(), Map.of("service", new Stateless()), new Holder(new Stateless())}) {
            String json = json(value);
            assertTrue(json.contains("\"class\":\"" + Stateless.class.getName() + "\""), json);
            assertTrue(json.contains("\"object_id\""), json);
        }
    }

    // B-12
    @Test
    void decimalsStayExactThroughHashing() throws IOException {
        String hashed = Hasher.hash(json(new Holder(new BigDecimal("12345678901234567.89"))));
        assertTrue(hashed.contains("12345678901234567.89"), hashed);
        assertTrue(Hasher.hash(json(new Holder(new BigDecimal("35.00")))).contains(":35.00"));
        assertNotEquals(rootHash(new Holder(new BigDecimal("12345678901234567.89"))),
                rootHash(new Holder(new BigDecimal("12345678901234567.88"))));
    }

    private static String json(Object value) throws IOException {
        return Codec.toReadableJson(Codec.decode(Codec.encode(value)));
    }

    private static String rootHash(Object value) throws IOException {
        return Hasher.hashWithRoot(json(value)).rootHash();
    }
}
