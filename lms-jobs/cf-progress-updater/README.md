# CF Progress Updater

CF Progress Updater is a Flink job that calculates Competency Framework (CF) and Competency Level (CL) progress for a learner when a course completes, and writes it to Cassandra.

## Getting Started

These instructions will get you a copy of the project up and running on your local machine for development and testing purposes. See deployment for notes on how to deploy the project on a yarn or kubernetes.

### Prerequisites

1. Download flink-1.13.6-scala_2.12 from [apache-flink-downloads](https://www.apache.org/dyn/closer.lua/flink/flink-1.13.6/flink-1.13.6-bin-scala_2.12.tgz).
2. Docker installed.
3. A running yarn cluster or a kubernetes cluster, with Redis, Cassandra and Kafka reachable from the cluster.

### Build

```
mvn clean install -pl lms-jobs/cf-progress-updater -am
```

## Deployment

### Yarn

```
./bin/flink run -m yarn-cluster -p 2 -yjm 1024m -ytm 1024m <lern-pipeline-jobs>/cf-progress-updater/target/cf-progress-updater-1.0.0.jar --config.file.path <path-to-config>
```

### Kubernetes

```
./bin/flink run -m localhost:8081 <lern-pipeline-jobs>/cf-progress-updater/target/cf-progress-updater-1.0.0.jar --config.file.path <path-to-config>
```

Helm values for this job are not part of this module.

## Processing

For each input event:

1. The event is accepted only if `eid` is `AUDIT`, `edata.type` is `enrol-complete`, and the user id (`actor.id`, falling back to `object.id`) is not blank. Other events are counted as skipped.
2. The course id comes from the `Course` entry in `context.cdata` (falling back to `object.rollup.l1`) and the batch id from the `CourseBatch` entry.
3. The user's completed batches are read from `sunbird_courses.user_enrolments` (rows with `status = 2`).
4. The ancestor batches of the completed batch are read from Redis (`<batchId>-ancestors`). For each ancestor, its activity is read from `sb_collection_tracking.batches_by_id`, its leaf nodes from Redis (`<ancestorBatchId>-leafnodes`), and the user's optional batches from `sb_collection_tracking.user_enrolments`.
5. Progress is `ceil(completed leaf nodes / total leaf nodes × 100)`, where completed includes optional batches. At 100% the row is marked `status = 2` with `completedon` set, otherwise `status = 1`.
6. The progress rows are updated in `sb_collection_tracking.user_enrolments` in batches of `threshold.batch.write.size`. When `enable.parent.progress.update` is `false` the statements are only logged.
7. When `activity.progress.audit.enabled` is `true`, an `activity-complete` audit event is written for each ancestor that reached 100%.

If the batch has no ancestors in Redis the event is counted as skipped.

## Event Structure

Input is the course completion audit event. Example:

```json
{
  "actor": {"id": "72f74abc-ff01-4b0b-9bb3-7c4f4cca8fba", "type": "User"},
  "eid": "AUDIT",
  "edata": {"props": ["status", "completedon"], "type": "enrol-complete"},
  "ver": "3.0",
  "ets": 1759986363140,
  "context": {
    "channel": "in.sunbird",
    "env": "Course",
    "sid": "8b7284f5-4007-4fc6-ad73-dd0f0432db04",
    "did": "c16f809b-4a63-4e98-a83d-76e536753ec9",
    "pdata": {"ver": "3.0", "id": "org.sunbird.learning.platform", "pid": "course-progress-updater"},
    "cdata": [
      {"type": "CourseBatch", "id": "0144172664199004160:do_21441672239907635218"},
      {"type": "Course", "id": "do_21441672239907635218"}
    ]
  },
  "mid": "LP.AUDIT.792ef87a-2e92-4275-a8f4-b5cab978fa5d",
  "object": {"id": "72f74abc-ff01-4b0b-9bb3-7c4f4cca8fba", "type": "User", "rollup": {"l1": "do_21441672239907635218"}},
  "tags": []
}
```

Only `enrol-complete` is processed. Other `edata.type` values are skipped.

## Output

| Config key | Default in shipped config | Event |
|---|---|---|
| `kafka.output.audit.topic` | `sunbirddev.cf.progress.audit` | `activity-complete` audit, only when `activity.progress.audit.enabled = true` |

Example audit event:

```json
{
  "actor": {"id": "72f74abc-ff01-4b0b-9bb3-7c4f4cca8fba", "type": "User"},
  "eid": "AUDIT",
  "edata": {"props": ["completedon"], "type": "activity-complete"},
  "context": {
    "channel": "in.sunbird",
    "env": "CF",
    "cdata": [
      {"type": "Activity", "id": "cf-1"},
      {"type": "ActivityType", "id": "CollectionFramework"},
      {"type": "Batch", "id": "0144172664199004160"}
    ]
  },
  "object": {"id": "72f74abc-ff01-4b0b-9bb3-7c4f4cca8fba", "type": "User", "rollup": {"l1": "cf-1"}}
}
```

## Redis

Read-only. The job reads these keys from the Redis database given by `redis.database.relationCache.id` (shipped config: `6`), on the host and port from `redis.host` and `redis.port`.

| Key | Type | Written by |
|---|---|---|
| `<batchId>-ancestors` | set of batch ids | cf-batch-manager (`CFBatchCacheUpdate`) |
| `<batchId>-leafnodes` | set of `<batchId>:<courseId>` | cf-batch-manager (`CFBatchCacheUpdate`) |

cf-batch-manager writes these keys to its Redis database (`redis.database.index`, shipped config `6`). `redis.database.relationCache.id` must point at the same database.

## Cassandra

| Keyspace.table | Config keys | Used for |
|---|---|---|
| `sunbird_courses.user_enrolments` | `course-cassandra.keyspace`, `course-cassandra.user-enrolments.table` | Reads the user's completed batches |
| `sb_collection_tracking.batches_by_id` | `collection-tracking-cassandra.keyspace`, `collection-tracking-cassandra.batches-by-id.table` | Reads the activity for each ancestor batch |
| `sb_collection_tracking.user_enrolments` | `collection-tracking-cassandra.keyspace`, `collection-tracking-cassandra.user-enrolments.table` | Reads optional batches and statuses, updates progress |

The CQL for these tables used by the tests is in `src/test/resources/test.cql`. The tables themselves are owned by the Sunbird platform.

## Configuration

| Key | Default | Description |
|---|---|---|
| `kafka.input.topic` | `sunbirddev.cf.progress.update.request` | Input events |
| `kafka.output.audit.topic` | `dev.cf.progress.audit` (code default; shipped config sets `sunbirddev.cf.progress.audit`) | Audit output |
| `kafka.groupId` | `sunbirddev-cf-progress-updater-group` | Consumer group |
| `task.consumer.parallelism` | `1` | Kafka source parallelism |
| `task.parallelism` | `2` | Processing parallelism |
| `lms-cassandra.host` / `.port` | `localhost` / `9042` (base config default) | Cassandra contact point |
| `course-cassandra.keyspace` | `sunbird_courses` | Course enrolment keyspace |
| `course-cassandra.user-enrolments.table` | `user_enrolments` | Course enrolment table |
| `collection-tracking-cassandra.keyspace` | `sb_collection_tracking` | Collection tracking keyspace |
| `collection-tracking-cassandra.user-enrolments.table` | `user_enrolments` | CF and CL enrolment table |
| `collection-tracking-cassandra.batches-by-id.table` | `batches_by_id` | Batch to activity lookup table |
| `redis.host` / `redis.port` | `localhost` / `6379` (base config default) | Redis host |
| `redis.database.relationCache.id` | none (shipped config: `6`) | Redis database holding the ancestor and leaf-node keys |
| `threshold.batch.write.size` | `10` | Number of update statements per Cassandra batch |
| `enable.parent.progress.update` | `false` | When `false`, progress updates are logged but not written |
| `activity.progress.audit.enabled` | `false` | When `true`, emits `activity-complete` audit events |

## Metrics

| Metric | Meaning |
|---|---|
| `total-events-count` | Events received |
| `success-events-count` | Events processed without error (includes events counted as skipped when no ancestors were found) |
| `failed-events-count` | Events that threw during processing |
| `skipped-event-count` | Events that are not `enrol-complete` audit events, or have no ancestors |
| `db-read-count` | Cassandra reads |
| `db-update-count` | Cassandra batch updates |
| `cache-hit-count` / `cache-miss-count` | Redis reads with and without results |

## Testing

```
mvn test -pl lms-jobs/cf-progress-updater -am
```

The Event, aggregate and config tests run without a cluster. `CFProgressAggregatesFunctionTestSpec` mocks Cassandra and Redis. `CFProgressUpdaterTaskTestSpec` starts an embedded Cassandra and a Flink mini cluster; it is not run as part of the default suite here.

## Contributing

1. Follow the existing code structure and patterns.
2. Add unit tests for new behaviour.
3. Update this README for any configuration or topic change.
4. Make sure all tests pass before submitting changes.
