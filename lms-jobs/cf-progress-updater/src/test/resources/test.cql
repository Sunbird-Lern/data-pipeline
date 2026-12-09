CREATE KEYSPACE IF NOT EXISTS sunbird_courses WITH replication = {'class': 'SimpleStrategy', 'replication_factor': 1};

CREATE TABLE IF NOT EXISTS sunbird_courses.user_enrolments (
    userid text,
    courseid text,
    batchid text,
    active boolean,
    completedon timestamp,
    progress int,
    status int,
    PRIMARY KEY (userid, courseid, batchid)
);

CREATE KEYSPACE IF NOT EXISTS sb_collection_tracking WITH replication = {'class': 'SimpleStrategy', 'replication_factor': 1};

CREATE TABLE IF NOT EXISTS sb_collection_tracking.user_enrolments (
    userid text,
    activityid text,
    activitytype text,
    batchid text,
    completedon timestamp,
    datetime timestamp,
    progress int,
    status int,
    statusmap map<text, int>,
    optional_batches list<text>,
    PRIMARY KEY (userid, activityid, activitytype, batchid)
);

CREATE TABLE IF NOT EXISTS sb_collection_tracking.batches_by_id (
    batchid text PRIMARY KEY,
    activityid text,
    activitytype text
);
