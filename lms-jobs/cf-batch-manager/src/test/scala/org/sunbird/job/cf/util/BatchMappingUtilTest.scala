package org.sunbird.job.cf.util

import org.mockito.ArgumentMatchers.{any, anyInt, anyString, eq => eqTo}
import org.mockito.Mockito._
import org.scalatest.{FlatSpec, Matchers}
import org.sunbird.job.cache.DataCache

import scala.collection.mutable

class BatchMappingUtilTest extends FlatSpec with Matchers {

  "storeBatchMapping" should "write id and type as json with setWithRetry when no ttl is given" in {
    val cache = mock(classOf[DataCache])
    BatchMappingUtil.storeBatchMapping(cache, "base:cf-1", "cf-1", "Competency Framework")

    verify(cache).setWithRetry("base:cf-1", """{"id":"cf-1","type":"Competency Framework"}""")
    verify(cache, never()).setWithExpiry(anyString(), anyString(), anyInt())
  }

  "storeBatchMapping" should "normalise the type case-insensitively" in {
    val cache = mock(classOf[DataCache])
    BatchMappingUtil.storeBatchMapping(cache, "base:cl-1", "cl-1", "competency level")
    BatchMappingUtil.storeBatchMapping(cache, "base:c-1", "c-1", "COURSE")

    verify(cache).setWithRetry("base:cl-1", """{"id":"cl-1","type":"Competency Level"}""")
    verify(cache).setWithRetry("base:c-1", """{"id":"c-1","type":"Course"}""")
  }

  "storeBatchMapping" should "keep unknown types as given" in {
    val cache = mock(classOf[DataCache])
    BatchMappingUtil.storeBatchMapping(cache, "base:x", "x", "Something Else")

    verify(cache).setWithRetry("base:x", """{"id":"x","type":"Something Else"}""")
  }

  "storeBatchMapping" should "use setWithExpiry when a positive ttl is given" in {
    val cache = mock(classOf[DataCache])
    BatchMappingUtil.storeBatchMapping(cache, "base:cf-1", "cf-1", "Competency Framework", Some(3600))

    verify(cache).setWithExpiry("base:cf-1", """{"id":"cf-1","type":"Competency Framework"}""", 3600)
    verify(cache, never()).setWithRetry(anyString(), anyString())
  }

  "storeBatchMapping" should "fall back to setWithRetry when the ttl is zero" in {
    val cache = mock(classOf[DataCache])
    BatchMappingUtil.storeBatchMapping(cache, "base:cf-1", "cf-1", "Competency Framework", Some(0))

    verify(cache).setWithRetry(eqTo("base:cf-1"), anyString())
    verify(cache, never()).setWithExpiry(anyString(), anyString(), anyInt())
  }

  "storeBatchMapping" should "do nothing when any argument is missing" in {
    val cache = mock(classOf[DataCache])
    BatchMappingUtil.storeBatchMapping(cache, null, "cf-1", "Competency Framework")
    BatchMappingUtil.storeBatchMapping(cache, "", "cf-1", "Competency Framework")
    BatchMappingUtil.storeBatchMapping(cache, "base", null, "Competency Framework")
    BatchMappingUtil.storeBatchMapping(cache, "base", "", "Competency Framework")
    BatchMappingUtil.storeBatchMapping(cache, "base", "cf-1", null)
    BatchMappingUtil.storeBatchMapping(cache, "base", "cf-1", "")

    verify(cache, never()).setWithRetry(anyString(), anyString())
    verify(cache, never()).setWithExpiry(anyString(), anyString(), anyInt())
  }

  "storeBatchMapping" should "tolerate a null cache" in {
    noException should be thrownBy BatchMappingUtil.storeBatchMapping(null, "base", "cf-1", "Competency Framework")
  }

  "storeBatchMapping" should "swallow cache write failures" in {
    val cache = mock(classOf[DataCache])
    doThrow(new RuntimeException("redis down")).when(cache).setWithRetry(anyString(), anyString())
    noException should be thrownBy BatchMappingUtil.storeBatchMapping(cache, "base", "cf-1", "Competency Framework")
  }

  "readBatchMapping" should "return the id and type stored for the batch" in {
    val cache = mock(classOf[DataCache])
    when(cache.getWithRetry("base")).thenReturn(mutable.Map[String, AnyRef]("id" -> "cf-1", "type" -> "Competency Framework"))

    BatchMappingUtil.readBatchMapping(cache, "base") should be(Some("cf-1" -> "Competency Framework"))
  }

  "readBatchMapping" should "return None when the batch is not cached" in {
    val cache = mock(classOf[DataCache])
    when(cache.getWithRetry(anyString())).thenReturn(mutable.Map[String, AnyRef]())

    BatchMappingUtil.readBatchMapping(cache, "base") should be(None)
  }

  "readBatchMapping" should "return None when the cached entry is incomplete" in {
    val cache = mock(classOf[DataCache])
    when(cache.getWithRetry("base")).thenReturn(mutable.Map[String, AnyRef]("id" -> "cf-1"))

    BatchMappingUtil.readBatchMapping(cache, "base") should be(None)
  }

  "readBatchMapping" should "return None for a null cache, blank batch id or a read failure" in {
    BatchMappingUtil.readBatchMapping(null, "base") should be(None)
    BatchMappingUtil.readBatchMapping(mock(classOf[DataCache]), "") should be(None)

    val failing = mock(classOf[DataCache])
    when(failing.getWithRetry(anyString())).thenThrow(new RuntimeException("redis down"))
    BatchMappingUtil.readBatchMapping(failing, "base") should be(None)
  }
}
