package scalafiddle.router

import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

class CodeFrameSpec extends AnyFunSuite with Matchers {
  test("the code frame does not share origin with other pages, nor open windows that do") {
    WebService.codeFramePolicy.name shouldBe "Content-Security-Policy"
    WebService.codeFramePolicy.value should startWith("sandbox ")
    WebService.codeFramePolicy.value should not include "allow-same-origin"
    WebService.codeFramePolicy.value should not include "escape-sandbox"
  }
}
