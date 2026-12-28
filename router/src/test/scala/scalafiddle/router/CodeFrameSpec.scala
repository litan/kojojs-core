package scalafiddle.router

import org.apache.pekko.http.scaladsl.model.headers.{Host, HttpOrigin}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

class CodeFrameSpec extends AnyFunSuite with Matchers {
  test("the code frame does not share origin with other pages, nor open windows that do") {
    WebService.codeFramePolicy.name shouldBe "Content-Security-Policy"
    WebService.codeFramePolicy.value should startWith("sandbox ")
    WebService.codeFramePolicy.value should not include "allow-same-origin"
    WebService.codeFramePolicy.value should not include "escape-sandbox"
  }

  test("the router's own pages may compile, with the port they are on, and no others") {
    val own = WebService.ownOrigins(Some(Host("example.org", 8880)))
    own should contain(HttpOrigin("http://example.org:8880"))
    own should contain(HttpOrigin("https://example.org:8880"))
    own should not contain HttpOrigin("http://example.org:9999")
    own should not contain HttpOrigin("http://example.com")
    WebService.ownOrigins(None) shouldBe empty
  }
}
