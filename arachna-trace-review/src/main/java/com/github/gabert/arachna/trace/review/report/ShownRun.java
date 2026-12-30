package com.github.gabert.arachna.trace.review.report;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.gabert.arachna.trace.review.run.CodeVersion;

/**
 * A recorded run as the page lists it.
 *
 * @param id      name of its folder, null when it is not one of the saved runs
 * @param created date and time, empty when not known
 * @param name    given by the user, empty when there is none
 */
public record ShownRun(String id, String created, String name, CodeVersion version) {

    private static final ObjectMapper JSON = new ObjectMapper();

    public static ShownRun of(RunStore.Stored stored, CodeVersion version) {
        return new ShownRun(idOf(stored), stored.run().created(), stored.run().nameByUser(), version);
    }

    public static String idOf(RunStore.Stored stored) {
        return stored.folder().getFileName().toString();
    }

    ShownRun named(String newName) {
        return new ShownRun(id, created, newName, version);
    }

    ObjectNode data() {
        ObjectNode data = JSON.createObjectNode().put("id", id).put("time", created).put("name", name);
        ObjectNode shown = data.putObject("version");
        describe(shown, version);
        ObjectNode modules = shown.putObject("modules");
        version.modules().forEach((folder, own) -> describe(modules.putObject(folder), own));
        return data;
    }

    static void describe(ObjectNode node, CodeVersion version) {
        node.put("name", version.name()).put("commit", version.commit()).put("time", version.time());
    }
}
