# Arachna Trace Review

Shows what a code change does when the program runs. The tool runs one scenario on the old and on the new code, records both with the Arachna Trace agent, and writes a page that compares them call by call. It is meant to be read next to the code diff before a change is approved.

Everything stays on your computer. It needs git, a JDK 17 or newer, and whatever your project needs to run. It does not need Kafka, ClickHouse or Docker.

## Use

Run it inside your project. Uncommitted changes are included.

With a test as the scenario, everything runs by itself:

```bash
java -jar arachna-review.jar --scenario "mvn test -Dtest=RenewalTest"
```

Clicking through the application yourself, once in the old and once in the new version:

```bash
java -jar arachna-review.jar --app "mvn spring-boot:run"
```

Wait until the application is ready, click through your case, and press Enter in the terminal. The tool stops the old version and starts the new one. Repeat the same steps there. Both versions should start with the same data; if they share a database, reset it in between.

The old code is taken from the point where your branch left the main branch, or from the last commit when you work on the main branch. `--base <commit>` selects another one. `--help` lists all options.

### Projects with several modules

Run the command in the top folder and let it build the needed modules, for Maven with `-am`:

```bash
java -jar arachna-review.jar --scenario "mvn test -pl policy-service -am -Dtest=RenewalTest -Dsurefire.failIfNoSpecifiedTests=false"
java -jar arachna-review.jar --app "mvn package -DskipTests -pl policy-app -am && java -jar policy-app/target/policy-app.jar"
```

Without `-am`, Maven takes the other modules from the local repository. Both runs would then use the same copy and a difference would be missed. The tool stops when a changed module was used without being built. It also refuses `mvn install`, because that would leave the old version in the local repository. A script that calls `mvn install` is not recognised.

## Where the evidence is kept

Each review has its own folder in `<home>/.arachna-trace/review/`, outside of your project and of git:

| File | Content |
|---|---|
| `review.html` | the comparison; one file that can be opened or sent on its own |
| `change.diff` | the code change, including uncommitted and new Java files |
| `recordings/` | the recorded calls of each run |
| `before.log`, `now.log` | output of the program |

`java -jar arachna-review.jar list` shows earlier reviews. Nothing is deleted automatically.

Recordings and pages contain the real argument values in plain text. Use test data only.

## Settings

Options can be kept in `arachna-review.properties` in the project. Lines that start with `agent.` are passed to the agent:

```properties
scenario=mvn test -Dtest=RenewalTest
packages=com.acme.renewal,com.acme.rating
copy=config/local.properties
agent.jpa_proxy_resolver=hibernate
```

`copy` names files the scenario needs but git does not have. Resolvers must be on the application's classpath; see [arachna-trace-jvm-extensions](../arachna-trace-jvm-extensions/README.md). All agent options are explained in [arachna-agent.cfg](../arachna-trace-agents/jvm/arachna-agent.cfg).

## Same input, same data

The table of requests shows the result of each request before and after the change side by side. A request is one entry into the program: a click in the application or a call from a test. Select a row to see its calls.

Results are compared only when both versions received the same input:

- **Orange**: same input, different result.
- **other input**: the values are shown, but not judged.

"Input" means the recorded parameters. The tool does not look into the database. Start both runs with the same data; the command can reset it:

```bash
java -jar arachna-review.jar --app "reset-test-data.cmd && mvn spring-boot:run"
```

## Values next to the code

Each line of code shows the calls made there with their recorded results, for example `isIsbn13: false`. "Did not run" is shown for methods of the same class, where the source leaves no doubt about which method is meant. A call to another class without a value either did not run or is not recorded, for example because it belongs to a library.

## How the page reaches its conclusions

Calls of both runs are paired by method and arguments. For each pair three facts are compared: did the code change, was the input the same, was the result the same. A result is the return value, an exception, or a change made to a parameter.

| Mark | Meaning |
|---|---|
| filled dot | The code changed, the input is the same and the result is different. The difference starts here. |
| hollow dot | The code changed, and the input or a called method differs too. Its own share is unknown. |
| hollow dot, "Cause not recorded" | Same code, same input, different result. |

Without `--once`, the old code runs twice. Values that differ between those two runs, such as timestamps, are left out and named at the bottom of the page. When you click by hand there is only one old run; then only times within the run and random UUIDs are left out.

### Renamed and moved methods

A method that is gone is compared with a new one when the name was kept or the parameter types and most of the code are the same. The page shows "was loyalty" or "was in RenewalService". It says "probably" when the code was changed as well. Methods without a counterpart are shown as new or removed. New names of parameters and of renamed or moved methods do not count as a code change.

If changed code calls another method whose result differs too, the caller gets a hollow dot: its own share is unknown.

### Modules

In a project with several modules, the top of the page says how many changes each module contains. The call tree names the module where a call enters another one. Each module has its own color as long as there are no more than 36; the colors stay the same between reviews until modules are added or removed.

## Limits

- The page describes this scenario only. A page without differences does not show that a change is safe.
- The database, static fields, constructors, getters, setters and changes a method makes to its own object are not recorded.
- Methods that changed but did not run are listed at the top of the page.
- The old code runs in a separate folder. A scenario that needs files outside of git must name them with `copy`.

## Structure

| Package | Role |
|---|---|
| `run` | exports the old version from git and runs the scenario with the agent |
| `recording` | reads the agent's `.dft` files into call trees |
| `source` | finds methods in both source versions with the JDK's parser |
| `compare` | pairs calls and derives the marks |
| `report` | writes the page and keeps the folders |

## Build

The agent is packed into the tool, so the shared and agent reactors come first:

```bash
cd arachna-trace-shared && mvn clean install
cd ../arachna-trace-agents/jvm && mvn clean install
cd ../../arachna-trace-review && mvn clean package
```

This produces `target/arachna-review.jar`.
