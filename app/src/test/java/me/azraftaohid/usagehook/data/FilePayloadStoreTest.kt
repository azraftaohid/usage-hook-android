package me.azraftaohid.usagehook.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.zip.GZIPOutputStream

class FilePayloadStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `save and read roundtrip stores gzip-compressed UTF-8 JSON and returns uncompressed byte length`() {
        val dir = File(tempFolder.newFolder(), "delivery_payloads")
        val store = FilePayloadStore(dir)
        val payload = buildString {
            append("""{"schemaVersion":1,"syncId":"sync-1","note":"café — 日本語","items":[""")
            append((1..100).joinToString(",") { """{"pkg":"com.example.app$it","ms":12345}""" })
            append("]}")
        }
        val expectedBytes = payload.toByteArray(StandardCharsets.UTF_8).size

        val savedBytes = store.save("sync-1", payload)
        assertEquals(expectedBytes, savedBytes)

        val gzFile = File(dir, "sync-1.json.gz")
        assertTrue(gzFile.isFile)

        // Verify GZIP magic header (0x1f, 0x8b) and actual compression
        val raw = gzFile.readBytes()
        assertTrue(raw.size >= 2)
        assertEquals(0x1f.toByte(), raw[0])
        assertEquals(0x8b.toByte(), raw[1])
        assertTrue("Expected gzipped file (${raw.size}) to be smaller than raw ($expectedBytes)", raw.size < expectedBytes)

        // Verify exact UTF-8 roundtrip and no leftover temp files
        assertEquals(payload, store.read("sync-1"))
        assertEquals(listOf("sync-1.json.gz"), dir.listFiles()?.map { it.name })
    }

    @Test
    fun `save atomically overwrites an existing payload for the same entryId`() {
        val dir = tempFolder.newFolder()
        val store = FilePayloadStore(dir)

        val first = """{"version":1,"body":"initial"}"""
        val second = """{"version":2,"body":"updated-payload"}"""

        assertEquals(first.toByteArray(StandardCharsets.UTF_8).size, store.save("entry_42", first))
        assertEquals(first, store.read("entry_42"))

        assertEquals(second.toByteArray(StandardCharsets.UTF_8).size, store.save("entry_42", second))
        assertEquals(second, store.read("entry_42"))
        assertEquals(listOf("entry_42.json.gz"), dir.listFiles()?.map { it.name })
    }

    @Test
    fun `rejects invalid and path-traversal entryIds on both save and read`() {
        val parent = tempFolder.newFolder()
        val dir = File(parent, "delivery_payloads")
        val store = FilePayloadStore(dir)

        // Place a valid file outside and a decoy file inside to ensure read cannot reach them
        val outsideFile = File(parent, "secret.json.gz")
        GZIPOutputStream(outsideFile.outputStream()).use { it.write("""{"secret":true}""".toByteArray()) }

        val invalidIds = listOf(
            "",
            " ",
            ".",
            "..",
            "../secret",
            "..\\secret",
            "nested/id",
            "nested\\id",
            "entry.with.dots",
            "entry with spaces",
            "entry\u0000id"
        )

        for (badId in invalidIds) {
            assertNull("Expected save to reject '$badId'", store.save(badId, """{"ok":true}"""))
            assertNull("Expected read to reject '$badId'", store.read(badId))
        }

        assertFalse(dir.exists())
        assertTrue(outsideFile.isFile)
    }

    @Test
    fun `enforces max uncompressed size guard on save and read`() {
        val dir = tempFolder.newFolder()
        val store = FilePayloadStore(dir, maxUncompressedBytes = 64)

        val withinLimit = "a".repeat(64)
        val overLimit = "a".repeat(65)

        assertEquals(64, store.save("ok-entry", withinLimit))
        assertEquals(withinLimit, store.read("ok-entry"))

        assertNull(store.save("too-big", overLimit))
        assertFalse(File(dir, "too-big.json.gz").exists())

        // Simulate a gzipped file on disk whose uncompressed size exceeds the guard
        val largeStore = FilePayloadStore(dir, maxUncompressedBytes = 1024)
        assertNotNull(largeStore.save("disk-big", "b".repeat(200)))
        assertNull(store.read("disk-big"))
    }

    @Test
    fun `pruneTo removes only unretained payload files and clearAll removes all stored payloads`() {
        val dir = tempFolder.newFolder()
        val store = FilePayloadStore(dir)

        store.save("id-1", """{"n":1}""")
        store.save("id-2", """{"n":2}""")
        store.save("id-3", """{"n":3}""")

        // Simulate a stale leftover temp file from a prior process kill
        val staleTemp = File(dir, ".tmp-id-99-stale.gz")
        staleTemp.writeText("partial-gzip")
        assertTrue(staleTemp.isFile)

        store.pruneTo(setOf("id-2"))

        assertNull(store.read("id-1"))
        assertEquals("""{"n":2}""", store.read("id-2"))
        assertNull(store.read("id-3"))
        assertFalse(File(dir, "id-1.json.gz").exists())
        assertTrue(File(dir, "id-2.json.gz").exists())
        assertFalse(File(dir, "id-3.json.gz").exists())
        assertFalse("Expected stale temp file to be pruned", staleTemp.exists())

        store.clearAll()
        assertNull(store.read("id-2"))
        assertTrue(dir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `handles missing files, corrupted gzip bytes, and I-O failures gracefully`() {
        val dir = tempFolder.newFolder()
        val store = FilePayloadStore(dir)

        assertNull(store.read("does-not-exist"))

        val corruptFile = File(dir, "corrupt-1.json.gz")
        corruptFile.writeBytes(byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05))
        assertNull(store.read("corrupt-1"))

        // Point store at a regular file instead of a directory to force an I/O failure on save
        val notADir = tempFolder.newFile("regular_file")
        val brokenStore = FilePayloadStore(notADir)
        assertNull(brokenStore.save("id-1", """{"a":1}"""))
        assertNull(brokenStore.read("id-1"))
        brokenStore.pruneTo(emptySet())
        brokenStore.clearAll()
    }

    @Test
    fun `NoOpPayloadStore safely no-ops all operations`() {
        assertNull(NoOpPayloadStore.save("id-1", """{"a":1}"""))
        assertNull(NoOpPayloadStore.read("id-1"))
        NoOpPayloadStore.pruneTo(setOf("id-1"))
        NoOpPayloadStore.clearAll()
    }
}
