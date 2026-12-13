package com.example.pcvm.dos

import java.io.File
import java.io.RandomAccessFile

data class VirtualFileEntry(
    val name: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val isExecutable: Boolean,
    val isSource: Boolean
)

/**
 * Persistent virtual C:\ drive backed by app-private storage.
 * Provides DOS-compatible 8.3 filename lookup and host file import/export.
 */
class VirtualDisk(val rootDir: File) {
    init {
        if (!rootDir.exists()) {
            rootDir.mkdirs()
        }
    }

    fun sanitizeDosName(rawName: String): String {
        val cleaned = rawName
            .trim()
            .replace('\\', '/')
            .substringAfterLast('/')
            .removePrefix("C:")
            .removePrefix("c:")
            .trimStart('/')
        // Keep safe filename characters
        return cleaned.replace(Regex("[^A-Za-z0-9._-]"), "_").uppercase()
    }

    fun resolveFile(dosPath: String): File {
        val name = sanitizeDosName(dosPath)
        // Case-insensitive match against existing files
        val existing = rootDir.listFiles()?.firstOrNull {
            it.isFile && it.name.equals(name, ignoreCase = true)
        }
        return existing ?: File(rootDir, name)
    }

    fun exists(name: String): Boolean = resolveFile(name).isFile

    fun listFiles(): List<VirtualFileEntry> {
        val files = rootDir.listFiles()?.filter { it.isFile } ?: emptyList()
        return files.sortedWith(
            compareByDescending<File> {
                val u = it.name.uppercase()
                u.endsWith(".COM") || u.endsWith(".EXE")
            }.thenBy { it.name.uppercase() }
        ).map { f ->
            val u = f.name.uppercase()
            VirtualFileEntry(
                name = f.name,
                sizeBytes = f.length(),
                lastModifiedMs = f.lastModified(),
                isExecutable = u.endsWith(".COM") || u.endsWith(".EXE") || u.endsWith(".BAT"),
                isSource = u.endsWith(".ASM") || u.endsWith(".TXT")
            )
        }
    }

    fun readBytes(name: String): ByteArray? {
        val f = resolveFile(name)
        return if (f.isFile) f.readBytes() else null
    }

    fun readText(name: String): String? = readBytes(name)?.toString(Charsets.UTF_8)

    fun writeBytes(name: String, data: ByteArray): File {
        val clean = sanitizeDosName(name)
        val f = File(rootDir, clean)
        f.writeBytes(data)
        return f
    }

    fun writeText(name: String, text: String): File =
        writeBytes(name, text.toByteArray(Charsets.UTF_8))

    fun deleteFile(name: String): Boolean {
        val f = resolveFile(name)
        return f.isFile && f.delete()
    }

    fun openRandomAccess(name: String, createIfMissing: Boolean): RandomAccessFile? {
        val f = resolveFile(name)
        if (!f.exists()) {
            if (!createIfMissing) return null
            f.createNewFile()
        }
        return RandomAccessFile(f, "rw")
    }

    fun totalUsedBytes(): Long =
        rootDir.listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L
}
