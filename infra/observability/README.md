# MedHub observability baseline

The API exposes Spring Boot Actuator health and Prometheus metrics on the dedicated
management listener (default TCP 9090). The public API listener remains on TCP 8080.
Production Compose exposes the management listener only to the private Compose network;
the Nginx ingress does not proxy /actuator paths.

## Metrics

- /actuator/prometheus: JVM, process, datasource pool and HTTP server metrics.
- http.server.requests: request count, status, method and latency histograms.
- Common tags: application and deployment environment.
- Do not add tenant IDs, patient IDs, user IDs, emails, tokens or other unbounded/sensitive
  values as metric labels.

Start the optional Prometheus scraper with:

```sh
docker compose -f compose.production.yml --profile observability up -d prometheus
```

Prometheus is bound to loopback on host port 9091 by default. Access it through a
trusted local tunnel or host session; do not publish it to the public internet.
The scraper reaches api:9090 over the private Compose network.

## Health

- /actuator/health/liveness: process liveness, intentionally independent of database health.
- /actuator/health/readiness: readiness including the database connection check.
- Health details are never exposed.

## Logging

Console logs use Spring Boot structured Logstash JSON. Configure the container runtime
or log collector to retain, rotate, restrict and forward logs. Never log access tokens,
invitation tokens, authorization headers, raw patient data or provider message bodies.

## Production requirements

Configure alert rules and an alert receiver for API availability, HTTP 5xx rate, latency,
database pool saturation, JVM pressure, worker heartbeat age, invitation queue age and
dead-letter count. The repository provides a scrape baseline, not an operated monitoring
service or an alerting/SLO program. Validate retention, backup, access control and incident
ownership before production.
