package org.sunbird.job.cf

import com.datastax.driver.core.{BoundStatement, PreparedStatement, ResultSet, Row, Session}
import com.fasterxml.jackson.databind.ObjectMapper
import com.typesafe.config.ConfigFactory
import org.mockito.Mockito
import org.mockito.invocation.InvocationOnMock
import org.mockito.stubbing.Answer
import org.sunbird.job.cache.DataCache
import org.sunbird.job.cf.domain.Event
import org.sunbird.job.cf.task.CfBatchManagerConfig
import org.sunbird.job.util.{CassandraUtil, HTTPResponse, HttpUtil}

import scala.collection.JavaConverters._
import scala.collection.mutable
import scala.collection.mutable.ListBuffer

/**
  * Shared fixtures and Mockito-backed fakes for the CF batch manager tests.
  * Redis, Cassandra and HTTP are mocked; the fakes answer by method name so that
  * the enrolment rules can run end to end without a cluster.
  */
object CfTestSupport {

  private val mapper = new ObjectMapper()

  def config(): CfBatchManagerConfig = new CfBatchManagerConfig(ConfigFactory.load("cf-batch-manager.conf"))

  def javaMap(json: String): java.util.Map[String, AnyRef] = mapper.readValue(json, classOf[java.util.Map[String, AnyRef]])

  /** Builds a BE_JOB_REQUEST style event; edata/cdata/actor are raw JSON fragments. */
  def event(edata: String, cdata: String = "[]", actor: String = "{}"): Event = {
    val json = s"""{"eid":"BE_JOB_REQUEST","mid":"LP.test","ets":1,"actor":$actor,"object":{"id":"cf-1","type":"CF"},"context":{"cdata":$cdata},"edata":$edata}"""
    new Event(mapper.readValue(json, classOf[java.util.Map[String, Any]]), 0, 1L)
  }

  def jsonList(values: List[String]): String = values.map(v => "\"" + v + "\"").mkString("[", ",", "]")

  /** Competency course leaf node. */
  def course(id: String, category: String = "Competency Course", oes: List[String] = Nil): String =
    s"""{"identifier":"$id","primaryCategory":"$category","observableElementIds":${jsonList(oes)}}"""

  /** Competency level node with optional level exam. */
  def level(id: String, index: Int, children: List[String], levelExam: Option[String] = None): String = {
    val exam = levelExam.map(e => s""","levelExam":{"collectionId":"$e"}""").getOrElse("")
    s"""{"identifier":"$id","primaryCategory":"Competency Level","index":$index,"children":[${children.mkString(",")}]$exam}"""
  }

  /** Competency framework root. Entrance exam is only written when provided. */
  def framework(enrollmentType: String, levels: List[String], entranceExam: Option[String] = None, id: String = "cf-1"): java.util.Map[String, AnyRef] = {
    val entrance = entranceExam.map(e => s""","entranceExam":{"enabled":"Yes","collectionId":"$e"}""").getOrElse("")
    javaMap(s"""{"identifier":"$id","enrollmentType":"$enrollmentType"$entrance,"children":[${levels.mkString(",")}]}""")
  }

  /** Entrance exam hierarchy with leaf content ids. */
  def entranceExam(id: String, contentIds: List[String]): java.util.Map[String, AnyRef] = {
    val children = contentIds.map(c => s"""{"identifier":"$c","mimeType":"application/pdf"}""")
    javaMap(s"""{"identifier":"$id","children":[${children.mkString(",")}]}""")
  }

  def row(values: Map[String, Any]): Row = Mockito.mock(classOf[Row], new Answer[AnyRef] {
    override def answer(inv: InvocationOnMock): AnyRef = {
      val name = if (inv.getArguments.nonEmpty) inv.getArgument[AnyRef](0).toString else ""
      inv.getMethod.getName match {
        case "isNull" => Boolean.box(values.get(name).forall(_ == null))
        case "getInt" => Integer.valueOf(values(name).asInstanceOf[Number].intValue())
        case "getString" => values(name).toString
        case "getMap" | "getList" | "getObject" => values(name).asInstanceOf[AnyRef]
        case _ => null
      }
    }
  })

  private def resultSet(rows: List[Row], applied: Boolean = true): ResultSet = Mockito.mock(classOf[ResultSet], new Answer[AnyRef] {
    override def answer(inv: InvocationOnMock): AnyRef = inv.getMethod.getName match {
      case "one" => rows.headOption.orNull
      case "all" => rows.asJava
      case "iterator" => rows.asJava.iterator()
      case "wasApplied" => Boolean.box(applied)
      case _ => null
    }
  })

  /**
    * In-memory stand-in for the Cassandra session. Prepared statements record their query and
    * bound arguments so that SELECTs are answered from the seeded tables and UPDATEs are recorded.
    */
  class FakeCassandra {
    /** (userid, activityid, batchid) -> (statusmap, optional_batches) on the CF enrolment row. */
    val statusRows = mutable.Map[(String, String, String), (java.util.Map[String, Integer], java.util.List[String])]()
    /** (userid, courseid) -> enrolment status. */
    val courseStatus = mutable.Map[(String, String), Int]()
    /** (courseid, batchid, userid, contentid) -> question scores as (questionId, score, maxScore). */
    val assessments = mutable.Map[(String, String, String, String), List[(String, Double, Double)]]()
    /** Applied UPDATE statements as (query, bound values). */
    val updates = ListBuffer[(String, Seq[AnyRef])]()

    private val bindings = new java.util.IdentityHashMap[AnyRef, (String, Seq[AnyRef])]()

    val session: Session = Mockito.mock(classOf[Session], new Answer[AnyRef] {
      override def answer(inv: InvocationOnMock): AnyRef = inv.getMethod.getName match {
        case "prepare" => prepare(inv.getArgument[String](0))
        case "execute" => execute(inv.getArgument[AnyRef](0))
        case _ => null
      }
    })

    def prepare(query: String): PreparedStatement = Mockito.mock(classOf[PreparedStatement], new Answer[AnyRef] {
      override def answer(inv: InvocationOnMock): AnyRef = inv.getMethod.getName match {
        case "getQueryString" => query
        case "bind" =>
          val bound = Mockito.mock(classOf[BoundStatement])
          bindings.put(bound, (query, inv.getArguments.toSeq))
          bound
        case _ => null
      }
    })

    private def execute(statement: AnyRef): ResultSet = {
      if (!bindings.containsKey(statement)) resultSet(Nil)
      else {
        val (query, args) = bindings.get(statement)
        if (query.startsWith("update")) {
          updates += ((query, args))
          resultSet(Nil, applied = true)
        } else resultSet(rowsFor(query, args.map(_.toString)))
      }
    }

    private def rowsFor(query: String, args: Seq[String]): List[Row] = {
      if (query.contains("statusmap")) {
        statusRows.get((args(0), args(1), args(2))).map { case (statusMap, optional) =>
          row(Map("statusmap" -> statusMap, "optional_batches" -> optional))
        }.toList
      } else if (query.contains("select status from")) {
        courseStatus.get((args(0), args(1))).map(s => row(Map("status" -> Integer.valueOf(s)))).toList
      } else if (query.contains("select question")) {
        assessments.get((args(0), args(1), args(2), args(3))).map { entries =>
          row(Map("question" -> questionList(entries)))
        }.toList
      } else Nil
    }

    private def questionList(entries: List[(String, Double, Double)]): java.util.List[AnyRef] = {
      val maps = entries.map { case (id, score, max) =>
        val m = new java.util.HashMap[String, AnyRef]()
        m.put("id", id)
        m.put("score", score.toString)
        m.put("max_score", max.toString)
        m
      }
      new java.util.ArrayList[AnyRef](maps.asJava)
    }
  }

  def cassandraUtil(fake: FakeCassandra): CassandraUtil = {
    val util = Mockito.mock(classOf[CassandraUtil])
    Mockito.when(util.session).thenReturn(fake.session)
    util
  }

  /**
    * Redis stand-in. Hierarchies are served by key (the hierarchy id), observable elements by "oe:<questionId>".
    * Every other key reads as empty; writes are accepted and verified via Mockito.
    */
  def dataCache(hierarchies: Map[String, java.util.Map[String, AnyRef]] = Map.empty,
                observableElements: Map[String, List[String]] = Map.empty): DataCache = {
    Mockito.mock(classOf[DataCache], new Answer[AnyRef] {
      override def answer(inv: InvocationOnMock): AnyRef = inv.getMethod.getName match {
        case "getWithRetry" =>
          val key = inv.getArgument[String](0)
          if (hierarchies.contains(key)) mutable.Map[String, AnyRef](hierarchies(key).asScala.toSeq: _*)
          else if (key.startsWith("oe:") && observableElements.contains(key.stripPrefix("oe:")))
            mutable.Map[String, AnyRef]("observableElementIds" -> new java.util.ArrayList[String](observableElements(key.stripPrefix("oe:")).asJava))
          else mutable.Map[String, AnyRef]()
        case "getKeyMembers" => new java.util.HashSet[String]()
        case _ => null
      }
    })
  }

  /** HTTP stand-in that records every POST (url, body) and answers 200. */
  class RecordingHttp {
    val posts = ListBuffer[(String, String)]()
    val util: HttpUtil = Mockito.mock(classOf[HttpUtil], new Answer[AnyRef] {
      override def answer(inv: InvocationOnMock): AnyRef = inv.getMethod.getName match {
        case "post" =>
          posts += ((inv.getArgument[String](0), inv.getArgument[String](1)))
          HTTPResponse(200, "{}")
        case _ => null
      }
    })
  }

  /** Sets a (possibly private) field on an object, searching superclasses. */
  def setField(target: AnyRef, name: String, value: Any): Unit = {
    var c: Class[_] = target.getClass
    while (c != null) {
      try {
        val field = c.getDeclaredField(name)
        field.setAccessible(true)
        field.set(target, value)
        return
      } catch {
        case _: NoSuchFieldException => c = c.getSuperclass
      }
    }
    throw new NoSuchFieldException(name)
  }
}
