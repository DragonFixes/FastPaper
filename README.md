<div align="center">

<img src="docs/assets/banner.svg" alt="FastPaper" width="100%">

<br>

[![Minecraft](https://img.shields.io/badge/minecraft-26.3-298046?style=for-the-badge&colorA=191920)](https://www.minecraft.net)
[![Java](https://img.shields.io/badge/java-25-ff6a3d?style=for-the-badge&colorA=191920)](https://adoptium.net)
[![Build](https://img.shields.io/github/actions/workflow/status/DragonFixes/FastPaper/build.yaml?branch=master&style=for-the-badge&colorA=191920&label=build)](https://github.com/DragonFixes/FastPaper/actions)
[![Discord](https://img.shields.io/badge/discord-join-5865f2?style=for-the-badge&colorA=191920&logo=discord&logoColor=white)](https://dsc.gg/streamline)
[![Issues](https://img.shields.io/github/issues/DragonFixes/FastPaper?style=for-the-badge&colorA=191920&colorB=ffb347)](https://github.com/DragonFixes/FastPaper/issues)
[![License](https://img.shields.io/badge/license-GPLv3-3a7bd5?style=for-the-badge&colorA=191920)](LICENSE.md)

**FastPaper** is a performance fork of [Paper](https://github.com/PaperMC/Paper) for Minecraft 26.3.<br>
The server does less work to reach the same result.

[Changes](CHANGES.md) · [Discord](https://dsc.gg/streamline) · [Game tests](gametests/README.md) · [Issues](https://github.com/DragonFixes/FastPaper/issues) · [Contributing](CONTRIBUTING.md)

</div>

> [!IMPORTANT]
> FastPaper is **not Paper** and is not made or supported by the PaperMC team.
> Report problems on the [FastPaper issue tracker](https://github.com/DragonFixes/FastPaper/issues), not to Paper.

> [!WARNING]
> Back up your worlds before switching any server to a fork.

## 🚀 Features

- **Every optimisation on out of the box.** Most keep gameplay the same: the same entities are found, in the same order, with the same random rolls and side effects. The ones that change tick order, timing or gameplay are marked in [CHANGES.md](CHANGES.md) and can be turned off one by one.
- **Less work per tick.** Changes skip work whose answer is already known, cache answers until their inputs change, or walk less data.
- **Faster selectors.** `@e[type=...]`, `@e[tag=...]` and `nbt=` checks go straight to the entities that can match.
- **Leaner mob AI.** Brains, sensors and villager POI searches skip lookups that cannot change the outcome.
- **Native region compression.** Chunk, entity and POI files are deflated by libdeflate, in the same zlib format.
- **Anti-xray that hides everything (off by default).** Ores, caves, structures and bases below the surface are sent as stone until a player can see them, so X-ray packs and freecam find nothing. Turn it on with `misc.visibility-anti-xray.enabled` in `config/leaf-global.yml`; see [CHANGES.md](CHANGES.md) for its settings and limits.
- **Every change has an off switch.** Each one is a `-D` flag or a config key (`config/fastpaper-global.yml`, `config/leaf-global.yml`, Gale's files), so it can be disabled without a rebuild.
- **Parallelism on by default.** Parallel entity ticking, async tracking, async pathfinding and async locate run on worker threads; ticking order and some timings differ from vanilla, so each has a switch to turn it off.
- **Built on [Swift](https://github.com/Swift-ality/SwiftPaper), [Leaf](https://github.com/Winds-Studio/Leaf) and [Purpur](https://github.com/PurpurMC/Purpur)** patches, with a gameplay-parity test suite behind them.

See **[CHANGES.md](CHANGES.md)** for every change, what it does, its switch, and measured gains, and
[docs/fastpaper-perf-candidates.md](docs/fastpaper-perf-candidates.md) for profiled candidates for future work.

## 🖥️ Server admins

### The loader (recommended)

The easiest way to run FastPaper is the **loader**, `fastpaperloader.jar`. It is a small jar
that keeps your server on the newest FastPaper build. On every start it:

- prints a report: links, your OS, CPU, RAM, Java and disk, plugins, worlds and past sessions;
- checks for Java 25 before downloading anything;
- downloads the newest build from `api.drak.gg` when yours is out of date, and checks its SHA-256;
- starts FastPaper with tuned JVM flags, or with the flags from your own start line.

If the API can't be reached, the cached build runs.

**Get it** from
[`api.drak.gg/v1/software/server/fastpaper/loader/latest`](https://api.drak.gg/v1/software/server/fastpaper/loader/latest),
which always serves the newest loader. From a shell, in your server folder:

```sh
curl -L -o fastpaperloader.jar https://api.drak.gg/v1/software/server/fastpaper/loader/latest
# or
wget -O fastpaperloader.jar https://api.drak.gg/v1/software/server/fastpaper/loader/latest
```

```powershell
Invoke-WebRequest https://api.drak.gg/v1/software/server/fastpaper/loader/latest -OutFile fastpaperloader.jar
```

**Run it** in place of the server jar:

```sh
java -Xmx8G -jar fastpaperloader.jar nogui
```

**On a server panel** (Pterodactyl and similar), upload `fastpaperloader.jar` and set it as the
server jar. Keep your usual startup line: the loader passes its `-Xmx` and other JVM flags on to
the server. A stop from the panel saves the world and stops the server cleanly.

The first start writes `fastpaper-loader.properties`, where you can pin a build, pick the `beta`
channel, set the heap or add JVM flags. See [fastpaper-loader/README.md](fastpaper-loader/README.md)
for every setting.

### The server jar

You can also run the server jar yourself, like any Paper server. Paper's
[documentation](https://docs.papermc.io) applies to configuration and plugins, except for the
FastPaper-specific switches listed in [CHANGES.md](CHANGES.md).

```sh
java -Xms4G -Xmx4G -jar fastpaper.jar --nogui
```

Turn a change off by passing its switch, for example `-Dfastpaper.selectorIndex=false`.

### ⌨️ Commands

| Command | Permission (default: op) | What it does |
|---|---|---|
| `/tpsbar (targets)` | `bukkit.command.tpsbar`, `bukkit.command.tpsbar.other` for targets | Toggles a boss bar with TPS, MSPT and ping |
| `/rambar (targets)` | `bukkit.command.rambar`, `bukkit.command.rambar.other` for targets | Toggles a boss bar with heap memory use |

Both bars come from [Purpur](https://github.com/PurpurMC/Purpur) (MIT). A player's choice is kept
across relogs and restarts. Titles, colors, fill mode and update interval are set under
`commands.tpsbar` and `commands.rambar` in `config/paper-global.yml`.

## 📦 Plugin developers

FastPaper keeps the Paper API. Plugins written for Paper 26.3 run on it unchanged, and you build
against Paper's own `paper-api` artifact.

<details>
<summary><b>Gradle</b> (Kotlin DSL)</summary>

```kotlin
repositories {
    maven {
        url = uri("https://repo.papermc.io/repository/maven-public/")
    }
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:26.3.build.+")
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(25))
}
```

</details>

<details>
<summary><b>Maven</b></summary>

```xml
<repository>
    <id>papermc</id>
    <url>https://repo.papermc.io/repository/maven-public/</url>
</repository>
```

```xml
<dependency>
    <groupId>io.papermc.paper</groupId>
    <artifactId>paper-api</artifactId>
    <version>[26.3.build,)</version>
    <scope>provided</scope>
</dependency>
```

</details>

## 🔨 Building from source

You need **JDK 25**, **Git** and an internet connection. Clone the repository with Git (a zip
download will not build), then on Windows run:

```bat
scripts\build-deploy.bat
```

This applies the patches, builds the server jar and puts it in `deploy\`. Other helper scripts are
in `scripts\`; see [AGENTS.md](AGENTS.md) for the list.

<details>
<summary>With Gradle directly</summary>

```sh
./gradlew applyPatches
./gradlew createPaperclipJar
```

The jar is written to `paper-server/build/libs`. Run `./gradlew tasks` for the full task list.

</details>

## 🧪 Testing

Gameplay-parity tests boot a real server and run vanilla GameTests against every change:

```sh
./gradlew :paper-server:runGameTests
```

See [gametests/README.md](gametests/README.md) for selectors, shadow-verify runs and parallel modes.

## 🤝 Contributing

Open pull requests against the `master` branch of
[DragonFixes/FastPaper](https://github.com/DragonFixes/FastPaper). The patch workflow is described
in [CONTRIBUTING.md](CONTRIBUTING.md), which comes from Paper and still applies to how patches are
made and rebuilt.

## 💬 Support

Report bugs on the [FastPaper issue tracker](https://github.com/DragonFixes/FastPaper/issues), and ask questions or chat on
[Discord](https://dsc.gg/streamline).

Do not report FastPaper problems to Paper's issue tracker, forums or Discord. If a bug also happens
on an unmodified Paper build, report it to Paper from that build.

## 📜 Credits

FastPaper builds on the work of these projects:

| Project | By | What FastPaper uses |
|---|---|---|
| [Paper](https://github.com/PaperMC/Paper) | the PaperMC team | The server FastPaper is a fork of |
| [Swift](https://github.com/Swift-ality/SwiftPaper) | Swift-ality | The performance patches |
| [Leaf](https://github.com/Winds-Studio/Leaf) | Winds Studio | Leaf's 26.3 patches, including the Gale patches they carry |
| [Purpur](https://github.com/PurpurMC/Purpur) | the PurpurMC team | Purpur's server changes and the `/tpsbar` and `/rambar` commands |
| [Leaves](https://github.com/LeavesMC/Leaves) | LeavesMC | The mod protocol framework and its Jade, AppleSkin, AsteorBar and Xaero map protocols (GPL-3.0), powered by [Jade](https://github.com/Snownee/Jade) and Xaero's maps |
| [Modify Player Data](https://github.com/eclipseisoffline/modifyplayerdata) | eclipseisoffline | The idea and behavior behind letting data commands modify players |

Each ported patch's commit message lists its original authors.

## ⚖️ License

FastPaper inherits its licensing from Paper and the projects above. See [LICENSE.md](LICENSE.md).

<div align="center">
<sub>Made faster, not different.</sub>
</div>
