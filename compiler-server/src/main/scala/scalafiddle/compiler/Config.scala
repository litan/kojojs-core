package scalafiddle.compiler

import java.util.Properties

import com.typesafe.config.ConfigFactory
import upickle.default._

import scala.collection.JavaConverters._
import scala.concurrent.duration._

case class Template(pre: String, post: String) {
  def fullSource(src: String) = pre + src + post
}

object Config {
  protected val config = ConfigFactory.load().getConfig("fiddle")

  val interface = config.getString("interface")
  val port      = config.getInt("port")
  val routerUrl = config.getString("routerUrl")
  val secret    = config.getString("secret")

  val libCache          = config.getString("libCache")
  val compilerCacheSize = config.getInt("compilerCacheSize")
  val warmUp            = config.getDuration("warmUp").toMillis.millis

  // read the generated version data
  protected val versionProps = new Properties()
  versionProps.load(getClass.getResourceAsStream("/version.properties"))

  val version            = versionProps.getProperty("version")
  val scalaVersion       = versionProps.getProperty("scalaVersion")
  val scalaMainVersion   = scalaVersion.split('.').take(2).mkString(".")
  // The label this compiler registers with, which the router matches to "// $ScalaVersion". It is the main
  // version, unless this compiler differs from the standard one (a patched scalac, say): "2.13-tr".
  val scalaLabel = sys.env.getOrElse("SCALAFIDDLE_COMPILER_LABEL", scalaMainVersion)
  val scalaJSVersion     = versionProps.getProperty("scalaJSVersion")
  val scalaJSMainVersion = scalaJSVersion.split('.').take(2).mkString(".")
  // in Scala.js 1.x the artifact suffix carries only the major version: page_sjs1_2.13
  val scalaJSMajorVersion = scalaJSVersion.split('.').head
  val aceVersion         = versionProps.getProperty("aceVersion")

}
