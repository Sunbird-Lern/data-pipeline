package org.sunbird.job.cf.functions

import org.apache.flink.streaming.api.functions.ProcessFunction
import org.mockito.ArgumentMatchers.{any, anyString}
import org.mockito.Mockito._
import org.scalatest.{FlatSpec, Matchers}
import org.scalatestplus.mockito.MockitoSugar
import org.sunbird.job.Metrics
import org.sunbird.job.cache.DataCache
import org.sunbird.job.cf.CfTestSupport
import org.sunbird.job.cf.CfTestSupport.{course, dataCache, framework, level, setField}
import org.sunbird.job.cf.domain.Event
import org.sunbird.job.cf.util.HierarchyHelper
import org.sunbird.job.util.CassandraUtil

class CFBatchCacheUpdateTest extends FlatSpec with Matchers with MockitoSugar {

  private val config = CfTestSupport.config()

  private val hierarchy = framework("Progress Based", List(
    level("cl-1", 1, List(course("c-1"), course("c-2")), levelExam = Some("exam-1")),
    level("cl-2", 2, List(course("c-3")))
  ))

  private def function(cache: DataCache): CFBatchCacheUpdate = {
    val fn = new CFBatchCacheUpdate(config)
    val cassandra = mock[CassandraUtil]
    setField(fn, "cassandraUtil", cassandra)
    setField(fn, "hierarchyHelper", new HierarchyHelper(cassandra, config.dbKeyspace, config.dbTable))
    setField(fn, "hierarchyCache", cache)
    fn
  }

  private val cacheEvent: Event = CfTestSupport.event(
    """{"action":"cf-batch-cache-create","activityId":"cf-1","activityType":"Competency Framework","batchId":"base"}""")

  "CFBatchCacheUpdate" should "write leaf nodes per competency level and the root leaf list" in {
    val cache = dataCache(hierarchies = Map("cf-1" -> hierarchy))
    val context = mock[ProcessFunction[Event, Event]#Context]

    function(cache).processElement(cacheEvent, context, mock[Metrics])

    verify(cache).createListWithRetry("base:cl-1-leafnodes", List("base:c-1", "base:c-2"))
    verify(cache).createListWithRetry("base:cl-2-leafnodes", List("base:c-3"))
    verify(cache).createListWithRetry("base-leafnodes", List("base:c-1", "base:c-2", "base:c-3"))
  }

  it should "write each course's ancestors as its level followed by the framework batch" in {
    val cache = dataCache(hierarchies = Map("cf-1" -> hierarchy))

    function(cache).processElement(cacheEvent, mock[ProcessFunction[Event, Event]#Context], mock[Metrics])

    verify(cache).createListWithRetry("base:c-1-ancestors", List("base:cl-1", "base"))
    verify(cache).createListWithRetry("base:c-2-ancestors", List("base:cl-1", "base"))
    verify(cache).createListWithRetry("base:c-3-ancestors", List("base:cl-2", "base"))
  }

  it should "count the event as processed on success" in {
    val cache = dataCache(hierarchies = Map("cf-1" -> hierarchy))
    val metrics = mock[Metrics]

    function(cache).processElement(cacheEvent, mock[ProcessFunction[Event, Event]#Context], metrics)

    verify(metrics).incCounter(config.processedEventCount)
    verify(metrics, never()).incCounter(config.failedEventCount)
  }

  it should "reject events with an action other than cf-batch-cache-create" in {
    val cache = dataCache(hierarchies = Map("cf-1" -> hierarchy))
    val wrongAction = CfTestSupport.event(
      """{"action":"batch-create","activityId":"cf-1","activityType":"Competency Framework","batchId":"base"}""")
    val metrics = mock[Metrics]

    function(cache).processElement(wrongAction, mock[ProcessFunction[Event, Event]#Context], metrics)

    verify(metrics).incCounter(config.failedEventCount)
    verify(cache, never()).createListWithRetry(anyString(), any())
    verify(cache, never()).setWithRetry(anyString(), anyString())
  }

  it should "write nothing when the framework hierarchy is missing" in {
    val cache = dataCache()

    function(cache).processElement(cacheEvent, mock[ProcessFunction[Event, Event]#Context], mock[Metrics])

    verify(cache, never()).createListWithRetry(anyString(), any())
  }
}
