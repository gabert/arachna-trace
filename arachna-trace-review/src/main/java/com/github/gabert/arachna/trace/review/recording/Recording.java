package com.github.gabert.arachna.trace.review.recording;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Everything recorded in one run.
 *
 * @param roots   outermost calls in the order in which they started
 * @param start   first recorded moment, epoch milliseconds, 0 when empty
 * @param end     last recorded moment
 * @param damaged entries that were cut off, e.g. because the program was killed
 * @param files   hold the values of the calls until the recording is closed
 */
public record Recording(List<Call> roots, long start, long end, int damaged, List<ValueFile> files) implements AutoCloseable {

    @Override
    public void close() throws IOException {
        for (ValueFile file : files) file.close();
    }

    public Set<String> classNames() {
        Set<String> names = new TreeSet<>();
        collectClassNames(roots, names);
        return names;
    }

    private static void collectClassNames(List<Call> calls, Set<String> names) {
        for (Call call : calls) {
            names.add(call.className);
            collectClassNames(call.children, names);
        }
    }
}
