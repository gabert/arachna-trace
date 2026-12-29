# Spring Boot example

A small library application: controller, service, repository, and an H2 database
in memory. [How to run it](https://github.com/gabert/arachna-trace-docs/blob/main/example/README.md).

What it takes to record a Spring Boot application is in three places:

| File | Content |
|---|---|
| `pom.xml` | the two plugins as dependencies |
| `LibraryApplication.java` | the `SessionIdFilter` bean |
| `arachna-agent.cfg`, `arachna-agent-http.cfg` | settings for files and for a server |

`test-run.sh` starts the application, sends two requests and prints the
recording. The second request fails because of what the first one changed.

`RestockAppraiser` contains two versions of one calculation. The property
`library.restock.policy` selects `classic` or `refactored`. The refactored one
swallows an exception, rounds differently, and sorts its argument in place.
