package org.sunbird.job.cf.util

import org.slf4j.LoggerFactory
import org.sunbird.job.cache.DataCache

import scala.collection.JavaConverters._

object CFCacheUtil {
  private val logger = LoggerFactory.getLogger(getClass)

  case class CLNode(id: String, index: Int)
  case class CLStructure(id: String, index: Int, courseIds: List[String], levelExam: java.util.Map[String, AnyRef]) {
    val levelExamId: String = {
      if (levelExam != null) {
        val v = levelExam.getOrDefault("collectionId", "").asInstanceOf[String]
        if (v != null && v.nonEmpty) v else null
      } else null
    }
  }

  private def metaKey(cfId: String): String = s"cf:$cfId:meta"
  private def clKey(cfId: String, clId: String): String = s"cf:$cfId:cl:$clId"

  def writeStructureToCache(cache: DataCache, cfId: String, orderedCLs: List[CLNode], structures: Map[String, CLStructure], enrollmentType: String, cfEntranceExamId: Option[String] = None): Unit = {
    if (cache == null) return
    try {
      val mapper = new com.fasterxml.jackson.databind.ObjectMapper()
      
      // Write meta (including CF-level entrance exam)
      val metaData = Map(
        "enrollmentType" -> (if (enrollmentType == null) "" else enrollmentType),
        "clOrder" -> orderedCLs.map(_.id).mkString(","),
        "cfEntranceExamId" -> cfEntranceExamId.getOrElse(""),
        "version" -> java.time.Instant.now().toString
      )
      cache.setWithRetry(metaKey(cfId), mapper.writeValueAsString(metaData.asJava))
      
      // Write each CL
      orderedCLs.foreach { clNode =>
        structures.get(clNode.id).foreach { s =>
          val clData = Map(
            "index" -> s.index.toString,
            "courses" -> s.courseIds.mkString(","),
            "levelExamId" -> (if (s.levelExamId != null) s.levelExamId else "")
          )
          cache.setWithRetry(clKey(cfId, s.id), mapper.writeValueAsString(clData.asJava))
        }
      }
      logger.info(s"RedisStructureWrite cf=$cfId meta+${orderedCLs.size}CLs written cfEntranceExam=${cfEntranceExamId.getOrElse("none")}")
    } catch { case ex: Exception => logger.warn(s"Redis structure write failed cf=$cfId", ex) }
  }

  def readStructureFromCache(cache: DataCache, cfId: String): (List[CLNode], Map[String, CLStructure], String, Option[String]) = {
    if (cache == null) return null
    try {
      // Read meta
      val metaMap = cache.getWithRetry(metaKey(cfId))
      if (metaMap.isEmpty) return null
      
      val enrollmentType = metaMap.getOrElse("enrollmentType", "").toString
      val clOrderStr = metaMap.getOrElse("clOrder", "").toString
      val cfEntranceExamId = metaMap.get("cfEntranceExamId").map(_.toString).filter(_.nonEmpty)
      
      if (clOrderStr.isEmpty) return null
      
      val clIds = clOrderStr.split(",").toList.filter(_.nonEmpty)
      val nodes = scala.collection.mutable.ListBuffer[CLNode]()
      val structures = scala.collection.mutable.Map[String, CLStructure]()
      
      // Read each CL
      clIds.foreach { clId =>
        val clMap = cache.getWithRetry(clKey(cfId, clId))
        if (clMap.nonEmpty) {
          val index = clMap.getOrElse("index", "0").toString.toInt
          val coursesStr = clMap.getOrElse("courses", "").toString
          val courses = if (coursesStr.nonEmpty) coursesStr.split(",").toList else Nil
          val levelExamIdRaw = clMap.get("levelExamId").orElse(clMap.get("levelexamid")).map(_.toString).getOrElse("")
          
          val levelExam = if (levelExamIdRaw.nonEmpty) { 
            val m = new java.util.HashMap[String, AnyRef](); m.put("collectionId", levelExamIdRaw); m 
          } else null
          
          nodes += CLNode(clId, index)
          structures += (clId -> CLStructure(clId, index, courses, levelExam))
        }
      }
      
      (nodes.toList.sortBy(_.index), structures.toMap, enrollmentType, cfEntranceExamId)
    } catch { case ex: Exception => logger.warn(s"Redis structure read failed cf=$cfId", ex); null }
  }

  def extractCLsAndCourses(hierarchy: java.util.Map[String, AnyRef], hierarchyHelper: HierarchyHelper, leafCourseCategories: Set[String] = Set("course", "competency course")): (List[CLNode], Map[String, CLStructure]) = {
    val clList = scala.collection.mutable.ListBuffer[CLNode]()
    val structures = scala.collection.mutable.Map[String, CLStructure]()
    
    hierarchyHelper.getChildren(hierarchy).asScala.foreach { child =>
      val primaryCategory = child.getOrDefault("primaryCategory", "").asInstanceOf[String]
      
      if (primaryCategory.equalsIgnoreCase("Competency Level")) {
        val levelId = child.getOrDefault("identifier", "").asInstanceOf[String]
        if (levelId != null && levelId.nonEmpty) {
          val index = child.get("index") match {
            case d: java.lang.Double  => d.intValue()
            case i: java.lang.Integer => i.intValue()
            case _ => 0
          }
          
          val levelExam = if (child.containsKey("levelExam")) child.get("levelExam").asInstanceOf[java.util.Map[String, AnyRef]] else null
          
          val levelChildren = child.getOrDefault("children", java.util.Collections.emptyList()).asInstanceOf[java.util.List[java.util.Map[String, AnyRef]]]
          val courseIds = levelChildren.asScala
            .filter(c => leafCourseCategories.contains(c.getOrDefault("primaryCategory", "").asInstanceOf[String].trim.toLowerCase))
            .map(_.getOrDefault("identifier", "").asInstanceOf[String])
            .filter(id => id != null && id.nonEmpty)
            .toList

          val structure = CLStructure(levelId, index, courseIds, levelExam)
          structures += (levelId -> structure)
          clList += CLNode(levelId, index)
        }
      }
    }
    
    (clList.toList.sortBy(_.index), structures.toMap)
  }

  def extractCFEntranceExamId(hierarchy: java.util.Map[String, AnyRef], enrollmentType: String): Option[String] = {
    if (!enrollmentType.equalsIgnoreCase("Entrance Exam Based")) return None
    if (!hierarchy.containsKey("entranceExam")) return None

    val entranceExam = hierarchy.get("entranceExam").asInstanceOf[java.util.Map[String, AnyRef]]
    val entranceEnabled = entranceExam.getOrDefault("enabled", "").asInstanceOf[String].equalsIgnoreCase("Yes")
    val entranceExamId = entranceExam.getOrDefault("collectionId", "").asInstanceOf[String]

    if (entranceEnabled && entranceExamId.nonEmpty) {
      logger.info(s"CFCacheUtil: CF-level entrance exam found - collectionId=$entranceExamId")
      Some(entranceExamId)
    } else None
  }
}
