package com.theundefined.eanalizer.domain

import java.io.ByteArrayOutputStream
import java.io.InputStream

/** Reads up to [limit] bytes, like `readNBytes`, which exists only since Android 13 (API 33). */
internal fun InputStream.readAtMost(limit: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(64 * 1024)
    while (out.size() < limit) {
        val n = read(buf, 0, minOf(buf.size, limit - out.size()))
        if (n < 0) break
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}
