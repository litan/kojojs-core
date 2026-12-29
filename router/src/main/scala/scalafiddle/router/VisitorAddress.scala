package scalafiddle.router

import java.net.InetAddress

import org.apache.pekko.http.scaladsl.model.RemoteAddress
import org.apache.pekko.http.scaladsl.model.headers.{`Remote-Address`, `X-Forwarded-For`}
import org.apache.pekko.http.scaladsl.server.Directive1
import org.apache.pekko.http.scaladsl.server.Directives._

/** The address a request comes from. Anybody can send X-Forwarded-For, so it counts only when it comes from our own proxy. */
object VisitorAddress {
  def parse(proxies: String): Set[InetAddress] =
    proxies.split(',').map(_.trim).filter(_.nonEmpty).map(InetAddress.getByName).toSet

  /** The proxy adds the address it sees last, so what the visitor made up comes before it. */
  def pick(proxies: Set[InetAddress], peer: Option[InetAddress], forwarded: Seq[RemoteAddress]): RemoteAddress =
    peer match {
      case Some(address) if proxies(address) => forwarded.lastOption.getOrElse(RemoteAddress(address))
      case Some(address)                     => RemoteAddress(address)
      case None                              => RemoteAddress.Unknown
    }

  def extract(proxies: Set[InetAddress]): Directive1[RemoteAddress] =
    extractRequest.map { request =>
      val peer      = request.headers.collectFirst { case `Remote-Address`(address) => address.toOption }.flatten
      val forwarded = request.headers.collect { case `X-Forwarded-For`(addresses) => addresses }.flatten
      pick(proxies, peer, forwarded)
    }
}
