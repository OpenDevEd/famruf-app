package net.famruf.main

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File

class UpdateBlobTest {
    /** Test-only key: bytes 0..63. Never a real key. */
    private val key = (0 until 64).joinToString("") { "%02x".format(it) }

    private fun res(name: String) = File(javaClass.classLoader!!.getResource(name)!!.toURI())
    private fun tmp() = File.createTempFile("famruf", ".bin").apply { deleteOnExit() }

    @Test fun decryptsFileWrittenByPythonTool() {
        val out = tmp()
        val tag = UpdateBlob.decrypt(res("update-fixture.bin"), out, key)
        assertArrayEquals(res("plain.bin").readBytes(), out.readBytes())
        assertEquals("370051972188ed3ffd78181e90bd4bf8053666bfb8d5865e2db33fef33f8fd3a", tag)
    }

    @Test fun roundTrip() {
        val plain = ByteArray(200_000) { (it * 31).toByte() }
        val blob = tmp().apply { writeBytes(UpdateBlob.encrypt(plain, key, ByteArray(16) { 7 })) }
        val out = tmp()
        UpdateBlob.decrypt(blob, out, key)
        assertArrayEquals(plain, out.readBytes())
    }

    @Test fun rejectsTamperedFile() {
        val bytes = res("update-fixture.bin").readBytes()
        bytes[100] = (bytes[100].toInt() xor 1).toByte()
        val blob = tmp().apply { writeBytes(bytes) }
        assertThrows(UpdateBlob.Invalid::class.java) { UpdateBlob.decrypt(blob, tmp(), key) }
    }

    @Test fun rejectsWrongKey() {
        // A different authentication half (bytes 32..63) must fail.
        val wrong = key.substring(0, 64) + "ff" + key.substring(66)
        assertThrows(UpdateBlob.Invalid::class.java) { UpdateBlob.decrypt(res("update-fixture.bin"), tmp(), wrong) }
    }

    @Test fun rejectsFileThatIsNotTheAnnouncedOne() {
        assertThrows(UpdateBlob.Invalid::class.java) {
            UpdateBlob.decrypt(res("update-fixture.bin"), tmp(), key, expectedTagHex = "00".repeat(32))
        }
    }
}
