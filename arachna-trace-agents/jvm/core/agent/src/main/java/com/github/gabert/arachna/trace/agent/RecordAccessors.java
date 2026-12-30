package com.github.gabert.arachna.trace.agent;

import net.bytebuddy.description.method.MethodDescription;
import net.bytebuddy.description.type.TypeDescription;
import net.bytebuddy.matcher.ElementMatcher;

/** The getters of Java records, which are named like the component: {@code name()} instead of {@code getName()}. */
final class RecordAccessors {

    private RecordAccessors() {}

    static ElementMatcher<MethodDescription> isRecordAccessor() {
        return method -> {
            if (method.isStatic() || !method.getParameters().isEmpty()) return false;
            TypeDescription type = method.getDeclaringType().asErasure();
            return type.isRecord()
                    && type.getRecordComponents().stream().anyMatch(component -> component.getActualName().equals(method.getActualName()));
        };
    }
}
