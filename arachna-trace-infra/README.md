# Server

Stores recordings in ClickHouse, gives them back for the comparison, and shows
the shared reviews.
[How it works](https://github.com/gabert/arachna-trace-docs/blob/main/server/README.md),
[how to run it](https://github.com/gabert/arachna-trace-docs/blob/main/deployment.md).

| Directory | Role |
|---|---|
| `record-collector-server` | receives batches over HTTP and passes them on |
| `record-processor-server` | decodes batches, pairs calls, stores them |
| `record-review-server` | gives stored calls to the review tool, stores and shows shared reviews |
| `record-standalone-server` | all three in one process, without Kafka |
| `clickhouse-init` | the tables |
| `docker-compose.yml` | Kafka and ClickHouse for development |
| `test-pipeline.sh` | runs the example application against collector, Kafka and processor |

```bash
mvn -f arachna-trace-shared install
mvn -f arachna-trace-infra install
```

The tests start Kafka and ClickHouse in Docker.
