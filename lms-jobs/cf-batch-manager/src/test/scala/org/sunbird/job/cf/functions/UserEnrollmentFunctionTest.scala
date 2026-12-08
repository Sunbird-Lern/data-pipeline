package org.sunbird.job.cf.functions

import com.fasterxml.jackson.databind.ObjectMapper
import org.apache.flink.streaming.api.functions.ProcessFunction
import org.scalatest.{FlatSpec, Matchers}
import org.scalatestplus.mockito.MockitoSugar
import org.mockito.Mockito.{mock => _, _}
import org.sunbird.job.Metrics
import org.sunbird.job.cache.DataCache
import org.sunbird.job.cf.CfTestSupport
import org.sunbird.job.cf.CfTestSupport.{FakeCassandra, RecordingHttp, cassandraUtil, course, dataCache, entranceExam, framework, level, setField}
import org.sunbird.job.cf.domain.Event
import org.sunbird.job.cf.util.HierarchyHelper

import scala.collection.JavaConverters._

/**
  * Enrolment rules of the user enrolment function. Redis, Cassandra and the LMS HTTP calls are
  * faked; the assertions are on the enrol calls the function makes, in order.
  */
class UserEnrollmentFunctionTest extends FlatSpec with Matchers with MockitoSugar {

  private val config = CfTestSupport.config()
  private val mapper = new ObjectMapper()
  private val clEndpoint = config.lmsBasePath + config.clEnrollRoute
  private val courseEndpoint = config.lmsBasePath + config.courseEnrollRoute

  /** One enrol call as sent to the LMS. */
  private case class Enrol(activityType: String, id: String, batchId: String, users: List[String])

  private def clEnrol(id: String, users: String*): Enrol = Enrol("Competency Level", id, s"base:$id", users.toList)
  private def courseEnrol(id: String, users: String*): Enrol = Enrol("Course", id, s"base:$id", users.toList)

  private def enrolments(http: RecordingHttp): List[Enrol] = http.posts.toList.collect {
    case (url, body) if url == clEndpoint || url == courseEndpoint =>
      val request = mapper.readTree(body).get("request")
      val users = request.get("userIds").elements().asScala.map(_.asText()).toList
      val batchId = request.get("batchId").asText()
      if (url == clEndpoint) Enrol("Competency Level", request.get("activityId").asText(), batchId, users)
      else Enrol("Course", request.get("courseId").asText(), batchId, users)
  }

  private def jsonUsers(users: Seq[String]): String = users.map(u => "\"" + u + "\"").mkString("[", ",", "]")

  private def initialEvent(users: String*): Event = CfTestSupport.event(
    s"""{"activityId":"cf-1","activityType":"Competency Framework","batchId":"base","userIds":${jsonUsers(users)}}""")

  private def completionEvent(courseId: String, users: String*): Event = CfTestSupport.event(
    s"""{"activityId":"cf-1","courseId":"$courseId","activityType":"Competency Framework","batchId":"base","userIds":${jsonUsers(users)}}""")

  private def build(cassandra: FakeCassandra, cache: DataCache, http: RecordingHttp): UserEnrollmentFunction = {
    val fn = new UserEnrollmentFunction(config)
    val util = cassandraUtil(cassandra)
    setField(fn, "cassandraUtil", util)
    setField(fn, "hierarchyHelper", new HierarchyHelper(util, config.dbKeyspace, config.dbTable))
    setField(fn, "hierarchyCache", cache)
    setField(fn, "httpUtil", http.util)
    setField(fn, "objectMapper", new ObjectMapper())
    val cfTable = s"${config.sbCollectionKeyspace}.${config.sbCollectionTable}"
    val assessmentTable = s"${config.assessmentAggKeyspace}.${config.assessmentAggTable}"
    setField(fn, "cfStatusMapPs", cassandra.prepare(s"select statusmap, optional_batches from $cfTable where userid=? and activityid=? and activitytype='Competency Framework' and batchid=?"))
    setField(fn, "userCourseStatusPs", cassandra.prepare(s"select status from ${config.userEnrollKeyspace}.${config.userEnrollTable} where userid=? and courseid=?"))
    setField(fn, "updateOptionalPs", cassandra.prepare(s"update $cfTable set optional_batches=? where userid=? and activityid=? and activitytype='Competency Framework' and batchid=? IF EXISTS"))
    setField(fn, "updateOptionalClPs", cassandra.prepare(s"update $cfTable set optional_batches=? where userid=? and activityid=? and activitytype='Competency Level' and batchid=? IF EXISTS"))
    setField(fn, "assessmentQuestionPs", cassandra.prepare(s"select question, last_attempted_on, updated_on, attempt_id from $assessmentTable where course_id=? and batch_id=? and user_id=? and content_id=?"))
    setField(fn, "assessmentContentListPs", cassandra.prepare(s"select content_id from $assessmentTable where course_id=? and batch_id=? and user_id=?"))
    fn
  }

  private def process(fn: UserEnrollmentFunction, event: Event): Metrics = {
    val metrics = mock[Metrics]
    fn.processElement(event, mock[ProcessFunction[Event, Event]#Context], metrics)
    verify(metrics, never()).incCounter(config.failedEventCount)
    metrics
  }

  // ---- Full enrolment -------------------------------------------------------

  "Full Enrollment" should "enrol all users in the first CL and its first course" in {
    val http = new RecordingHttp
    val cache = dataCache(hierarchies = Map("cf-1" -> framework("Full Enrollment", List(
      level("cl-1", 1, List(course("c-1"), course("c-2")), levelExam = Some("exam-1")),
      level("cl-2", 2, List(course("c-3")))
    ))))

    process(build(new FakeCassandra, cache, http), initialEvent("u1", "u2"))

    enrolments(http) should be(List(clEnrol("cl-1", "u1", "u2"), courseEnrol("c-1", "u1", "u2")))
  }

  // ---- Progress based: optional courses -------------------------------------

  private val progressBasedTwoCourses = framework("Progress Based", List(
    level("cl-1", 1, List(course("c-1"), course("c-2")), levelExam = Some("exam-1")),
    level("cl-2", 2, List(course("c-3")), levelExam = Some("exam-2"))
  ))

  "Progress Based initial enrolment" should "enrol a completed course as optional in parallel and start with the first mandatory course" in {
    val cassandra = new FakeCassandra
    cassandra.courseStatus.put(("u1", "c-2"), 2)
    val http = new RecordingHttp

    process(build(cassandra, dataCache(hierarchies = Map("cf-1" -> progressBasedTwoCourses)), http), initialEvent("u1", "u2"))

    enrolments(http) should be(List(
      clEnrol("cl-1", "u1", "u2"),
      courseEnrol("c-2", "u1"),
      courseEnrol("c-1", "u1", "u2")
    ))
  }

  it should "persist the optional course against the competency level" in {
    val cassandra = new FakeCassandra
    cassandra.courseStatus.put(("u1", "c-2"), 2)

    process(build(cassandra, dataCache(hierarchies = Map("cf-1" -> progressBasedTwoCourses)), new RecordingHttp), initialEvent("u1", "u2"))

    cassandra.updates.exists { case (query, args) =>
      query.contains("activitytype='Competency Level'") &&
        args.head.asInstanceOf[java.util.List[String]].asScala.contains("base:c-2")
    } should be(true)
  }

  it should "send the level exam straight after the courses when every course is optional" in {
    val cassandra = new FakeCassandra
    cassandra.courseStatus.put(("u1", "c-1"), 2)
    cassandra.courseStatus.put(("u1", "c-2"), 2)
    val http = new RecordingHttp

    process(build(cassandra, dataCache(hierarchies = Map("cf-1" -> progressBasedTwoCourses)), http), initialEvent("u1"))

    enrolments(http) should be(List(
      clEnrol("cl-1", "u1"),
      courseEnrol("c-1", "u1"),
      courseEnrol("c-2", "u1"),
      courseEnrol("exam-1", "u1")
    ))
  }

  "Progress Based progression" should "skip an optional course and enrol the next mandatory course in the same CL" in {
    val cassandra = new FakeCassandra
    // The optional course is persisted on the CF enrolment row, as the progression path reads it from there.
    cassandra.statusRows.put(("u1", "cf-1", "base"), (new java.util.HashMap[String, Integer](), List("base:c-2").asJava))
    val http = new RecordingHttp
    val hierarchy = framework("Progress Based", List(
      level("cl-1", 1, List(course("c-1"), course("c-2"), course("c-3")))
    ))

    process(build(cassandra, dataCache(hierarchies = Map("cf-1" -> hierarchy)), http), completionEvent("c-1", "u1"))

    enrolments(http) should be(List(courseEnrol("c-3", "u1")))
  }

  // ---- Entrance exam based: placement by assessment result ------------------

  private val entranceHierarchies = Map(
    "entrance-1" -> entranceExam("entrance-1", List("q-content-1"))
  )
  private val entranceObservables = Map("qA" -> List("oe-1"))

  private def entranceCassandra(passingUsers: Seq[String], failingUsers: Seq[String]): FakeCassandra = {
    val cassandra = new FakeCassandra
    passingUsers.foreach(u => cassandra.assessments.put(("entrance-1", "base:entrance-1", u, "q-content-1"), List(("qA", 1.0, 1.0))))
    failingUsers.foreach(u => cassandra.assessments.put(("entrance-1", "base:entrance-1", u, "q-content-1"), List(("qA", 0.0, 1.0))))
    cassandra
  }

  "Entrance Exam Based initial enrolment" should "enrol all users in the CF entrance exam only" in {
    val http = new RecordingHttp
    val hierarchy = framework("Entrance Exam Based", List(level("cl-1", 1, List(course("c-1")))), entranceExam = Some("entrance-1"))

    process(build(new FakeCassandra, dataCache(hierarchies = Map("cf-1" -> hierarchy)), http), initialEvent("u1", "u2"))

    enrolments(http) should be(List(courseEnrol("entrance-1", "u1", "u2")))
  }

  "Entrance Exam Based completion" should "place a user who masters all OEs of a CL's only course at the level exam and keep others on the mandatory course" in {
    val http = new RecordingHttp
    val hierarchy = framework("Entrance Exam Based", List(
      level("cl-1", 1, List(course("c-1", oes = List("oe-1"))), levelExam = Some("exam-1"))
    ), entranceExam = Some("entrance-1"))
    val cache = dataCache(
      hierarchies = Map("cf-1" -> hierarchy) ++ entranceHierarchies,
      observableElements = entranceObservables)

    process(build(entranceCassandra(passingUsers = Seq("u1"), failingUsers = Seq("u2")), cache, http),
      completionEvent("entrance-1", "u1", "u2"))

    enrolments(http) should be(List(
      clEnrol("cl-1", "u1"),
      courseEnrol("c-1", "u1"),
      courseEnrol("exam-1", "u1"),
      clEnrol("cl-1", "u2"),
      courseEnrol("c-1", "u2")
    ))
  }

  it should "skip a CL whose courses are all optional and has no level exam, then enrol the next CL sequentially" in {
    val http = new RecordingHttp
    val hierarchy = framework("Entrance Exam Based", List(
      level("cl-1", 1, List(course("c-1", oes = List("oe-1")))),
      level("cl-2", 2, List(course("c-3")))
    ), entranceExam = Some("entrance-1"))
    val cache = dataCache(
      hierarchies = Map("cf-1" -> hierarchy) ++ entranceHierarchies,
      observableElements = entranceObservables)

    process(build(entranceCassandra(passingUsers = Seq("u1"), failingUsers = Nil), cache, http),
      completionEvent("entrance-1", "u1"))

    enrolments(http) should be(List(
      clEnrol("cl-1", "u1"),
      courseEnrol("c-1", "u1"),
      clEnrol("cl-2", "u1"),
      courseEnrol("c-3", "u1")
    ))
  }

  it should "enrol nothing when the entrance exam is not the CF's configured entrance exam" in {
    val http = new RecordingHttp
    val hierarchy = framework("Entrance Exam Based", List(level("cl-1", 1, List(course("c-1")))), entranceExam = Some("entrance-1"))

    process(build(new FakeCassandra, dataCache(hierarchies = Map("cf-1" -> hierarchy)), http), completionEvent("some-other-course", "u1"))

    enrolments(http) should be(Nil)
  }
}
