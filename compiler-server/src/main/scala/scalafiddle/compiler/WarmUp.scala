package scalafiddle.compiler

import org.slf4j.LoggerFactory

import scala.concurrent.duration._
import scala.io.Source
import scala.util.control.NonFatal

/**
  * Compiles a small program repeatedly in a newly started compiler, so that the first users need not wait for the JVM to get up to speed.
  */
object WarmUp {
  private val log = LoggerFactory.getLogger(getClass)

  /** Starts no new round after the time limit. A failure is logged and otherwise ignored: a cold compiler is better than none. */
  def run(libraryManager: LibraryManager, limit: FiniteDuration): Unit = {
    val deadline = limit.fromNow
    var times    = Vector.empty[Long]
    try {
      lazy val program = {
        val in = Source.fromInputStream(getClass.getResourceAsStream("/warmup.scala.txt"), "UTF-8")
        // The router adds its default libraries to every program. They are among those it sent here, and the only ones unless it is given more.
        try in.mkString + libraryManager.depLibs.map(lib => s"// $$FiddleDependency $lib").mkString("\n", "\n", "\n")
        finally in.close()
      }
      while (deadline.hasTimeLeft()) {
        val start         = System.nanoTime()
        val compiler      = new Compiler(libraryManager, program)
        val (errors, res) = compiler.compile()
        if (res.isEmpty) throw new IllegalArgumentException(s"The program does not compile: $errors")
        try res.foreach(compiler.fastOpt)
        catch { case NonFatal(e) => throw new IllegalArgumentException(s"The program does not link: ${compiler.getLog.mkString("; ")}", e) }
        times :+= (System.nanoTime() - start) / 1000000L
      }
      if (times.nonEmpty)
        log.info(s"Warmed up with ${times.size} compilations, the first in ${times.head} ms and the last in ${times.last} ms")
    } catch {
      case NonFatal(e) => log.warn(s"Could not warm up after ${times.size} compilations", e)
    }
  }
}
