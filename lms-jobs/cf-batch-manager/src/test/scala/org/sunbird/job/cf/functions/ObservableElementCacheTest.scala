package org.sunbird.job.cf.functions

import org.mockito.ArgumentMatchers.{any, anyString, eq => eqTo}
import org.mockito.Mockito._
import org.scalatest.{FlatSpec, Matchers}
import org.scalatestplus.mockito.MockitoSugar
import org.sunbird.job.cache.DataCache
import org.sunbird.job.cf.CfTestSupport
import org.sunbird.job.cf.CfTestSupport.setField
import org.sunbird.job.util.{HTTPResponse, HttpUtil}


/** The observable-element lookup cache is the only cf-batch-manager key written with `redis.ttl`. */
class ObservableElementCacheTest extends FlatSpec with Matchers with MockitoSugar {

  private val config = CfTestSupport.config()

  private def lookup(fn: UserEnrollmentFunction, questionId: String): List[String] = {
    val m = classOf[UserEnrollmentFunction].getDeclaredMethod("getObservableElements", classOf[String])
    m.setAccessible(true)
    m.invoke(fn, questionId).asInstanceOf[List[String]]
  }

  private def build(cache: DataCache, http: HttpUtil): UserEnrollmentFunction = {
    val fn = new UserEnrollmentFunction(config)
    setField(fn, "hierarchyCache", cache)
    setField(fn, "httpUtil", http)
    setField(fn, "objectMapper", new com.fasterxml.jackson.databind.ObjectMapper())
    fn
  }

  "getObservableElements" should "cache a search result with redis.ttl expiry" in {
    val cache = mock[DataCache]
    doReturn(scala.collection.mutable.Map[String, AnyRef](), Nil: _*).when(cache).getWithRetry("oe:q1")
    val http = mock[HttpUtil](new org.mockito.stubbing.Answer[AnyRef] {
      override def answer(inv: org.mockito.invocation.InvocationOnMock): AnyRef =
        if (inv.getMethod.getName == "post") HTTPResponse(200, """{"result":{"content":[{"observableElementIds":["oe-1","oe-2"]}]}}""") else null
    })

    lookup(build(cache, http), "q1") should be(List("oe-1", "oe-2"))
    verify(cache).setWithExpiry(eqTo("oe:q1"), eqTo("""{"observableElementIds":["oe-1","oe-2"]}"""), eqTo(config.redisTtlSeconds))
    verify(cache, never()).setWithRetry(anyString(), anyString())
  }

  it should "use the cached value without calling search" in {
    val cache = mock[DataCache]
    doReturn(scala.collection.mutable.Map[String, AnyRef]("observableElementIds" -> java.util.Arrays.asList("oe-9")), Nil: _*)
      .when(cache).getWithRetry("oe:q2")
    val http = mock[HttpUtil]

    lookup(build(cache, http), "q2") should be(List("oe-9"))
    verifyNoInteractions(http)
    verify(cache, never()).setWithExpiry(anyString(), anyString(), any[Int]())
  }
}
