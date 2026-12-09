package org.sunbird.job.cf.task

import com.typesafe.config.{ConfigFactory, ConfigValueFactory}
import org.scalatest.{FlatSpec, Matchers}

class CfBatchManagerConfigTest extends FlatSpec with Matchers {

  private val config = new CfBatchManagerConfig(ConfigFactory.load("cf-batch-manager.conf"))

  "CfBatchManagerConfig" should "read the kafka topics from the job config" in {
    config.kafkaInputTopic should be("dev.cf.batch.request")
    config.kafkaAuditEventTopic should be("dev.telemetry.raw")
    config.kafkaFailedEventTopic should be("dev.cf.batch.failed")
    config.kafkaProgressionAuditTopic should be("dev.user.enrollment.audit")
  }

  it should "build the LMS endpoints from the base path and routes" in {
    config.lmsBasePath should be("http://lms-service:9000")
    config.clEnrollRoute should be("/private/v1/activity/enroll")
    config.courseEnrollRoute should be("/private/v1/course/enroll")
    config.clBatchCreateRoute should be("/private/v1/batch/create")
    config.courseBatchCreateRoute should be("/private/v1/course/batch/create")
  }

  it should "default the entrance exam threshold to 100 percent and the Redis hierarchy db to 6" in {
    config.entranceExamOptionalThreshold should be(100)
    config.cfHierarchyRedisDb should be(6)
    config.redisTtlSeconds should be(86400)
  }

  it should "treat Course and Competency Course as leaf course categories by default" in {
    config.leafCourseCategories should be(Set("course", "competency course"))
  }

  it should "use configured values when the optional keys are set" in {
    val custom = new CfBatchManagerConfig(ConfigFactory.load("cf-batch-manager.conf")
      .withValue("entrance.exam.optional.threshold.percent", ConfigValueFactory.fromAnyRef(70))
      .withValue("leaf.course.categories", ConfigValueFactory.fromAnyRef("Course, Competency Course , Practice")))

    custom.entranceExamOptionalThreshold should be(70)
    custom.leafCourseCategories should be(Set("course", "competency course", "practice"))
  }

  it should "expose a distinct output tag per action" in {
    val tags = Set(config.batchUpdateOutputTag.getId, config.userEnrollmentOutputTag.getId, config.batchCacheOutputTag.getId)
    tags should have size 3
  }
}
