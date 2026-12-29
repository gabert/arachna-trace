# Java agent

Records method calls with arguments, results and exceptions, without a change
in the recorded program.
[How to use it](https://github.com/gabert/arachna-trace-docs/blob/main/record.md).

| Directory | Content |
|---|---|
| `arachna-agent.cfg` | all options, explained |
| `core/agent` | instruments the classes and records the calls |
| `core/serializer` | buffer, and writing to files or to a server |
| `benchmarks` | measures the cost for the recorded program |

```bash
mvn -f arachna-trace-shared install
mvn -f arachna-trace-agents/jvm install
```

The result is `core/agent/target/arachna-trace-agent.jar`, with all libraries
packed inside. Plugins are not packed inside, because they need classes of the
recorded application.
