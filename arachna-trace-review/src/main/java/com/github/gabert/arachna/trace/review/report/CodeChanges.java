package com.github.gabert.arachna.trace.review.report;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.gabert.arachna.trace.review.source.CodeDiff;
import com.github.gabert.arachna.trace.review.source.MethodSource;
import com.github.gabert.arachna.trace.review.source.SourceTree;

import java.util.Collection;
import java.util.Comparator;

/**
 * Changes of the code as the page shows them.
 *
 * @param modules      folders of the modules in both versions, with a slash at their end
 * @param repositories folders of all repositories, the project's own is the empty one
 */
record CodeChanges(Collection<String> modules, Collection<String> repositories) {

    private static final ObjectMapper JSON = new ObjectMapper();

    ObjectNode describe(CodeDiff.Change change) {
        MethodSource any = change.now() != null ? change.now() : change.before();
        String module = moduleOfFile(change.path());
        String repository = repositoryOf(change.path(), repositories);
        int place = module != null ? module.length() : repository.isEmpty() ? 0 : repository.length() + 1;
        ObjectNode node = JSON.createObjectNode().put("repo", repository).put("mod", nameOfModule(module)).put("file", change.path().substring(place));
        if (change.className() != null) node.put("type", change.className()).put("cls", simpleName(change.className()));
        if (SourceTree.isTest(change.path())) node.put("test", true);
        if (any != null) node.put("name", SourceTree.nameOf(any.key()));
        if (change.around()) node.put("around", true);
        switch (change.kind()) {
            case ADDED -> node.put("added", true);
            case REMOVED -> node.put("removed", true);
            case CHANGED -> node.put("cc", true);
            case ONLY_NAMES -> node.put("names", true);
            case ONLY_TEXT -> node.put("text", true);
            case MOVED -> { }
        }
        if (change.before() != null && change.now() != null
                && !(change.before().key().equals(change.now().key()) && change.path().equals(change.oldPath()))) {
            String oldKey = change.before().key();
            node.putObject("was").put("name", SourceTree.nameOf(oldKey)).put("cls", simpleName(SourceTree.classOf(oldKey)))
                    .put("mod", nameOfModule(moduleOfFile(change.oldPath()))).put("maybe", change.uncertain());
        }
        if (change.lines() == null) return node;
        int indent = change.lines().stream().map(CodeDiff.Line::text).filter(text -> !text.isBlank())
                .mapToInt(text -> text.length() - text.stripLeading().length()).min().orElse(0);
        ArrayNode lines = node.putArray("lines");
        for (CodeDiff.Line line : change.lines()) {
            lines.addArray().add(line.sign()).add(line.before()).add(line.now()).add(line.text().substring(Math.min(indent, line.text().length())));
        }
        return node;
    }

    /** Folder of the module a file belongs to; null for a file outside of all modules, such as a README in the top folder. */
    private String moduleOfFile(String path) {
        int sources = path.startsWith("src/") ? 0 : path.indexOf("/src/") + 1;
        if (sources > 0 || path.startsWith("src/")) return path.substring(0, sources);
        return modules.stream().filter(path::startsWith).max(Comparator.comparingInt(String::length)).orElse(null);
    }

    /** Empty for the top folder. */
    static String nameOfModule(String folder) {
        return folder == null || folder.isEmpty() ? "" : folderName(folder);
    }

    /** "modules/rating-core/" becomes "rating-core". */
    static String folderName(String folder) {
        if (folder.isEmpty()) return "top folder";
        return folder.substring(folder.lastIndexOf('/', folder.length() - 2) + 1, folder.length() - 1);
    }

    /** The innermost repository that contains the file or folder. */
    static String repositoryOf(String path, Collection<String> repositories) {
        return repositories.stream().filter(folder -> folder.isEmpty() || path.startsWith(folder + "/"))
                .max(Comparator.comparingInt(String::length)).orElse("");
    }

    static String simpleName(String className) {
        return className.substring(className.lastIndexOf('.') + 1);
    }
}
