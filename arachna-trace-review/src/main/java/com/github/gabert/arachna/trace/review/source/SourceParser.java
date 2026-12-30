package com.github.gabert.arachna.trace.review.source;

import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.LineMap;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.TreeScanner;
import com.sun.source.util.Trees;

import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.StandardLocation;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/** Finds the methods of a Java file with the JDK's own parser. Nothing is compiled. */
final class SourceParser {

    /** Pseudo method that stands for fields and initialisers of a class. */
    static final String FIELDS = "<fields>";
    static final String CONSTRUCTOR = "<init>";

    /** Kept from file to file. Without it the parser searches the whole class path again for each one. */
    private static StandardJavaFileManager noClassPath;

    private SourceParser() {}

    /** One file at a time: a file manager cannot be shared by threads. */
    static synchronized Map<String, MethodSource> parse(Path file) throws IOException {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) throw new IOException("A JDK is needed to read source code, but this is only a JRE.");
        if (noClassPath == null) {
            StandardJavaFileManager files = compiler.getStandardFileManager(null, null, StandardCharsets.UTF_8);
            files.setLocation(StandardLocation.CLASS_PATH, List.of());
            noClassPath = files;
        }
        String text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8).replace("\r\n", "\n");
        JavaFileObject source = new SimpleJavaFileObject(URI.create("string:///Source.java"), JavaFileObject.Kind.SOURCE) {
            @Override
            public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                return text;
            }
        };
        // Syntax errors go to the listener: a broken file yields what could be read.
        JavacTask task = (JavacTask) compiler.getTask(null, noClassPath, problem -> { }, List.of("-proc:none"), null, List.of(source));
        Map<String, MethodSource> methods = new LinkedHashMap<>();
        for (CompilationUnitTree unit : task.parse()) {
            String prefix = unit.getPackageName() == null ? "" : unit.getPackageName() + ".";
            FileContext context = new FileContext(unit, Trees.instance(task).getSourcePositions(),
                    file.getFileName().toString(), text.split("\n", -1));
            for (Tree type : unit.getTypeDecls()) {
                if (type instanceof ClassTree tree) addClass(tree, prefix + tree.getSimpleName(), context, methods);
            }
        }
        return methods;
    }

    private static void addClass(ClassTree type, String className, FileContext context, Map<String, MethodSource> methods) {
        StringBuilder fields = new StringBuilder();
        List<String> fieldLines = new ArrayList<>();
        List<Integer> fieldNumbers = new ArrayList<>();
        int lastLine = 0;
        Set<String> recordable = type.getMembers().stream()
                .filter(member -> member instanceof MethodTree method && isRecordable(method))
                .map(member -> shape(((MethodTree) member).getName(), ((MethodTree) member).getParameters().size()))
                .collect(Collectors.toSet());
        for (Tree member : type.getMembers()) {
            if (member instanceof MethodTree method) {
                MethodSource source = context.source(method, className + "." + method.getName() + parameters(method), recordable);
                if (source != null) methods.putIfAbsent(source.key(), source);
            } else if (member instanceof ClassTree nested) {
                addClass(nested, className + "$" + nested.getSimpleName(), context, methods);
            } else {
                MethodSource source = context.source(member, "", Set.of());
                if (source == null) continue;
                fields.append(source.canonical()).append('\n');
                // Several fields can share a line, above all those of a record.
                int known = Math.min(Math.max(0, lastLine - source.firstLine() + 1), source.lines().size());
                fieldLines.addAll(source.lines().subList(known, source.lines().size()));
                fieldNumbers.addAll(source.numbers().subList(known, source.lines().size()));
                lastLine = Math.max(lastLine, source.firstLine() + source.lines().size() - 1);
            }
        }
        if (!fieldNumbers.isEmpty()) {
            String key = className + "." + FIELDS;
            methods.put(key, new MethodSource(key, context.fileName, fieldNumbers, fieldLines, fields.toString(),
                    List.of(), List.of()));
        }
    }

    /** Mirrors the agent's rules; when in doubt the answer is no. */
    private static boolean isRecordable(MethodTree method) {
        String name = method.getName().toString();
        int parameters = method.getParameters().size();
        boolean variable = parameters > 0 && method.getParameters().get(parameters - 1).toString().contains("...");
        return method.getBody() != null && !variable && !isNeverRecorded(name, parameters);
    }

    /** The agent leaves out constructors, getters, setters and the methods every object has. */
    static boolean isNeverRecorded(String name, int parameters) {
        return parameters == 0 && (startsWithWord(name, "get") || startsWithWord(name, "is"))
                || parameters == 1 && startsWithWord(name, "set")
                || Set.of(FIELDS, CONSTRUCTOR, "toString", "equals", "hashCode").contains(name);
    }

    /** {@code setName} starts with the word "set", {@code settle} does not. */
    private static boolean startsWithWord(String name, String word) {
        return name.startsWith(word) && (name.length() == word.length() || !Character.isLowerCase(name.charAt(word.length())));
    }

    private static String shape(CharSequence name, int parameters) {
        return name + "/" + parameters;
    }

    private static String parameters(MethodTree method) {
        return "(" + String.join(",", method.getParameters().stream().map(SourceParser::simpleType).toList()) + ")";
    }

    private static String simpleType(VariableTree parameter) {
        String type = parameter.getType().toString().replaceAll("@\\w+(\\([^)]*\\))?\\s*", "");
        String array = "[]".repeat((type.length() - type.replace("[]", "").length()) / 2) + (type.endsWith("...") ? "[]" : "");
        String raw = type.replace("...", "").replace("[]", "").replaceAll("<.*>", "").trim();
        return raw.substring(raw.lastIndexOf('.') + 1) + array;
    }

    private record FileContext(CompilationUnitTree unit, SourcePositions positions, String fileName, String[] lines) {

        MethodSource source(Tree tree, String key, Set<String> recordable) {
            long start = positions.getStartPosition(unit, tree);
            long end = positions.getEndPosition(unit, tree);
            if (start < 0 || end < 0) return null; // written by the compiler, e.g. a default constructor
            LineMap map = unit.getLineMap();
            int first = (int) map.getLineNumber(start);
            int last = (int) map.getLineNumber(end);
            CallFinder calls = new CallFinder(this, recordable);
            tree.accept(calls, null);
            last = Math.min(last, lines.length);
            return new MethodSource(key, fileName, IntStream.rangeClosed(first, last).boxed().toList(),
                    Arrays.asList(lines).subList(first - 1, last), tree.toString(),
                    tree instanceof MethodTree method
                            ? method.getParameters().stream().map(parameter -> parameter.getName().toString()).toList() : List.of(),
                    calls.ownCalls);
        }

        int endLine(Tree tree) {
            return (int) unit.getLineMap().getLineNumber(positions.getEndPosition(unit, tree));
        }
    }

    /** Lambdas and inner classes are skipped for own calls: their code may run later or elsewhere. */
    private static final class CallFinder extends TreeScanner<Void, Void> {

        final List<MethodSource.OwnCall> ownCalls = new ArrayList<>();
        private final FileContext context;
        private final Set<String> recordable;
        private int deferred;

        CallFinder(FileContext context, Set<String> recordable) {
            this.context = context;
            this.recordable = recordable;
        }

        @Override
        public Void visitMethodInvocation(MethodInvocationTree call, Void unused) {
            ExpressionTree target = call.getMethodSelect();
            int arguments = call.getArguments().size();
            boolean own = target instanceof IdentifierTree
                    || target instanceof MemberSelectTree select && select.getExpression().toString().equals("this");
            String name = target instanceof MemberSelectTree select
                    ? select.getIdentifier().toString() : target.toString();
            if (own && deferred == 0 && recordable.contains(shape(name, arguments))) {
                ownCalls.add(new MethodSource.OwnCall(context.endLine(target), name));
            }
            return super.visitMethodInvocation(call, unused);
        }

        @Override
        public Void visitLambdaExpression(LambdaExpressionTree lambda, Void unused) {
            deferred++;
            super.visitLambdaExpression(lambda, unused);
            deferred--;
            return null;
        }

        @Override
        public Void visitClass(ClassTree type, Void unused) {
            deferred++;
            super.visitClass(type, unused);
            deferred--;
            return null;
        }
    }
}
