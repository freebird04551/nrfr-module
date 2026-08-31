plugins {
    `java-library`
}

val sdkRoot = providers.environmentVariable("ANDROID_SDK_ROOT")
    .orElse(providers.environmentVariable("ANDROID_HOME"))
    .orElse(providers.environmentVariable("LOCALAPPDATA").map { "$it/Android/Sdk" })

val sdkDirectory = file(sdkRoot.get())
val platformsDirectory = sdkDirectory.resolve("platforms")
val androidJar = platformsDirectory.listFiles()
    ?.filter { it.isDirectory && it.name.startsWith("android-") }
    ?.maxByOrNull { it.name.removePrefix("android-").toIntOrNull() ?: 0 }
    ?.resolve("android.jar")
    ?.takeIf { it.isFile }
    ?: error("Android SDK platform android.jar was not found under $platformsDirectory")

dependencies {
    compileOnly(files(androidJar))
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(17)
}

val isWindows = System.getProperty("os.name").lowercase().contains("windows")
val d8Name = if (isWindows) "d8.bat" else "d8"
val buildToolsDirectory = sdkDirectory.resolve("build-tools")
val d8Executable = buildToolsDirectory.listFiles()
    ?.filter { it.isDirectory }
    ?.sortedByDescending { it.name }
    ?.map { it.resolve(d8Name) }
    ?.firstOrNull { it.isFile }
    ?: error("Android SDK d8 was not found under $buildToolsDirectory")

val dexDirectory = layout.buildDirectory.dir("dex")

tasks.register<Exec>("dex") {
    group = "build"
    description = "Compile the root command backend to a raw DEX file"
    dependsOn(tasks.jar)

    doFirst {
        delete(dexDirectory)
        dexDirectory.get().asFile.mkdirs()
    }

    commandLine(
        d8Executable,
        "--min-api", "30",
        "--output", dexDirectory.get().asFile,
        tasks.jar.get().archiveFile.get().asFile,
    )
}
