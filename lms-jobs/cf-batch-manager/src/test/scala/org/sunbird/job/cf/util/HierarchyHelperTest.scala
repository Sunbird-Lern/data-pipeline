package org.sunbird.job.cf.util

import org.mockito.ArgumentMatchers.{any, anyString}
import org.mockito.Mockito._
import org.scalatest.{FlatSpec, Matchers}
import org.sunbird.job.cache.DataCache
import org.sunbird.job.cf.CfTestSupport
import org.sunbird.job.cf.CfTestSupport.{course, javaMap, level, row}
import org.sunbird.job.util.CassandraUtil

import scala.collection.JavaConverters._
import scala.collection.mutable

class HierarchyHelperTest extends FlatSpec with Matchers {

  private val keyspace = "sunbird_content"
  private val table = "content_hierarchy"
  private val hierarchyJson = """{"identifier":"cf-1","enrollmentType":"Progress Based","children":[{"identifier":"cl-1","primaryCategory":"Competency Level"}]}"""

  private def cassandraReturning(json: String): CassandraUtil = {
    val util = mock(classOf[CassandraUtil])
    when(util.find(anyString())).thenReturn(List(row(Map("hierarchy" -> json))).asJava)
    util
  }

  "getHierarchy" should "parse the hierarchy json stored in Cassandra" in {
    val helper = new HierarchyHelper(cassandraReturning(hierarchyJson), keyspace, table)

    val hierarchy = helper.getHierarchy("cf-1")

    hierarchy.get("identifier") should be("cf-1")
    hierarchy.get("enrollmentType") should be("Progress Based")
  }

  it should "return an empty map when the row does not exist" in {
    val util = mock(classOf[CassandraUtil])
    when(util.find(anyString())).thenReturn(java.util.Collections.emptyList[com.datastax.driver.core.Row]())

    new HierarchyHelper(util, keyspace, table).getHierarchy("cf-1") shouldBe empty
  }

  it should "return an empty map instead of failing when Cassandra throws" in {
    val util = mock(classOf[CassandraUtil])
    when(util.find(anyString())).thenThrow(new RuntimeException("cassandra down"))

    new HierarchyHelper(util, keyspace, table).getHierarchy("cf-1") shouldBe empty
  }

  "readHierarchyFromDb" should "not query Cassandra when keyspace or table is not configured" in {
    val util = mock(classOf[CassandraUtil])
    val helper = new HierarchyHelper(util, "", table)

    helper.readHierarchyFromDb("cf-1") should be("")
    verify(util, never()).find(anyString())
  }

  "getHierarchyWithCache" should "return the cached hierarchy without touching Cassandra" in {
    val util = mock(classOf[CassandraUtil])
    val cache = mock(classOf[DataCache])
    when(cache.getWithRetry("cf-1")).thenReturn(mutable.Map[String, AnyRef]("identifier" -> "cf-1", "enrollmentType" -> "Progress Based"))

    val hierarchy = new HierarchyHelper(util, keyspace, table).getHierarchyWithCache("cf-1", cache)

    hierarchy.get("identifier") should be("cf-1")
    verify(util, never()).find(anyString())
  }

  it should "read from Cassandra on a cache miss and populate the cache" in {
    val cache = mock(classOf[DataCache])
    when(cache.getWithRetry(anyString())).thenReturn(mutable.Map[String, AnyRef]())

    val hierarchy = new HierarchyHelper(cassandraReturning(hierarchyJson), keyspace, table).getHierarchyWithCache("cf-1", cache)

    hierarchy.get("enrollmentType") should be("Progress Based")
    verify(cache).setWithRetry(org.mockito.ArgumentMatchers.eq("cf-1"), anyString())
  }

  it should "not write to the cache when Cassandra has no hierarchy" in {
    val util = mock(classOf[CassandraUtil])
    when(util.find(anyString())).thenReturn(java.util.Collections.emptyList[com.datastax.driver.core.Row]())
    val cache = mock(classOf[DataCache])
    when(cache.getWithRetry(anyString())).thenReturn(mutable.Map[String, AnyRef]())

    new HierarchyHelper(util, keyspace, table).getHierarchyWithCache("cf-1", cache) shouldBe empty
    verify(cache, never()).setWithRetry(anyString(), anyString())
  }

  it should "work without a cache" in {
    val hierarchy = new HierarchyHelper(cassandraReturning(hierarchyJson), keyspace, table).getHierarchyWithCache("cf-1", null)

    hierarchy.get("identifier") should be("cf-1")
  }

  "getChildren" should "return the children of the hierarchy" in {
    val helper = new HierarchyHelper(null, keyspace, table)
    val hierarchy = CfTestSupport.framework("Progress Based", List(level("cl-1", 1, List(course("c-1")))))

    helper.getChildren(hierarchy).asScala.map(_.get("identifier")) should be(List("cl-1"))
  }

  it should "return an empty list when there are no children" in {
    val helper = new HierarchyHelper(null, keyspace, table)

    helper.getChildren(javaMap("""{"identifier":"cf-1"}""")) shouldBe empty
  }
}
