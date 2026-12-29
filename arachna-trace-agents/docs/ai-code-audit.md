# Auditing AI-generated code with Arachna Trace

Two workflows for the reviewer of agent-written code. A diff and the
agent's own description of it both describe *intent*. A recording shows
*behavior*: what the code did, with real data and in what order.

Config keys referenced below are documented in the
[agent configuration reference](../jvm/docs/reference/agent-config.md).

---

## 1. Compare two versions — what did the change do?

**Question answered:** *"Did behavior change where the agent claimed —
and only there?"*

[arachna-trace-review](../../arachna-trace-review/README.md) runs one
scenario on the old and on the new code, records both, and writes a page
that shows the code change and the runtime change of each call next to
each other. It works from git on your own computer, without a server.

It covers only the scenario that ran. A page without differences does not
show that a change is safe.

## 2. Liveness sweep — does everything the AI kept actually run?

**Question answered:** *"Which code survived the change without ever
executing?"*

**Rationale.** Agentic refactors leave orphans — duplicated helpers,
branches nothing calls anymore. Static tools reason about reachability;
a recording states execution as fact. Structural mode
(`serialize_values=false`) is cheap enough (see the
[performance page](../jvm/docs/reference/performance.md)) to leave on
for a full regression suite or a day of staging traffic.

**Workflow:**

1. Attach the agent with `serialize_values=false` and
   `instrumentation_inventory=<path>` — the agent writes one line per
   method it instrumented, in the exact signature format traces carry.
2. Exercise the application: regression suite, staging traffic.
3. List what ran and compare the two lists (format parity is guaranteed by
   a test):

   ```bash
   sort instrumented-methods.txt > inventory.sorted
   grep -h '^MS;' SESSION-*/*.dft | cut -d';' -f2- | sort -u > observed.sorted
   comm -23 inventory.sorted observed.sorted   # instrumented, never called
   ```

The result is a list of methods that were woven but never executed
under everything that was thrown at the application — pruning
candidates, each with the evidence of the traffic that failed to reach
it. The inverse (`comm -13`) lists observed-but-not-inventoried
signatures, useful when comparing traffic across differently-scoped
runs.

**Scope note:** the inventory contains methods of classes the JVM
actually *loaded* (instrumentation happens at class load). A class the
exercised traffic never even loads produces no inventory lines — such
code is not missed by the sweep, it is one step deader: not only never
called but never linked. Class-level liveness for the never-loaded tail
comes from the classloader, not the tracer.

With the server setup, the same list is `SELECT DISTINCT signature FROM calls`
in ClickHouse, filtered by `session_id`.
