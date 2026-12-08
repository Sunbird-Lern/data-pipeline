# CF Batch Manager

CF Batch Manager is a Flink job that prepares Competency Framework (CF) batches and enrols users into them. It creates the batches for each Competency Level (CL) and course in a framework, keeps the batch-to-activity mapping and the framework structure in Redis, and enrols users into the first CL and course according to the framework's enrolment type.

## Getting Started

These instructions will get you a copy of the project up and running on your local machine for development and testing purposes. See deployment for notes on how to deploy the project on a yarn or kubernetes.

### Prerequisites

1. Download flink-1.13.6-scala_2.12 from [apache-flink-downloads](https://www.apache.org/dyn/closer.lua/flink/flink-1.13.6/flink-1.13.6-bin-scala_2.12.tgz).
2. Docker installed.
3. A running yarn cluster or a kubernetes cluster, with Redis, Cassandra, Kafka and the LMS service reachable from the cluster.

### Build

```
mvn clean install -pl lms-jobs/cf-batch-manager -am
```

## Deployment

### Yarn

```
./bin/flink run -m yarn-cluster -p 2 -yjm 1024m -ytm 1024m <lern-pipeline-jobs>/cf-batch-manager/target/cf-batch-manager-1.0.0.jar --config.file.path <path-to-config>
```

### Kubernetes

```
./bin/flink run -m localhost:8081 <lern-pipeline-jobs>/cf-batch-manager/target/cf-batch-manager-1.0.0.jar --config.file.path <path-to-config>
```

Helm values for this job are not part of this module.

## Inputs

All inputs are read from Kafka.

| Config key | Default in shipped config | Events consumed |
|---|---|---|
| `kafka.input.topic` | `dev.cf.batch.request` | `batch-create`, `activity-enroll` |
| `kafka.audit.progression.topic` | `dev.user.enrollment.audit` | `AUDIT` events with `edata.type = enrol-complete` |

### Example: batch-create

Creates the CL and course batches for a CF and writes the batch mappings. Handled by `BatchUpdaterFunction`.

```json
{
  "eid": "BE_JOB_REQUEST",
  "ets": 1762900000000,
  "mid": "LP.1762900000000.8c1f2a4e",
  "actor": {"id": "cf-batch-manager", "type": "System"},
  "context": {"channel": "in.sunbird", "pdata": {"id": "org.sunbird.platform", "ver": "1.0"}},
  "object": {"id": "do_cf_1", "type": "CompetencyFramework"},
  "edata": {
    "action": "batch-create",
    "activityId": "do_cf_1",
    "activityType": "Competency Framework",
    "batchId": "0130001234567890",
    "name": "Teacher CF batch",
    "description": "CF batch for the 2026 cohort",
    "startDate": "2026-01-01",
    "endDate": "2026-12-31",
    "enrollmentType": "Progress Based",
    "enrollmentEndDate": "2026-12-01",
    "createdBy": "user-admin-1",
    "createdFor": ["org-1"]
  }
}
```

`enrollmentType` is one of `Full Enrollment`, `Progress Based` or `Entrance Exam Based`. Any other value is treated as `Full Enrollment`.

### Example: activity-enroll

Enrols users into the first CL and course. Without `edata.courseId` this is the initial enrolment. With `edata.courseId` it is a progression step after that course completes. Handled by `UserEnrollmentFunction`.

```json
{
  "eid": "BE_JOB_REQUEST",
  "ets": 1762900000500,
  "mid": "LP.1762900000500.4d9e0b71",
  "actor": {"id": "cf-batch-manager", "type": "System"},
  "context": {"channel": "in.sunbird"},
  "object": {"id": "do_cf_1", "type": "CompetencyFramework"},
  "edata": {
    "action": "activity-enroll",
    "activityId": "do_cf_1",
    "activityType": "Competency Framework",
    "batchId": "0130001234567890",
    "userIds": ["user-1", "user-2"]
  }
}
```

### Example: progression audit (enrol-complete)

Published when a learner completes a course. It is consumed from the enrolment audit topic produced by `activity-aggregate-updater` and drives the next enrolment step.

```json
{
  "actor": {"id": "user-1", "type": "User"},
  "eid": "AUDIT",
  "edata": {"props": ["status", "completedon"], "type": "enrol-complete"},
  "ver": "3.0",
  "ets": 1762900100000,
  "context": {
    "channel": "in.sunbird",
    "env": "Course",
    "cdata": [
      {"type": "CourseBatch", "id": "0130001234567890"},
      {"type": "Course", "id": "do_course_1"}
    ]
  },
  "mid": "LP.AUDIT.5a0f3c2e",
  "object": {"id": "user-1", "type": "User", "rollup": {"l1": "do_course_1"}},
  "tags": []
}
```

## Outputs

| Config key | Default in shipped config | Status |
|---|---|---|
| `kafka.output.audit.topic` | `dev.telemetry.raw` | Sink is wired, but no code currently emits to the audit output tag |
| `kafka.output.failed.topic` | `dev.cf.batch.failed` | Sink is wired, but no code currently emits to the failed output tag |

Batch creation and enrolment are done with HTTP calls to the LMS service rather than through these topics:

| Purpose | Config keys | Default in shipped config |
|---|---|---|
| Create a CL batch | `service.lms.basePath`, `batch.create.endpoint.cl` | `/private/v1/batch/create` |
| Create a course batch | `service.lms.basePath`, `batch.create.endpoint.course` | `/private/v1/course/batch/create` |
| Enrol into a CL | `service.lms.basePath`, `service.clEnroll.endpoint` | `/private/v1/activity/enroll` |
| Enrol into a course | `service.lms.basePath`, `service.courseEnroll.endpoint` | `/private/v1/course/enroll` |
| Observable element lookup | `service.search.basePath` | `<search-base-url>` (`/v3/search`) |
| Activity to batch lookup (fallback) | `es.basePath`, `es.activityBatch.index` | `<es-base-url>`, `activity-batch` |

## Redis

Redis database index is `redis.database.index` (shipped config: `6`). Host and port come from `redis.host` (`localhost`) and `redis.port` (`6379`). The job uses these keys:

| Key | Type | Written by | Read by |
|---|---|---|---|
| `<cfId>` | string (hierarchy JSON) | `HierarchyHelper` | `HierarchyHelper`, `CFCacheUtil` |
| `<batchId>` | string `{"id":..,"type":..}` | `BatchUpdaterFunction` (via `BatchMappingUtil`) | `UserEnrollmentFunction` (CF id lookup) |
| `cf:<cfId>:meta` | string (JSON) | `CFCacheUtil` | `CFCacheUtil` |
| `cf:<cfId>:cl:<clId>` | string (JSON) | `CFCacheUtil` | `CFCacheUtil` |
| `<baseBatch>-leafnodes` | set of `<baseBatch>:<courseId>` | `CFBatchCacheUpdate` | cf-progress-updater |
| `<baseBatch>:<clId>-leafnodes` | set | `CFBatchCacheUpdate` | cf-progress-updater |
| `<baseBatch>:<courseId>-ancestors` | set | `CFBatchCacheUpdate` | cf-progress-updater |
| `oe:<questionId>` | string (`observableElementIds`) | `UserEnrollmentFunction` | `UserEnrollmentFunction` |

`redis.ttl` (shipped config: `86400`) applies only to the `oe:<questionId>` lookup cache. Batch mappings, CF/CL metadata and the ancestor/leaf-node keys do not expire, because enrolment and progress read them long after they are written.

The leaf-node and ancestor keys are written to database `6` (`redis.database.index`). cf-progress-updater reads them from `redis.database.relationCache.id`, which must point at the same database (shipped config: `6`).

## Cassandra

| Keyspace.table | Config keys | Used for |
|---|---|---|
| `dev_hierarchy_store.content_hierarchy` (shipped default) | `lms-cassandra.keyspace`, `lms-cassandra.table` | Reads the CF and course hierarchy on cache miss |
| `sunbird_courses.user_enrolments` | `user-enrolments-cassandra.keyspace`, `user-enrolments-cassandra.table` | Reads course status to detect optional courses |
| `sb_collection_tracking.user_enrolments` | `sb-collection-cassandra.keyspace`, `sb-collection-cassandra.table` | Reads `statusmap` and `optional_batches`, and updates `optional_batches` |
| `sunbird_courses.assessment_aggregator` | `assessment-aggregator-cassandra.keyspace`, `assessment-aggregator-cassandra.table` | Reads question scores for entrance exam based optional courses |

The table schemas are owned by the Sunbird platform and are not defined in this module.

## Configuration

| Key | Default | Description |
|---|---|---|
| `kafka.input.topic` | `dev.cf.batch.request` | Input events |
| `kafka.audit.progression.topic` | `dev.user.enrollment.audit` | Progression audit input |
| `kafka.output.audit.topic` | `dev.telemetry.raw` | Audit output (see Outputs) |
| `kafka.output.failed.topic` | `dev.cf.batch.failed` | Failed event output (see Outputs) |
| `kafka.groupId` | `cf-batch-manager-group` | Consumer group |
| `task.consumer.parallelism` | `1` | Kafka source parallelism |
| `task.batch.updater.parallelism` | `1` | Parallelism of the batch and enrolment functions |
| `lms-cassandra.host` / `.port` | `localhost` / `9042` (base config default) | Cassandra contact point |
| `lms-cassandra.keyspace` / `.table` | `dev_hierarchy_store` / `content_hierarchy` | Hierarchy table |
| `service.lms.basePath` | `<lms-base-url>` (placeholder in shipped config) | LMS base URL |
| `batch.create.endpoint.cl` | `/private/v1/batch/create` | CL batch create route |
| `batch.create.endpoint.course` | `/private/v1/course/batch/create` | Course batch create route |
| `service.clEnroll.endpoint` | `/private/v1/activity/enroll` | CL enrol route |
| `service.courseEnroll.endpoint` | `/private/v1/course/enroll` | Course enrol route |
| `service.search.basePath` | `<search-base-url>` (code default is a placeholder) | Search service (observable elements) |
| `es.basePath` | `<es-base-url>` (code default is a placeholder) | Elasticsearch (activity to batch fallback) |
| `es.activityBatch.index` | `activity-batch` | Elasticsearch index |
| `redis.host` / `redis.port` | `localhost` / `6379` (base config default; set per environment) | Redis for the hierarchy and batch cache |
| `redis.database.index` | `6` | Redis database for the hierarchy and batch cache |
| `redis.ttl` | `86400` | Expiry in seconds for the `oe:<questionId>` lookup cache |
| `user-enrolments-cassandra.keyspace` / `.table` | `sunbird_courses` / `user_enrolments` | Course enrolment table |
| `sb-collection-cassandra.keyspace` / `.table` | `sb_collection_tracking` / `user_enrolments` | CF and CL enrolment table |
| `assessment-aggregator-cassandra.keyspace` | `sunbird_courses` (same as user enrolments) | Assessment aggregator keyspace |
| `assessment-aggregator-cassandra.table` | `assessment_aggregator` | Assessment aggregator table |
| `leaf.course.categories` | `Course,Competency Course` | Primary categories treated as course leaves (case-insensitive) |
| `entrance.exam.optional.threshold.percent` | `100` | Minimum percentage score on an entrance exam question to mark its observable elements as mastered |

## Testing

```
mvn test -pl lms-jobs/cf-batch-manager -am
```

The unit tests use Mockito fakes for Redis, Cassandra and HTTP, so they do not need a running cluster. `UserEnrollmentFunctionTest` covers the enrolment rules: full enrolment, progress based optional courses, a fully optional CL that goes straight to its level exam, progression past optional courses, and entrance exam placement (including skipping a fully optional CL that has no level exam).

## Contributing

1. Follow the existing code structure and patterns.
2. Add unit tests for new behaviour.
3. Update this README for any configuration or topic change.
4. Make sure all tests pass before submitting changes.
