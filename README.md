# Arachna Trace

Shows what a Java code change does when the program runs.

You see the code change in a pull request, but not its effect. Arachna Trace
runs the same scenario on the old and on the new code, records the method
calls with their real values, and writes a page that compares both runs:

- the result of each request before and after the change
- the call tree, with a mark where a difference starts
- the changed code with the recorded values next to it

It needs no change in your code. The page describes the scenario you ran. A
page without differences does not show that a change is safe.

## Compare two versions

Everything runs on your own computer. You need git, JDK 17 or newer and Maven.

Build it once:

```bash
cd arachna-trace-shared && mvn clean install
cd ../arachna-trace-agents/jvm && mvn clean install
cd ../../arachna-trace-review && mvn clean package
```

Then run it inside your own project, with a test:

```bash
java -jar path/to/arachna-review.jar --scenario "mvn test -Dtest=RenewalTest"
```

or by clicking through the application yourself:

```bash
java -jar path/to/arachna-review.jar --app "mvn spring-boot:run"
```

See [arachna-trace-review](arachna-trace-review/README.md) for projects with
several modules, settings and limits.

## Record a single run

The agent can also be used alone, for example to look for the place where a
value becomes wrong. It writes one text file per thread.

```bash
java -javaagent:path/to/arachna-trace-agent.jar="config=path/to/arachna-agent.cfg" \
     -jar your-app.jar
```

See the [JVM agent](arachna-trace-agents/jvm/README.md).

## Server setup

Recordings can also be sent to a server and stored in ClickHouse, where they
are read with SQL. The review tool does not need this and does not read from
it. See [arachna-trace-infra](arachna-trace-infra/README.md), or
[release](release/README.md) for a demo with Docker.

## Real values are recorded

Recordings contain arguments and return values in plain text, including
personal data and passwords if they pass through a recorded method. Use test
data, and limit the recorded packages.

## Project layout

| Directory | Content |
|---|---|
| [arachna-trace-review/](arachna-trace-review/README.md) | compares the old and the new version of a program |
| [arachna-trace-agents/](arachna-trace-agents/README.md) | the agents; today the JVM agent |
| [arachna-trace-jvm-extensions/](arachna-trace-jvm-extensions/README.md) | session and Hibernate resolvers, and how to write your own |
| [arachna-trace-infra/](arachna-trace-infra/README.md) | collector, Kafka, processor, ClickHouse |
| [arachna-trace-shared/](arachna-trace-shared/README.md) | code used by the agent, the server and the review tool |
| [arachna-trace-demos/](arachna-trace-demos/README.md) | sample applications with the agent attached |
| [spec/](spec/README.md) | the recording format, for writing an agent in another language |

The documentation was drafted with an AI assistant. If it does not match the
code, trust the code and open an issue.

## License

Apache License 2.0, see [LICENSE](LICENSE). To contribute, see
[CONTRIBUTING.md](CONTRIBUTING.md).
