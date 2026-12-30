package scalafiddle.client

import java.util.UUID

import org.scalajs.dom
import org.scalajs.dom.ext.Ajax
import org.scalajs.dom.raw._

import scala.async.Async.{async, await}
import scala.concurrent.{Future, Promise}
import scala.scalajs.concurrent.JSExecutionContext.Implicits.queue
import scala.scalajs.js
import scala.scalajs.js.annotation.{JSExport, JSExportTopLevel, JSGlobal}
import scala.scalajs.js.timers.{SetIntervalHandle, SetTimeoutHandle}
import scala.scalajs.js.typedarray.Uint8Array
import java.nio.charset.StandardCharsets
import scalafiddle.shared.{CompilationResponse, CompletionResponse, EditorAnnotation}

@JSGlobal("Zlib.Gzip")
@js.native
class Gzip(data: js.Array[Byte]) extends js.Object {
  def compress(): Uint8Array = js.native
}

@JSGlobal("sha1")
@js.native
object SHA1 extends js.Object {
  def apply(s: String): String = js.native
}

case class SourceFile(name: String,
                      code: String,
                      prefix: List[String] = Nil,
                      postfix: List[String] = Nil,
                      indent: Int = 0,
                      fiddleId: Option[String] = None,
                      id: String = UUID.randomUUID().toString)

@js.native
trait EditorAnnotationJS extends js.Object {
  val row: Int
  val col: Int
  val text: js.Array[String]
  val tpe: String
}

@js.native
trait CompilationResponseJS extends js.Object {
  val jsCode: js.Array[String]
  val annotations: js.Array[EditorAnnotationJS]
  val log: String
}

@js.native
trait CompletionResponseJS extends js.Object {
  val completions: js.Array[js.Array[String]]
}

class Client(editURL: String) {
  implicit val RedLogger = scalafiddle.client.Client.RedLogger
  var sourceFiles        = Seq(SourceFile("ScalaFiddle.scala", ""))
  var currentSource      = sourceFiles.head.id

  def currentSourceFile = sourceFiles.find(_.id == currentSource).get

  val runIcon           = dom.document.getElementById("run-icon").asInstanceOf[HTMLElement]
  val resetIcon         = dom.document.getElementById("reset-icon").asInstanceOf[HTMLElement]
  val stopIcon          = dom.document.getElementById("stop-icon").asInstanceOf[HTMLElement]
  def codeFrame         = dom.document.getElementById("codeframe").asInstanceOf[HTMLIFrameElement]
  val fiddleSelectorDiv = dom.document.getElementById("fiddleSelectorDiv").asInstanceOf[HTMLElement]
  val fiddleSelector    = dom.document.getElementById("fiddleSelector").asInstanceOf[HTMLSelectElement]
  val editLink          = dom.document.getElementById("editLink").asInstanceOf[HTMLElement]

  editLink.onclick = editClicked _

  def editClicked(e: MouseEvent): Unit = {
    val link = editURL + s"?zrc=${encodeSource(reconstructSource(editor.code, currentSourceFile))}"
    dom.window.open(link, target = "_blank")
    e.stopPropagation()
  }

  // Every run and every stop gets a number. What belongs to an earlier one is ignored when it comes: an answer from
  // the server, or a program that was about to start.
  private var turn = 0

  private def nextTurn(): Int = {
    turn += 1
    // after the first run, which may have a stored result, the source is always sent
    if (turn > 1) Client.initializing = false
    turn
  }

  def exec(s: String, myTurn: Int): Unit = {
    Client.clear()

    showStatus("RUNNING")
    js.timers.setTimeout(20) {
      if (myTurn == turn) Client.sendFrameCmd("code", s)
    }
  }

  val editor: Editor = new Editor(
    Seq(
      ("Compile", "Enter", () => fastOpt()),
      ("FullOptimize", "Shift-Enter", () => fullOpt()),
      ("Complete", "Space", () => editor.complete()),
      ("Parse", "Alt-Enter", parseFull _)
    ),
    complete _,
    RedLogger
  )

  // the button is not there when the page is embedded with hideButtons=run
  private def showRunning(running: Boolean): Unit =
    if (runIcon != null) {
      if (running) runIcon.classList.add("active") else runIcon.classList.remove("active")
    }

  def beginCompilation(): Future[Unit] = {
    showRunning(true)
    replaceFrame("COMPILING")
  }

  /** Stops the program, and a compilation that is going on. The code in the editor stays. */
  def stop(): Unit = {
    nextTurn()
    showRunning(false)
    replaceFrame("Stopped")
  }

  private def replaceFrame(status: String): Future[Unit] = {
    // Fully clear the code iframe by replacing it. If it were reloaded, the end of an earlier load could be taken
    // for this one, and the program would be sent to a frame that is about to go away.
    val p     = Promise[Unit]
    val old   = codeFrame
    val fresh = old.cloneNode(false).asInstanceOf[HTMLIFrameElement]
    fresh.onload = (e: Event) => {
      showStatus(status)
      p.trySuccess(())
    }
    old.parentNode.replaceChild(fresh, old)
    p.future
  }

  def endCompilation(): Unit = {
    showRunning(false)
    showStatus("RESULT")
    editor.focus()
  }

  def showError(errStr: String): Unit = {
    Client.clear()
    showStatus("Errors")
    // the frame shows it as HTML, and messages from the compiler are full of types like `List[<error>]`
    val text = errStr.replace("&", "&amp;").replace("<", "&lt;")
    Client.printOutput(Client.tag("pre")(text, Map("class" -> "error")))
  }

  def reconstructSource(source: String, srcFile: SourceFile): String = {
    val indented = source.split("\n").map(l => (" " * srcFile.indent) + l).map(_ + "\n").mkString
    // use map instead of mkString to prevent an empty list from generating a single line
    srcFile.prefix.map(_ + "\n").mkString + indented + "\n" + srcFile.postfix.map(_ + "\n").mkString
  }

  def encodeSource(source: String): String = {
    import com.github.marklister.base64.Base64._
    import js.JSConverters._

    implicit def scheme: B64Scheme = base64Url
    val fullSource                 = source.getBytes(StandardCharsets.UTF_8)
    val compressedBuffer           = new Gzip(fullSource.toJSArray).compress()
    val compressedSource           = new Array[Byte](compressedBuffer.length)
    var i                          = 0
    while (i < compressedBuffer.length) {
      compressedSource(i) = compressedBuffer.get(i).toByte
      i += 1
    }
    Encoder(compressedSource).toBase64
  }

  def readCompilationResponse(jsonStr: String): CompilationResponse = {
    val r = js.JSON.parse(jsonStr).asInstanceOf[CompilationResponseJS]
    CompilationResponse(
      if (r.jsCode.isEmpty) None else Some(r.jsCode(0)),
      r.annotations.map { a =>
        EditorAnnotation(a.row, a.col, a.text.toSeq, a.tpe)
      }.toSeq,
      r.log
    )
  }

  def readCompletionResponse(jsonStr: String): CompletionResponse = {
    val r = js.JSON.parse(jsonStr).asInstanceOf[CompletionResponseJS]
    CompletionResponse(
      r.completions.map(c => (c(0), c(1))).toList
    )
  }

  def compileServer(code: String, opt: String): Future[CompilationResponse] = {
    val fullSource = reconstructSource(code, currentSourceFile)

    val compResp: Future[Option[CompilationResponse]] = if (Client.initializing) {
      // first try loading the compilation result using SHA1 hash code only
      val sha1 = SHA1(fullSource).toUpperCase
      Ajax
        .get(
          url = s"compileResult?opt=$opt&sourceSHA1=$sha1"
        )
        .map { res =>
          Some(readCompilationResponse(res.responseText))
        } recover {
        case _: dom.ext.AjaxException =>
          None
      }
    } else Future.successful(None)
    compResp.flatMap {
      case Some(r) =>
        Future.successful(r)
      case None =>
        // post actual source code and get compilation result
        Ajax
          .post(
            url = s"compile?opt=$opt",
            data = fullSource
          )
          .map { res =>
            readCompilationResponse(res.responseText)
          }
    }
  }

  def performCompile(opt: String): Future[Unit] = {
    val myTurn               = nextTurn()
    val cleared              = beginCompilation()
    val pendingCompileResult = compileServer(editor.code, opt)
    for {
      _         <- cleared // the result is shown in the new frame, so wait until it can receive it
      jsCodeOpt <- processCompilationResponse(pendingCompileResult, myTurn)
    } yield {
      jsCodeOpt.foreach(exec(_, myTurn))
    }
  }

  def fullOpt(): Future[Unit] = performCompile("full")

  def fastOpt(): Future[Unit] = performCompile("fast")

  def parseFull() = {
    Client.clear()
    Client.printOutput(Client.tag("h2")("Full source code"))
    Client.printOutput(
      Client.tag("pre")(reconstructSource(editor.code, currentSourceFile).replace("&", "&amp;") replace ("<", "&lt;")))
  }

  // attach handlers to icons
  if (runIcon != null) {
    runIcon.onclick = (e: MouseEvent) => {
      if (e.shiftKey)
        fullOpt()
      else
        fastOpt()
    }
  }

  if (resetIcon != null) {
    resetIcon.onclick = (e: MouseEvent) => {
      // Init: back to the original, and the user's changes are kept. My changes: back to them.
      val code = editor.code
      originals.get(currentSource).foreach { original =>
        if (code != original) {
          changes += currentSource -> code
          editor.replaceCode(original)
        } else changes.get(currentSource).foreach(editor.replaceCode)
        editor.setAnnotations(Nil) // they belong to the other text
      }
      stop()
      editor.focus()
    }
    editor.onChange(() => updateResetButton())
  }

  if (stopIcon != null) {
    stopIcon.onclick = (e: MouseEvent) => {
      stop()
      editor.focus()
    }
  }

  fiddleSelector.onchange = (e: Event) => {
    val sel = fiddleSelector.options(fiddleSelector.selectedIndex).value
    dom.console.log(s"Fiddle selected $sel")
    updateSource(editor.code)
    selectSource(sel)
  }

  // The programs as they were on the page, and what the user had made of them at the latest Init, by the id of the source
  private var originals = Map.empty[String, String]
  private var changes   = Map.empty[String, String]

  /** The button brings back the changes while the original is shown, and there are any. */
  private def updateResetButton(): Unit =
    if (resetIcon != null) {
      val bringBack = changes.contains(currentSource) && originals.get(currentSource).contains(editor.code)
      resetIcon.querySelector(".button").textContent = if (bringBack) "My changes" else "Init"
      resetIcon.title =
        if (bringBack) "Stop, and bring back your changes" else "Stop, and go back to the original program. Your changes are kept"
    }

  def showStatus(status: String) = {
    Client.sendFrameCmd("label", status)
  }

  val fiddleStart = """\s*// \$FiddleStart\s*$""".r
  val fiddleEnd   = """\s*// \$FiddleEnd\s*$""".r

  // separate source code into pre,main,post blocks
  def extractCode(src: SourceFile): SourceFile = {
    val lines = src.code.split('\n')
    val (pre, main, post) = lines.foldLeft((List.empty[String], List.empty[String], List.empty[String])) {
      case ((preList, mainList, postList), line) =>
        line match {
          case fiddleStart() =>
            (line :: mainList ::: preList, Nil, Nil)
          case fiddleEnd() =>
            (preList, mainList, line :: postList)
          case l if postList.nonEmpty =>
            (preList, mainList, line :: postList)
          case _ =>
            (preList, line :: mainList, postList)
        }
    }
    // remove indentation from main part
    val indent = main.filter(_.nonEmpty).map(_.takeWhile(_ == ' ').length) match {
      case l if l.nonEmpty => l.min
      case _               => 0
    }
    src.copy(code = main.reverse.map(_.drop(indent)).mkString("", "\n", "\n"),
             prefix = pre.reverse,
             postfix = post.reverse,
             indent = indent)
  }

  def setSources(sources: Seq[SourceFile]): Unit = {
    sourceFiles = sources.map(extractCode)
    fiddleSelector.innerHTML = sourceFiles
      .map { source =>
        Client.tag("option")(source.name, Map("value" -> source.id))
      }
      .mkString("")
    if (sourceFiles.size > 1) {
      fiddleSelectorDiv.style.display = "inherit"
    } else {
      fiddleSelectorDiv.style.display = "none"
    }
    selectSource(sourceFiles.head.id)
  }

  def selectSource(id: String): Unit = {
    sourceFiles.find(_.id == id).foreach { src =>
      currentSource = src.id
      editor.sess.setValue(src.code)
      if (!originals.contains(src.id)) originals += src.id -> editor.code
      updateResetButton()
    /*
      editLink.href = src.fiddleId match {
        case Some(fiddleId) => editURL + "sf/" + fiddleId
        case None           => editURL + s"?zrc=${encodeSource(reconstructSource(editor.code, currentSourceFile))}"
      }
     */
    }
  }

  def updateSource(code: String): Unit = {
    sourceFiles = sourceFiles.collect {
      case sf: SourceFile if sf.id == currentSource => sf.copy(code = code)
      case sf                                       => sf
    }
  }

  def processCompilationResponse(res: Future[CompilationResponse], myTurn: Int): Future[Option[String]] = {
    res
      .map {
        case _ if myTurn != turn => None
        case response =>
          endCompilation()
          val prefixLines = currentSourceFile.prefix.size
          editor.setAnnotations(response.annotations.map(a => a.copy(row = a.row - prefixLines)))
          if (response.jsCode.isEmpty) {
            // show compiler errors in output
            val allErrors = response.annotations
              .map { ann =>
                s"ScalaFiddle.scala:${ann.row + 1 - prefixLines}: ${ann.tpe}: ${ann.text.mkString("\n")}"
              }
              .mkString("\n")
            showError(allErrors)
          }
          response.jsCode
      }
      .recover {
        case _ if myTurn != turn => None
        case e: Throwable =>
          endCompilation()
          showError(e match {
            case dom.ext.AjaxException(xhr) if xhr.status == 0 =>
              "Can't reach the server. Check your network connection and press Run to try again."
            case dom.ext.AjaxException(xhr) => s"Error: ${xhr.responseText}"
            case _                          => e.toString
          })
          Client.logError(e.toString)
          None
      }
  }

  def complete(): Future[CompletionResponse] = async {
    val code = reconstructSource(editor.code, currentSourceFile)
    val row  = editor.row + currentSourceFile.prefix.size
    val col  = editor.column + currentSourceFile.indent
    val intOffset = col + code
      .split("\n")
      .take(row)
      .map(_.length + 1)
      .sum

    val f = Ajax
      .post(
        url = s"complete?offset=$intOffset",
        data = code
      )
      .map { res =>
        readCompletionResponse(res.responseText)
      } recover {
      case e: dom.ext.AjaxException =>
        showError(s"Error: ${e.xhr.responseText}")
        throw e
      case e: Throwable =>
        showError(e.toString)
        throw e
    }

    val res = await(f)
    res
  }
}

@JSExportTopLevel("Client")
object Client {
  implicit val RedLogger = new Logger(logError)

  var intervalHandles = List.empty[SetIntervalHandle]
  var timeoutHandles  = List.empty[SetTimeoutHandle]

  dom.window.onerror = { (event: dom.Event, source: String, fileno: Int, columnNumber: Int, x: Any) =>
    dom.console.log("dom.onerror")
    Client.logError(event.toString)
  }

  // listen to messages from the iframe
  dom.window.addEventListener("message", (e: MessageEvent) => {
    // not from a program that has been stopped, nor from the page around this one
    if (e.source eq codeFrame.contentWindow) sendFrameCmd("label", "RESULT")
  })

  def parseUriParameters(search: String): Map[String, String] = {
    search
      .drop(1)
      .split('&')
      .filter(_.nonEmpty)
      .map { part =>
        val pair  = part.split("=")
        val key   = js.URIUtils.decodeURIComponent(pair(0))
        val value = if (pair.length > 1) js.URIUtils.decodeURIComponent(pair(1)) else ""
        key -> value
      }
      .toMap
  }

  var initializing   = true
  val queryParams    = parseUriParameters(dom.window.location.search)
  val previewMode    = queryParams.contains("preview")
  val envId          = queryParams.getOrElse("env", "default")
  def codeFrame      = dom.document.getElementById("codeframe").asInstanceOf[HTMLIFrameElement]

  dom.console.log(s"queryParams: $queryParams")

  private[Client] def tag(name: String)(content: String, attrs: Map[String, String] = Map.empty): String = {
    s"""<$name${attrs.map { case (a, v) => s"""$a="$v"""" }.mkString(" ", " ", "")}>$content</$name>"""
  }

  def logError(s: String): Unit = {
    dom.console.error(s)
  }

  def sendFrameCmd(cmd: String, data: String = "") = {
    val msg = js.Dynamic.literal(cmd = cmd, data = data)
    try {
      codeFrame.contentWindow.postMessage(msg, "*")
    } catch {
      case e: Throwable =>
        dom.console.log(s"Error sending message to worker thread: $e")
    }
  }

  def clear() = {
    dom.console.log(s"Clearing ${timeoutHandles.size} timeouts and ${intervalHandles.size} intervals")
    // clear all timers
    timeoutHandles.foreach(js.timers.clearTimeout)
    timeoutHandles = Nil
    intervalHandles.foreach(js.timers.clearInterval)
    intervalHandles = Nil
    sendFrameCmd("clear")
  }

  val subFiddleRE = """// \$SubFiddle (\w.+)""".r
  def parseFiddles(srcCode: String): Seq[SourceFile] = {
    val lines = srcCode.split('\n').toSeq.map(_.replaceAll("[\\n\\r]", ""))
    val (prevSources, lastSource) = lines.foldLeft((List.empty[SourceFile], SourceFile("ScalaFiddle.scala", ""))) {
      case ((acc, src), line) =>
        line match {
          case subFiddleRE(name) =>
            val newSrc = SourceFile(name.trim, "")
            (src :: acc, newSrc)
          case _ =>
            (acc, src.copy(code = src.code + line + "\n"))
        }
    }
    (lastSource :: prevSources).filter(_.code.replaceAll("\\s", "").nonEmpty).reverse
  }

  def defaultCode(id: String) =
    s"""println("There was an error loading fiddle with identifier '$id'")
        |println("Loading an empty application so you can get started")
    """.stripMargin

  @JSExport
  def main(useFull: Boolean,
           scalaFiddleSourceUrl: String,
           scalaFiddleEditUrl: String,
           baseEnv: String,
           passive: Boolean): Unit =
    task * async {
      initializing = true
      clear()
      Editor.initEditor
      val client = new Client(scalaFiddleEditUrl)
      val f: Future[Any] = if (queryParams.contains("sfid")) {
        val ids = queryParams("sfid").split(",").toList
        val sources = await(Future.sequence(ids.map { id =>
          loadSource(scalaFiddleSourceUrl, id) recover {
            case e => SourceFile("ScalaFiddle.scala", baseEnv).copy(code = defaultCode(id))
          }
        }))
        client.setSources(sources)
        if (!passive) {
          client.fullOpt()
        } else Future.successful(())
      } else if (queryParams.contains("source")) {
        val srcCode = queryParams("source")
        client.showStatus("Loading")
        // check for sub-fiddles
        val sources = await(Future(parseFiddles(srcCode)))
        client.setSources(sources)
        if (!passive) {
          client.fullOpt()
        } else Future.successful(())
      } else {
        client.setSources(Seq(SourceFile("ScalaFiddle.scala", baseEnv)))
        Future.successful(())
      }
      f.foreach(_ => initializing = false)
    }

  val fiddleName = """\s*// \$FiddleName\s+(.+)$""".r

  def parseName(source: String): Option[String] = {
    source.split("\n").collectFirst {
      case fiddleName(name) => name
    }
  }

  def loadSource(url: String, id: String): Future[SourceFile] = {
    Ajax.get(url + id).map { res =>
      val source = res.responseText
      val name   = parseName(source).getOrElse("ScalaFiddle")
      SourceFile(name, source, fiddleId = Some(id))
    }
  }

  def printOutput(ss: String) = {
    val html = tag("div")(ss)
    Client.sendFrameCmd("print", html)
  }
}
