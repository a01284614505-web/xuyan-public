package me.rerere.rikkahub.data.sync

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.CheckedInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

internal const val MAX_SETTINGS_BYTES = 16L * 1024 * 1024
internal const val MAX_BACKUP_ENTRIES = 100_000

internal fun validateSettingsEnvelope(fields: JsonObject) {
    // A provider-only export also uses settings.json. Decoding it as Settings resets unrelated fields.
    val hasLists = fields["providers"] is JsonArray && fields["assistants"] is JsonArray
    val legacy = "chatModelId" in fields && ("fastModelId" in fields || "assistantId" in fields)
    require(hasLists || legacy) { "Incomplete or unrelated settings backup" }
}

// Keep space for the live app and restore journal even when the source has no known length.
internal fun File.transferBudget(): Long = (usableSpace - 64L * 1024 * 1024).coerceAtLeast(0)

internal suspend fun InputStream.copyBackupTo(output: OutputStream, limit: Long): Long {
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        currentCoroutineContext().ensureActive()
        val count = read(buffer)
        currentCoroutineContext().ensureActive()
        if (count < 0) return total
        require(count > 0) { "Backup stream stopped making progress" }
        require(count <= limit - total) { "Backup exceeds the size limit or available storage" }
        output.write(buffer, 0, count)
        total += count
    }
}

internal fun ZipFile.validateBackupEntries() {
    require(size() <= MAX_BACKUP_ENTRIES) { "Too many backup entries" }
    val names = hashSetOf<String>()
    for (entry in entries()) {
        require(names.add(entry.name)) { "Duplicate backup entry" }
    }
}

internal suspend fun ZipFile.readBackupEntry(entry: ZipEntry, limit: Long): ByteArray {
    require(!entry.isDirectory && entry.size in 0L..minOf(limit, Int.MAX_VALUE.toLong())) {
        "Invalid or oversized backup entry"
    }
    val bytes = ByteArray(entry.size.toInt())
    CheckedInputStream(getInputStream(entry), CRC32()).use { input ->
        var offset = 0
        while (offset < bytes.size) {
            currentCoroutineContext().ensureActive()
            val count = input.read(bytes, offset, minOf(64 * 1024, bytes.size - offset))
            require(count > 0) { "Incomplete backup entry" }
            offset += count
        }
        require(input.read() == -1 && input.checksum.value == entry.crc) { "Corrupt backup entry" }
    }
    currentCoroutineContext().ensureActive()
    return bytes
}
