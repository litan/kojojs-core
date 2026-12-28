import sbt._

/**
  * Application settings. Configure the build for your application here.
  * You normally don't have to touch the actual build definition after this.
  */
object Settings {

  /** Options for the scala compiler */
  val scalacArgs = Seq(
    "-Xlint",
    "-unchecked",
    "-deprecation",
    "-feature"
  )

  /** Declare global dependency versions here to avoid mismatches in multi part dependencies */
  object versions {
    val fiddle = "1.1.1"

    // Versions compatible with Scala 2.13.18 / Scala.js 1.x. kamon, macro-paradise and
    // kind-projector were removed entirely (not needed on 2.13, or no 2.13 releases).
    val scalatest = "3.2.19"
    val pekko     = "1.7.1"
    val pekkoHttp = "1.5.0"
    val upickle   = "1.6.0"
    val ace       = "1.2.2"
    val dom       = "1.2.0"   // still has the raw package; the jump to 2.x is separate work
    val scalatags = "0.9.4"
    val async     = "1.0.1"   // needs the -Xasync compiler flag
    val coursier  = "2.1.24"
    val jsoup     = "1.24.1"
    val base64    = "0.3.0"
  }

  val pekko = Seq(
    "org.apache.pekko" %% "pekko-actor"  % versions.pekko,
    "org.apache.pekko" %% "pekko-stream" % versions.pekko,
    "org.apache.pekko" %% "pekko-slf4j"  % versions.pekko,
    "org.apache.pekko" %% "pekko-http"   % versions.pekkoHttp
  )

  val logging = Seq(
    "net.logstash.logback" % "logstash-logback-encoder" % "5.0",
    "ch.qos.logback"       % "logback-classic"          % "1.3.16"
  )

  /** Fixed versions of transitive dependencies with known vulnerabilities, all within the same major line */
  val securityOverrides = Seq(
    "ch.qos.logback"             % "logback-core"        % "1.3.16",
    "com.fasterxml.jackson.core" % "jackson-annotations" % "2.18.13",
    "com.fasterxml.jackson.core" % "jackson-core"        % "2.18.13",
    "com.fasterxml.jackson.core" % "jackson-databind"    % "2.18.13",
    "com.google.code.gson"       % "gson"                % "2.8.9",
    "com.google.guava"           % "guava"               % "33.7.2-jre",
    "org.apache.commons"         % "commons-lang3"       % "3.18.0",
    "org.codehaus.plexus"        % "plexus-utils"        % "4.0.3",
    "org.jline"                  % "jline"               % "3.30.15"
  )
}
