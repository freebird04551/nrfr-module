val moduleVersion = "0.4.8"

tasks.register<Zip>("assembleModule") {
    group = "distribution"
    description = "Build the KernelSU/APatch flashable module ZIP"
    dependsOn(":backend:dex")

    archiveFileName.set("Nrfr-Module-v$moduleVersion.zip")
    destinationDirectory.set(layout.buildDirectory.dir("outputs/module"))

    doFirst {
        destinationDirectory.get().asFile.listFiles()
            ?.filter { it.isFile && it.name.startsWith("Nrfr-Module-v") && it.extension == "zip" }
            ?.forEach { oldArchive ->
                check(oldArchive.delete()) { "Unable to remove old module archive: $oldArchive" }
            }
    }

    from(layout.projectDirectory.dir("module"))
    from(layout.projectDirectory.file("LICENSE"))
    from(layout.projectDirectory.file("backend/build/dex/classes.dex")) {
        into("bin")
        rename { "nrfr.dex" }
    }
}
