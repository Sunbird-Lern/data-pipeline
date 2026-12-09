package org.sunbird.job.cf.functions

import com.fasterxml.jackson.databind.ObjectMapper
import org.apache.flink.streaming.api.functions.ProcessFunction
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.{any, anyString, eq => eqTo}
import org.mockito.Mockito._
import org.scalatest.{FlatSpec, Matchers}
import org.scalatestplus.mockito.MockitoSugar
import org.sunbird.job.Metrics
import org.sunbird.job.cache.DataCache
import org.sunbird.job.cf.CfTestSupport
import org.sunbird.job.cf.CfTestSupport.{RecordingHttp, course, dataCache, framework, level, setField}
import org.sunbird.job.cf.domain.Event
import org.sunbird.job.cf.util.HierarchyHelper
import org.sunbird.job.util.CassandraUtil

class BatchUpdaterFunctionTest extends FlatSpec with Matchers with MockitoSugar {

  private val config = CfTestSupport.config()
  private val mapper = new ObjectMapper()
  private val clEndpoint = config.lmsBasePath + config.clBatchCreateRoute
  private val courseEndpoint = config.lmsBasePath + config.courseBatchCreateRoute

  private val hierarchy = framework("Entrance Exam Based", List(
    level("cl-1", 1, List(course("c-1")), levelExam = Some("exam-1")),
    level("cl-2", 2, List(course("c-2")))
  ), entranceExam = Some("entrance-1"))

  private val batchEvent: Event = CfTestSupport.event(
    """{"activityId":"cf-1","activityType":"Competency Framework","batchId":"base","name":"CF","userIds":["u1"]}""")

  private def function(cache: DataCache, http: RecordingHttp): BatchUpdaterFunction = {
    val fn = new BatchUpdaterFunction(config)
    val cassandra = mock[CassandraUtil]
    setField(fn, "cassandraUtil", cassandra)
    setField(fn, "hierarchyHelper", new HierarchyHelper(cassandra, config.dbKeyspace, config.dbTable))
    setField(fn, "hierarchyCache", cache)
    setField(fn, "httpUtil", http.util)
    fn
  }

  /** (endpoint, batchId, courseId-or-activityId) for each batch create call. */
  private def createdBatches(http: RecordingHttp): Set[(String, String, String)] = http.posts.map { case (url, body) =>
    val request = mapper.readTree(body).get("request")
    val id = Option(request.get("courseId")).getOrElse(request.get("activityId")).asText()
    (url, request.get("batchId").asText(), id)
  }.toSet

  "BatchUpdaterFunction" should "create CL, course and entrance exam batches and hand off to the cache updater" in {
    val http = new RecordingHttp
    val cache = dataCache(hierarchies = Map("cf-1" -> hierarchy))
    val context = mock[ProcessFunction[Event, Event]#Context]
    val metrics = mock[Metrics]

    function(cache, http).processElement(batchEvent, context, metrics)

    createdBatches(http) should be(Set(
      (clEndpoint, "base:cl-1", "cl-1"),
      (clEndpoint, "base:cl-2", "cl-2"),
      (courseEndpoint, "base:c-1", "c-1"),
      (courseEndpoint, "base:c-2", "c-2"),
      (courseEndpoint, "base:exam-1", "exam-1"),
      (courseEndpoint, "base:entrance-1", "entrance-1")
    ))
  }

  it should "store batch to id mappings for the framework, levels and courses" in {
    val http = new RecordingHttp
    val cache = dataCache(hierarchies = Map("cf-1" -> hierarchy))
    val context = mock[ProcessFunction[Event, Event]#Context]

    function(cache, http).processElement(batchEvent, context, mock[Metrics])

    verify(cache).setWithRetry("base", """{"id":"cf-1","type":"Competency Framework"}""")
    verify(cache).setWithRetry("base:cl-1", """{"id":"cl-1","type":"Competency Level"}""")
    verify(cache).setWithRetry("base:c-1", """{"id":"c-1","type":"Course"}""")
    verify(cache).setWithRetry("base:entrance-1", """{"id":"entrance-1","type":"Course"}""")
  }

  it should "emit a cf-batch-cache-create event carrying the same batch context" in {
    val http = new RecordingHttp
    val cache = dataCache(hierarchies = Map("cf-1" -> hierarchy))
    val context = mock[ProcessFunction[Event, Event]#Context]
    val metrics = mock[Metrics]

    function(cache, http).processElement(batchEvent, context, metrics)

    val captor = ArgumentCaptor.forClass(classOf[Event])
    verify(context).output(eqTo(config.batchCacheOutputTag), captor.capture())
    captor.getValue.action should be(config.batchCacheCreateAction)
    captor.getValue.activityId should be("cf-1")
    captor.getValue.batchId should be("base")
    verify(metrics).incCounter(config.processedEventCount)
  }

  it should "ignore events for activity types other than Competency Framework" in {
    val http = new RecordingHttp
    val cache = dataCache(hierarchies = Map("cf-1" -> hierarchy))
    val context = mock[ProcessFunction[Event, Event]#Context]
    val metrics = mock[Metrics]
    val courseEvent = CfTestSupport.event("""{"activityId":"c-1","activityType":"Course","batchId":"base","userIds":["u1"]}""")

    function(cache, http).processElement(courseEvent, context, metrics)

    http.posts shouldBe empty
    verify(context, never()).output(any[org.apache.flink.streaming.api.scala.OutputTag[Event]](), any[Event]())
    verify(metrics, never()).incCounter(config.processedEventCount)
  }

  it should "create nothing when the framework hierarchy is empty" in {
    val http = new RecordingHttp
    val context = mock[ProcessFunction[Event, Event]#Context]
    val metrics = mock[Metrics]

    function(dataCache(), http).processElement(batchEvent, context, metrics)

    http.posts shouldBe empty
    verify(context, never()).output(any[org.apache.flink.streaming.api.scala.OutputTag[Event]](), any[Event]())
    verify(metrics, never()).incCounter(config.processedEventCount)
  }
}
