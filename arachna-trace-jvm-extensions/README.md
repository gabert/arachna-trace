# Plugins for the Java agent

Each directory is a complete, separate plugin with one to three classes. Copy
one to write your own;
[Agents and plugins](https://github.com/gabert/arachna-trace-docs/blob/main/plugins/README.md)
explains the steps.

| Plugin | Setting | Purpose |
|---|---|---|
| `session-resolver-config` | `session_resolver=config` | a fixed session name |
| `session-resolver-spring` | `session_resolver=spring-session` | the HTTP session of a Jakarta Servlet application |
| `jpa-proxy-resolver-hibernate` | `jpa_proxy_resolver=hibernate` | the data of Hibernate objects |

The plugins depend only on the interfaces in `arachna-trace-shared/spi`, not on
the agent. That is why they are not in the agent's directory.

```bash
mvn -f arachna-trace-shared install
mvn -f arachna-trace-jvm-extensions install
```
