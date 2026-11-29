package com.martin.ruby.backup

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * What's inside a backup, before encryption: the memory database files and the key that
 * opens them, compressed with gzip. Compressing happens before encrypting, because
 * encrypted data looks random and can't be compressed.
 */
class BackupContents(
    /** The memory database key, so a new phone can open the restored files. */
    val databaseKey: ByteArray,
    /** When the backup was made (wall-clock time). */
    val createdMillis: Long,
    /** How many messages were in memory, to show before restoring. */
    val messageCount: Int,
    /** The database file. */
    val database: ByteArray,
    /** Its write-ahead log: recent changes not yet moved into [database]. May be empty. */
    val wal: ByteArray,
    /**
     * A few settings worth keeping with her memory (so far the voice choice), as plain names
     * and values. Empty in backups made before format 2.
     */
    val settings: Map<String, String> = emptyMap(),
) {

    fun pack(): ByteArray = ByteArrayOutputStream().also { bytes ->
        DataOutputStream(GZIPOutputStream(bytes)).use { out ->
            out.writeInt(FORMAT)
            out.writeLong(createdMillis)
            out.writeInt(messageCount)
            out.writeBlock(databaseKey)
            out.writeBlock(database)
            out.writeBlock(wal)
            out.writeInt(settings.size)
            settings.forEach { (k, v) ->
                out.writeUTF(k)
                out.writeUTF(v)
            }
        }
    }.toByteArray()

    companion object {
        /** 2 added [settings]; format 1 backups are still read. */
        private const val FORMAT = 2
        private const val MAX_SETTINGS = 1_000
        private const val MAX_BLOCK = 1 shl 30 // 1 GB; anything larger means a damaged file

        fun unpack(packed: ByteArray): BackupContents = try {
            DataInputStream(GZIPInputStream(ByteArrayInputStream(packed))).use { input ->
                val format = input.readInt()
                if (format != 1 && format != FORMAT) throw IOException("Unknown backup contents format $format.")
                val createdMillis = input.readLong()
                val messageCount = input.readInt()
                val databaseKey = input.readBlock()
                val database = input.readBlock()
                val wal = input.readBlock()
                val settings = if (format >= 2) {
                    val n = input.readInt()
                    if (n !in 0..MAX_SETTINGS) throw IOException("Bad settings count $n.")
                    (0 until n).associate { input.readUTF() to input.readUTF() }
                } else {
                    emptyMap()
                }
                BackupContents(databaseKey, createdMillis, messageCount, database, wal, settings)
            }
        } catch (e: IOException) {
            throw BackupCrypto.CantOpen("The backup's contents are damaged: ${e.message}")
        }

        private fun DataOutputStream.writeBlock(bytes: ByteArray) {
            writeInt(bytes.size)
            write(bytes)
        }

        private fun DataInputStream.readBlock(): ByteArray {
            val size = readInt()
            if (size !in 0..MAX_BLOCK) throw IOException("Bad block size $size.")
            return ByteArray(size).also { readFully(it) }
        }
    }
}
