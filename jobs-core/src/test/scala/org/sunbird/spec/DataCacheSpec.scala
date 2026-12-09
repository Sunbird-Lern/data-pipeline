package org.sunbird.spec

import org.mockito.ArgumentMatchers.{any, anyInt, anyString}
import org.mockito.Mockito._
import org.scalatest.{FlatSpec, Matchers}
import org.scalatestplus.mockito.MockitoSugar
import org.sunbird.job.cache.{DataCache, RedisConnect}
import redis.clients.jedis.Jedis
import redis.clients.jedis.exceptions.JedisConnectionException

class DataCacheSpec extends FlatSpec with Matchers with MockitoSugar {

  private val dbIndex = 6

  private def cacheWith(redisConnect: RedisConnect): DataCache = {
    val cache = new DataCache(null, redisConnect, dbIndex, Nil)
    cache.init()
    cache
  }

  "setWithExpiry" should "write the value with setex when ttl is positive" in {
    val jedis = mock[Jedis]
    val redisConnect = mock[RedisConnect]
    when(redisConnect.getConnection(dbIndex)).thenReturn(jedis)

    cacheWith(redisConnect).setWithExpiry("batch-1", """{"id":"cf-1"}""", 86400)

    verify(jedis).setex("batch-1", 86400, """{"id":"cf-1"}""")
    verify(jedis, never()).set(anyString(), anyString())
  }

  "setWithExpiry" should "fall back to a plain set when ttl is zero" in {
    val jedis = mock[Jedis]
    val redisConnect = mock[RedisConnect]
    when(redisConnect.getConnection(dbIndex)).thenReturn(jedis)

    cacheWith(redisConnect).setWithExpiry("batch-2", "v", 0)

    verify(jedis).set("batch-2", "v")
    verify(jedis, never()).setex(anyString(), anyInt(), anyString())
  }

  "setWithExpiry" should "fall back to a plain set when ttl is negative" in {
    val jedis = mock[Jedis]
    val redisConnect = mock[RedisConnect]
    when(redisConnect.getConnection(dbIndex)).thenReturn(jedis)

    cacheWith(redisConnect).setWithExpiry("batch-3", "v", -1)

    verify(jedis).set("batch-3", "v")
    verify(jedis, never()).setex(anyString(), anyInt(), anyString())
  }

  "setWithExpiry" should "reconnect and retry with setex when the connection fails" in {
    val broken = mock[Jedis]
    val fresh = mock[Jedis]
    val redisConnect = mock[RedisConnect]
    when(redisConnect.getConnection(dbIndex)).thenReturn(broken, fresh)
    when(broken.setex(anyString(), anyInt(), anyString())).thenThrow(new JedisConnectionException("connection reset"))

    cacheWith(redisConnect).setWithExpiry("batch-4", "v", 300)

    verify(broken).close()
    verify(fresh).setex("batch-4", 300, "v")
    verify(redisConnect, times(2)).getConnection(dbIndex)
  }
}
