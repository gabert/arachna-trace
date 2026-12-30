package com.github.gabert.arachna.trace.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;

import net.bytebuddy.description.type.TypeDescription;
import org.junit.jupiter.api.Test;

import java.util.List;

class AccessorsTest {

    record Price(int net, int tax) {
        int gross() { return net + tax; }
        int net(int discount) { return net - discount; }
        static Price free() { return new Price(0, 0); }
    }

    static class Basket {
        int net() { return 1; }
    }

    static class Claim {
        String getName() { return ""; }
        String get_id() { return ""; }
        boolean isOpen() { return true; }
        void setName(String name) { }
        void set(String value) { }

        void settle(String number) { }
        void setup(String number) { }
        String getaway() { return ""; }
        boolean issue() { return true; }
        void setPeriod(int from, int to) { }
    }

    @Test
    void onlyTheGettersOfARecordAreAccessors() {
        assertEquals(List.of("net", "tax"), accessorsOf(Price.class));
        assertEquals(List.of(), accessorsOf(Basket.class));
    }

    @Test
    void aWordThatOnlyBeginsLikeAnAccessorIsNone() {
        assertEquals(List.of("getName", "get_id", "isOpen", "set", "setName"), accessorsOf(Claim.class));
    }

    private static List<String> accessorsOf(Class<?> type) {
        return TypeDescription.ForLoadedType.of(type).getDeclaredMethods().filter(Accessors.isAccessor()).stream()
                .map(method -> method.getName()).sorted().toList();
    }
}
