package com.github.gabert.arachna.trace.agent;

import net.bytebuddy.description.method.MethodDescription;
import net.bytebuddy.description.type.TypeDescription;
import net.bytebuddy.matcher.ElementMatcher;
import net.bytebuddy.matcher.ElementMatchers;

/**
 * Getters and setters, which are not recorded. ByteBuddy only looks at the first letters of the name and takes
 * {@code settle(String)} for a setter; here a small letter after them means that they belong to another word.
 */
final class Accessors {

    private Accessors() {}

    static ElementMatcher<MethodDescription> isAccessor() {
        return method -> isGetter(method) || isSetter(method) || isRecordAccessor(method);
    }

    private static boolean isGetter(MethodDescription method) {
        return ElementMatchers.isGetter().matches(method) && isPrefix(method.getName().startsWith("is") ? "is" : "get", method);
    }

    private static boolean isSetter(MethodDescription method) {
        return ElementMatchers.isSetter().matches(method) && isPrefix("set", method);
    }

    private static boolean isPrefix(String start, MethodDescription method) {
        String name = method.getName();
        return name.length() == start.length() || !Character.isLowerCase(name.charAt(start.length()));
    }

    /** The getters of Java records are named like the component: {@code name()} instead of {@code getName()}. */
    private static boolean isRecordAccessor(MethodDescription method) {
        if (method.isStatic() || !method.getParameters().isEmpty()) return false;
        TypeDescription type = method.getDeclaringType().asErasure();
        return type.isRecord()
                && type.getRecordComponents().stream().anyMatch(component -> component.getActualName().equals(method.getActualName()));
    }
}
