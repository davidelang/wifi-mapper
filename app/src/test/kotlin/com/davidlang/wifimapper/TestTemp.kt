package com.davidlang.wifimapper

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/** One directory for a test. The caller deletes it before the test returns. */
internal object TestTemp {
    fun create(prefix: String): File {
        val parent = parent()
        Files.createDirectories(parent)
        return Files.createTempDirectory(parent, prefix).toFile()
    }

    private fun parent(): Path {
        val configured = System.getProperty("java.io.tmpdir")
        if (!configured.isNullOrBlank() && !onRamDisk(configured)) {
            return File(configured).toPath()
        }
        return appBuild().toPath()
    }

    /** `/tmp` and `/var/tmp` are a ram disk. `java.io.tmpdir` does not follow `TMPDIR`. */
    private fun onRamDisk(path: String): Boolean {
        val canonical = try {
            File(path).canonicalPath
        } catch (_: IOException) {
            File(path).absolutePath
        }.trimEnd('/')
        return canonical == "/tmp" ||
            canonical == "/var/tmp" ||
            canonical.startsWith("/tmp/") ||
            canonical.startsWith("/var/tmp/")
    }

    private fun appBuild(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            if (File(dir, "app/build.gradle.kts").isFile) return File(dir, "app/build")
            if (dir.name == "app" && File(dir, "build.gradle.kts").isFile) return File(dir, "build")
            dir = dir.parentFile
        }
        return File("build")
    }
}
