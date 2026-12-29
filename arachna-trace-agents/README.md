# Arachna Trace Agents

Parent directory for **language-specific agent implementations**.

An agent hooks into a running program and emits trace records in the
[language-neutral wire format](../spec/SPEC.md). Each runtime needs
its own implementation (bytecode for the JVM, CLR profiler API for
.NET, `sys.monitoring` for Python, eBPF uprobes for native, …) — but
they all speak the same wire format on the way out, so any conformant
agent plugs into the shared [infra](../arachna-trace-infra/) pipeline
without infrastructure changes.

## Implementations

| Language | Directory | Status |
|---|---|---|
| JVM (Java, Kotlin, Scala, Groovy) | [`jvm/`](jvm/) | reference implementation |
| .NET, Python, Node, Go, Ruby, native | — | open contribution surface; start with the [porting guide](../spec/PORTING-GUIDE.md) |

## Contract

The full normative contract any conformant agent must satisfy lives
in [`../spec/`](../spec/), starting with [`SPEC.md`](../spec/SPEC.md).
[`PORTING-GUIDE.md`](../spec/PORTING-GUIDE.md) is the practical
checklist for writing an agent in a new language.
