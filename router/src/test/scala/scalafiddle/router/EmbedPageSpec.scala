package scalafiddle.router

import java.nio.charset.StandardCharsets

import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import scalafiddle.router.frontend.Static

class EmbedPageSpec extends AnyFunSuite with Matchers {
  private def page(params: (String, String)*) =
    new String(Static.renderPage(Nil, params.toMap), StandardCharsets.UTF_8)

  private def buttonsIn(html: String) =
    "id=\"(run|stop|reset)-icon\"".r.findAllMatchIn(html).map(_.group(1)).toList

  test("the buttons are Run, Stop and Init") {
    buttonsIn(page()) shouldBe List("run", "stop", "reset")
  }

  test("a page can hide buttons, and one that hides Run has no Stop") {
    buttonsIn(page("hideButtons" -> "reset")) shouldBe List("run", "stop")
    buttonsIn(page("hideButtons" -> "stop")) shouldBe List("run", "reset")
    buttonsIn(page("hideButtons" -> "run")) shouldBe List("reset")
    buttonsIn(page("hideButtons" -> "run,reset")) shouldBe Nil
  }
}
