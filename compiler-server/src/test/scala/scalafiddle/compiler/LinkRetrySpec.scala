package scalafiddle.compiler

import org.scalajs.linker.interface.LinkingException
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

class LinkRetrySpec extends AnyWordSpec with Matchers {

  // fails the given number of times, then gives the number of the attempt
  private class Work(failures: Int, error: => Throwable) {
    var attempts = 0
    def run(): Int = {
      attempts += 1
      if (attempts <= failures) throw error
      attempts
    }
  }

  private def crash = new RuntimeException("The Scala.js optimizer crashed")

  "Linking" should {
    "be tried again after a crash" in {
      val work    = new Work(1, crash)
      var retries = 0
      Compiler.withOneRetry(work.run())(_ => retries += 1) shouldBe 2
      retries shouldBe 1
    }

    "be tried only once when it succeeds" in {
      Compiler.withOneRetry(new Work(0, crash).run())(_ => fail("tried again")) shouldBe 1
    }

    "give up after the second crash" in {
      val work = new Work(9, crash)
      an[RuntimeException] should be thrownBy Compiler.withOneRetry(work.run())(_ => ())
      work.attempts shouldBe 2
    }

    "not be tried again for an error in the program" in {
      val work = new Work(9, new LinkingException("There were linking errors"))
      a[LinkingException] should be thrownBy Compiler.withOneRetry(work.run())(_ => ())
      work.attempts shouldBe 1
    }
  }
}
