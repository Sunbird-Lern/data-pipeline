package org.sunbird.spec

import java.io.{ByteArrayInputStream, ByteArrayOutputStream, ObjectInputStream, ObjectOutputStream}

import org.scalatest.{FlatSpec, Matchers}
import org.sunbird.job.domain.reader.{JobRequest, JobRequestReaderException}

import scala.collection.JavaConverters._

class ReaderTestRequest(map: java.util.Map[String, Any]) extends JobRequest(map, 0, 0L)

class JobRequestSpec extends FlatSpec with Matchers {

  private def nestedJavaEvent(): java.util.Map[String, Any] = {
    val context = new java.util.HashMap[String, Any]()
    context.put("channel", "in.sunbird")
    val cdata = new java.util.ArrayList[Any]()
    cdata.add(javaMap("type" -> "CourseBatch", "id" -> "batch-1"))
    cdata.add(javaMap("type" -> "Course", "id" -> "course-1"))
    context.put("cdata", cdata)
    val event = new java.util.HashMap[String, Any]()
    event.put("mid", "LP.1")
    event.put("context", context)
    event
  }

  private def javaMap(pairs: (String, Any)*): java.util.Map[String, Any] = {
    val m = new java.util.HashMap[String, Any]()
    pairs.foreach { case (k, v) => m.put(k, v) }
    m
  }

  "read" should "return a scalar from a nested java map" in {
    val request = new ReaderTestRequest(nestedJavaEvent())
    request.read[String]("context.channel") should be(Some("in.sunbird"))
    request.mid() should be("LP.1")
  }

  "read" should "return None for a missing path" in {
    val request = new ReaderTestRequest(nestedJavaEvent())
    request.read[String]("context.missing.deep") should be(None)
    request.read[String]("nothing") should be(None)
  }

  "readOrDefault" should "return the default when the path is absent" in {
    val request = new ReaderTestRequest(nestedJavaEvent())
    request.readOrDefault[String]("edata.action", "fallback") should be("fallback")
  }

  "mustReadValue" should "throw JobRequestReaderException for a missing path" in {
    val request = new ReaderTestRequest(nestedJavaEvent())
    assertThrows[JobRequestReaderException] {
      request.mustReadValue[String]("edata.action")
    }
  }

  "read" should "read values under a nested scala map" in {
    val event = javaMap("edata" -> Map("action" -> "enrol-complete", "progress" -> 100))
    val request = new ReaderTestRequest(event)
    request.read[String]("edata.action") should be(Some("enrol-complete"))
    request.read[Int]("edata.progress") should be(Some(100))
  }

  "read" should "read values under a scala map nested inside a java map" in {
    val event = javaMap("object" -> javaMap("rollup" -> Map("l1" -> "course-9")))
    val request = new ReaderTestRequest(event)
    request.read[String]("object.rollup.l1") should be(Some("course-9"))
    request.read[String]("object.rollup.l2") should be(None)
  }

  "readOrDefaultAsScalaList" should "convert a java list of java maps" in {
    val request = new ReaderTestRequest(nestedJavaEvent())
    val cdata = request.readOrDefaultAsScalaList("context.cdata")
    cdata.size should be(2)
    cdata.head("type") should be("CourseBatch")
    cdata(1)("id") should be("course-1")
  }

  "readOrDefaultAsScalaList" should "convert a scala list of scala maps" in {
    val event = javaMap("context" -> Map("cdata" -> List(Map("type" -> "Course", "id" -> "c-1"))))
    val request = new ReaderTestRequest(event)
    val cdata = request.readOrDefaultAsScalaList("context.cdata")
    cdata should be(List(Map[String, AnyRef]("type" -> "Course", "id" -> "c-1")))
  }

  "readOrDefaultAsScalaList" should "convert a java list nested inside a scala map" in {
    val inner = new java.util.ArrayList[Any]()
    inner.add(javaMap("id" -> "u-1"))
    val event = javaMap("edata" -> Map("users" -> inner))
    val request = new ReaderTestRequest(event)
    request.readOrDefaultAsScalaList("edata.users") should be(List(Map[String, AnyRef]("id" -> "u-1")))
  }

  "readOrDefaultAsScalaList" should "return an empty list when the path is absent or not a list" in {
    val request = new ReaderTestRequest(nestedJavaEvent())
    request.readOrDefaultAsScalaList("context.missing") should be(Nil)
    request.readOrDefaultAsScalaList("context.channel") should be(Nil)
  }

  "readOrDefaultAsScalaMap" should "convert a java map" in {
    val request = new ReaderTestRequest(nestedJavaEvent())
    val context = request.readOrDefaultAsScalaMap("context")
    context("channel") should be("in.sunbird")
    context.keySet should contain("cdata")
  }

  "readOrDefaultAsScalaMap" should "convert a scala map" in {
    val event = javaMap("edata" -> Map("action" -> "enrol-complete"))
    val request = new ReaderTestRequest(event)
    request.readOrDefaultAsScalaMap("edata") should be(Map[String, AnyRef]("action" -> "enrol-complete"))
  }

  "readOrDefaultAsScalaMap" should "return an empty map when the path is absent" in {
    val request = new ReaderTestRequest(nestedJavaEvent())
    request.readOrDefaultAsScalaMap("edata") should be(Map.empty)
  }

  "JobRequest" should "survive java serialization with its map intact" in {
    val original = new ReaderTestRequest(nestedJavaEvent())
    val bytes = new ByteArrayOutputStream()
    val out = new ObjectOutputStream(bytes)
    out.writeObject(original)
    out.close()
    val restored = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray)).readObject().asInstanceOf[ReaderTestRequest]

    restored.mid() should be("LP.1")
    restored.readOrDefaultAsScalaList("context.cdata").map(_("id")) should be(List("batch-1", "course-1"))
  }
}
