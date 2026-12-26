package io.github.jonassjoh.kronaby.android.diagnostics

import java.io.File
import java.io.IOException
import java.io.OutputStream

/** Opens once, writes a UTF-8 snapshot and closes before reporting success. */
internal fun writeDiagnosticText(text: String, openDestination: () -> OutputStream?) {
    val stream = openDestination() ?: throw IOException("Document provider returned no output stream")
    stream.bufferedWriter(Charsets.UTF_8).use { it.write(text) }
}

/**
 * Writes the copy of the log that Share hands to another app. Every share gets a file name of its own and removes
 * the copies before it, so that a read grant from an earlier share never shows a later log.
 */
internal fun writeSharedLog(directory: File, name: String, text: String): File {
    directory.mkdirs()
    directory.listFiles()?.forEach { it.delete() }
    return File(directory, name).apply { writeText(text) }
}
