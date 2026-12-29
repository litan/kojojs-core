package scalafiddle.router

import java.net.InetAddress

import org.apache.pekko.http.scaladsl.model.RemoteAddress
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

class VisitorAddressSpec extends AnyWordSpec with Matchers {
  def ip(s: String)     = InetAddress.getByName(s)
  def remote(s: String) = RemoteAddress(ip(s))
  val proxies           = VisitorAddress.parse("127.0.0.1, ::1")

  "The visitor's address" should {
    "be the sender's, whatever the visitor states" in {
      VisitorAddress.pick(proxies, Some(ip("192.0.2.1")), Nil) shouldBe remote("192.0.2.1")
      VisitorAddress.pick(proxies, Some(ip("192.0.2.1")), Seq(remote("198.51.100.7"))) shouldBe remote("192.0.2.1")
    }
    "come from our own proxy, over IPv4 and IPv6" in {
      for (proxy <- Seq("127.0.0.1", "::1"))
        VisitorAddress.pick(proxies, Some(ip(proxy)), Seq(remote("192.0.2.1"))) shouldBe remote("192.0.2.1")
    }
    "be the last one, which the proxy saw itself" in {
      VisitorAddress.pick(proxies, Some(ip("127.0.0.1")), Seq(remote("198.51.100.7"), remote("192.0.2.1"))) shouldBe remote("192.0.2.1")
    }
    "be the proxy's when it states none, and unknown without a sender" in {
      VisitorAddress.pick(proxies, Some(ip("127.0.0.1")), Nil) shouldBe remote("127.0.0.1")
      VisitorAddress.pick(proxies, None, Seq(remote("192.0.2.1"))) shouldBe RemoteAddress.Unknown
    }
  }
}
