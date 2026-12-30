package me.rerere.rikkahub.data.repository

import android.content.Context
import android.system.Os
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceSnapshotTest {
    @Test fun replacementDoesNotRedirectTheAlreadyOpenDescriptor() {
        val base = File(ApplicationProvider.getApplicationContext<Context>().cacheDir, UUID.randomUUID().toString())
        val root = File(base, "workspace/files")
        val source = File(root, "folder/a")
        val sibling = File(base, "other")
        val bytes = ByteArray(65536) { it.toByte() }
        try {
            check(source.parentFile!!.mkdirs())
            source.writeBytes(bytes)
            sibling.writeText("unrelated")
            val output = object : ByteArrayOutputStream() {
                override fun write(buffer: ByteArray, off: Int, len: Int) {
                    if (size() == 0) {
                        check(source.renameTo(File(root, "original")))
                        Os.symlink(sibling.path, source.path)
                    }
                    super.write(buffer, off, len)
                }
            }
            copyWorkspaceSnapshot(root, "folder/a", output)
            assertArrayEquals(bytes, output.toByteArray())
            for (path in listOf("folder/a", "../../other", "folder", "missing")) {
                val denied = ByteArrayOutputStream()
                assertTrue(runCatching { copyWorkspaceSnapshot(root, path, denied) }.isFailure)
                assertTrue(denied.size() == 0)
            }
            check(source.delete())
            check(source.parentFile!!.delete())
            Os.symlink(base.path, source.parentFile!!.path)
            assertTrue(runCatching { copyWorkspaceSnapshot(root, "folder/other", ByteArrayOutputStream()) }.isFailure)
        } finally {
            // Unlink the fixture before walking its parent, including on assertion failure.
            File(root, "folder").delete()
            base.deleteRecursively()
        }
    }
}
