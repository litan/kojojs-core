package coursier.util

import org.jsoup.Jsoup

import scala.jdk.CollectionConverters._

/** Replaces the class with the same name in coursier-util, which uses an old copy of jsoup inside that jar. The build leaves
  * both out, see build.sbt. coursier calls it to read the links in a directory listing of a repository. */
abstract class WebPageCompatibility {
  def listWebPageRawElements(page: String): Iterator[String] =
    Jsoup.parse(page).select("a").iterator.asScala.map(_.attr("href"))
}
