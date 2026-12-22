# FastPaper loader

`fastpaperloader.jar` starts a FastPaper server and keeps it up to date. Put it in the server
folder and start it in place of the server jar:

```sh
java -Xmx8G -jar fastpaperloader.jar nogui
```

On every start it:

1. Prints a report right away: links to GitHub and the
   [Discord](https://drak.gg/discord/streamline), your OS, CPU, RAM, Java and free disk, then the
   server folder's plugins, worlds and their sizes, port, player limit, and session history
   (start count, how the last run ended, total uptime).
2. Checks that Java 25 or newer is installed, before downloading anything.
3. Asks `api.drak.gg` for the newest build of your Minecraft version. The build is downloaded
   only if its SHA-256 differs from the jar in `cache/fastpaper/`, and a download replaces the
   cached jar only once its hash checks out. If the API is unreachable, the cached jar runs.
4. Starts FastPaper in a child JVM with the heap, flag preset and SIMD module set up. Console
   input reaches the server as usual, and the loader exits with the server's exit code.

The loader needs no particular Java to start, so on an old JVM it tells you which Java to install.

## Settings

The first start writes `fastpaper-loader.properties`. When the loader gains new settings, they
are added to an existing file.

| Key | Default | What it does |
|---|---|---|
| `minecraft-version` | the loader's version (26.3) | Version to run, or `latest` |
| `channel` | `stable` | `stable`; `beta` also gets stable builds; `experimental` gets every build. The newest one runs |
| `build` | `latest` | A build number keeps the server on that build |
| `auto-update` | `true` | `false` runs the cached jar without checking |
| `api-url` | `https://api.drak.gg` | Where builds come from |
| `memory` | `auto` | Heap such as `4G`; `auto` is explained below |
| `flags` | `aikar` | `aikar` (G1 for Minecraft), `zgc`, or `none` |
| `simd` | `true` | Adds `--add-modules=jdk.incubator.vector` |
| `jvm-args` | | More JVM arguments, space separated |
| `server-args` | | More server arguments, e.g. `nogui --port 25566` |
| `java` | | Java executable for the server; empty uses the loader's |
| `restart-on-crash` | `false` | Start again after an error exit |
| `restart-delay-seconds` | `10` | Pause before a crash restart |
| `colors` | `auto` | Colored loader output |
| `tips` | `true` | Show a tip in the report |
| `local-jar` | | Run this jar instead of downloading one |

With `memory=auto`, the loader picks the heap in this order:

1. `-Xmx`/`-Xms` given to the loader itself.
2. `-XX:MaxRAMPercentage` given to the loader, which leaves sizing to the JVM.
3. 50% of RAM, or 85% inside Docker, Kubernetes or Pterodactyl.

All other JVM arguments given to the loader (`-D`, `-XX`, `-javaagent`) are passed to the server
after the preset, so your own flags win. Choosing a garbage collector yourself (for example
`-XX:+UseZGC`) turns the preset off.

Don't reuse a full start line from a plain server jar (`-Xms10G -Xmx10G -XX:+AlwaysPreTouch ...`).
Those flags also apply to the loader's own JVM, which would then hold 10 GiB next to the
server's. Give the loader only `-Xmx` and put the rest in `memory=` / `jvm-args=`. The loader
warns when it sees this.

Add `--loader-dry-run` to print the report and the server command without starting anything.

## Server panels

For Pterodactyl and similar panels, set the server jar to `fastpaperloader.jar` and keep the
usual startup line, e.g. `java -Xms128M -XX:MaxRAMPercentage=95.0 -jar fastpaperloader.jar`.
A stop from the panel sends SIGTERM to the loader, which forwards it so the server saves and
stops. If it hasn't stopped after 90 seconds, it is killed.

## Building

```powershell
scripts\build-loader.bat              # build + tests, copy to deploy\loader\
scripts\publish-loader.bat            # upload deploy\loader\fastpaperloader.jar to api.drak.gg
```

The newest published loader is at
`https://api.drak.gg/v1/software/server/fastpaper/loader/latest`.

The loader is a standalone Gradle build compiled for Java 8 bytecode, separate from the server
build (which targets Java 25).
