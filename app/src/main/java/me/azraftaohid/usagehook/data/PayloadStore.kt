package me.azraftaohid.usagehook.data

import android.content.Context
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

interface PayloadStore {
    fun save(entryId: String, jsonBody: String): Int?

    fun read(entryId: String): String?

    fun pruneTo(retainedEntryIds: Set<String>)

    fun clearAll()
}

object NoOpPayloadStore : PayloadStore {
    override fun save(entryId: String, jsonBody: String): Int? = null

    override fun read(entryId: String): String? = null

    override fun pruneTo(retainedEntryIds: Set<String>) = Unit

    override fun clearAll() = Unit
}

class FilePayloadStore(
    private val directory: File,
    private val maxUncompressedBytes: Int = DEFAULT_MAX_UNCOMPRESSED_BYTES
) : PayloadStore {

    constructor(
        context: Context,
        maxUncompressedBytes: Int = DEFAULT_MAX_UNCOMPRESSED_BYTES
    ) : this(
        directory = context.applicationContext.filesDir.resolve(DIRECTORY_NAME),
        maxUncompressedBytes = maxUncompressedBytes
    )

    override fun save(entryId: String, jsonBody: String): Int? {
        if (!isValidEntryId(entryId)) return null
        val uncompressedBytes = jsonBody.toByteArray(StandardCharsets.UTF_8)
        if (uncompressedBytes.size > maxUncompressedBytes) return null

        var tempFile: File? = null
        return try {
            if (!directory.exists() && !directory.mkdirs() && !directory.isDirectory) {
                return null
            }
            if (!directory.isDirectory) return null

            val targetFile = File(directory, "$entryId$FILE_SUFFIX")
            val candidateTemp = File(directory, "$TEMP_PREFIX$entryId-${UUID.randomUUID()}$TEMP_SUFFIX")
            tempFile = candidateTemp

            GZIPOutputStream(candidateTemp.outputStream().buffered()).use { gzip ->
                gzip.write(uncompressedBytes)
            }

            moveAtomicallyOrReplace(candidateTemp, targetFile)
            tempFile = null
            uncompressedBytes.size
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        } finally {
            tempFile?.let { file ->
                runCatching { file.delete() }
            }
        }
    }

    override fun read(entryId: String): String? {
        if (!isValidEntryId(entryId)) return null
        val targetFile = File(directory, "$entryId$FILE_SUFFIX")
        if (!targetFile.isFile) return null

        return try {
            val buffer = ByteArray(IO_BUFFER_SIZE)
            val output = ByteArrayOutputStream()
            GZIPInputStream(targetFile.inputStream().buffered()).use { gzip ->
                var totalRead = 0
                while (true) {
                    val count = gzip.read(buffer)
                    if (count == -1) break
                    totalRead += count
                    if (totalRead > maxUncompressedBytes) {
                        return null
                    }
                    output.write(buffer, 0, count)
                }
            }
            output.toString(StandardCharsets.UTF_8.name())
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    override fun pruneTo(retainedEntryIds: Set<String>) {
        runCatching {
            if (!directory.isDirectory) return
            val children = directory.listFiles() ?: return
            for (child in children) {
                if (!child.isFile) continue
                val name = child.name
                if (name.startsWith(TEMP_PREFIX) && name.endsWith(TEMP_SUFFIX)) {
                    runCatching { child.delete() }
                    continue
                }
                if (!name.endsWith(FILE_SUFFIX)) continue
                val entryId = name.removeSuffix(FILE_SUFFIX)
                if (entryId !in retainedEntryIds) {
                    runCatching { child.delete() }
                }
            }
        }
    }

    override fun clearAll() {
        runCatching {
            if (!directory.isDirectory) return
            val children = directory.listFiles() ?: return
            for (child in children) {
                if (child.isFile) {
                    runCatching { child.delete() }
                }
            }
        }
    }

    private fun moveAtomicallyOrReplace(source: File, target: File) {
        val sourcePath = source.toPath()
        val targetPath = target.toPath()
        try {
            Files.move(
                sourcePath,
                targetPath,
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(
                sourcePath,
                targetPath,
                StandardCopyOption.REPLACE_EXISTING
            )
        }
    }

    companion object {
        const val DIRECTORY_NAME = "delivery_payloads"
        const val FILE_SUFFIX = ".json.gz"
        const val DEFAULT_MAX_UNCOMPRESSED_BYTES = 2 * 1024 * 1024
        private const val TEMP_PREFIX = ".tmp-"
        private const val TEMP_SUFFIX = ".gz"
        private const val IO_BUFFER_SIZE = 8 * 1024
        private val SAFE_ENTRY_ID_REGEX = Regex("^[A-Za-z0-9_-]+$")

        fun isValidEntryId(entryId: String): Boolean {
            return entryId.isNotEmpty() && SAFE_ENTRY_ID_REGEX.matches(entryId)
        }
    }
}
