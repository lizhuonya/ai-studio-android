package com.aistudio.client

import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

object DeltaPatcher {

    private val MAGIC = byteArrayOf(
        'A'.code.toByte(), 'I'.code.toByte(), 'S'.code.toByte(), 'D'.code.toByte(),
        'L'.code.toByte(), 'T'.code.toByte(), '0'.code.toByte(), '1'.code.toByte()
    )

    private const val HEADER_SIZE = 80L
    private const val OP_END: Int = 0x00
    private const val OP_COPY: Int = 0x01
    private const val OP_DATA: Int = 0x02
    private const val COPY_BUFFER_SIZE = 64 * 1024

    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(COPY_BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read > 0) digest.update(buffer, 0, read)
            }
        }
        return digest.digest().toHex()
    }

    fun applyPatch(
        baseApk: File,
        patchFile: File,
        outApk: File,
        onProgress: ((Long, Long) -> Unit)? = null
    ): Result<File> {
        var tempFile: File? = null
        try {
            if (!baseApk.isFile) throw IllegalArgumentException("baseApk not found: ${baseApk.path}")
            if (!patchFile.isFile) throw IllegalArgumentException("patchFile not found: ${patchFile.path}")

            val baseSize = baseApk.length()
            val patchSize = patchFile.length()
            if (patchSize < HEADER_SIZE) throw IllegalArgumentException("patch file too small: $patchSize")

            val baseSha = sha256Hex(baseApk)

            val outParent = outApk.absoluteFile.parentFile
            if (outParent != null && !outParent.exists() && !outParent.mkdirs()) {
                throw IllegalStateException("cannot create output directory: ${outParent.path}")
            }
            val tmp = File(outParent ?: File("."), outApk.name + ".tmp." + System.nanoTime())
            tempFile = tmp

            var expectedNewSha: ByteArray
            var expectedNewSize: Long

            RandomAccessFile(patchFile, "r").use { patch ->
                // ---- Header ----
                val header = ByteArray(HEADER_SIZE.toInt())
                patch.readFully(header)

                for (i in MAGIC.indices) {
                    if (header[i] != MAGIC[i]) {
                        throw IllegalArgumentException("bad magic")
                    }
                }

                val baseShaBytes = header.copyOfRange(8, 40)
                val newShaBytes = header.copyOfRange(40, 72)
                expectedNewSha = newShaBytes
                expectedNewSize = readU64(header, 72)

                if (expectedNewSize < 0L) throw IllegalArgumentException("invalid new_size: $expectedNewSize")

                val actualBaseShaBytes = hexToBytes(baseSha)
                if (!MessageDigest.isEqual(baseShaBytes, actualBaseShaBytes)) {
                    throw IllegalArgumentException("base_sha256 mismatch")
                }

                // ---- Ops stream ----
                RandomAccessFile(baseApk, "r").use { base ->
                    RandomAccessFile(tmp, "rw").use { out ->
                        out.setLength(0L)

                        var written = 0L
                        val copyBuf = ByteArray(COPY_BUFFER_SIZE)
                        val dataBuf = ByteArray(COPY_BUFFER_SIZE)
                        val opBuf = ByteArray(1)

                        while (true) {
                            patch.readFully(opBuf)
                            val op = opBuf[0].toInt() and 0xFF

                            when (op) {
                                OP_END -> break

                                OP_COPY -> {
                                    val baseOffset = readU64From(patch)
                                    val length = readU64From(patch)

                                    if (baseOffset < 0L || length < 0L) {
                                        throw IllegalArgumentException("negative copy range")
                                    }
                                    if (baseOffset > baseSize || length > baseSize - baseOffset) {
                                        throw IllegalArgumentException("copy out of base bounds")
                                    }
                                    if (length > expectedNewSize - written) {
                                        throw IllegalArgumentException("copy exceeds new_size")
                                    }

                                    base.seek(baseOffset)
                                    var remaining = length
                                    while (remaining > 0L) {
                                        val toRead = minOf(remaining, COPY_BUFFER_SIZE.toLong()).toInt()
                                        base.readFully(copyBuf, 0, toRead)
                                        out.write(copyBuf, 0, toRead)
                                        remaining -= toRead
                                        written += toRead
                                        onProgress?.invoke(written, expectedNewSize)
                                    }
                                }

                                OP_DATA -> {
                                    val length = readU64From(patch)
                                    if (length < 0L) throw IllegalArgumentException("negative data length")
                                    if (length > expectedNewSize - written) {
                                        throw IllegalArgumentException("data exceeds new_size")
                                    }
                                    if (length > patchSize - patch.filePointer) {
                                        throw IllegalArgumentException("data exceeds patch bounds")
                                    }

                                    var remaining = length
                                    while (remaining > 0L) {
                                        val toRead = minOf(remaining, COPY_BUFFER_SIZE.toLong()).toInt()
                                        patch.readFully(dataBuf, 0, toRead)
                                        out.write(dataBuf, 0, toRead)
                                        remaining -= toRead
                                        written += toRead
                                        onProgress?.invoke(written, expectedNewSize)
                                    }
                                }

                                else -> throw IllegalArgumentException("unknown op: $op")
                            }
                        }

                        if (written != expectedNewSize) {
                            throw IllegalArgumentException("size mismatch: written=$written expected=$expectedNewSize")
                        }
                        out.fd.sync()
                    }
                }
            }

            // ---- Verify output SHA-256 ----
            val actualNewSha = sha256Hex(tmp)
            val actualNewShaBytes = hexToBytes(actualNewSha)
            if (!MessageDigest.isEqual(expectedNewSha, actualNewShaBytes)) {
                throw IllegalArgumentException("new_sha256 mismatch")
            }

            if (outApk.exists() && !outApk.delete()) {
                throw IllegalStateException("cannot replace existing output: ${outApk.path}")
            }
            if (!tmp.renameTo(outApk)) {
                tmp.copyTo(outApk, overwrite = true)
                tmp.delete()
            }
            tempFile = null
            return Result.success(outApk)
        } catch (t: Throwable) {
            try {
                tempFile?.delete()
            } catch (_: Throwable) {
            }
            try {
                if (outApk.exists()) outApk.delete()
            } catch (_: Throwable) {
            }
            return Result.failure(t)
        }
    }

    private fun readU64(buf: ByteArray, offset: Int): Long {
        var v = 0L
        for (i in 0 until 8) {
            v = (v shl 8) or (buf[offset + i].toLong() and 0xFFL)
        }
        return v
    }

    private fun readU64From(raf: RandomAccessFile): Long {
        val b = ByteArray(8)
        raf.readFully(b)
        return readU64(b, 0)
    }

    private fun ByteArray.toHex(): String {
        val sb = StringBuilder(size * 2)
        for (b in this) {
            val v = b.toInt() and 0xFF
            sb.append(HEX_CHARS[v ushr 4])
            sb.append(HEX_CHARS[v and 0x0F])
        }
        return sb.toString()
    }

    private fun hexToBytes(hex: String): ByteArray {
        if (hex.length % 2 != 0) throw IllegalArgumentException("invalid hex length")
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(hex[i * 2], 16)
            val lo = Character.digit(hex[i * 2 + 1], 16)
            if (hi < 0 || lo < 0) throw IllegalArgumentException("invalid hex char")
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    private val HEX_CHARS = "0123456789abcdef".toCharArray()
}
