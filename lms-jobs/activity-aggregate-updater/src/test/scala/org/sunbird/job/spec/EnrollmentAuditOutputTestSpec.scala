package org.sunbird.job.spec

import com.typesafe.config.{Config, ConfigFactory, ConfigValueFactory}
import org.apache.flink.api.common.typeinfo.TypeInformation
import org.apache.flink.api.java.typeutils.TypeExtractor
import org.apache.flink.streaming.api.functions.ProcessFunction
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.{any, anyString, eq => eqTo}
import org.mockito.Mockito._
import org.scalatest.{FlatSpec, Matchers}
import org.scalatestplus.mockito.MockitoSugar
import org.sunbird.job.Metrics
import org.sunbird.job.aggregate.domain.CollectionProgress
import org.sunbird.job.aggregate.functions.CollectionProgressCompleteFunction
import org.sunbird.job.aggregate.task.ActivityAggregateUpdaterConfig

import java.util.Date

class EnrollmentAuditOutputTestSpec extends FlatSpec with Matchers with MockitoSugar {

  implicit val listTypeInfo: TypeInformation[List[CollectionProgress]] = TypeExtractor.getForClass(classOf[List[CollectionProgress]])
  implicit val stringTypeInfo: TypeInformation[String] = TypeExtractor.getForClass(classOf[String])

  private val baseConfig: Config = ConfigFactory.load("test.conf")

  private def configWithFlag(enabled: Option[Boolean]): ActivityAggregateUpdaterConfig = {
    val config = enabled match {
      case Some(v) => baseConfig.withValue("activity.enrollment.audit.enabled", ConfigValueFactory.fromAnyRef(v))
      case None => baseConfig
    }
    new ActivityAggregateUpdaterConfig(config)
  }

  private val progress = CollectionProgress(
    userId = "user-1", batchId = "batch-1", courseId = "course-1", progress = 100,
    completedOn = new Date(), contentStatus = Map("content-1" -> 2), inputContents = List("content-1"), completed = true)

  private def runCompletion(config: ActivityAggregateUpdaterConfig): ProcessFunction[List[CollectionProgress], String]#Context = {
    val function = new CollectionProgressCompleteFunction(config)
    val context = mock[ProcessFunction[List[CollectionProgress], String]#Context]
    function.generateAuditEvent(progress, context)(mock[Metrics])
    context
  }

  "enrollment audit flag" should "be off by default" in {
    configWithFlag(None).enrollmentAuditEnabled should be(false)
    configWithFlag(Some(false)).enrollmentAuditEnabled should be(false)
  }

  "enrollment audit flag" should "be readable when enabled" in {
    configWithFlag(Some(true)).enrollmentAuditEnabled should be(true)
  }

  "generateAuditEvent" should "not emit to the enrollment audit output by default" in {
    val config = configWithFlag(None)
    val context = runCompletion(config)

    verify(context, times(1)).output(eqTo(config.auditEventOutputTag), anyString())
    verify(context, never()).output(eqTo(config.enrollmentAuditEventOutputTag), any[String]())
  }

  "generateAuditEvent" should "emit the same enrol-complete payload to the enrollment audit output when enabled" in {
    val config = configWithFlag(Some(true))
    val context = runCompletion(config)

    val mainPayload = ArgumentCaptor.forClass(classOf[String])
    verify(context, times(1)).output(eqTo(config.auditEventOutputTag), mainPayload.capture())
    val enrollmentPayload = ArgumentCaptor.forClass(classOf[String])
    verify(context, times(1)).output(eqTo(config.enrollmentAuditEventOutputTag), enrollmentPayload.capture())

    enrollmentPayload.getValue should be(mainPayload.getValue)
    enrollmentPayload.getValue should include("\"type\":\"enrol-complete\"")
    enrollmentPayload.getValue should include("\"id\":\"user-1\"")
    enrollmentPayload.getValue should include("\"id\":\"course-1\"")
  }

  "enrollment audit topic" should "default to dev.user.enrollment.audit when the key is absent" in {
    configWithFlag(None).kafkaEnrollmentAuditEventTopic should be("dev.user.enrollment.audit")
  }

  "enrollment audit topic" should "come from kafka.output.enrollment.audit.topic when configured" in {
    val config = baseConfig.withValue("kafka.output.enrollment.audit.topic", ConfigValueFactory.fromAnyRef("sunbirddev.user.enrollment.audit"))
    new ActivityAggregateUpdaterConfig(config).kafkaEnrollmentAuditEventTopic should be("sunbirddev.user.enrollment.audit")
  }
}
