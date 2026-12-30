package com.github.gabert.arachna.trace.review.source;

import java.util.List;

/**
 * One method as written in a source file.
 *
 * @param key       class, name and erased parameter types; matches a recorded call
 * @param file      file name for display
 * @param numbers   line number of each element of {@code lines}
 * @param lines     the source text
 * @param canonical the same code without comments and formatting
 * @param parameters names of the parameters
 * @param ownCalls  calls to methods of the same class that the agent records; without a recording they did not run
 */
public record MethodSource(String key, String file, List<Integer> numbers, List<String> lines, String canonical,
                           List<String> parameters, List<OwnCall> ownCalls) {

    public record OwnCall(int line, String name) {}

    int firstLine() {
        return numbers.get(0);
    }
}
