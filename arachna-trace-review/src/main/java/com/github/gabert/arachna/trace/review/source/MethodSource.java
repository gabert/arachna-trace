package com.github.gabert.arachna.trace.review.source;

import java.util.List;
import java.util.Set;

/**
 * One method as written in a source file.
 *
 * @param key       class, name and erased parameter types; matches a recorded call
 * @param file      file name for display
 * @param firstLine line number of the first element of {@code lines}
 * @param lines     the source text
 * @param canonical the same code without comments and formatting
 * @param parameters names of the parameters
 * @param ownCalls  calls to methods of the same class that the agent records; without a recording they did not run
 * @param getters   names of called getters, which the agent never records
 */
public record MethodSource(String key, String file, int firstLine, List<String> lines, String canonical,
                           List<String> parameters, List<OwnCall> ownCalls, Set<String> getters) {

    public record OwnCall(int line, String name) {}
}
