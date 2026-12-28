import java.io.{BufferedOutputStream, FileOutputStream}
import java.util.zip.{ZipEntry, ZipFile, ZipOutputStream}

import sbt._

import scala.collection.JavaConverters._

object StripJar {

  /** Copies a jar without the entries below any of `prefixes`. Fails if one of them has no entries, or if a class that is kept
    * mentions `unused`, so that a changed jar is noticed. */
  def apply(jar: File, prefixes: Seq[String], unused: String, out: File): File = {
    IO.createDirectory(out.getParentFile)
    val in  = new ZipFile(jar)
    val zip = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(out)))
    try {
      val entries = in.entries.asScala.toList
      prefixes.foreach(p => if (!entries.exists(_.getName.startsWith(p))) sys.error(s"$jar has no $p"))
      entries.filterNot(e => prefixes.exists(p => e.getName.startsWith(p))).foreach { e =>
        val copy = new ZipEntry(e.getName)
        copy.setTime(e.getTime)
        zip.putNextEntry(copy)
        if (!e.isDirectory) {
          val bytes = IO.readBytes(in.getInputStream(e))
          if (e.getName.endsWith(".class") && new String(bytes, "ISO-8859-1").contains(unused))
            sys.error(s"${e.getName} in $jar uses $unused")
          zip.write(bytes)
        }
        zip.closeEntry()
      }
    } finally {
      zip.close()
      in.close()
    }
    out
  }
}
