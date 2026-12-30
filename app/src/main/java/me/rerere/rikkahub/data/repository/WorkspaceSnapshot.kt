package me.rerere.rikkahub.data.repository

import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.OutputStream

// Pin each directory before resolving its child. Never reopen a checked pathname.
internal fun copyWorkspaceSnapshot(root: File, relative: String, output: OutputStream) {
    val flags = OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK
    fun open(path: String, directory: Boolean): ParcelFileDescriptor {
        val fd = Os.open(path, flags, 0)
        return try {
            if (directory) require(OsConstants.S_ISDIR(Os.fstat(fd).st_mode))
            ParcelFileDescriptor.dup(fd)
        } finally {
            Os.close(fd)
        }
    }

    val parts = relative.split('/')
    require(parts.none { it.isBlank() || it == "." || it == ".." || '\u0000' in it })
    val workspace = requireNotNull(root.parentFile)
    val base = requireNotNull(workspace.parentFile)
    var parent = open(base.absolutePath, true)
    try {
        for (name in listOf(workspace.name, root.name) + parts.dropLast(1)) {
            val next = open("/proc/self/fd/${parent.fd}/$name", true)
            parent.close()
            parent = next
        }
        val file = open("/proc/self/fd/${parent.fd}/${parts.last()}", false)
        ParcelFileDescriptor.AutoCloseInputStream(file).use { input ->
            val stat = Os.fstat(file.fileDescriptor)
            require(OsConstants.S_ISREG(stat.st_mode) && stat.st_nlink.toLong() == 1L && stat.st_size in 0L..(32L * 1024 * 1024))
            val buffer = ByteArray(16384)
            var remaining = stat.st_size
            while (remaining > 0) {
                check(!Thread.currentThread().isInterrupted)
                val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                check(read > 0)
                output.write(buffer, 0, read)
                remaining -= read
            }
            check(input.read() == -1)
            val after = Os.fstat(file.fileDescriptor)
            check(after.st_size == stat.st_size && after.st_mtime == stat.st_mtime)
        }
    } finally {
        parent.close()
    }
}
