package dev.ringlab.app.ui

import java.io.File

/** Finds the Gradle root (the folder holding settings.gradle.kts) from the test working directory (app/app). */
object SourceTree {
    val root: File by lazy {
        var dir: File? = File("").absoluteFile
        while (dir != null && !File(dir, "settings.gradle.kts").exists()) dir = dir.parentFile
        requireNotNull(dir) { "settings.gradle.kts not found above ${File("").absolutePath}" }
    }

    fun file(path: String): File = File(root, path)

    fun kotlinFiles(path: String): List<File> =
        file(path).walkTopDown().filter { it.isFile && it.extension == "kt" }.sortedBy { it.path }.toList()

    fun relative(f: File): String = f.relativeTo(root).invariantSeparatorsPath
}
