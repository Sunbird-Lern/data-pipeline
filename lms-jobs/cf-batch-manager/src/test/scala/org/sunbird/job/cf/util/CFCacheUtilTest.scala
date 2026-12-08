package org.sunbird.job.cf.util

import com.fasterxml.jackson.databind.ObjectMapper
import org.mockito.ArgumentMatchers.{any, anyString}
import org.mockito.Mockito._
import org.scalatest.{FlatSpec, Matchers}
import org.sunbird.job.cache.DataCache
import org.sunbird.job.cf.CfTestSupport.{course, framework, javaMap, level}
import org.sunbird.job.cf.util.CFCacheUtil.{CLNode, CLStructure}

import scala.collection.JavaConverters._
import scala.collection.mutable

class CFCacheUtilTest extends FlatSpec with Matchers {

  private val hierarchyHelper = new HierarchyHelper(null, "ks", "tbl")
  private val leafCategories = Set("course", "competency course")

  /** Cache that stores what is written and reads it back, as Redis would. */
  private def roundTripCache(): DataCache = {
    val store = mutable.Map[String, String]()
    val mapper = new ObjectMapper()
    val cache = mock(classOf[DataCache])
    doAnswer(inv => { store.put(inv.getArgument[String](0), inv.getArgument[String](1)); null })
      .when(cache).setWithRetry(anyString(), anyString())
    when(cache.getWithRetry(anyString())).thenAnswer(inv => {
      val key = inv.getArgument[String](0)
      store.get(key) match {
        case Some(json) => mutable.Map[String, AnyRef](mapper.readValue(json, classOf[java.util.Map[String, AnyRef]]).asScala.toSeq: _*)
        case None => mutable.Map[String, AnyRef]()
      }
    })
    cache
  }

  "extractCLsAndCourses" should "return competency levels ordered by index with their leaf courses" in {
    val hierarchy = framework("Progress Based", List(
      level("cl-2", 2, List(course("c-3")), levelExam = Some("exam-2")),
      level("cl-1", 1, List(course("c-1"), course("c-2"), course("theme-1", category = "Competency Theme")), levelExam = Some("exam-1"))
    ))

    val (clNodes, structures) = CFCacheUtil.extractCLsAndCourses(hierarchy, hierarchyHelper, leafCategories)

    clNodes should be(List(CLNode("cl-1", 1), CLNode("cl-2", 2)))
    structures("cl-1").courseIds should be(List("c-1", "c-2"))
    structures("cl-1").levelExamId should be("exam-1")
    structures("cl-2").courseIds should be(List("c-3"))
  }

  it should "treat a level without a level exam as having no level exam id" in {
    val hierarchy = framework("Full Enrollment", List(level("cl-1", 1, List(course("c-1")))))

    val (_, structures) = CFCacheUtil.extractCLsAndCourses(hierarchy, hierarchyHelper, leafCategories)

    structures("cl-1").levelExamId should be(null)
  }

  it should "skip nodes that are not competency levels or have no identifier" in {
    val hierarchy = framework("Full Enrollment", List(
      """{"identifier":"theme-1","primaryCategory":"Competency Theme","children":[]}""",
      """{"primaryCategory":"Competency Level","index":1,"children":[]}"""
    ))

    val (clNodes, structures) = CFCacheUtil.extractCLsAndCourses(hierarchy, hierarchyHelper, leafCategories)

    clNodes shouldBe empty
    structures shouldBe empty
  }

  it should "accept a fractional index from the hierarchy" in {
    val hierarchy = framework("Full Enrollment", List(
      """{"identifier":"cl-1","primaryCategory":"Competency Level","index":2.0,"children":[]}"""
    ))

    val (clNodes, _) = CFCacheUtil.extractCLsAndCourses(hierarchy, hierarchyHelper, leafCategories)

    clNodes should be(List(CLNode("cl-1", 2)))
  }

  "extractCFEntranceExamId" should "return the entrance exam for an enabled entrance exam based framework" in {
    val hierarchy = framework("Entrance Exam Based", Nil, entranceExam = Some("entrance-1"))

    CFCacheUtil.extractCFEntranceExamId(hierarchy, "Entrance Exam Based") should be(Some("entrance-1"))
  }

  it should "return None for other enrolment types, disabled exams or a missing exam" in {
    val withExam = framework("Progress Based", Nil, entranceExam = Some("entrance-1"))
    CFCacheUtil.extractCFEntranceExamId(withExam, "Progress Based") should be(None)

    val disabled = javaMap("""{"identifier":"cf-1","enrollmentType":"Entrance Exam Based","entranceExam":{"enabled":"No","collectionId":"entrance-1"}}""")
    CFCacheUtil.extractCFEntranceExamId(disabled, "Entrance Exam Based") should be(None)

    val noExam = framework("Entrance Exam Based", Nil)
    CFCacheUtil.extractCFEntranceExamId(noExam, "Entrance Exam Based") should be(None)
  }

  "writeStructureToCache and readStructureFromCache" should "round trip the level order, courses and level exams" in {
    val cache = roundTripCache()
    val (orderedCLs, structures) = CFCacheUtil.extractCLsAndCourses(framework("Progress Based", List(
      level("cl-1", 1, List(course("c-1"), course("c-2")), levelExam = Some("exam-1")),
      level("cl-2", 2, List(course("c-3")))
    )), hierarchyHelper, leafCategories)

    CFCacheUtil.writeStructureToCache(cache, "cf-1", orderedCLs, structures, "Progress Based", Some("entrance-1"))
    val (readCLs, readStructures, enrollmentType, entranceExam) = CFCacheUtil.readStructureFromCache(cache, "cf-1")

    readCLs should be(orderedCLs)
    enrollmentType should be("Progress Based")
    entranceExam should be(Some("entrance-1"))
    readStructures("cl-1").courseIds should be(List("c-1", "c-2"))
    readStructures("cl-1").levelExamId should be("exam-1")
    readStructures("cl-2").levelExamId should be(null)
  }

  "readStructureFromCache" should "return null when nothing has been cached for the framework" in {
    CFCacheUtil.readStructureFromCache(roundTripCache(), "cf-unknown") should be(null)
  }

  "readStructureFromCache" should "return null for a null cache" in {
    CFCacheUtil.readStructureFromCache(null, "cf-1") should be(null)
  }

  "writeStructureToCache" should "do nothing for a null cache" in {
    noException should be thrownBy CFCacheUtil.writeStructureToCache(null, "cf-1", Nil, Map.empty, "Full Enrollment")
  }
}
