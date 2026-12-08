package org.sunbird.job.cf.functions

import org.apache.flink.streaming.api.functions.ProcessFunction
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito._
import org.scalatest.{FlatSpec, Matchers}
import org.scalatestplus.mockito.MockitoSugar
import org.sunbird.job.Metrics
import org.sunbird.job.cf.CfTestSupport
import org.sunbird.job.cf.domain.Event

class CfEventRouterTest extends FlatSpec with Matchers with MockitoSugar {

  private val config = CfTestSupport.config()
  private val validCdata = """[{"type":"Competency Framework","id":"cf-1"},{"type":"CourseBatch","id":"base:cf-1"}]"""

  private def route(event: Event): (ProcessFunction[Event, Event]#Context, Metrics) = {
    val router = new CfEventRouter(config)
    val context = mock[ProcessFunction[Event, Event]#Context]
    val metrics = mock[Metrics]
    router.processElement(event, context, metrics)
    (context, metrics)
  }

  private def eventWithAction(action: String, activityType: String = "Competency Framework"): Event =
    CfTestSupport.event(
      s"""{"action":"$action","activityType":"$activityType","activityId":"cf-1","batchId":"base","userIds":["u1"]}""",
      validCdata)

  "CfEventRouter" should "send batch-create events to the batch updater output" in {
    val event = eventWithAction(config.batchUpdateAction)
    val (context, metrics) = route(event)

    verify(context).output(config.batchUpdateOutputTag, event)
    verify(metrics).incCounter(config.processedEventCount)
  }

  it should "send activity-enroll events to the user enrolment output" in {
    val event = eventWithAction(config.userEnrollmentAction)
    val (context, metrics) = route(event)

    verify(context).output(config.userEnrollmentOutputTag, event)
    verify(metrics).incCounter(config.processedEventCount)
  }

  it should "send cf-batch-cache-create events to the batch cache output" in {
    val event = eventWithAction(config.batchCacheCreateAction)
    val (context, metrics) = route(event)

    verify(context).output(config.batchCacheOutputTag, event)
    verify(metrics).incCounter(config.processedEventCount)
  }

  it should "count and drop events with an unsupported action" in {
    val (context, metrics) = route(eventWithAction("unknown-action"))

    verify(context, never()).output(any[org.apache.flink.streaming.api.scala.OutputTag[Event]](), any[Event]())
    verify(metrics).incCounter(config.failedEventCount)
    verify(metrics, never()).incCounter(config.processedEventCount)
  }

  it should "count and drop events that fail validation" in {
    val (context, metrics) = route(eventWithAction(config.batchUpdateAction, activityType = "Course"))

    verify(context, never()).output(any[org.apache.flink.streaming.api.scala.OutputTag[Event]](), any[Event]())
    verify(metrics).incCounter(config.failedEventCount)
    verify(metrics, never()).incCounter(config.processedEventCount)
  }

  it should "count every event it receives" in {
    val (_, metrics) = route(eventWithAction(config.batchUpdateAction))

    verify(metrics).incCounter(config.totalEventCount)
  }
}
