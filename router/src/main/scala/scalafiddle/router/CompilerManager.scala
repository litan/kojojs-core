package scalafiddle.router

import org.apache.pekko.actor._
import scalafiddle.shared._
import upickle.default._

import scala.collection.mutable
import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.duration._

case class RegisterCompiler(id: String, compilerService: ActorRef, scalaVersion: String)

case class UnregisterCompiler(id: String)

case class UpdateState(id: String, newState: CompilerState)

case class CancelCompilation(id: String)

case class CancelCompletion(id: String)

case object RefreshLibraries

case object CheckCompilers

case object CheckQueue

/**
  * Hands out requests to the compilers.
  *
  * @param maxWait how long a request may wait for a free compiler
  * @param maxQueue how many requests may wait
  */
class CompilerManager(maxWait: FiniteDuration, maxQueue: Int) extends Actor with ActorLogging {
  import CompilerManager._

  val compilers          = mutable.Map.empty[String, CompilerInfo]
  var compilerQueue      = mutable.Queue.empty[Job]
  val compilationPending = mutable.Map.empty[String, Job]
  var currentLibs        = Map.empty[String, Seq[ExtLib]]
  var compilerTimer      = context.system.scheduler.schedule(5.minute, 1.minute, context.self, CheckCompilers)
  var queueTimer         = context.system.scheduler.schedule(500.millis, 500.millis, context.self, CheckQueue)
  val dependencyRE       = """ *// \$FiddleDependency (.+)""".r
  val scalaVersionRE     = """ *// \$ScalaVersion (.+)""".r
  val defaultLibs: Map[String, String] =
    Config.defaultLibs.map { case (v, libs) => v -> libs.map(lib => s"// $$FiddleDependency $lib").mkString("\n", "\n", "\n") }

  def now = System.currentTimeMillis()

  override def preStart(): Unit = {
    super.preStart()
    // try to load libraries
    currentLibs = loadLibraries(Config.extLibs, Config.defaultLibs)
    if (missingLibs.nonEmpty) {
      // the web server that has the list may start later than the router
      context.system.scheduler.scheduleOnce(retryLibraries, context.self, RefreshLibraries)
    }
  }

  override def postStop(): Unit = {
    compilerTimer.cancel()
    queueTimer.cancel()
    super.postStop()
  }

  /** How long to wait before a list that could not be loaded is asked for again. */
  def retryLibraries: FiniteDuration = 5.seconds

  /** The Scala versions whose list has never been loaded. Their compilers get no programs until it is. */
  def missingLibs: Seq[String] = Config.scalaVersions.filterNot(currentLibs.contains)

  /** The libraries of each Scala version. A version whose list can't be loaded is left out. */
  def loadLibraries(libUris: Map[String, String], defaultLibs: Map[String, Seq[String]]): Map[String, Seq[ExtLib]] = {
    Config.scalaVersions.flatMap { version =>
      ((forLabel(libUris, version), forLabel(defaultLibs, version)) match {
        case (Some(uri), Some(versionLibs)) =>
          try {
            log.debug(s"Loading libraries from $uri")
            val data = if (uri.startsWith("file:")) {
              // load from file system
              scala.io.Source.fromFile(uri.drop(5), "UTF-8").mkString
            } else if (uri.startsWith("http")) {
              // load from internet
              System.setProperty(
                "http.agent",
                "Mozilla/5.0 (Windows NT 6.1; WOW64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/28.0.1500.29 Safari/537.36")
              scala.io.Source.fromURL(uri, "UTF-8").mkString
            } else {
              // load from resources
              scala.io.Source.fromInputStream(getClass.getResourceAsStream(uri), "UTF-8").mkString
            }
            val extLibs = read[Seq[String]](data)
            Some((extLibs ++ versionLibs).map(ExtLib(_)))
          } catch {
            case e: Throwable =>
              log.error(e, s"Unable to load libraries")
              None
          }
        case _ =>
          Some(Nil)
      }).map(version -> _)
    }.toMap
  }

  def extractLibs(source: String): (Set[ExtLib], Option[String]) = {
    val codeLines = source.replaceAll("\r", "").split('\n')
    val libs = codeLines.collect {
      case dependencyRE(dep) => ExtLib(dep)
    }.toSet
    val version = codeLines.collect {
      case scalaVersionRE(v) => v
    }.headOption
    (libs, version)
  }

  // Fiddles saved earlier carry "// $ScalaVersion 2.12". There is no 2.12 compiler after the 2.13
  // migration, so those are mapped to 2.13 to keep old links working (the Kojo API is source compatible).
  def compilerVersion(asked: Option[String]): String = asked.getOrElse(DefaultScalaVersion) match {
    case "2.12" => "2.13"
    case v      => v
  }

  def selectCompiler(req: CompilerRequest): Option[CompilerInfo] = {
    // extract libs from the source
    val (libs, scalaVersionOpt) = extractLibs(req.source)
    val scalaVersion            = compilerVersion(scalaVersionOpt)

    log.debug(s"Selecting compiler for Scala $scalaVersion and libs $libs")
    // check that all libs are supported
    val versionLibs = currentLibs.getOrElse(scalaVersion, Vector.empty)
    // log.debug(s"Libraries:\n$versionLibs")
    // without the list no compiler is ready, and the request waits
    if (!missingLibs.contains(scalaVersion))
      libs.foreach(lib => if (!versionLibs.contains(lib)) throw new IllegalArgumentException(s"Library $lib is not supported"))
    // select the best available compiler server based on:
    // 1) time of last activity
    // 2) set of libraries
    compilers.values.toSeq
      .filter(c => c.state == CompilerState.Ready && c.scalaVersion == scalaVersion)
      .sortBy(_.lastActivity)
      .zipWithIndex
      .sortBy(info => if (info._1.lastLibs == libs) -1 else info._2) // use index to ensure stable sort
      .headOption
      .map(_._1.copy(lastLibs = libs))
  }

  def updateCompilerState(id: String, newState: CompilerState): Unit = {
    if (compilers.contains(id)) {
      compilers.update(id, compilers(id).copy(state = newState, lastActivity = now))
    }
  }

  def compilerSeen(id: String): Unit = {
    if (compilers.contains(id)) {
      compilers.update(id, compilers(id).copy(lastSeen = now))
    }
  }

  /**
    * Gives waiting requests to free compilers. The address with the fewest running compilations goes first, so that one
    * eager visitor can't keep the others out, and then the oldest request. The rest keep waiting, see CheckQueue.
    */
  def processQueue(): Unit = {
    // looking for libraries in the source takes time, so only do it when there is a compiler to choose
    def canStart = compilers.isEmpty || compilers.values.exists(_.state == CompilerState.Ready)
    val waiting  = compilerQueue.toBuffer
    compilerQueue = mutable.Queue.empty
    while (waiting.nonEmpty && canStart) {
      val running = compilationPending.values.groupBy(_.req.clientAddress).map { case (address, jobs) => address -> jobs.size }
      val job     = waiting.minBy(job => (running.getOrElse(job.req.clientAddress, 0), job.added))
      waiting -= job
      startOrWait(job)
    }
    compilerQueue ++= waiting
    compilerQueue = compilerQueue.sortBy(_.added)
  }

  /** Forgets a compiler that is gone, and tells whoever was waiting for it. */
  private def removeCompiler(id: String): Unit = {
    compilers -= id
    compilationPending.remove(id).foreach(_.sender ! Left("The compiler stopped, please try again"))
  }

  private def startOrWait(job: Job): Unit = {
    try {
      selectCompiler(job.req) match {
        case Some(compilerInfo) =>
          // lastActivity is refreshed here too, otherwise it would keep the time of the previous
          // Ready state while the compiler is busy (the /status endpoint reports it)
          compilers.update(compilerInfo.id, compilerInfo.copy(state = CompilerState.Compiling, lastActivity = now))
          compilationPending += compilerInfo.id -> job.copy(started = now)
          // add default libs
          log.debug(s"Sending compiler request to ${compilerInfo.id}")
          compilerInfo.compilerService ! job.req.updated(src => src + forLabel(defaultLibs, compilerInfo.scalaVersion).getOrElse(""))
        case None if compilers.isEmpty =>
          // no compilers registered at this point
          log.error("No compiler instance currently registered")
          job.sender ! Left("No compiler instance currently registered")
        case None if compilers.values.exists(_.scalaVersion == compilerVersion(extractLibs(job.req.source)._2)) =>
          // all are busy or starting
          compilerQueue.enqueue(job)
        case None =>
          // no compiler available
          log.error("No suitable compiler available")
          job.sender ! Left("No suitable compiler available")
      }
    } catch {
      case e: Throwable =>
        log.error(e, s"Compilation failed")
        job.sender ! Left(e.getMessage)
    }
  }

  private def refuse(job: Job): Unit = {
    log.info(s"${job.describe}, refused after ${now - job.added} ms, ${compilerQueue.size} waiting")
    job.sender ! Left(Busy)
  }

  def receive = {
    case RegisterCompiler(id, compilerService, scalaVersion) =>
      compilers += id -> CompilerInfo(id,
                                      compilerService,
                                      scalaVersion,
                                      CompilerState.Initializing,
                                      now,
                                      "unknown",
                                      Set.empty,
                                      now)
      log.debug(s"Registered compiler $id for Scala $scalaVersion")
      // send current libraries. If they are missing the compiler gets them later, and is not ready until then
      if (!missingLibs.contains(scalaVersion))
        compilerService ! UpdateLibraries(currentLibs.getOrElse(scalaVersion, Nil))
      context.watch(compilerService)

    case UnregisterCompiler(id) =>
      compilers.get(id).foreach(info => context.unwatch(info.compilerService))
      removeCompiler(id)

    case Terminated(compilerService) =>
      // check if it still exist in the map
      compilers.find(_._2.compilerService == compilerService) match {
        case Some((id, info)) =>
          removeCompiler(id)
        case _ =>
      }

    case CompilerPing(id) =>
      compilerSeen(id)

    case UpdateState(id, newState) =>
      updateCompilerState(id, newState)

    case req: CompilerRequest =>
      val job = Job(req, sender(), now)
      if (compilerQueue.size >= maxQueue) refuse(job)
      else {
        compilerQueue.enqueue(job)
        processQueue()
      }

    case CheckQueue =>
      val (expired, waiting) = compilerQueue.partition(job => now - job.added > maxWait.toMillis)
      compilerQueue = waiting
      expired.foreach(refuse)

    case CancelCompilation(id) =>
      compilerQueue = compilerQueue.filterNot(_.req.id == id)

    case (id: String, CompilerReady) =>
      log.info(s"Compiler $id is now ready")
      updateCompilerState(id, CompilerState.Ready)
      processQueue()

    case (id: String, response: CompilerResponse) =>
      log.debug(s"Received compiler response from $id")
      updateCompilerState(id, CompilerState.Ready)
      compilationPending.get(id) match {
        case Some(job) =>
          compilationPending -= id
          log.info(s"${job.describe}, waited ${job.started - job.added} ms, took ${now - job.started} ms, ${outcome(response)}")
          job.sender ! Right(response)
        case None =>
          log.error(s"No compilation pending for compiler $id")
      }
      processQueue()

    case RefreshLibraries =>
      try {
        log.debug("Refreshing libraries")
        val newLibs = loadLibraries(Config.extLibs, Config.defaultLibs)
        // are there any changes? A list that can't be loaded now is kept as it was
        val changed = newLibs.filter { case (version, libs) => !currentLibs.get(version).contains(libs) }
        currentLibs ++= changed
        // inform the connected compilers
        for (comp <- compilers.values; libs <- changed.get(comp.scalaVersion)) comp.compilerService ! UpdateLibraries(libs)
        if (Config.scalaVersions.exists(version => !newLibs.contains(version))) {
          // try again soon
          context.system.scheduler.scheduleOnce(retryLibraries, context.self, RefreshLibraries)
        } else if (changed.nonEmpty) {
          // refresh again
          context.system.scheduler.scheduleOnce(Config.refreshLibraries, context.self, RefreshLibraries)
        }
      } catch {
        case e: Throwable =>
          log.error(s"Error while refreshing libraries", e)
      }

    case CheckCompilers =>
      compilers.foreach {
        case (id, compiler) =>
          if (now - compiler.lastSeen > 120 * 1000) {
            log.error(s"Compiler service $id not seen in ${(now - compiler.lastSeen) / 1000} seconds, terminating compiler")
            context.stop(compiler.compilerService)
          }
      }

    case GetStatus =>
      sender() ! RouterStatus(
        registered = compilers.size,
        ready = compilers.values.count(_.state == CompilerState.Ready),
        compiling = compilers.values.count(_.state == CompilerState.Compiling),
        initializing = compilers.values.count(_.state == CompilerState.Initializing),
        queued = compilerQueue.size,
        pending = compilationPending.size,
        compilers = compilers.values.toSeq.sortBy(_.id).map { c =>
          CompilerStatus(c.id, c.scalaVersion, c.state.toString, (now - c.lastActivity) / 1000, (now - c.lastSeen) / 1000)
        }
      )

    case other =>
      log.error(s"Received unknown message $other")
  }
}

object CompilerManager {
  def props = Props(new CompilerManager(Config.queueMaxWait, Config.queueMaxSize))

  val DefaultScalaVersion = "2.13"
  val Busy                = "All compilers are busy, please try again in a moment"

  /** A request, who to answer, and when it came and was given to a compiler. */
  case class Job(req: CompilerRequest, sender: ActorRef, added: Long, started: Long = 0) {

    /** For the log: who and how much, but not the program itself. */
    def describe: String = {
      val kind = req match {
        case c: CompilationRequest => s"compile ${c.opt}"
        case _: CompletionRequest  => "complete"
      }
      s"$kind from ${req.clientAddress}, ${req.source.length} characters"
    }
  }

  def outcome(response: CompilerResponse): String = response match {
    case CompilationResponse(None, _, _) => "with errors"
    case _                               => "ok"
  }

  /** The Scala version a label stands for: "2.13-tr" is Scala 2.13, with a patched compiler. */
  def baseVersion(label: String): String = label.takeWhile(_ != '-')

  /** What is configured per Scala version, for a label: its own entry, else the one of its base version. */
  def forLabel[A](byVersion: Map[String, A], label: String): Option[A] =
    byVersion.get(label).orElse(byVersion.get(baseVersion(label)))

  case class CompilerInfo(id: String,
                          compilerService: ActorRef,
                          scalaVersion: String,
                          state: CompilerState,
                          lastActivity: Long,
                          lastClient: String,
                          lastLibs: Set[ExtLib],
                          lastSeen: Long)

}
