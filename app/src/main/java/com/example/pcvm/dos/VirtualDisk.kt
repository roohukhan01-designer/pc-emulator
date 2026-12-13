package com.example.pcvm.dos

import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.zip.ZipInputStream

data class VirtualFileEntry(
    val name: String,
    val relativePath: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val isExecutable: Boolean
)

data class ZipInstallResult(
    val ok: Boolean,
    val folderName: String,
    val filesExtracted: Int,
    val executablesFound: List<String>,
    val message: String
)

/**
 * Persistent virtual C:\ drive with full hierarchical subdirectories,
 * current working directory (CWD), DOS path resolution, and .ZIP package installation.
 */
class VirtualDisk(val rootDir: File) {
    @Volatile
    var currentRelDir: String = "" // "" = C:\, "GAMES" = C:\GAMES
        private set

    init {
        if (!rootDir.exists()) {
            rootDir.mkdirs()
        }
    }

    fun currentDosPrompt(): String =
        if (currentRelDir.isEmpty()) "C:\\>" else "C:\\${currentRelDir.replace('/', '\\')}>"

    fun currentDosPath(): String =
        if (currentRelDir.isEmpty()) "" else currentRelDir.replace('/', '\\')

    fun resetCwd() {
        currentRelDir = ""
    }

    fun sanitizeSegment(seg: String): String =
        seg.trim().replace(Regex("[^A-Za-z0-9._-]"), "_").uppercase()

    private fun resolveTargetFile(dosPath: String): File {
        var p = dosPath.trim().replace('\\', '/')
        val fromRoot = p.startsWith("C:/", ignoreCase = true) ||
            p.startsWith("C:", ignoreCase = true) ||
            p.startsWith("/")
        p = p.removePrefix("C:").removePrefix("c:").trimStart('/')

        val parts = ArrayList<String>()
        if (!fromRoot && currentRelDir.isNotEmpty()) {
            parts.addAll(currentRelDir.split('/').filter { it.isNotEmpty() })
        }
        for (raw in p.split('/')) {
            when (raw) {
                "", "." -> {}
                ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1)
                else -> parts.add(sanitizeSegment(raw))
            }
        }

        var cur = rootDir
        for (part in parts) {
            val match = cur.listFiles()?.firstOrNull { it.name.equals(part, ignoreCase = true) }
            cur = match ?: File(cur, part)
        }
        return cur
    }

    fun resolveFile(dosPath: String): File = resolveTargetFile(dosPath)

    fun relativePathOf(file: File): String {
        val rootPath = rootDir.canonicalPath
        val filePath = file.canonicalPath
        if (!filePath.startsWith(rootPath)) return file.name
        return filePath.removePrefix(rootPath).trimStart(File.separatorChar).replace(File.separatorChar, '/')
    }

    fun exists(dosPath: String): Boolean = resolveTargetFile(dosPath).isFile

    fun dirExists(dosPath: String): Boolean = resolveTargetFile(dosPath).isDirectory

    fun changeDir(dosPath: String): Boolean {
        val target = resolveTargetFile(dosPath)
        if (!target.isDirectory) return false
        val rel = relativePathOf(target)
        currentRelDir = if (rel == "." || rel == rootDir.name) "" else rel
        return true
    }

    fun makeDir(dosPath: String): Boolean {
        val target = resolveTargetFile(dosPath)
        if (target.exists()) return target.isDirectory
        return target.mkdirs()
    }

    fun removeDir(dosPath: String): Boolean {
        val target = resolveTargetFile(dosPath)
        if (!target.isDirectory || target.canonicalPath == rootDir.canonicalPath) return false
        return target.delete()
    }

    fun listFiles(relDir: String = currentRelDir): List<VirtualFileEntry> {
        val dir = if (relDir.isEmpty()) rootDir else resolveTargetFile("C:/$relDir")
        val children = dir.listFiles() ?: return emptyList()
        return children.sortedWith(
            compareByDescending<File> { it.isDirectory }
                .thenByDescending {
                    val u = it.name.uppercase()
                    u.endsWith(".COM") || u.endsWith(".EXE")
                }
                .thenBy { it.name.uppercase() }
        ).map { f ->
            val u = f.name.uppercase()
            VirtualFileEntry(
                name = f.name,
                relativePath = relativePathOf(f),
                isDirectory = f.isDirectory,
                sizeBytes = if (f.isFile) f.length() else 0L,
                lastModifiedMs = f.lastModified(),
                isExecutable = f.isFile && (u.endsWith(".COM") || u.endsWith(".EXE") || u.endsWith(".BAT"))
            )
        }
    }

    fun listAllExecutables(): List<VirtualFileEntry> {
        val out = mutableListOf<VirtualFileEntry>()
        fun walk(dir: File) {
            dir.listFiles()?.forEach { f ->
                if (f.isDirectory) {
                    walk(f)
                } else {
                    val u = f.name.uppercase()
                    if (u.endsWith(".COM") || u.endsWith(".EXE") || u.endsWith(".BAT")) {
                        out.add(
                            VirtualFileEntry(
                                name = f.name,
                                relativePath = relativePathOf(f),
                                isDirectory = false,
                                sizeBytes = f.length(),
                                lastModifiedMs = f.lastModified(),
                                isExecutable = true
                            )
                        )
                    }
                }
            }
        }
        walk(rootDir)
        return out.sortedBy { it.relativePath.uppercase() }
    }

    fun readBytes(dosPath: String): ByteArray? {
        val f = resolveTargetFile(dosPath)
        return if (f.isFile) f.readBytes() else null
    }

    fun readText(dosPath: String): String? = readBytes(dosPath)?.toString(Charsets.UTF_8)

    fun writeBytes(dosPath: String, data: ByteArray): File {
        val f = resolveTargetFile(dosPath)
        f.parentFile?.mkdirs()
        f.writeBytes(data)
        return f
    }

    fun writeText(dosPath: String, text: String): File =
        writeBytes(dosPath, text.toByteArray(Charsets.UTF_8))

    fun deleteFile(dosPath: String): Boolean {
        val f = resolveTargetFile(dosPath)
        return if (f.isDirectory) f.deleteRecursively() else (f.isFile && f.delete())
    }

    fun openRandomAccess(dosPath: String, createIfMissing: Boolean): RandomAccessFile? {
        val f = resolveTargetFile(dosPath)
        if (!f.exists()) {
            if (!createIfMissing) return null
            f.parentFile?.mkdirs()
            f.createNewFile()
        }
        if (!f.isFile) return null
        return RandomAccessFile(f, "rw")
    }

    /**
     * Extracts a .ZIP PC app/game package into C:\APPS\<NAME>\ (preserving folder structure).
     */
    fun installZipArchive(archiveName: String, input: InputStream): ZipInstallResult {
        val baseFolder = sanitizeSegment(
            archiveName.substringBeforeLast('.').ifBlank { "APP" }
        ).take(16)
        val targetRoot = File(File(rootDir, "APPS"), baseFolder)
        targetRoot.mkdirs()

        var extracted = 0
        val executables = mutableListOf<String>()
        val targetCanon = targetRoot.canonicalPath

        try {
            ZipInputStream(input).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    val cleanName = entry.name.replace('\\', '/').trimStart('/')
                    if (cleanName.isNotEmpty() && !cleanName.contains("..")) {
                        val outFile = File(targetRoot, cleanName)
                        if (outFile.canonicalPath.startsWith(targetCanon)) {
                            if (entry.isDirectory) {
                                outFile.mkdirs()
                            } else {
                                outFile.parentFile?.mkdirs()
                                outFile.outputStream().use { fos ->
                                    zis.copyTo(fos)
                                }
                                extracted++
                                val u = outFile.name.uppercase()
                                if (u.endsWith(".COM") || u.endsWith(".EXE") || u.endsWith(".BAT")) {
                                    executables.add(relativePathOf(outFile))
                                }
                            }
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
        } catch (e: Exception) {
            return ZipInstallResult(
                ok = false,
                folderName = "APPS/$baseFolder",
                filesExtracted = extracted,
                executablesFound = executables,
                message = "ZIP extraction error: ${e.message ?: "Corrupt archive"}"
            )
        }

        return ZipInstallResult(
            ok = extracted > 0,
            folderName = "APPS/$baseFolder",
            filesExtracted = extracted,
            executablesFound = executables,
            message = if (extracted > 0) {
                "Installed $extracted file(s) to C:\\APPS\\$baseFolder"
            } else {
                "Archive contained no extractable files."
            }
        )
    }

    fun totalUsedBytes(): Long {
        fun sumDir(d: File): Long = d.listFiles()?.sumOf {
            if (it.isDirectory) sumDir(it) else it.length()
        } ?: 0L
        return sumDir(rootDir)
    }
}
