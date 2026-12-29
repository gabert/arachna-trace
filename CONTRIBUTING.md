# Contributing to Arachna Trace

## How to contribute

1. For a larger change, open an issue first, so that the scope is agreed.
2. Create a branch and make the change. Include tests where the module
   already has them.
3. Open a pull request against `main`. Describe why the change is
   needed; the diff shows what it does.

## An agent for another language

The [recording format](https://github.com/gabert/arachna-trace-docs/blob/main/spec/README.md) is the contract between
agents and everything that reads recordings. An agent that follows it works
with the existing server setup without changes there. Start with
[PORTING-GUIDE.md](https://github.com/gabert/arachna-trace-docs/blob/main/spec/PORTING-GUIDE.md); the JVM agent in
`arachna-trace-agents/jvm/` is the reference implementation.

## A resolver for another framework

Session and JPA proxy resolvers are small plugins for the JVM agent. See
[arachna-trace-jvm-extensions](arachna-trace-jvm-extensions/README.md).

## Not in scope

- **Performance and APM features**, such as latency profiling or flame graphs.
- **Lethal weapons systems.** Contributions for this domain are not
  accepted. Defensive non-lethal applications are acceptable.

## Conventions

- Java code targets JDK 17. New agents follow the conventions of their
  own language.
- Comments explain why, not what.
- Commit messages use the imperative mood.
- A change of the recording format or of an option also needs a change in
  [arachna-trace-docs](https://github.com/gabert/arachna-trace-docs).

## License

The project is licensed under the [Apache License 2.0](LICENSE). By
submitting a contribution, you agree that it is licensed under the same
terms.
