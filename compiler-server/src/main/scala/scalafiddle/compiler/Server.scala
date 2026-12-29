package scalafiddle.compiler

import org.apache.pekko.actor.{ActorSystem, Props}
import org.apache.pekko.stream.ActorMaterializer
import org.apache.pekko.util.Timeout
import org.slf4j.LoggerFactory

import scala.concurrent.duration._
import scala.language.postfixOps

object Server extends App {
  implicit val system       = ActorSystem()
  implicit val timeout      = Timeout(30.seconds)
  implicit val materializer = ActorMaterializer()
  implicit val ec           = system.dispatcher
  val log                   = LoggerFactory.getLogger(getClass)

  log.info(s"Scala Fiddle compiler ${Config.version}")

  val manager = system.actorOf(Props[Manager], "Manager")
}
