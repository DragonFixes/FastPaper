// The loader is a standalone build: the root build applies paperweight,
// checkstyle and a Java 25 release to every subproject, while the loader must
// run on old JVMs so it can tell their owners which Java FastPaper needs.
rootProject.name = "fastpaper-loader"
