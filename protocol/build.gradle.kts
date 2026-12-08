plugins {
    `java-library`
}

// Must stay Java-8 bytecode and avoid APIs missing on Android 4.4 (java.nio.file,
// java.util.function, streams, java.time). D8 desugars lambdas for API 19.
tasks.withType<JavaCompile>().configureEach {
    options.release.set(8)
    options.encoding = "UTF-8"
    options.compilerArgs.add("-Xlint:-options")
}

dependencies {
    testImplementation(libs.junit4)
}
