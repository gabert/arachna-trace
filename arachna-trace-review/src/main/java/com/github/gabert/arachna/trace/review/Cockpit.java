package com.github.gabert.arachna.trace.review;

import com.github.gabert.arachna.trace.review.recording.LiveCalls;
import com.github.gabert.arachna.trace.review.report.ReviewStore;
import com.github.gabert.arachna.trace.review.report.RunStore.Stored;
import com.github.gabert.arachna.trace.review.report.SavedRun;
import com.github.gabert.arachna.trace.review.run.Application;
import com.github.gabert.arachna.trace.review.run.ReviewException;
import org.jline.terminal.Attributes;
import org.jline.terminal.Size;
import org.jline.terminal.Terminal;
import org.jline.terminal.TerminalBuilder;
import org.jline.utils.AttributedString;
import org.jline.utils.AttributedStringBuilder;
import org.jline.utils.AttributedStyle;
import org.jline.utils.Display;
import org.jline.utils.InfoCmp.Capability;
import org.jline.utils.NonBlockingReader;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;

/**
 * The screen from which the user manages everything: starts the application,
 * logs parts of its work, names them, and compares any two of them.
 */
final class Cockpit {

    /** A line the cursor can stand on. */
    private sealed interface Item {
        record Live(LiveCalls.Request request) implements Item {}
        record Run(Stored stored) implements Item {}
        record Request(Stored stored, int position) implements Item {}
        record Review(Path folder) implements Item {}
    }

    private record Line(AttributedString text, Item item) {}

    private interface Action {
        void run() throws IOException, InterruptedException;
    }

    private interface TextAction {
        void run(String text) throws IOException, InterruptedException;
    }

    private static final int REFRESH_MILLIS = 250;
    private static final long CHECK_CODE_MILLIS = 3_000;
    private static final int MAX_NAME = 80;
    private static final int CTRL_C = 3;
    private static final int ESCAPE = 27;
    private static final int UP = -100;
    private static final int DOWN = -101;
    private static final int LEFT = -102;
    private static final int RIGHT = -103;
    private static final int IGNORED = -104;

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault());

    private static final AttributedStyle PLAIN = AttributedStyle.DEFAULT;
    private static final AttributedStyle BOLD = PLAIN.bold();
    private static final AttributedStyle QUIET = PLAIN.foreground(AttributedStyle.BRIGHT + AttributedStyle.BLACK);
    private static final AttributedStyle FRAME = PLAIN.foreground(AttributedStyle.CYAN);
    private static final AttributedStyle GOOD = PLAIN.foreground(AttributedStyle.GREEN);
    private static final AttributedStyle WARNING = PLAIN.foreground(AttributedStyle.YELLOW);
    private static final AttributedStyle LOGGING = PLAIN.foreground(AttributedStyle.RED).bold();

    private final Workbench work;
    private final Terminal terminal;
    private final Display display;

    private List<Stored> runs = List.of();
    /** Title of each comparison, by its folder. */
    private Map<Path, String> reviews = Map.of();
    private Item selected;
    /** While logging, the cursor follows the newest request until the user moves it. */
    private boolean follow = true;
    /** The run whose requests are shown. */
    private Path unfolded;
    /** The run that was marked to be compared with another one. */
    private Path marked;

    private String message = "";
    private AttributedStyle messageStyle = PLAIN;

    /** A question at the bottom; null when keys have their normal meaning. */
    private String question;
    private final StringBuilder answer = new StringBuilder();
    private int answerCursor;
    private TextAction whenAnswered;
    private Action whenConfirmed;

    private int drawnWidth;
    private int drawnHeight;

    private volatile int filesChanged;
    private volatile boolean finished;

    private Cockpit(Workbench work, Terminal terminal) {
        this.work = work;
        this.terminal = terminal;
        this.display = new Display(terminal, true);
    }

    static void run(ReviewOptions options) throws IOException, InterruptedException {
        // The characters for frames are sent as they are; every terminal of today can show them.
        System.setProperty("org.jline.utils.disableAlternateCharset", "true");
        try (Workbench work = new Workbench(options, Path.of(System.getProperty("user.home"), ".arachna-trace"));
             Terminal terminal = TerminalBuilder.builder().system(true).build()) {
            terminal.enterRawMode();
            // Ctrl-C comes as a key. As a signal it would also end the application, before the run is saved.
            Attributes keys = terminal.getAttributes();
            keys.setLocalFlag(Attributes.LocalFlag.ISIG, false);
            terminal.setAttributes(keys);
            terminal.puts(Capability.enter_ca_mode);
            try {
                new Cockpit(work, terminal).loop();
            } finally {
                terminal.puts(Capability.cursor_visible);
                terminal.puts(Capability.exit_ca_mode);
                terminal.flush();
            }
        }
    }

    private void loop() throws IOException, InterruptedException {
        Thread watcher = new Thread(this::watchCode, "arachna-trace-code-watcher");
        watcher.setDaemon(true);
        watcher.start();
        attempt(this::reload);
        if (!runs.isEmpty()) selected = new Item.Run(runs.get(runs.size() - 1));
        try {
            while (!finished) {
                // Pasted text and held keys arrive faster than the screen can be drawn.
                if (terminal.reader().peek(1) < 0) draw();
                int key = readKey();
                if (key == CTRL_C) {
                    clearQuestion();
                    attempt(this::quit);
                } else if (key != NonBlockingReader.READ_EXPIRED && key != IGNORED) {
                    attempt(() -> handle(key));
                }
                if (work.isLogging() && !work.application().isRunning()) attempt(this::endLogging);
            }
        } finally {
            finished = true;
        }
    }

    /** Reading many files takes a moment, so it must not delay the keys. */
    private void watchCode() {
        while (!finished) {
            try {
                Thread.sleep(CHECK_CODE_MILLIS);
                filesChanged = work.filesChangedSinceStart();
            } catch (InterruptedException stopped) {
                return;
            } catch (IOException | RuntimeException beingChanged) {
                // Looked at again soon.
            }
        }
    }

    private void attempt(Action action) throws InterruptedException {
        try {
            action.run();
        } catch (IOException | RuntimeException problem) {
            tell(problem instanceof ReviewException ? problem.getMessage() : problem.toString(), WARNING);
        }
    }

    private void tell(String text, AttributedStyle style) {
        message = text;
        messageStyle = style;
    }

    /** Shows what is being done, for steps that take a while. */
    private void busy(String text) {
        tell(text, QUIET);
        draw();
    }

    // ---- Keys -----------------------------------------------------------------

    private int readKey() throws IOException {
        NonBlockingReader keys = terminal.reader();
        int key = keys.read(REFRESH_MILLIS);
        if (key == NonBlockingReader.EOF) {
            finished = true;
            return IGNORED;
        }
        if (key != ESCAPE) return key;
        int next = keys.read(50);
        if (next != '[' && next != 'O') return ESCAPE;
        int code = keys.read(50);
        while (code >= '0' && code <= '9' || code == ';') code = keys.read(50);
        return switch (code) {
            case 'A' -> UP;
            case 'B' -> DOWN;
            case 'C' -> RIGHT;
            case 'D' -> LEFT;
            default -> IGNORED;
        };
    }

    private void handle(int key) throws IOException, InterruptedException {
        if (whenConfirmed != null) {
            Action confirmed = whenConfirmed;
            clearQuestion();
            if (key == 'y' || key == 'Y') confirmed.run();
            return;
        }
        if (whenAnswered != null) {
            type(key);
            return;
        }
        message = "";
        switch (key) {
            case UP -> move(-1);
            case DOWN -> move(1);
            case 's', 'S' -> startOrStopApplication();
            case 'l', 'L' -> startOrEndLogging();
            case 'c', 'C' -> checkpoint();
            case 'n', 'N' -> name();
            case 'v', 'V' -> compare();
            case 'd', 'D' -> delete();
            case '\r', '\n' -> open();
            case 'q', 'Q' -> quit();
            case ESCAPE -> marked = null;
            default -> { }
        }
    }

    private void type(int key) throws IOException, InterruptedException {
        switch (key) {
            case '\r', '\n' -> {
                TextAction answered = whenAnswered;
                String text = answer.toString().strip();
                clearQuestion();
                answered.run(text);
            }
            case ESCAPE -> clearQuestion();
            case LEFT -> answerCursor = Math.max(0, answerCursor - 1);
            case RIGHT -> answerCursor = Math.min(answer.length(), answerCursor + 1);
            case 8, 127 -> {
                if (answerCursor > 0) answer.deleteCharAt(--answerCursor);
            }
            default -> {
                if (key >= ' ' && key <= Character.MAX_VALUE) answer.insert(answerCursor++, (char) key);
            }
        }
    }

    private void ask(String text, String suggested, TextAction action) {
        question = text;
        answer.setLength(0);
        answer.append(suggested);
        answerCursor = suggested.length();
        whenAnswered = action;
    }

    private void confirm(String text, Action action) {
        question = text;
        whenConfirmed = action;
    }

    private void clearQuestion() {
        question = null;
        whenAnswered = null;
        whenConfirmed = null;
    }

    private static String shortened(String name) {
        return name.length() > MAX_NAME ? name.substring(0, MAX_NAME) : name;
    }

    // ---- What the keys do -------------------------------------------------------

    private void startOrStopApplication() throws IOException, InterruptedException {
        if (work.application() == null) {
            ask("Command that starts the application: ", work.command(), command -> {
                busy("Starting the application\u2026");
                filesChanged = 0;
                work.startApplication(command);
                tell("Started. When it is ready, go to where your case begins and press l.", PLAIN);
            });
        } else if (work.isLogging()) {
            confirm("Logging is on. End it, save the run and stop the application? (y/n) ", () -> {
                endLogging();
                stopApplication();
            });
        } else {
            stopApplication();
        }
    }

    private void stopApplication() throws IOException, InterruptedException {
        busy("Stopping the application\u2026");
        work.stopApplication();
        tell("The application is stopped.", PLAIN);
    }

    private void startOrEndLogging() throws IOException, InterruptedException {
        if (work.isLogging()) {
            endLogging();
        } else if (work.application() == null || !work.application().isRunning()) {
            tell("The application is not running. Start it with s.", WARNING);
        } else {
            ask("Name of this run (can stay empty), Enter starts logging: ", "", name -> {
                busy("Starting\u2026");
                follow = true;
                selected = null;
                work.startLogging(shortened(name));
                tell("Logging. Click through your case, then press l.", PLAIN);
            });
        }
    }

    private void endLogging() throws IOException, InterruptedException {
        busy("Saving what was logged\u2026");
        int before = runs.size();
        String remark = work.endLogging();
        reload();
        if (runs.size() > before) selected = new Item.Run(runs.get(runs.size() - 1));
        tell(remark != null ? remark : "The run is saved.", remark != null ? WARNING : GOOD);
    }

    /** The moment counts at which the key was pressed, not when the name is complete. */
    private void checkpoint() {
        if (!work.isLogging()) {
            tell("Checkpoints are set while logging is on.", WARNING);
            return;
        }
        askForCheckpoint("Name of the checkpoint: ", System.currentTimeMillis());
    }

    private void askForCheckpoint(String text, long time) {
        ask(text, "", name -> {
            if (name.isEmpty()) askForCheckpoint("A checkpoint needs a name: ", time);
            else work.addCheckpoint(time, shortened(name));
        });
    }

    private void name() {
        if (selected instanceof Item.Live live) {
            ask("Name of the request: ", work.nameOf(live.request()), text -> work.nameRequest(live.request(), shortened(text)));
        } else if (selected instanceof Item.Request request) {
            SavedRun run = request.stored().run();
            ask("Name of the request: ", run.requests().get(request.position()).name(), text ->
                    save(request.stored(), run.withRequestNamed(request.position(), shortened(text))));
        } else if (selected instanceof Item.Run run) {
            ask("Name of the run: ", run.stored().run().name(), text -> save(run.stored(), run.stored().run().named(shortened(text))));
        } else {
            tell("Select a request or a run first.", WARNING);
        }
    }

    private void save(Stored stored, SavedRun changed) throws IOException, InterruptedException {
        changed.write(stored.folder());
        reload();
    }

    /** The first press marks a run, the second one compares it with the selected one. The older run is always "before". */
    private void compare() throws IOException, InterruptedException {
        if (!(selected instanceof Item.Run run)) {
            tell("Select a run first.", WARNING);
            return;
        }
        int now = positionOf(run.stored().folder());
        int other = positionOf(marked);
        if (other < 0 || other == now) {
            marked = other == now ? null : run.stored().folder();
            tell(marked == null ? "" : "Now select the other run and press v again.", PLAIN);
            return;
        }
        marked = null;
        busy("Comparing\u2026");
        Path review = work.compare(runs.get(Math.min(now, other)), runs.get(Math.max(now, other)));
        reload();
        selected = new Item.Review(review);
        show(review);
    }

    private int positionOf(Path folder) {
        for (int i = 0; i < runs.size(); i++) {
            if (runs.get(i).folder().equals(folder)) return i;
        }
        return -1;
    }

    private void open() throws IOException {
        if (selected instanceof Item.Review review) show(review.folder());
        else if (selected instanceof Item.Run run) unfolded = run.stored().folder().equals(unfolded) ? null : run.stored().folder();
    }

    private void show(Path review) throws IOException {
        URI page = work.pageOf(review);
        if (Browser.open(page)) tell("The page is open in the browser.", GOOD);
        else tell("No browser could be started. Open " + page, WARNING);
    }

    private void delete() {
        if (selected instanceof Item.Run run) {
            confirm("Delete the run " + describe(run.stored().run()) + " with its recording? (y/n) ", () -> {
                work.delete(run.stored());
                afterDeleting("The run is deleted.");
            });
        } else if (selected instanceof Item.Review review) {
            confirm("Delete this comparison? The runs stay. (y/n) ", () -> {
                work.deleteReview(review.folder());
                afterDeleting("The comparison is deleted.");
            });
        } else {
            tell("Select a run or a comparison first.", WARNING);
        }
    }

    private void afterDeleting(String text) throws IOException, InterruptedException {
        List<Item> before = items();
        int position = before.indexOf(selected);
        reload();
        List<Item> left = items();
        selected = left.isEmpty() ? null : left.get(Math.max(0, Math.min(position, left.size() - 1)));
        tell(text, PLAIN);
    }

    private void quit() throws IOException, InterruptedException {
        if (work.isLogging()) {
            confirm("Logging is on. End it, save the run and quit? (y/n) ", () -> {
                endLogging();
                leave();
            });
        } else if (work.application() != null && work.application().isRunning()) {
            confirm("Stop the application and quit? (y/n) ", this::leave);
        } else {
            leave();
        }
    }

    private void leave() {
        busy("Closing\u2026");
        finished = true;
    }

    private void reload() throws IOException, InterruptedException {
        runs = work.runs();
        Map<Path, String> found = new LinkedHashMap<>();
        for (Path review : work.reviews()) found.put(review, ReviewStore.titleOf(review));
        reviews = found;
        if (selected instanceof Item.Run run) selected = positionOf(run.stored().folder()) < 0 ? null
                : new Item.Run(runs.get(positionOf(run.stored().folder())));
        if (selected instanceof Item.Request request) selected = positionOf(request.stored().folder()) < 0 ? null
                : new Item.Request(runs.get(positionOf(request.stored().folder())), request.position());
    }

    private void move(int step) {
        List<Item> items = items();
        if (items.isEmpty()) return;
        int position = items.indexOf(selected);
        position = position < 0 ? (step > 0 ? 0 : items.size() - 1) : Math.max(0, Math.min(items.size() - 1, position + step));
        selected = items.get(position);
        List<LiveCalls.Request> live = work.isLogging() ? work.liveRequests() : List.of();
        follow = !live.isEmpty() && selected.equals(new Item.Live(live.get(live.size() - 1)));
    }

    private List<Item> items() {
        return lines().stream().map(Line::item).filter(item -> item != null).toList();
    }

    // ---- Drawing ----------------------------------------------------------------

    private void draw() {
        Size size = terminal.getSize();
        int width = Math.max(40, size.getColumns());
        int height = Math.max(12, size.getRows());
        if (width != drawnWidth || height != drawnHeight) {
            display.resize(height, width);
            display.clear();
            drawnWidth = width;
            drawnHeight = height;
        }

        if (follow && work.isLogging()) {
            List<LiveCalls.Request> live = work.liveRequests();
            selected = live.isEmpty() ? null : new Item.Live(live.get(live.size() - 1));
        }
        List<AttributedString> top = header(width);
        List<AttributedString> bottom = footer(width);
        List<Line> body = lines();
        int room = Math.max(1, height - top.size() - bottom.size());
        int cursor = 0;
        for (int i = 0; i < body.size(); i++) if (selected != null && selected.equals(body.get(i).item())) cursor = i;
        int first = Math.max(0, Math.min(cursor - room / 2, body.size() - room));

        List<AttributedString> screen = new ArrayList<>(top);
        for (int i = first; i < first + room; i++) {
            if (i >= body.size()) {
                screen.add(AttributedString.EMPTY);
                continue;
            }
            boolean here = selected != null && i == cursor;
            screen.add(cut(new AttributedStringBuilder().styled(FRAME, here ? " \u203a " : "   ")
                    .append(body.get(i).text()).toAttributedString(), width));
        }
        screen.addAll(bottom);
        boolean typing = whenAnswered != null;
        terminal.puts(typing ? Capability.cursor_visible : Capability.cursor_invisible);
        int column = typing ? Math.min(width - 1, 1 + question.length() + answerCursor - answerStart(width)) : 0;
        display.update(screen, size.cursorPos(typing ? height - bottom.size() + 1 : height - 1, column));
    }

    private List<AttributedString> header(int width) {
        List<AttributedString> lines = new ArrayList<>();
        String title = " Arachna Trace ", project = " " + work.project.getFileName() + " ";
        lines.add(new AttributedString("\u256d\u2500" + title + "\u2500".repeat(Math.max(1, width - title.length() - project.length() - 5))
                + project + "\u2500\u256e", FRAME));
        Application application = work.application();
        AttributedStringBuilder state = new AttributedStringBuilder();
        if (application == null) {
            state.styled(QUIET, "not running");
        } else if (application.isRunning()) {
            state.styled(GOOD, "running").append(" since " + time(application.startedAt()) + " \u00b7 " + work.codeDescription());
            if (filesChanged > 0) state.styled(WARNING, " \u00b7 " + filesChanged + (filesChanged == 1 ? " file" : " files") + " changed since, restart to use the new code");
        } else {
            state.styled(WARNING, "ended by itself, exit code " + application.exitCode()).append(". Press s to close it.");
        }
        lines.add(boxed("Application", state, width));
        AttributedStringBuilder logging = new AttributedStringBuilder();
        if (work.isLogging()) {
            int requests = work.liveRequests().size();
            logging.styled(LOGGING, "\u25cf ON").append("  " + (work.runName().isEmpty() ? "" : work.runName() + " \u00b7 ")
                    + requests + (requests == 1 ? " request" : " requests") + " \u00b7 " + work.liveCalls() + " calls");
        } else {
            logging.styled(QUIET, "off");
        }
        lines.add(boxed("Logging", logging, width));
        if (application != null) {
            List<String> output = application.lastOutput(30);
            // The agent's own messages matter only when something went wrong.
            if (application.isRunning()) output = output.stream().filter(text -> !text.startsWith("[ArachnaTrace]")).toList();
            output = output.subList(Math.max(0, output.size() - (application.isRunning() ? 1 : 6)), output.size());
            for (int i = 0; i < output.size(); i++) {
                lines.add(boxed(i == 0 ? "Output" : "", new AttributedStringBuilder().styled(QUIET, output.get(i).replaceAll("\\p{Cntrl}", " ")), width));
            }
        }
        lines.add(new AttributedString("\u2570" + "\u2500".repeat(width - 2) + "\u256f", FRAME));
        return lines;
    }

    private static AttributedString boxed(String label, AttributedStringBuilder text, int width) {
        AttributedString content = cut(text.toAttributedString(), width - 18);
        return new AttributedStringBuilder().styled(FRAME, "\u2502 ").styled(BOLD, String.format("%-13s", label)).append(content)
                .append(" ".repeat(Math.max(0, width - 17 - content.columnLength()))).styled(FRAME, " \u2502").toAttributedString();
    }

    private List<Line> lines() {
        List<Line> lines = new ArrayList<>();
        if (work.isLogging()) {
            lines.add(heading("Now"));
            List<LiveCalls.Request> requests = work.liveRequests();
            List<SavedRun.Request> shown = requests.stream()
                    .map(request -> new SavedRun.Request(request.startedAt(), request.sequence(), work.nameOf(request))).toList();
            addRequests(lines, shown, work.liveCheckpoints(), "", true, i -> new Item.Live(requests.get(i)));
            if (requests.isEmpty()) lines.add(new Line(new AttributedString("Nothing yet", QUIET), null));
            lines.add(new Line(AttributedString.EMPTY, null));
        }
        lines.add(heading("Runs"));
        if (runs.isEmpty()) lines.add(new Line(new AttributedString("None yet. Start the application with s, then log a part of its work with l.", QUIET), null));
        for (int i = 0; i < runs.size(); i++) {
            Stored stored = runs.get(i);
            SavedRun run = stored.run();
            int requests = run.requests().size();
            AttributedStringBuilder text = new AttributedStringBuilder();
            text.styled(stored.folder().equals(marked) ? LOGGING : PLAIN, stored.folder().equals(marked) ? "\u25cf" : " ");
            text.append(String.format("%3d  %s  ", i + 1, run.created()));
            if (!run.name().isEmpty()) text.styled(BOLD, run.name() + "  ");
            text.styled(QUIET, requests + (requests == 1 ? " request" : " requests") + " \u00b7 " + run.code().description());
            lines.add(new Line(text.toAttributedString(), new Item.Run(stored)));
            if (stored.folder().equals(unfolded)) addRequests(lines, run.requests(), run.checkpoints(), "      ", false, n -> new Item.Request(stored, n));
        }
        if (!reviews.isEmpty()) {
            lines.add(new Line(AttributedString.EMPTY, null));
            lines.add(heading("Comparisons"));
            reviews.forEach((review, title) -> lines.add(new Line(new AttributedString("     " + title), new Item.Review(review))));
        }
        return lines;
    }

    /**
     * @param brief only the newest request and the ones with a name. An application can get many
     *              requests while it is logged, and a list that keeps growing hides everything else.
     */
    private static void addRequests(List<Line> lines, List<SavedRun.Request> requests, List<SavedRun.Checkpoint> checkpoints,
                                    String indent, boolean brief, IntFunction<Item> item) {
        int next = 0;
        for (int i = 0; i <= requests.size(); i++) {
            long time = i < requests.size() ? requests.get(i).startedAt() : Long.MAX_VALUE;
            for (; next < checkpoints.size() && checkpoints.get(next).time() <= time; next++) {
                lines.add(new Line(new AttributedString(indent + "\u2500\u2500 " + checkpoints.get(next).name() + " \u2500\u2500", FRAME), null));
            }
            if (i == requests.size()) break;
            SavedRun.Request request = requests.get(i);
            if (brief && i < requests.size() - 1 && request.name().isEmpty()) continue;
            lines.add(new Line(new AttributedStringBuilder().append(String.format("%s%4d  %s  ", indent, i + 1, time(request.startedAt())))
                    .styled(BOLD, request.name()).toAttributedString(), item.apply(i)));
        }
    }

    private List<AttributedString> footer(int width) {
        List<AttributedString> lines = new ArrayList<>();
        lines.add(new AttributedString("\u2500".repeat(width), QUIET));
        if (question != null) {
            AttributedStringBuilder line = new AttributedStringBuilder().append(" ").styled(BOLD, question);
            if (whenAnswered != null) line.append(answer.substring(Math.min(answer.length(), answerStart(width))));
            lines.add(cut(line.toAttributedString(), width));
            lines.add(new AttributedString(whenAnswered != null ? " Enter  confirm    Esc  cancel" : " y  yes    any other key  no", QUIET));
            return lines;
        }
        for (String line : message.split("\n")) lines.addAll(new AttributedString(" " + line, messageStyle).columnSplitLength(width - 1));
        List<AttributedString> keys = new ArrayList<>();
        boolean started = work.application() != null, logging = work.isLogging();
        key(keys, "s", started ? "stop application" : "start application");
        if (started) key(keys, "l", logging ? "end logging" : "start logging");
        if (logging) key(keys, "c", "checkpoint");
        if (selected instanceof Item.Live || selected instanceof Item.Request) key(keys, "n", "name request");
        if (selected instanceof Item.Run run) {
            key(keys, "n", "name run");
            key(keys, "v", marked == null || marked.equals(run.stored().folder()) ? "compare" : "compare with this");
            key(keys, "Enter", "requests");
        }
        if (selected instanceof Item.Review) key(keys, "Enter", "open");
        if (selected instanceof Item.Run || selected instanceof Item.Review) key(keys, "d", "delete");
        key(keys, "\u2191\u2193", "select");
        key(keys, "q", "quit");
        AttributedStringBuilder line = new AttributedStringBuilder();
        for (AttributedString key : keys) {
            if (line.columnLength() + key.columnLength() + 3 > width) {
                lines.add(line.toAttributedString());
                line = new AttributedStringBuilder();
            }
            line.append(line.length() == 0 ? " " : "   ").append(key);
        }
        lines.add(line.toAttributedString());
        return lines;
    }

    private static void key(List<AttributedString> keys, String key, String meaning) {
        keys.add(new AttributedStringBuilder().styled(FRAME, key).append(" " + meaning).toAttributedString());
    }

    /** A long answer moves to the left, so that its end can be seen. */
    private int answerStart(int width) {
        return Math.max(0, answerCursor - Math.max(5, width - question.length() - 3));
    }

    private static Line heading(String text) {
        return new Line(new AttributedString(text, BOLD), null);
    }

    private static AttributedString cut(AttributedString text, int width) {
        return text.columnLength() <= width ? text
                : new AttributedStringBuilder().append(text.columnSubSequence(0, width - 1)).append("\u2026").toAttributedString();
    }

    private static String describe(SavedRun run) {
        return run.name().isEmpty() ? "of " + run.created() : "\"" + run.name() + "\"";
    }

    private static String time(long moment) {
        return TIME.format(Instant.ofEpochMilli(moment));
    }
}
