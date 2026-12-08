package org.sunbird.job.cf.util

import org.mockito.ArgumentMatchers.{any, anyString, eq => eqTo}
import org.mockito.Mockito._
import org.scalatest.{FlatSpec, Matchers}
import org.sunbird.job.util.{HTTPResponse, HttpUtil}

class EnrollmentApiUtilTest extends FlatSpec with Matchers {

  private val clEndpoint = "http://lms/private/v1/activity/enroll"
  private val courseEndpoint = "http://lms/private/v1/course/enroll"

  "generateBatchId" should "append the id to a plain base batch" in {
    EnrollmentApiUtil.generateBatchId("base", "c-1") should be("base:c-1")
  }

  it should "use only the part before the first colon when the base is already composite" in {
    EnrollmentApiUtil.generateBatchId("base:cf-1", "c-1") should be("base:c-1")
  }

  it should "return the id alone when there is no base batch" in {
    EnrollmentApiUtil.generateBatchId(null, "c-1") should be("c-1")
    EnrollmentApiUtil.generateBatchId("", "c-1") should be("c-1")
  }

  "buildEnrollRequest" should "send courseId for a course" in {
    val body = EnrollmentApiUtil.buildEnrollRequest("Course", "c-1", "base:c-1", List("u1", "u2"))

    body should include("\"courseId\":\"c-1\"")
    body should not include "activityType"
    body should include("\"batchId\":\"base:c-1\"")
    body should include("\"userIds\":[\"u1\",\"u2\"]")
    body should startWith("{\"request\":{")
  }

  it should "send activityId and activityType for a competency level" in {
    val body = EnrollmentApiUtil.buildEnrollRequest("Competency Level", "cl-1", "base:cl-1", List("u1"))

    body should include("\"activityId\":\"cl-1\"")
    body should include("\"activityType\":\"Competency Level\"")
    body should not include "courseId"
  }

  "enrollActivity" should "post course enrolments to the course endpoint" in {
    val http = mock(classOf[HttpUtil])
    when(http.post(anyString(), anyString(), any())).thenReturn(HTTPResponse(200, "{}"))

    EnrollmentApiUtil.enrollActivity(http, "Course", "c-1", "base:c-1", List("u1"), "test", clEndpoint, courseEndpoint)

    verify(http).post(eqTo(courseEndpoint), anyString(), any())
    verify(http, never()).post(eqTo(clEndpoint), anyString(), any())
  }

  it should "post competency level enrolments to the CL endpoint" in {
    val http = mock(classOf[HttpUtil])
    when(http.post(anyString(), anyString(), any())).thenReturn(HTTPResponse(200, "{}"))

    EnrollmentApiUtil.enrollActivity(http, "Competency Level", "cl-1", "base:cl-1", List("u1"), "test", clEndpoint, courseEndpoint)

    verify(http).post(eqTo(clEndpoint), anyString(), any())
    verify(http, never()).post(eqTo(courseEndpoint), anyString(), any())
  }

  it should "rethrow when the HTTP call fails" in {
    val http = mock(classOf[HttpUtil])
    when(http.post(anyString(), anyString(), any())).thenThrow(new RuntimeException("lms unavailable"))

    assertThrows[RuntimeException] {
      EnrollmentApiUtil.enrollActivity(http, "Course", "c-1", "base:c-1", List("u1"), "test", clEndpoint, courseEndpoint)
    }
  }
}
