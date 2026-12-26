package com.granify.app.sharing

import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal const val TEMPORARY = ".tmp"

private val lenient = Json { ignoreUnknownKeys = true }

/** An unreadable file counts as missing: losing a day's counts is better than failing for good. */
internal fun <T> File.readJson(serializer: KSerializer<T>): T? {
    if (!exists()) return null
    return runCatching { lenient.decodeFromString(serializer, readText()) }.getOrNull()
}

internal fun <T> File.replaceWith(serializer: KSerializer<T>, value: T) {
    replaceWith(Json.encodeToString(serializer, value))
}

internal fun File.files(): List<File> = listFiles().orEmpty().filterNot { it.name.endsWith(TEMPORARY) }

internal fun File.moveInto(folder: File, name: String) {
    folder.mkdirs()
    check(renameTo(File(folder, name))) { "Could not move $name" }
}

/** Never leaves a half-written file behind. */
internal fun File.replaceWith(text: String) {
    parentFile?.mkdirs()
    val temporary = File(parentFile, name + TEMPORARY)
    temporary.writeText(text)
    // Unlike renameTo, this also replaces an existing file on Windows, where the tests run too.
    Files.move(temporary.toPath(), toPath(), StandardCopyOption.ATOMIC_MOVE)
}
