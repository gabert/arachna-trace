package com.github.gabert.arachna.trace.agent.recording;

import java.nio.charset.StandardCharsets;
import java.security.CodeSource;
import java.security.ProtectionDomain;

/** Where each traced class was loaded from. Asked once per class, and released together with it. */
final class CodeSources {

    private static final ClassValue<byte[]> LOCATIONS = new ClassValue<>() {
        @Override
        protected byte[] computeValue(Class<?> type) {
            try {
                ProtectionDomain domain = type.getProtectionDomain();
                CodeSource source = domain == null ? null : domain.getCodeSource();
                return source == null || source.getLocation() == null ? null
                        : source.getLocation().toString().getBytes(StandardCharsets.UTF_8);
            } catch (RuntimeException notAllowed) {
                return null;
            }
        }
    };

    private CodeSources() {}

    /** UTF-8, or null when the JVM does not know it, for example for generated classes. Must not be changed. */
    static byte[] of(Class<?> type) {
        return LOCATIONS.get(type);
    }
}
