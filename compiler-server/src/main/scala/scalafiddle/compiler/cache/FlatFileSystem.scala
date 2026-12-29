package scalafiddle.compiler.cache

import java.io.{ByteArrayInputStream, FileOutputStream, InputStream, RandomAccessFile}
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import java.security.MessageDigest
import java.util.zip.{ZipEntry, ZipInputStream}

import org.slf4j.LoggerFactory
import org.xerial.snappy.Snappy
import upickle.default._

case class FlatFile(path: String, offset: Long, compressedSize: Int, origSize: Int)

object FlatFile { implicit val rw: ReadWriter[FlatFile] = macroRW }

// hash is the SHA-1 of the content of the jar, and empty in caches written before it was added
case class FlatJar(name: String, files: Seq[FlatFile], hash: String = "")

object FlatJar { implicit val rw: ReadWriter[FlatJar] = macroRW }

// larray has no Scala 2.13 release, so the data file is read through a java.nio FileChannel:
// for each file the relevant region is read and decompressed with Snappy in memory.
class FlatFileSystem(dataChannel: FileChannel, val jars: Seq[FlatJar], val index: Map[String, FlatFile]) {

  // the compiler loads thousands of files by jar and path, too many to search through the lists each time
  private lazy val jarIndex: Map[String, Map[String, FlatFile]] =
    jars.iterator.map(jar => jar.name -> jar.files.iterator.map(file => file.path -> file).toMap).toMap

  def exists(path: String) = index.contains(path)

  def load(flatJar: FlatJar, path: String): Array[Byte] = {
    load(jarIndex(flatJar.name)(path))
  }

  def load(path: String): Array[Byte] = {
    load(index(path))
  }

  def load(file: FlatFile): Array[Byte] = {
    val compressed = java.nio.ByteBuffer.allocate(file.compressedSize)
    var pos        = file.offset
    while (compressed.hasRemaining) {
      val n = dataChannel.read(compressed, pos)
      if (n < 0) throw new java.io.EOFException(s"Unexpected EOF reading ${file.path}")
      pos += n
    }
    Snappy.uncompress(compressed.array())
  }

  def filter(f: Set[String]): FlatFileSystem = {
    val newJars = jars.filter(j => f.contains(j.name))
    new FlatFileSystem(dataChannel, newJars, FlatFileSystem.createIndex(newJars))
  }
}

object FlatFileSystem {
  val log = LoggerFactory.getLogger(getClass)

  def apply(location: Path): FlatFileSystem = {
    location.toFile.mkdirs()
    val jars                         = readMetadata(location)
    val index: Map[String, FlatFile] = createIndex(jars)
    new FlatFileSystem(openData(location), jars, index)
  }

  private def openData(location: Path): FileChannel =
    new RandomAccessFile(location.resolve("data").toFile, "r").getChannel

  private def createIndex(jars: Seq[FlatJar]): Map[String, FlatFile] = {
    jars.iterator.flatMap(_.files.map(file => (file.path, file))).toMap
  }

  private def readMetadata(location: Path): Seq[FlatJar] = {
    read[Seq[FlatJar]](new String(Files.readAllBytes(location.resolve("index.json")), StandardCharsets.UTF_8))
  }

  private val validExtensions = Set("class", "sjsir")
  private def validFile(entry: ZipEntry) = {
    val name = entry.getName
    val dot  = name.lastIndexOf('.')
    val ext  = if (dot < 0) "" else name.substring(dot + 1)
    !entry.isDirectory && validExtensions.contains(ext)
  }

  private def sha1(bytes: Array[Byte]): String =
    MessageDigest.getInstance("SHA-1").digest(bytes).map("%02x".format(_)).mkString

  def build(location: Path, jars: Seq[(String, InputStream)]): FlatFileSystem = {
    // if metadata already exists, read it in
    val existingJars = if (location.resolve("index.json").toFile.exists()) readMetadata(location) else Seq.empty[FlatJar]

    // a jar can get new content and keep its name, such as the page jar when the version is not changed
    // (an iterator, to keep one jar at a time in memory)
    val newJars = jars.iterator.map {
      case (name, stream) =>
        val bytes = try stream.readAllBytes() finally stream.close()
        (name, bytes, sha1(bytes))
    }.filterNot { case (name, _, hash) => existingJars.exists(jar => jar.name == name && jar.hash == hash) }

    // make location path
    location.toFile.mkdirs()

    val dataFile = location.resolve("data").toFile
    val fos      = new FileOutputStream(dataFile, true)
    var offset   = dataFile.length()

    // read through all new JARs, append contents to data and create metadata
    val addedJars = newJars.map { case (name, bytes, hash) =>
      log.debug(s"Extracting JAR $name")
      val jarStream = new ZipInputStream(new ByteArrayInputStream(bytes))
      val entries = Iterator
        .continually(jarStream.getNextEntry)
        .takeWhile(_ != null)
        .filter(validFile)

      val files = entries.map { entry =>
        // read and compress the file
        val content    = jarStream.readAllBytes()
        val compressed = Snappy.compress(content)
        fos.write(compressed)
        val ff = FlatFile(entry.getName, offset, compressed.length, content.length)
        offset += compressed.length
        ff
      }.toList
      jarStream.close()
      FlatJar(name, files, hash)
    }.toList
    fos.close()

    // the old content of a replaced jar stays in the data file, unused, since other compilers may be reading it
    val finalJars = existingJars.filterNot(jar => addedJars.exists(_.name == jar.name)) ++ addedJars
    val json      = write(finalJars)
    Files.write(location.resolve("index.json"), json.getBytes(StandardCharsets.UTF_8))

    new FlatFileSystem(openData(location), finalJars, createIndex(finalJars))
  }
}
