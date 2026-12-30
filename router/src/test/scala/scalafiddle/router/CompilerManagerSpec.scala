package scalafiddle.router

import org.apache.pekko.actor.{ActorRef, ActorSystem, Props}
import org.apache.pekko.testkit.{TestKit, TestProbe}
import org.scalatest.BeforeAndAfterAll
import org.scalatest.flatspec.AnyFlatSpecLike
import org.scalatest.matchers.should.Matchers

import java.util.concurrent.atomic.AtomicInteger

import scala.concurrent.duration._
import scalafiddle.shared._

/** What happens to requests when there are more of them than compilers. */
class CompilerManagerSpec
    extends TestKit(ActorSystem("manager"))
    with AnyFlatSpecLike
    with Matchers
    with BeforeAndAfterAll {

  override def afterAll(): Unit = TestKit.shutdownActorSystem(system)

  val busy = Left(CompilerManager.Busy)
  val done = CompilationResponse(Some("js"), Nil, "")

  def request(id: String) = CompilationRequest(id, "the source", "192.0.2.1", "fast")

  def newManager(maxWait: FiniteDuration = 10.seconds, maxQueue: Int = 10): ActorRef =
    system.actorOf(Props(new CompilerManager(maxWait, maxQueue)))

  def addCompiler(manager: ActorRef, id: String, ready: Boolean = true, version: String = "2.13"): TestProbe = {
    val compiler = TestProbe()
    manager ! RegisterCompiler(id, compiler.ref, version)
    compiler.expectMsgType[UpdateLibraries]
    if (ready) manager ! (id -> CompilerReady)
    compiler
  }

  "Requests" should "wait for a free compiler and be answered in order" in {
    val client      = TestProbe()
    implicit val me = client.ref
    val manager     = newManager()
    val compiler    = addCompiler(manager, "c")
    for (id <- Seq("1", "2", "3")) manager ! request(id)
    for (id <- Seq("1", "2", "3")) {
      compiler.expectMsgType[CompilationRequest].id shouldBe id
      compiler.expectNoMessage(100.millis) // one at a time
      manager ! ("c" -> done.copy(log = id))
      client.expectMsg(Right(done.copy(log = id)))
    }
  }

  they should "take turns between addresses, so that one can't keep the others out" in {
    val client      = TestProbe()
    implicit val me = client.ref
    val manager     = newManager()
    val a           = addCompiler(manager, "a")
    val b           = addCompiler(manager, "b")
    for (id <- Seq("1", "2", "3", "4")) manager ! request(id) // all from the same address, two are started
    a.expectMsgType[CompilationRequest]
    b.expectMsgType[CompilationRequest]
    manager ! request("other").copy(clientAddress = "192.0.2.2")
    manager ! ("a" -> done)
    a.expectMsgType[CompilationRequest].id shouldBe "other"
    manager ! ("b" -> done)
    b.expectMsgType[CompilationRequest].id shouldBe "3"
  }

  they should "get an answer when their compiler stops" in {
    val client      = TestProbe()
    implicit val me = client.ref
    val manager     = newManager()
    val compiler    = addCompiler(manager, "c")
    manager ! request("1")
    compiler.expectMsgType[CompilationRequest]
    manager ! UnregisterCompiler("c")
    client.expectMsg(Left("The compiler stopped, please try again"))
  }

  they should "wait for a compiler that is starting" in {
    val client      = TestProbe()
    implicit val me = client.ref
    val manager     = newManager()
    val compiler    = addCompiler(manager, "c", ready = false)
    manager ! request("1")
    compiler.expectNoMessage(100.millis)
    manager ! ("c" -> CompilerReady)
    compiler.expectMsgType[CompilationRequest].id shouldBe "1"
  }

  they should "be refused when they have waited too long, but not once they are being compiled" in {
    val client      = TestProbe()
    implicit val me = client.ref
    val manager     = newManager(maxWait = 1.second)
    val compiler    = addCompiler(manager, "c")
    manager ! request("1")
    manager ! request("2")
    compiler.expectMsgType[CompilationRequest].id shouldBe "1"
    client.expectMsg(5.seconds, busy)
    client.expectNoMessage(1.second)
    manager ! ("c" -> done)
    client.expectMsg(Right(done))
    compiler.expectNoMessage(200.millis) // 2 is forgotten
  }

  they should "be refused at once when too many are waiting" in {
    val client      = TestProbe()
    implicit val me = client.ref
    val manager     = newManager(maxQueue = 2)
    addCompiler(manager, "c")
    for (id <- Seq("1", "2", "3", "4")) manager ! request(id) // 1 is compiled, 2 and 3 wait
    client.expectMsg(300.millis, busy)
    client.expectNoMessage(200.millis)
  }

  they should "not be compiled after they are cancelled" in {
    val client      = TestProbe()
    implicit val me = client.ref
    val manager     = newManager()
    val compiler    = addCompiler(manager, "c")
    for (id <- Seq("1", "2", "3")) manager ! request(id)
    manager ! CancelCompilation("2")
    compiler.expectMsgType[CompilationRequest].id shouldBe "1"
    manager ! ("c" -> done)
    compiler.expectMsgType[CompilationRequest].id shouldBe "3"
  }

  they should "fail at once without compilers, for another Scala version or an unknown library" in {
    val client      = TestProbe()
    implicit val me = client.ref
    val manager     = newManager()
    manager ! request("1")
    client.expectMsg(Left("No compiler instance currently registered"))
    addCompiler(manager, "c")
    manager ! request("2").copy(source = "// $ScalaVersion 2.11")
    client.expectMsg(Left("No suitable compiler available"))
    manager ! request("3").copy(source = "// $FiddleDependency a %% b % 1")
    client.expectMsgType[Left[String, _]].value should include("not supported")
  }

  they should "wait for the compiler with their label, and those from 2.12 for 2.13" in {
    val client      = TestProbe()
    implicit val me = client.ref
    val manager     = newManager()
    val plain       = addCompiler(manager, "c")
    val turkish     = addCompiler(manager, "tr", ready = false, version = "2.13-tr")
    manager ! request("1").copy(source = "// $ScalaVersion 2.13-tr")
    plain.expectNoMessage(100.millis)
    manager ! request("2").copy(source = "// $ScalaVersion 2.12")
    plain.expectMsgType[CompilationRequest].id shouldBe "2"
    manager ! ("tr" -> CompilerReady)
    turkish.expectMsgType[CompilationRequest].id shouldBe "1"
  }

  "The list of libraries" should "be asked for until it comes, while the compilers and the programs wait" in {
    val client      = TestProbe()
    implicit val me = client.ref
    val library     = "a %% b % 1"
    val loads       = new AtomicInteger
    val manager = system.actorOf(Props(new CompilerManager(10.seconds, 10) {
      override def retryLibraries = 300.millis
      override def loadLibraries(uris: Map[String, String], defaults: Map[String, Seq[String]]) =
        if (loads.incrementAndGet() < 3) Map.empty else Map("2.13" -> Seq(ExtLib(library)))
    }))
    val compiler = TestProbe()
    manager ! RegisterCompiler("c", compiler.ref, "2.13")
    manager ! request("1").copy(source = s"// $$FiddleDependency $library")
    compiler.expectNoMessage(100.millis)
    compiler.expectMsg(UpdateLibraries(Seq(ExtLib(library))))
    client.expectNoMessage(100.millis)
    manager ! ("c" -> CompilerReady)
    compiler.expectMsgType[CompilationRequest].id shouldBe "1"
    loads.get shouldBe 3
  }

  it should "stay as it was when it can't be loaded again" in {
    val client      = TestProbe()
    implicit val me = client.ref
    val library     = "a %% b % 1"
    val loads       = new AtomicInteger
    val manager = system.actorOf(Props(new CompilerManager(10.seconds, 10) {
      override def loadLibraries(uris: Map[String, String], defaults: Map[String, Seq[String]]) =
        if (loads.incrementAndGet() == 1) Map("2.13" -> Seq(ExtLib(library))) else Map.empty
    }))
    val compiler = addCompiler(manager, "c")
    manager ! RefreshLibraries
    compiler.expectNoMessage(200.millis)
    loads.get shouldBe 2
    manager ! request("1").copy(source = s"// $$FiddleDependency $library")
    compiler.expectMsgType[CompilationRequest].id shouldBe "1"
  }

  "The log" should "say who and how much, but not hold the program" in {
    val text = CompilerManager.Job(request("1"), ActorRef.noSender, 0).describe
    text shouldBe "compile fast from 192.0.2.1, 10 characters"
  }
}
