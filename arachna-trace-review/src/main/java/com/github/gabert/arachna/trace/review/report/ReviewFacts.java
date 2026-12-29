package com.github.gabert.arachna.trace.review.report;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.github.gabert.arachna.trace.review.run.OldVersion;
import com.github.gabert.arachna.trace.review.run.ReviewedCode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What a review was about, for programs and for a search. Written next to the
 * page as {@code review.json}; facts that are not known are left out.
 *
 * @param review      name of the review's folder
 * @param title       title given by the user
 * @param created     date and time of the review
 * @param runBy       name from the git settings
 * @param repository  address of the code repository
 * @param folder      folder of the project inside the repository, if it is not the top one
 * @param code        the new code
 * @param base        the old code
 * @param scenario    the command that was run
 * @param byHand      true when a person clicked through the application
 * @param runs        ids of the recordings on the server, if they are there
 * @param ticket      added when the review is kept
 * @param pullRequest added when the review is kept
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ReviewFacts(String review, String title, String created, String runBy, String repository, String folder,
                          ReviewedCode code, OldVersion.Base base, String scenario, boolean byHand,
                          Collection<String> runs, String ticket, String pullRequest) {

    static final String FILE = "review.json";

    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(SerializationFeature.INDENT_OUTPUT)
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .setSerializationInclusion(JsonInclude.Include.NON_NULL);

    /** Folder of the project inside the repository, or null for the top folder. */
    public static String folder(Path repository, Path project) {
        String folder = repository.relativize(project).toString().replace('\\', '/');
        return folder.isEmpty() ? null : folder;
    }

    /** Many teams name branches after their ticket, e.g. feature/INS-1234-renewal. Null if there is none. */
    public static String ticketOf(Path review) throws IOException {
        ReviewFacts facts = read(review);
        Matcher ticket = Pattern.compile("(?<![A-Za-z0-9])[A-Z][A-Z0-9]+-\\d+(?![A-Za-z0-9])").matcher(facts == null ? "" : facts.code().branch());
        return ticket.find() ? ticket.group() : null;
    }

    /** The facts of a review, or null for reviews made before they were written. */
    static ReviewFacts read(Path review) throws IOException {
        Path file = review.resolve(FILE);
        return Files.exists(file) ? JSON.readValue(file.toFile(), ReviewFacts.class) : null;
    }

    public void write(Path review) throws IOException {
        Files.writeString(review.resolve(FILE), JSON.writeValueAsString(this) + "\n");
    }

    ReviewFacts kept(String commit, String ticket, String pullRequest) {
        return new ReviewFacts(review, title, created, runBy, repository, folder,
                new ReviewedCode(code.branch(), commit, code.tree()), base, scenario, byHand, runs, ticket, pullRequest);
    }
}
