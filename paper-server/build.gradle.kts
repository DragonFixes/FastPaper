import io.papermc.fill.model.BuildChannel
import io.papermc.paperweight.attribute.DevBundleOutput
import io.papermc.paperweight.util.*
import java.time.Instant

plugins {
    `java-library`
    `maven-publish`
    idea
    id("io.papermc.paperweight.core")
    id("io.papermc.paperweight.paper-checkstyle")
    id("io.papermc.fill.gradle") version "1.0.14"
}

val paperMavenPublicUrl = "https://repo.papermc.io/repository/maven-public/"

dependencies {
    mache("io.papermc:mache:26.3+build.2")
    paperclip("io.papermc:paperclip:3.0.4")
}

paperweight {
    minecraftVersion = providers.gradleProperty("mcVersion")
    gitFilePatches = false
    // Base name of the bundler/paperclip jars (fastpaper-paperclip-<version>.jar)
    bundlerJarName = "fastpaper"

    updatingMinecraft {
        //oldPaperCommit = "e5fe71723e2ffde7cc9fafc085ac3bb73e63175e"
    }
}

paperCheckstyle {
    directoriesToSkipFile = layout.projectDirectory.file(".checkstyle/ignored_directories.txt")
}

tasks.generateDevelopmentBundle {
    libraryRepositories.addAll(
        "https://repo.maven.apache.org/maven2/",
        paperMavenPublicUrl,
        "https://maven.leafmc.one/snapshots/",
    )
}

abstract class Services {
    @get:Inject
    abstract val archiveOperations: ArchiveOperations
}
val services = objects.newInstance<Services>()

if (project.providers.gradleProperty("publishDevBundle").isPresent) {
    val devBundleComponent = publishing.softwareComponentFactory.adhoc("devBundle")
    components.add(devBundleComponent)

    val devBundle = configurations.consumable("devBundle") {
        attributes.attribute(DevBundleOutput.ATTRIBUTE, objects.named(DevBundleOutput.ZIP))
        outgoing.artifact(tasks.generateDevelopmentBundle.flatMap { it.devBundleFile })
    }
    devBundleComponent.addVariantsFromConfiguration(devBundle) {}

    val runtime = configurations.consumable("serverRuntimeClasspath") {
        attributes.attribute(DevBundleOutput.ATTRIBUTE, objects.named(DevBundleOutput.SERVER_DEPENDENCIES))
        attributes.attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
        extendsFrom(configurations.runtimeClasspath.get())
    }
    devBundleComponent.addVariantsFromConfiguration(runtime) {
        mapToMavenScope("runtime")
    }

    val compile = configurations.consumable("serverCompileClasspath") {
        attributes.attribute(DevBundleOutput.ATTRIBUTE, objects.named(DevBundleOutput.SERVER_DEPENDENCIES))
        attributes.attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_API))
        extendsFrom(configurations.compileClasspath.get())
    }
    devBundleComponent.addVariantsFromConfiguration(compile) {
        mapToMavenScope("compile")
    }

    tasks.withType(GenerateMavenPom::class).configureEach {
        doLast {
            val text = destination.readText()
            // Remove dependencies from pom, dev bundle is designed for gradle module metadata consumers
            destination.writeText(
                text.substringBefore("<dependencies>") + text.substringAfter("</dependencies>")
            )
        }
    }

    publishing {
        publications.create<MavenPublication>("devBundle") {
            artifactId = "dev-bundle"
            from(devBundleComponent)
        }
    }
}

val log4jPlugins = sourceSets.create("log4jPlugins")
configurations.named(log4jPlugins.compileClasspathConfigurationName) {
    extendsFrom(configurations.compileClasspath.get())
}
val alsoShade: Configuration = configurations.create("alsoShade")

configurations.consumable("runtimeConfiguration") {
    attributes.attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
    extendsFrom(configurations.getByName(sourceSets.main.get().runtimeElementsConfigurationName))
}

// Configure mockito agent that is needed in newer java versions
val mockitoAgent = configurations.register("mockitoAgent")
abstract class MockitoAgentProvider : CommandLineArgumentProvider {
    @get:CompileClasspath
    abstract val fileCollection: ConfigurableFileCollection

    override fun asArguments(): Iterable<String> {
        return listOf("-javaagent:" + fileCollection.files.single().absolutePath)
    }
}

dependencies {
    implementation(project(":paper-api"))

    // Leaf libraries
    implementation("com.github.thatsmusic99:ConfigurationMaster-API:v2.0.0-rc.3") { // Leaf config
        exclude(group = "org.yaml", module = "snakeyaml")
    }
    implementation("com.github.luben:zstd-jni:1.5.7-9") // Luminol - Buffered Linear
    implementation("net.openhft:zero-allocation-hashing:2026.0") // Luminol - Buffered Linear
    implementation("com.github.ben-manes.caffeine:caffeine:3.2.4")
    implementation(platform("ca.spottedleaf.leafpile:bom:1.3.3"))
    implementation("ca.spottedleaf.leafpile:common")
    implementation("ca.spottedleaf.leafpile:concurrentutil")
    implementation("ca.spottedleaf.leafpile:converter")
    implementation("ca.spottedleaf.leafpile:ioutil")
    implementation("org.jline:jline-terminal-ffm:4.4.6")
    implementation("net.minecrell:terminalconsoleappender:1.3.0")
    implementation("net.kyori:adventure-text-serializer-ansi")

    /*
      Required to add the missing Log4j2Plugins.dat file from log4j-core
      which has been removed by Mojang. Without it, log4j has to classload
      all its classes to check if they are plugins.
      Scanning takes about 1-2 seconds so adding this speeds up the server start.
     */
    implementation("org.apache.logging.log4j:log4j-core:2.26.0")
    log4jPlugins.annotationProcessorConfigurationName("org.apache.logging.log4j:log4j-core:2.26.0") // Needed to generate meta for our Log4j plugins
    runtimeOnly(log4jPlugins.output)
    alsoShade(log4jPlugins.output)

    implementation("com.velocitypowered:velocity-native:4.3.2-20261103.192818-3") { // Leaf
        isTransitive = false
    }
    implementation("io.netty:netty-codec-haproxy:4.2.17.Final") // Add support for proxy protocol
    implementation("org.apache.logging.log4j:log4j-iostreams:2.26.0")
    implementation("org.ow2.asm:asm-commons:9.11.1")
    implementation("org.spongepowered:configurate-yaml:4.2.0")

    // Purpur libraries
    implementation("org.mozilla:rhino-runtime:1.7.15.1")
    implementation("org.mozilla:rhino-engine:1.7.15.1")
    implementation("dev.omega24:upnp4j:1.0")

    // Deps that were previously in the API but have now been moved here for backwards compat, eventually to be removed
    runtimeOnly("commons-lang:commons-lang:2.6")
    runtimeOnly("org.xerial:sqlite-jdbc:3.49.1.0")
    runtimeOnly("com.mysql:mysql-connector-j:9.2.0")
    runtimeOnly("com.lmax:disruptor:3.4.4")
    implementation("com.googlecode.json-simple:json-simple:1.1.1") { // change to runtimeOnly once Timings is removed
        isTransitive = false // includes junit
    }

    testImplementation("io.github.classgraph:classgraph:4.8.184") // For mob goal test
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:6.0.3")
    testImplementation("org.junit.jupiter:junit-jupiter:6.0.3")
    testImplementation("org.junit.platform:junit-platform-suite-engine:6.0.3")
    testImplementation("org.hamcrest:hamcrest:2.2")
    testImplementation("org.mockito:mockito-core:5.22.0")
    mockitoAgent("org.mockito:mockito-core:5.22.0") { isTransitive = false } // Configure mockito agent that is needed in newer java versions
    testImplementation("org.ow2.asm:asm-tree:9.11.1")
    testImplementation("org.junit-pioneer:junit-pioneer:2.3.0") // CartesianTest

    // Spark
    implementation("me.lucko:spark-api:0.1-dev-284ead8-20260826.125727-1") // Leaf - Better spark integration
    implementation("me.lucko:spark-paper:1.10-dev-284ead8-20260826.125812-1") { // Leaf - Better spark integration
        // spark-paper is only usable as its shadow jar: the server code imports the relocated
        // me.lucko.spark.paper.common classes, which the plain project jar does not contain.
        attributes { attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.SHADOWED)) }
    }

    implementation("io.netty:netty-all:4.2.17.Final") // Leaf - io_uring support
}

tasks.jar {
    manifest {
        val git = Git(rootProject.layout.projectDirectory.path)
        val mcVersion = rootProject.providers.gradleProperty("mcVersion").get()
        val build = System.getenv("BUILD_NUMBER") ?: null
        val buildTime = providers.environmentVariable("BUILD_STARTED_AT").map(Instant::parse).orElse(Instant.EPOCH).get()
        val gitHash = git.exec(providers, "rev-parse", "--short=7", "HEAD").get().trim()
        val implementationVersion = "$mcVersion-${build ?: "DEV"}-$gitHash"
        val date = git.exec(providers, "show", "-s", "--format=%ci", gitHash).get().trim()
        val gitBranch = git.exec(providers, "rev-parse", "--abbrev-ref", "HEAD").get().trim()
        attributes(
            "Main-Class" to "org.bukkit.craftbukkit.Main",
            "Implementation-Title" to "FastPaper",
            "Implementation-Version" to implementationVersion,
            "Implementation-Vendor" to date,
            "Specification-Title" to "FastPaper",
            "Specification-Version" to project.version,
            "Specification-Vendor" to "DragonFixes",
            "Brand-Id" to "dragonfixes:fastpaper",
            "Brand-Name" to "FastPaper",
            "Build-Number" to (build ?: ""),
            "Build-Time" to buildTime.toString(),
            "Git-Branch" to gitBranch,
            "Git-Commit" to gitHash,
        )
        for (tld in setOf("net", "com", "org")) {
            attributes("$tld/bukkit", "Sealed" to true)
        }
    }
}

// Compile tests with -parameters for better junit parameterized test names
tasks.compileTestJava {
    options.compilerArgs.add("-parameters")
}

tasks.named<JavaCompile>(log4jPlugins.compileJavaTaskName) {
    options.compilerArgs.addAll(
        listOf(
            "-Alog4j.graalvm.groupId=${project.group}",
            "-Alog4j.graalvm.artifactId=${project.name}"
        )
    )
}

// Compile tasks need more than the default memory to avoid OOMs
tasks.withType<JavaCompile>().configureEach {
    options.forkOptions.memoryMaximumSize = "2G"
}

val scanJarForBadCalls = tasks.register<io.papermc.paperweight.tasks.ScanJarForBadCalls>("scanJarForBadCalls") {
    badAnnotations.add("Lio/papermc/paper/annotation/DoNotUse;")
    jarToScan.set(tasks.jar.flatMap { it.archiveFile })
    classpath.from(configurations.compileClasspath)
}
tasks.check {
    dependsOn(scanJarForBadCalls)
}

// Use TCA for console improvements
tasks.jar {
    val archiveOperations = services.archiveOperations
    from(alsoShade.elements.map {
        it.map { f ->
            if (f.asFile.isFile) {
                archiveOperations.zipTree(f.asFile)
            } else {
                f.asFile
            }
        }
    })
}

tasks.test {
    include("**/**TestSuite.class")
    workingDir = temporaryDir
    useJUnitPlatform {
        forkEvery = 1
        excludeTags("Slow")
    }

    // Configure mockito agent that is needed in newer java versions
    val provider = objects.newInstance<MockitoAgentProvider>()
    provider.fileCollection.from(mockitoAgent)
    jvmArgumentProviders.add(provider)

    // Hides repeated jline/joml warnings due to forking
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    systemProperty("joml.nounsafe", true)
}

tasks.withType<io.papermc.paperweight.tasks.CreateBundlerJar>().configureEach {
    extraManifestMainAttributes = mapOf(
        "Enable-Native-Access" to "ALL-UNNAMED",
    )
}

val generatedDir: java.nio.file.Path = layout.projectDirectory.dir("src/generated/java").asFile.toPath()
idea {
    module {
        generatedSourceDirs.add(generatedDir.toFile())
    }
}
sourceSets {
    main {
        java {
            srcDir(generatedDir)
        }
    }
}

fun TaskContainer.registerRunTask(
    name: String,
    block: JavaExec.() -> Unit
): TaskProvider<JavaExec> = register<JavaExec>(name) {
    group = "runs"
    mainClass.set("org.bukkit.craftbukkit.Main")
    standardInput = System.`in`
    workingDir = rootProject.layout.projectDirectory
        .dir(providers.gradleProperty("paper.runWorkDir").getOrElse("run"))
        .asFile
    javaLauncher.set(project.javaToolchains.launcherFor {
        languageVersion.set(JavaLanguageVersion.of(25))
        @Suppress("UnstableApiUsage")
        vendor.set(JvmVendorSpec.JETBRAINS)
    })
    jvmArgs("-XX:+AllowEnhancedClassRedefinition", "--enable-native-access=ALL-UNNAMED", "--add-modules=jdk.incubator.vector")

    if (rootProject.childProjects["test-plugin"] != null) {
        val testPluginJar = rootProject.project(":test-plugin").tasks.jar.flatMap { it.archiveFile }
        inputs.file(testPluginJar)
        args("-add-plugin=${testPluginJar.get().asFile.absolutePath}")
    }

    args("--nogui")
    systemProperty("net.kyori.adventure.text.warnWhenLegacyFormattingDetected", true)
    if (providers.gradleProperty("paper.runDisableWatchdog").getOrElse("false") == "true") {
        systemProperty("disable.watchdog", true)
    }
    systemProperty("io.papermc.paper.suppress.sout.nags", true)
    systemProperty("paper.alwaysPrintWarningState", true)
    systemProperty("paper.maxChatCommandInputSize", 32767)
    systemProperty("paper.disableMigrationDelay", true)
    systemProperty("joml.nounsafe", true)
    systemProperty("paper.updatingMinecraft", providers.gradleProperty("updatingMinecraft").getOrElse("false").toBoolean())

    val memoryGb = providers.gradleProperty("paper.runMemoryGb").getOrElse("2")
    minHeapSize = "${memoryGb}G"
    maxHeapSize = "${memoryGb}G"

    doFirst {
        workingDir.mkdirs()
    }

    block(this)
}

tasks.registerRunTask("runServer") {
    description = "Spin up a test server from the Mojang mapped server jar"
    classpath(tasks.jar)
    classpath(configurations.runtimeClasspath)
}

tasks.registerRunTask("runDevServer") {
    description = "Spin up a test server without assembling a jar"
    classpath(sourceSets.main.map { it.runtimeClasspath })
}

tasks.registerRunTask("runBundler") {
    description = "Spin up a test server from the Mojang mapped bundler jar"
    classpath(tasks.createBundlerJar.flatMap { it.outputZip })
    mainClass.set(null as String?)
}
tasks.registerRunTask("runPaperclip") {
    description = "Spin up a test server from the Mojang mapped Paperclip jar"
    classpath(tasks.createPaperclipJar.flatMap { it.outputZip })
    mainClass.set(null as String?)
}

// Server jar name: <project>-<mc-version>-<git-hash>-server.jar, e.g. fastpaper-26.3-59d2c636-server.jar
tasks.createPaperclipJar {
    val projectName = rootProject.name
    val mcVersion = rootProject.providers.gradleProperty("mcVersion").map { it.trim() }
    val gitHash = Git(rootProject.layout.projectDirectory.path)
        .exec(providers, "rev-parse", "--short=8", "HEAD").map { it.trim() }
    outputZip.set(layout.buildDirectory.file(mcVersion.zip(gitHash) { mc, hash ->
        "libs/$projectName-$mc-$hash-server.jar"
    }))
}

fill {
    project("paper")
    versionFamily(paperweight.minecraftVersion.map { it.split(".", "-").takeWhile { part -> part.toIntOrNull() != null }.take(2).joinToString(".") })
    version(paperweight.minecraftVersion)

    build {
        channel = providers.gradleProperty("channel").map { BuildChannel.valueOf(it.uppercase()) }

        downloads {
            register("server:default") {
                file = tasks.createPaperclipJar.flatMap { it.outputZip }
                nameResolver.set { project, _, version, build -> "$project-$version-$build.jar" }
            }
        }
    }
}

// FastPaper start - gameplay-parity tests (vanilla GameTest framework inside a real Paper server)
// ./gradlew :paper-server:runGameTests [-PgameTests=fastpaper:*] [-PgameTestPacks=<dir of datapacks>] [-PgameTestKeepWorld=true]
//                                     [-PgameTestJvmArgs="-Dfastpaper.nbtKeyFilter=false"]
// Fresh flat world in paper-server/build/gametest/run, test datapacks copied into world/datapacks, JUnit XML at
// paper-server/build/gametest/report.xml. Exit code = failed required tests, so the task fails when gameplay changed.
tasks.register<JavaExec>("runGameTests") {
    group = "verification"
    description = "Run GameTest-framework parity tests inside a real Paper server (see io.papermc.paper.fastpaper.gametest)"
    mainClass.set("org.bukkit.craftbukkit.Main")
    classpath(sourceSets.main.map { it.runtimeClasspath })
    // -PgameTestDir=<name> gives a run its own folder under build/, so suites can run side by side (with -PgameTestPort)
    val base = layout.buildDirectory.dir(providers.gradleProperty("gameTestDir").getOrElse("gametest"))
    val runDir = base.map { it.dir("run") }
    workingDir = runDir.get().asFile
    jvmArgs("--enable-native-access=ALL-UNNAMED", "--add-modules=jdk.incubator.vector", "-Xms2G", "-Xmx2G")
    systemProperty("com.mojang.eula.agree", true)
    systemProperty("joml.nounsafe", true)
    systemProperty("io.papermc.paper.suppress.sout.nags", true)
    systemProperty("paper.disableMigrationDelay", true)
    systemProperty("disable.watchdog", true)
    systemProperty("fastpaper.gametest", providers.gradleProperty("gameTests").getOrElse("*:*"))
    systemProperty("fastpaper.gametest.report", base.get().file("report.xml").asFile.absolutePath)
    val resultFile = base.get().file("result.txt").asFile
    systemProperty("fastpaper.gametest.result", resultFile.absolutePath)
    isIgnoreExitValue = true
    doLast {
        val failed = if (resultFile.isFile) resultFile.readText().trim().toIntOrNull() else null
        when {
            failed == null -> throw GradleException("GameTests did not finish (no result in $resultFile) - see the server log above")
            failed > 0 -> throw GradleException("$failed required GameTest(s) failed - see paper-server/build/gametest/report.xml")
            else -> logger.lifecycle("All required GameTests passed")
        }
    }
    args("--nogui", "--noconsole")
    // extra JVM flags for the test server, e.g. -PgameTestJvmArgs="-Dfastpaper.nbtKeyFilter=false"
    val extraJvmArgs = providers.gradleProperty("gameTestJvmArgs").orNull?.split(" ")?.filter { it.isNotBlank() } ?: emptyList()
    jvmArgs(extraJvmArgs)
    // The server ships with every optimisation on, including those that change gameplay or timing. The parity
    // suite compares against vanilla, so by default it pins those to vanilla: the FastPaper ones below
    // (unless -PgameTestJvmArgs names them) and the Leaf ones in leaf-global.yml (written in doFirst).
    // -PgameTestShippedDefaults=true runs the suite with the shipped defaults instead.
    val shippedDefaults = providers.gradleProperty("gameTestShippedDefaults").map { it.toBoolean() }.getOrElse(false)
    if (!shippedDefaults) {
        listOf("fastpaper.asyncEntities", "fastpaper.asyncPathfinding", "fastpaper.asyncLocate")
            .filter { key -> extraJvmArgs.none { it.startsWith("-D$key=") } }
            .forEach { systemProperty(it, false) }
    }
    // -PgameTestSecureSeed=true turns the secure seed and structures on, for fastpaper:secure_seed_locate
    val secureSeed = providers.gradleProperty("gameTestSecureSeed").map { it.toBoolean() }.getOrElse(false)
    // -PgameTestSleepingBlockEntity=false gives the ticks of hoppers that never sleep, which fastpaper:hopper_* expects
    val sleepingBlockEntity = providers.gradleProperty("gameTestSleepingBlockEntity").map { it.toBoolean() }.getOrElse(true)
    val packs = providers.gradleProperty("gameTestPacks").orElse(rootProject.layout.projectDirectory.dir("gametests/packs").asFile.absolutePath)
    val runDirFile = runDir.get().asFile
    val keepWorld = providers.gradleProperty("gameTestKeepWorld").map { it.toBoolean() }.getOrElse(false)
    val port = providers.gradleProperty("gameTestPort").getOrElse("25599") // FastPaper - lets two suites run on one machine
    doFirst {
        val dir = runDirFile
        if (!keepWorld) {
            dir.resolve("world").deleteRecursively()
        }
        dir.mkdirs()
        resultFile.delete()
        // Settings files from an earlier run would keep that run's values; each run starts from the defaults.
        val configDir = dir.resolve("config")
        listOf("fastpaper-global.yml", "leaf-global.yml", "gale-global.yml", "gale-world-defaults.yml").forEach { configDir.resolve(it).delete() }
        if (!shippedDefaults) {
            // Leaf options that change gameplay or timing, pinned to vanilla; Leaf adds every other key with its default.
            configDir.mkdirs()
            configDir.resolve("leaf-global.yml").writeText(
                """
                |async:
                |  async-mob-spawning:
                |    enabled: false
                |performance:
                |  dab:
                |    enabled: false
                |  faster-random-generator:
                |    enabled: false
                |  throttle-mob-spawning:
                |    enabled: false
                |  datapack:
                |    skip-inactive-entity-for-execute-command: false
                |  despawn-time:
                |    proactive-weak-loading-despawn: false
                |  optimize-no-action-time:
                |    disable-light-check: false
                |  only-tick-items-in-hand: false
                |  optimize-player-movement: false
                |  optimize-random-tick: false
                |  optimize-waypoint: false
                |  optimized-powered-rails: false
                |  optimize-entity-activation: false
                |  optimize-mob-spawning: false
                |  optimize-mob-despawn: false
                |  sleeping-block-entity: $sleepingBlockEntity
                |network:
                |  async-switch-state: false
                |misc:
                |  secure-seed:
                |    enabled: $secureSeed
                |""".trimMargin()
            )
        }
        dir.resolve("eula.txt").writeText("eula=true\n")
        dir.resolve("server.properties").writeText(
            listOf(
                "level-type=minecraft\\:flat", "generate-structures=$secureSeed", "online-mode=false", "server-port=$port",
                "spawn-protection=0", "view-distance=4", "simulation-distance=4", "enable-query=false",
                "spawn-monsters=false", "spawn-animals=false", "max-players=1"
            ).joinToString("\n", postfix = "\n")
        )
        val src = File(packs.get())
        val dst = dir.resolve("world/datapacks")
        dst.mkdirs()
        src.listFiles()?.filter { it.isDirectory || it.name.endsWith(".zip") }?.forEach { it.copyRecursively(dst.resolve(it.name), overwrite = true) }
    }
}
// FastPaper end - gameplay-parity tests
