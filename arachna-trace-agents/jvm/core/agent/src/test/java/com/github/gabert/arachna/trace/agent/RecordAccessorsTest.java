package com.github.gabert.arachna.trace.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;

import net.bytebuddy.description.type.TypeDescription;
import org.junit.jupiter.api.Test;

import java.util.List;

class RecordAccessorsTest {

    record Price(int net, int tax) {
        int gross() { return net + tax; }
        int net(int discount) { return net - discount; }
        static Price free() { return new Price(0, 0); }
    }

    static class Basket {
        int net() { return 1; }
    }

    @Test
    void onlyTheGettersOfARecordAreAccessors() {
        assertEquals(List.of("net", "tax"), accessorsOf(Price.class));
        assertEquals(List.of(), accessorsOf(Basket.class));
    }

    private static List<String> accessorsOf(Class<?> type) {
        return TypeDescription.ForLoadedType.of(type).getDeclaredMethods().filter(RecordAccessors.isRecordAccessor()).stream()
                .map(method -> method.getName()).sorted().toList();
    }
}
