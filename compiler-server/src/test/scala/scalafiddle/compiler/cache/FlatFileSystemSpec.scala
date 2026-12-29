package scalafiddle.compiler.cache

import java.io.{ByteArrayInputStream, ByteArrayOutputStream, InputStream}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.util.zip.{ZipEntry, ZipOutputStream}

import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

class FlatFileSystemSpec extends AnyWordSpec with Matchers {

  private def jar(files: (String, String)*): InputStream = {
    val bytes = new ByteArrayOutputStream
    val zip   = new ZipOutputStream(bytes)
    files.foreach {
      case (path, content) =>
        val entry = new ZipEntry(path)
        entry.setTime(0) // the same files give the same jar
        zip.putNextEntry(entry)
        zip.write(content.getBytes(UTF_8))
        zip.closeEntry()
    }
    zip.close()
    new ByteArrayInputStream(bytes.toByteArray)
  }

  private def text(ffs: FlatFileSystem, jarName: String, path: String): String =
    new String(ffs.load(ffs.jars.find(_.name == jarName).get, path), UTF_8)

  private def newCache(): Path = Files.createTempDirectory("ffs")

  private def dataSize(cache: Path): Long = Files.size(cache.resolve("data"))

  "The library cache" should {
    "give the files of each jar" in {
      val ffs = FlatFileSystem.build(newCache(), Seq("a.jar" -> jar("X.class" -> "a"), "b.jar" -> jar("X.class" -> "b", "Y.sjsir" -> "y")))
      text(ffs, "a.jar", "X.class") shouldBe "a"
      text(ffs, "b.jar", "X.class") shouldBe "b"
      text(ffs, "b.jar", "Y.sjsir") shouldBe "y"
    }

    "not unpack a jar again when it is the same" in {
      val cache = newCache()
      FlatFileSystem.build(cache, Seq("page.jar" -> jar("X.class" -> "same")))
      val size = dataSize(cache)
      val ffs  = FlatFileSystem.build(cache, Seq("page.jar" -> jar("X.class" -> "same")))
      dataSize(cache) shouldBe size
      text(ffs, "page.jar", "X.class") shouldBe "same"
    }

    "notice new content in a jar with the same name" in {
      val cache  = newCache()
      val before = FlatFileSystem.build(cache, Seq("page.jar" -> jar("X.class" -> "old"), "lib.jar" -> jar("L.class" -> "lib")))
      val after  = FlatFileSystem.build(cache, Seq("page.jar" -> jar("X.class" -> "new"), "lib.jar" -> jar("L.class" -> "lib")))
      text(after, "page.jar", "X.class") shouldBe "new"
      text(after, "lib.jar", "L.class") shouldBe "lib"
      after.jars.map(_.name).sorted shouldBe Seq("lib.jar", "page.jar")
      after.jars.map(_.hash).toSet should not be before.jars.map(_.hash).toSet
      // a compiler that started before the change goes on with what it had
      text(before, "page.jar", "X.class") shouldBe "old"
    }

    "read a cache written without hashes, and unpack its jars once more" in {
      val cache = newCache()
      FlatFileSystem.build(cache, Seq("page.jar" -> jar("X.class" -> "old")))
      val index = cache.resolve("index.json")
      val json  = new String(Files.readAllBytes(index), UTF_8)
      val older = json.replaceAll(""","hash":"[0-9a-f]*"""", "")
      older should not be json
      Files.write(index, older.getBytes(UTF_8))
      val ffs = FlatFileSystem.build(cache, Seq("page.jar" -> jar("X.class" -> "new")))
      text(ffs, "page.jar", "X.class") shouldBe "new"
    }
  }
}
