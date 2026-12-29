package scalafiddle.compiler

import org.apache.pekko.actor.{Actor, ActorRef, ActorSystem, Props, Status}
import org.apache.pekko.stream.scaladsl.{Keep, Sink, Source}
import org.scalatest.BeforeAndAfterAll
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import scala.concurrent.Await
import scala.concurrent.duration._

class ActorFlowSpec extends AnyWordSpec with Matchers with BeforeAndAfterAll {
  implicit val system: ActorSystem = ActorSystem("ActorFlowSpec")

  override def afterAll(): Unit = Await.result(system.terminate(), 10.seconds)

  // answers each message, and stops at "stop" as CompileActor does
  class Echo(out: ActorRef) extends Actor {
    def receive = {
      case "stop" => context.stop(self)
      case msg    => out ! msg
    }
    override def postStop(): Unit = out ! Status.Success(())
  }

  "A connection" should {
    "be closed in both directions when its actor stops" in {
      val flow = ActorFlow.actorRef[String, String](out => Props(new Echo(out)))
      // the input never ends by itself, like the connection to the router
      val ((_, inputClosed), output) = Source(List("a", "b", "stop"))
        .concatMat(Source.maybe[String])(Keep.right)
        .watchTermination()(Keep.both)
        .via(flow)
        .toMat(Sink.seq)(Keep.both)
        .run()
      Await.result(output, 5.seconds) shouldBe Seq("a", "b")
      Await.ready(inputClosed, 5.seconds).isCompleted shouldBe true
    }
  }
}
