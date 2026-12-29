# Review tool

Runs one scenario on the old and on the new code, records both with the agent,
and writes a page that compares them.
[How to use it](https://github.com/gabert/arachna-trace-docs/blob/main/review.md).

| Package | Role |
|---|---|
| `run` | exports the old version from git and runs the scenario with the agent |
| `recording` | receives the agent's records, stores the calls as text, reads them into call trees; the values stay on the disk |
| `source` | finds methods in both source versions with the JDK's parser |
| `compare` | pairs calls and derives the marks |
| `report` | writes the page, and collects what is kept of a review |
| `server` | stores recordings on the company's server instead, loads them from there, and shares reviews |

`mvn install -DskipTests` in the top folder builds `target/arachna-review.jar`.
The agent is packed into it, so after a change in the agent or in
`arachna-trace-shared` build all of them again.
