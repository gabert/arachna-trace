# Arachna Trace

Shows what a Java code change does when the program runs. It runs the same
scenario on the old and on the new code, records the method calls with their
real values, and writes a page that compares both runs.

```bash
mvn install -DskipTests
java -jar arachna-trace-review/target/arachna-review.jar --help
```

You need git, JDK 17 or newer and Maven. The
**[quick start](https://github.com/gabert/arachna-trace-docs/blob/main/quick-start.md)**
leads through a first comparison. All documentation is in
[arachna-trace-docs](https://github.com/gabert/arachna-trace-docs).

Recordings contain real values in plain text, including personal data and
passwords if they pass through a recorded method. Use test data.

## Source code

| Part | Directory | Content |
|---|---|---|
| Review tool | [arachna-trace-review](arachna-trace-review/README.md) | runs a scenario on the old and the new code and compares both |
| Agents and plugins | [arachna-trace-agents](arachna-trace-agents/README.md) | records a running program; today for Java |
| | [arachna-trace-jvm-extensions](arachna-trace-jvm-extensions/README.md) | plugins for sessions and Hibernate, and examples for your own |
| Server | [arachna-trace-infra](arachna-trace-infra/README.md) | stores recordings in ClickHouse and shows the shared reviews |
| | `deploy/company`, `deploy/cloud` | files to run the server |
| | `release` | container images |
| Example application | [arachna-trace-demos](arachna-trace-demos/README.md) | sample programs with the agent attached |
| Used by all | [arachna-trace-shared](arachna-trace-shared/README.md) | the recording format in Java, and the plugin interfaces |
| Tests | `arachna-trace-integration-tests` | the agent in running programs |

Agents, server and example do not use each other's code. They meet only in
`arachna-trace-shared`.

Licensed under the [Apache License 2.0](LICENSE). To contribute, see
[CONTRIBUTING.md](CONTRIBUTING.md).
