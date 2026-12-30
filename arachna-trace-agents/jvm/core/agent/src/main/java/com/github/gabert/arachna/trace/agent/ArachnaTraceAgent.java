package com.github.gabert.arachna.trace.agent;

import com.github.gabert.arachna.trace.agent.advice.ArachnaTraceAdvice;
import com.github.gabert.arachna.trace.agent.advice.ArachnaTraceAdviceNoAx;
import com.github.gabert.arachna.trace.agent.advice.ArachnaTraceAdviceStructural;
import com.github.gabert.arachna.trace.agent.advice.ExecutorAdvice;
import com.github.gabert.arachna.trace.agent.advice.ForkJoinAdvice;
import com.github.gabert.arachna.trace.agent.recording.RecordingSwitch;
import com.github.gabert.arachna.trace.agent.recording.RequestRecorder;
import net.bytebuddy.agent.builder.AgentBuilder;
import net.bytebuddy.asm.Advice;
import net.bytebuddy.description.type.TypeDescription;
import net.bytebuddy.dynamic.DynamicType;
import net.bytebuddy.matcher.ElementMatcher;
import net.bytebuddy.matcher.ElementMatchers;
import net.bytebuddy.utility.JavaModule;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import java.util.Set;
import java.util.Map;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;

public class ArachnaTraceAgent {
    private static final String AGENT_PACKAGE = "com.github.gabert.arachna.trace.agent";
    private static final String AGENT_RECORDER_EXCLUDE_PACKAGE = "com.github.gabert.arachna.trace.recorder";
    private static final String AGENT_CODEC_EXCLUDE_PACKAGE = "com.github.gabert.arachna.trace.codec";
    private static final String AGENT_SHADED_EXCLUDE_PACKAGE = "com.github.gabert.arachna.trace.shaded";
    // SPI APIs + resolver impls run inside the recording path (session lookup,
    // proxy unwrap during serialization) — instrumenting them would recurse.
    private static final String AGENT_SPI_EXCLUDE_PACKAGE = "com.github.gabert.arachna.trace.spi";

    public static void premain(String agentArgs,
                               Instrumentation instrumentation) {

        AgentConfig agentConfig;

        try {
            agentConfig = AgentConfig.from(agentArgs);
        } catch (Exception e) {
            System.err.println("[ArachnaTrace] Failed to load agent config. Agent disabled.");
            e.printStackTrace();
            return;
        }

        // Inject bootstrap classes BEFORE ArachnaTraceAdvice or any executor advice
        // classes are used, so that RequestContext is loaded from bootstrap (not
        // system CL) when first referenced.
        if (agentConfig.isPropagateRequestId()) {
            injectBootstrapClasses(instrumentation);
        }

        System.out.println("[ArachnaTrace] Agent attached — destination=" + agentConfig.getDestination()
                + ", matchers=" + agentConfig.getMatchersInclude().size() + " include / "
                + agentConfig.getMatchersExclude().size() + " exclude");

        RecorderManager manager = RecorderManager.create(agentConfig);
        if (manager != null) {
            RequestRecorder recorder = new RequestRecorder(manager.getBuffer(), agentConfig);
            if (agentConfig.getRecordWhileFileExists() != null) {
                RecordingSwitch.follow(new File(agentConfig.getRecordWhileFileExists()), recorder);
            }
            ArachnaTraceAdvice.setup(recorder);
        }

        Advice advice = selectAdvice(agentConfig);

        ElementMatcher.Junction<TypeDescription> matcherInclude = ElementMatchers.none();
        for (String regex : agentConfig.getMatchersInclude()) {
            matcherInclude = matcherInclude.or(ElementMatchers.nameMatches(regex));
        }

        ElementMatcher.Junction<TypeDescription> typeMatcher = matcherInclude;
        if (!agentConfig.getMatchersExclude().isEmpty()) {
            ElementMatcher.Junction<TypeDescription> matcherExclude = ElementMatchers.none();
            for (String regex : agentConfig.getMatchersExclude()) {
                matcherExclude = matcherExclude.or(ElementMatchers.nameMatches(regex));
            }
            typeMatcher = typeMatcher.and(ElementMatchers.not(matcherExclude));
        }

        ElementMatcher.Junction<TypeDescription> matcherAgentPackage =
                ElementMatchers.nameStartsWith(AGENT_PACKAGE)
                        .or(ElementMatchers.nameStartsWith(AGENT_RECORDER_EXCLUDE_PACKAGE))
                        .or(ElementMatchers.nameStartsWith(AGENT_CODEC_EXCLUDE_PACKAGE))
                        .or(ElementMatchers.nameStartsWith(AGENT_SHADED_EXCLUDE_PACKAGE))
                        .or(ElementMatchers.nameStartsWith(AGENT_SPI_EXCLUDE_PACKAGE))
                        .or(ElementMatchers.nameContains("$$"));

        // One definition of "which methods get advice" — shared by the
        // transformer and the instrumentation inventory so the inventory
        // is exactly the set of methods that can appear in traces.
        ElementMatcher.Junction<net.bytebuddy.description.method.MethodDescription> methodMatcher =
                ElementMatchers.<net.bytebuddy.description.method.MethodDescription>isMethod()
                        // Bridge/synthetic methods delegate to the real
                        // implementation — tracing them records every
                        // generic-override call twice.
                        .and(ElementMatchers.not(ElementMatchers.isBridge()))
                        .and(ElementMatchers.not(ElementMatchers.isSynthetic()))
                        .and(ElementMatchers.not(ElementMatchers.isGetter()))
                        .and(ElementMatchers.not(RecordAccessors.isRecordAccessor()))
                        .and(ElementMatchers.not(ElementMatchers.isSetter()))
                        .and(ElementMatchers.not(ElementMatchers.named("toString")))
                        .and(ElementMatchers.not(ElementMatchers.named("equals")))
                        .and(ElementMatchers.not(ElementMatchers.named("hashCode")));

        AgentBuilder agentBuilder = new AgentBuilder.Default()
                .type(typeMatcher)
                .transform((DynamicType.Builder<?> builder,
                            TypeDescription type,
                            ClassLoader loader,
                            JavaModule module,
                            ProtectionDomain pd) -> builder.visit(advice.on(methodMatcher)))
                .disableClassFormatChanges() // Prevent class format changes for frameworks
                .ignore(matcherAgentPackage);

        if (agentConfig.getInstrumentationInventory() != null) {
            InstrumentationInventory inventory = InstrumentationInventory.create(
                    agentConfig.getInstrumentationInventory(), methodMatcher);
            if (inventory != null) {
                agentBuilder = agentBuilder.with(inventory);
                System.out.println("[ArachnaTrace] Instrumentation inventory: "
                        + agentConfig.getInstrumentationInventory());
            }
        }

        agentBuilder.installOn(instrumentation);

        if (agentConfig.isPropagateRequestId()) {
            installExecutorInstrumentation(instrumentation);
        }
    }

    /**
     * Picks the advice variant matching the configuration so the inlined
     * bytecode never boxes values the recorder would discard: structural
     * mode binds no values at all; the AX-off variant (default tag set)
     * skips the exit-side argument array.
     */
    private static Advice selectAdvice(AgentConfig config) {
        if (!config.isSerializeValues()) {
            return Advice.to(ArachnaTraceAdviceStructural.class);
        }
        boolean captureExitArgs = config.shouldEmit("AX") && config.shouldEmit("AR");
        return captureExitArgs
                ? Advice.to(ArachnaTraceAdvice.class)
                : Advice.to(ArachnaTraceAdviceNoAx.class);
    }

    private static void injectBootstrapClasses(Instrumentation instrumentation) {
        // Build a small temp JAR with just the classes needed by executor advice
        // when inlined into JDK classes (ThreadPoolExecutor, ForkJoinPool).
        // We read class bytes as resources to avoid triggering class loading —
        // if the system CL loaded them first, we'd get two copies and the
        // ThreadLocals would be different.
        String[] classResources = {
                "com/github/gabert/arachna/trace/agent/bootstrap/RequestContext.class",
                // Nested classes are separate class files — every one used by
                // RequestContext must ship in the bootstrap jar or its static
                // initializer throws NoClassDefFoundError at premain.
                "com/github/gabert/arachna/trace/agent/bootstrap/RequestContext$State.class",
                "com/github/gabert/arachna/trace/agent/bootstrap/PropagatingRunnable.class",
                "com/github/gabert/arachna/trace/agent/bootstrap/PropagatingCallable.class"
        };

        try {
            File tempJar = File.createTempFile("arachna-trace-bootstrap", ".jar");
            tempJar.deleteOnExit();

            try (JarOutputStream jos = new JarOutputStream(new FileOutputStream(tempJar))) {
                ClassLoader cl = ArachnaTraceAgent.class.getClassLoader();
                for (String resource : classResources) {
                    try (InputStream is = cl.getResourceAsStream(resource)) {
                        if (is == null) {
                            throw new RuntimeException("Cannot find resource: " + resource);
                        }
                        jos.putNextEntry(new JarEntry(resource));
                        is.transferTo(jos);
                        jos.closeEntry();
                    }
                }
            }

            instrumentation.appendToBootstrapClassLoaderSearch(new JarFile(tempJar));

            // After injection, add a module reads edge so java.base can access
            // our bootstrap-injected classes (which land in the unnamed module).
            Class<?> injectedClass = Class.forName(
                    "com.github.gabert.arachna.trace.agent.bootstrap.RequestContext", true, null);
            Module javaBase = Object.class.getModule();
            Module unnamedBootstrap = injectedClass.getModule();
            instrumentation.redefineModule(
                    javaBase,
                    Set.of(unnamedBootstrap),
                    Map.of(),
                    Map.of(),
                    Set.of(),
                    Map.of());
        } catch (Exception e) {
            System.err.println("[ArachnaTrace] Warning: failed to inject bootstrap classes. "
                    + "Cross-thread request ID propagation may not work.");
            e.printStackTrace();
        }
    }

    private static void installExecutorInstrumentation(Instrumentation instrumentation) {
        // We need to retransform JDK classes (ThreadPoolExecutor, ForkJoinPool),
        // which AgentBuilder.Default ignores by default — hence the empty ignore matcher.

        // ThreadPoolExecutor.execute(Runnable) — covers @Async, ExecutorService.submit(),
        // and ScheduledThreadPoolExecutor (which extends ThreadPoolExecutor).
        retransformJdkType(instrumentation, ThreadPoolExecutor.class,
                (builder, type, loader, module, pd) -> builder.visit(
                        Advice.to(ExecutorAdvice.class)
                                .on(ElementMatchers.named("execute")
                                        .and(ElementMatchers.takesArgument(0, Runnable.class)))));

        // ForkJoinPool.execute(Runnable) and submit(Callable) — covers
        // CompletableFuture chains and ForkJoinPool.commonPool() use.
        retransformJdkType(instrumentation, ForkJoinPool.class,
                (builder, type, loader, module, pd) -> builder
                        .visit(Advice.to(ForkJoinAdvice.ExecuteRunnable.class)
                                .on(ElementMatchers.named("execute")
                                        .and(ElementMatchers.takesArgument(0, Runnable.class))))
                        .visit(Advice.to(ForkJoinAdvice.SubmitCallable.class)
                                .on(ElementMatchers.named("submit")
                                        .and(ElementMatchers.takesArgument(0, java.util.concurrent.Callable.class)))));

        System.out.println("[ArachnaTrace] Executor instrumentation installed (request ID propagation)");
    }

    private static void retransformJdkType(Instrumentation instrumentation,
                                           Class<?> targetType,
                                           AgentBuilder.Transformer transformer) {
        new AgentBuilder.Default()
                .disableClassFormatChanges()
                .with(AgentBuilder.RedefinitionStrategy.RETRANSFORMATION)
                .ignore(ElementMatchers.none())
                .type(ElementMatchers.is(targetType))
                .transform(transformer)
                .installOn(instrumentation);
    }
}
