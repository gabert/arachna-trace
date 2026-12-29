# Arachna Trace release / quickstart

Runs the server setup (collector, Kafka, processor, ClickHouse) with a demo
application. Only Docker is required — Java is **not** needed for the demo (the demo Spring Boot app already runs in a container with
the agent baked in).

## Try it

```bash
mkdir arachna-trace && cd arachna-trace
curl -O https://raw.githubusercontent.com/gabert/arachna-trace/main/release/compose.yml
docker-compose up
```

The demo container fires a small traffic burst on boot. Its recorded calls
are in ClickHouse and can be read with SQL:

```bash
docker-compose exec clickhouse clickhouse-client \
    --user arachna_trace --password arachna_trace -d arachna_trace \
    --query "SELECT signature, return_type, duration_ms FROM calls ORDER BY ts_in LIMIT 20 FORMAT PrettyCompact"
```

The setup has no screen. To compare a code change on your own computer, with
a page to read, use [arachna-trace-review](../arachna-trace-review/README.md); it does
not need this setup.

To shut everything down and reclaim the disk:

```bash
docker-compose down -v
```

## What's running

| Service | Role |
|---|---|
| `kafka` | Single-node KRaft broker, buffers binary records |
| `clickhouse` | Stores parsed calls + payloads |
| `collector` | Receives binary records from agents over HTTP, publishes to Kafka |
| `processor` | Consumes Kafka, renders + hashes, writes to ClickHouse |
| `demo-spring-boot` | Library demo app with the Arachna Trace agent attached |
| `demo-traffic` | One-shot container that hits the demo a few times so the store is non-empty |

No service exposes a host port; they talk over the internal Docker network.

## Upgrading

To pull a newer release into the same `arachna-trace/` directory:

```bash
docker-compose down -v           # stop + wipe ClickHouse volume (clean slate)
curl -fsSLO https://raw.githubusercontent.com/gabert/arachna-trace/main/release/compose.yml
docker-compose pull              # pull new images from GHCR
docker-compose up                # demo-traffic auto-fires
```

`-v` is the simple path. ClickHouse runs schema-init only on a fresh
data directory, so when a release adds columns or indexes the cleanest
upgrade is to wipe and re-initialise. For a demo deployment this is
fine — the demo container regenerates traffic on boot.

To keep existing session data across an upgrade, apply the release's
schema delta against the existing volume instead of wiping. For
**v0.0.1 → v0.0.2** (adds the `payload_tokens` bloom-filter index for
value-search):

```bash
docker-compose down              # keep the volume
curl -fsSLO https://raw.githubusercontent.com/gabert/arachna-trace/main/release/compose.yml
docker-compose pull
docker-compose run --rm -T clickhouse \
    clickhouse-client --user arachna_trace --password arachna_trace -d arachna_trace \
    --query "ALTER TABLE payloads ADD COLUMN IF NOT EXISTS payload_tokens Array(String), ADD INDEX IF NOT EXISTS idx_payload_tokens payload_tokens TYPE bloom_filter(0.01) GRANULARITY 4"
docker-compose up
```

Future releases will list any required schema deltas in their notes.

---

## Releasing (maintainer)

The compose pulls images from `ghcr.io/gabert/arachna-trace-*`. Cutting a new
release is a single command:

```bash
./release/release.sh v0.1.0
```

The script verifies the local environment (Docker, multi-arch buildx
builder, GHCR auth, repo layout), then builds all four images for
`linux/amd64` + `linux/arm64` and pushes them with both `:v0.1.0` and
`:latest` tags.

### One-time prerequisites

1. **Docker Desktop** (or any Docker daemon with `buildx`).
2. **GHCR auth.** Create a Personal Access Token (classic) with the
   `write:packages` scope at <https://github.com/settings/tokens>, then:

   ```bash
   echo $GHCR_TOKEN | docker login ghcr.io -u gabert --password-stdin
   ```

3. **First push of a new image name → flip the package to public.** GHCR
   creates new packages as private. Until they're public, anonymous
   `docker pull` (i.e. `docker-compose up` for any user without
   credentials) fails. Either:

   - Web UI: GitHub → your profile → Packages → click the package →
     Package settings → Change visibility → Public.
   - Or `gh` CLI:

     ```bash
     for n in arachna-trace-collector arachna-trace-processor \
              arachna-trace-demo-spring-boot arachna-trace-clickhouse; do
       gh api -X PATCH /user/packages/container/$n -f visibility=public
     done
     ```

### After the release

Update the version pinned in `release/compose.yml` (the `:vX.Y.Z`
tags) and commit. That's the version users will pull on their next
`docker-compose pull && docker-compose up`.
