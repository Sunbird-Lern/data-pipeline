package org.sunbird.job.domain.reader

import org.sunbird.job.util.JSONUtil

import scala.collection.JavaConverters._

abstract class JobRequest(val map: java.util.Map[String, Any], val partition: Int, val offset: Long) extends Serializable {

  def getMap(): java.util.Map[String, Any] = map

  def getJson(): String = JSONUtil.serialize(getMap())

  def mid(): String = read[String](keyPath = EventsPath.MID_PATH).orNull

  def kafkaKey(): String = mid()

  def read[T](keyPath: String): Option[T] = try {
    val parentMap = lastParentMap(map, keyPath)
    Option(parentMap.readChild.orNull.asInstanceOf[T])
  } catch {
    case ex: Exception =>
      None
  }

  def readOrDefault[T](keyPath: String, defaultValue: T): T = {
    read(keyPath).getOrElse(defaultValue)
  }

  def readOrDefaultAsScalaList(keyPath: String): List[Map[String, AnyRef]] = {
    read[Any](keyPath) match {
      case Some(l: java.util.List[_]) => l.asScala.toList.map(toScalaMap)
      case Some(l: Iterable[_]) => l.toList.map(toScalaMap)
      case _ => List()
    }
  }

  def readOrDefaultAsScalaMap(keyPath: String): Map[String, AnyRef] = toScalaMap(read[Any](keyPath).orNull)

  // The JSON mapper may produce either java or scala collections for nested values, accept both.
  private def toScalaMap(value: Any): Map[String, AnyRef] = value match {
    case m: java.util.Map[_, _] => m.asScala.map { case (k, v) => k.toString -> v.asInstanceOf[AnyRef] }.toMap
    case m: scala.collection.Map[_, _] => m.map { case (k, v) => k.toString -> v.asInstanceOf[AnyRef] }.toMap
    case _ => Map()
  }

  @throws[JobRequestReaderException]
  def mustReadValue[T](keyPath: String): T = {
    read(keyPath).getOrElse({
      val mid = read("mid")
      throw new JobRequestReaderException(s"keyPath is not available in the $mid ")
    })
  }

  override def toString: String = "JobRequest {map=" + map + "}"

  private def childOf(parent: Any, key: String): Any = parent match {
    case m: java.util.Map[_, _] => m.asInstanceOf[java.util.Map[String, Any]].get(key)
    case m: scala.collection.Map[_, _] => m.asInstanceOf[scala.collection.Map[String, Any]].getOrElse(key, null)
    case _ => null
  }

  private def lastParentMap(map: java.util.Map[String, Any], keyPath: String): ParentType = {
    try {
      val keys = keyPath.split("\\.")
      val lastIndex = keys.length - 1
      var parent: Any = map
      var i = 0
      while (i < lastIndex && parent != null) {
        parent = childOf(parent, keys(i))
        i += 1
      }
      parent match {
        case m: java.util.Map[_, _] => new ParentMap(m.asInstanceOf[java.util.Map[String, Any]], keys(lastIndex))
        case m: scala.collection.Map[_, _] => new ParentMap(m.asInstanceOf[scala.collection.Map[String, Any]].asJava, keys(lastIndex))
        case _ => null
      }
    } catch {
      case ex: Exception =>
        null
    }
  }
}

class JobRequestReaderException(val message: String) extends Exception(message) {}
