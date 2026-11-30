plugins {
    java
}

group = "gg.drak.fastpaper"
version = providers.gradleProperty("loaderVersion").getOrElse("1.0.0")

// Minecraft version the loader asks for by default, read from the FastPaper build.
val mcVersion = providers.fileContents(layout.projectDirectory.file("../gradle.properties")).asText.map { text ->
    Regex("""(?m)^mcVersion\s*=\s*(\S+)""").find(text)?.groupValues?.get(1) ?: "26.3"
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

repositories {
    mavenCentral()
}

dependencies {
    testImplementation(platform("org.junit:junit-bom:5.13.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = Charsets.UTF_8.name()
    // Java 8 bytecode: any JVM can start the loader and be told which Java FastPaper needs.
    options.release = 8
    options.compilerArgs.add("-Xlint:-options")
}

tasks.compileTestJava {
    options.release = 25
}

tasks.test {
    useJUnitPlatform()
}

tasks.jar {
    archiveFileName = "fastpaperloader.jar"
    inputs.property("mcVersion", mcVersion)
    manifest {
        attributes(
            "Main-Class" to "gg.drak.fastpaper.loader.FastPaperLoader",
            "Implementation-Title" to "FastPaper Loader",
            "Implementation-Version" to project.version,
            "FastPaper-Minecraft-Version" to mcVersion.get(),
        )
    }
}
