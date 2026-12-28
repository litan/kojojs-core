# kojojs-core: the router and the compilers of iKojo

iKojo (KojoJS) is [Kojo](https://www.kogics.net/kojo) in the browser. It is built on
[ScalaFiddle](https://github.com/scalafiddle), and consists of three kinds of processes in two repositories:

| Process | Repository | Default port | What it does |
|---|---|---|---|
| editor server | [kojojs-editor](https://github.com/litan/kojojs-editor) | 9000 | the web page with the editor, saved programs, log in, the list of libraries |
| router | this one, `router` | 8880 | takes programs from the browser, gives them to a free compiler, caches the results, serves embedded programs |
| compiler | this one, `compiler-server` | none towards browsers | compiles Scala to JavaScript. Connects to the router; there can be several |

The browser loads the page from the editor server, sends the program to the router, and runs the JavaScript that comes back.
The Kojo API that programs use (the turtle, pictures and so on) is in `page`, and the code that runs in embedded programs is in `client`.

## Run it on your own computer

You need [sbt](https://www.scala-sbt.org/) and Java 21 for this repository, and Java 8 for kojojs-editor.
The compiler does not run on Java 8.

1. Start the editor server first, as described in [kojojs-editor](https://github.com/litan/kojojs-editor). The router fetches the list of libraries from it.
2. In this repository, start `sbt` and give these commands. Both processes run in the background of sbt:

   ```
   router/reStart
   compilerServer/reStart
   ```

3. Open http://localhost:9000, write a program and press Run. The first compilation takes longer, since libraries are downloaded and the compiler is cold.

`router/reStop` and `compilerServer/reStop` stop them. If you started the router before the editor server, every compilation fails: do `router/reStart` again.

IntelliJ IDEA: import the sbt project, and give the same commands in the sbt shell.

## Test

```
sbt router/test
```

There are no automatic tests of the compiler: press Run on a program or two.

## Build packages

```
sbt router/universal:packageBin compilerServer/universal:packageBin
```

gives `router/target/universal/scalafiddle-router-<version>.zip` and `compiler-server/target/universal/scalafiddle-core-<version>.zip`.
Each has a start script in `bin`. How to run them on a server is described together with the editor server, in
[docs/DEPLOY.md](https://github.com/litan/kojojs-editor/blob/master/docs/DEPLOY.md) in kojojs-editor.

## Settings

The settings are in `router/src/main/resources/reference.conf` and `compiler-server/src/main/resources/reference.conf`. The most useful ones can be given as environment variables:

| Variable | For | Default | Meaning |
|---|---|---|---|
| `SCALAFIDDLE_SECRET` | both | `secret` | shared by the router and its compilers. **Always set your own on a server** |
| `SCALAFIDDLE_INTERFACE`, `SCALAFIDDLE_PORT` | router | `0.0.0.0`, `8880` | where it listens |
| `SCALAFIDDLE_LIBRARIES_URL` | router | `{"2.13": "http://localhost:9000/libraries/2.13"}` | the list of libraries, from the editor server |
| `SCALAFIDDLE_SOURCE_URL` | router | `http://localhost:9000/raw/` | where the browser gets the source of an embedded program |
| `SCALAFIDDLE_EDIT_URL` | router | `http://localhost:9000/` | the editor, linked from embedded programs. Read by the browser |
| `SCALAFIDDLE_CACHE_DIR` | router | `target/cache` | compiled programs. Empty it when the Kojo API or a library has changed |
| `SCALAFIDDLE_ROUTER_URL` | compiler | `ws://localhost:8880/compiler` | the router to connect to |
| `SCALAFIDDLE_LIBCACHE` | compiler | `target/extlibs` | downloaded libraries |

The router only accepts requests from pages on the addresses in `fiddle.corsOrigins`. Give your own with `JAVA_OPTS="-Dfiddle.corsOrigins.0=https://kojo.example.org"`.

## Monitoring

The router has two endpoints for monitoring:

* `GET /status?secret=<secret>` returns JSON with the number of registered, ready, compiling and initializing
  compilers, the compile queue, and one row per compiler (`state`, `lastActivitySeconds`, `lastSeenSeconds`).
  It needs the router secret (`SCALAFIDDLE_SECRET`, the same one compilers use to register).
  A compiler that is alive and pinging but stuck compiling shows as a high `lastActivitySeconds`, a low
  `lastSeenSeconds` and `state` = `Compiling`.
* `GET /health?min=N` answers with the status code only: `200` if at least `N` compilers are registered
  (default 1), `503` otherwise. It needs no secret and has no body, so it can be used directly as an HTTP
  health check. A compiler that is busy still counts as registered.

If `SCALAFIDDLE_SECRET` is not set, the router starts with the public default secret and logs an error.

## A compiler with a different label

A compiler registers with the router under a Scala version label, and the router sends a fiddle to the compiler whose label equals the fiddle's `// $ScalaVersion` line. The label is the main version (`2.13`) unless `SCALAFIDDLE_COMPILER_LABEL` is set, for example to `2.13-tr` for a compiler with a patched `scalac`. For the router, add the label to `SCALAFIDDLE_SCALAVERSIONS` (`["2.13","2.13-tr"]`). A label that has no entry of its own in the library settings takes the libraries and default libraries of its base version (the part before the `-`).

To run such a compiler from the stock build, `tools/stage-patched-compiler.sh <staged-dir> <output-dir> <name | jar-dir>` makes a copy of the staged compiler (`sbt compilerServer/stage`) with `scala-compiler` and `scala-reflect` replaced by the patched ones. A name (`tr`) is looked up in `tools/patched-compilers.txt`: the jars are downloaded from the release url there and checked against the sha256 there. A directory is used as it is. It stops if the Scala version of the jars is not the staged one. Run the copy with `SCALAFIDDLE_COMPILER_LABEL` set.
