package com.github.gabert.arachna.trace.reviews;


import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.stream.Collectors;

/** The start page of the review server. */
final class ListPage {

    static final int MAX_SHOWN = 200;

    private ListPage() {}

    static String of(Database.Found found, String search) throws IOException {
        String rows = found.reviews().stream().map(ListPage::row).collect(Collectors.joining());
        try (InputStream template = ListPage.class.getResourceAsStream("/reviews/list.html")) {
            String page = new String(template.readAllBytes(), StandardCharsets.UTF_8);
            // The rows come last: they contain texts of other people, which must not be replaced again.
            return page.replace("{{search}}", escape(search).replace("{{", "{&#123;"))
                    .replace("{{summary}}", summary(found.total(), search))
                    .replace("{{hidden}}", found.reviews().isEmpty() ? "hidden" : "")
                    .replace("{{rows}}", rows);
        }
    }

    private static String summary(long found, String search) {
        if (found == 0 && search.isEmpty()) return "No reviews yet. Send one with the command <code>keep</code> of the review tool.";
        String count = found + (found == 1 ? " review" : " reviews");
        if (!search.isEmpty()) count += " found";
        return found > MAX_SHOWN ? count + ", the newest " + MAX_SHOWN + " are shown. Search to see others." : count;
    }

    private static String row(Review review) {
        String address = escape(review.address());
        String title = review.fact("/title");
        String branch = review.fact("/code/branch");
        return "<tr><td><a href=\"" + address + "\">" + escape(title != null ? title : "Changes on " + branch) + "</a>"
                + (title == null ? "" : "<small>" + escape(branch) + "</small>") + "</td><td>" + escape(review.project())
                + "</td><td>" + escape(review.fact("/ticket")) + "</td><td>" + pullRequest(review.fact("/pullRequest"))
                + "</td><td>" + escape(review.fact("/created").substring(0, 10)) + "<small>" + escape(review.fact("/runBy"))
                + "</small></td><td><a href=\"" + address + "change.diff\">Code change</a></td></tr>\n";
    }

    /** Often an address, then it can be opened. */
    private static String pullRequest(String text) {
        if (text == null || !text.matches("https?://\\S+")) return escape(text);
        return "<a href=\"" + escape(text) + "\">" + escape(text.replaceFirst("^.*/(?=[^/]+/?$)", "")) + "</a>";
    }

    private static String escape(String text) {
        return text == null ? "" : text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }
}
