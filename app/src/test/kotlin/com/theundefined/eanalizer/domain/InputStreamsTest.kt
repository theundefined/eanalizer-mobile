package com.theundefined.eanalizer.domain

import java.io.ByteArrayInputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Test

class InputStreamsTest {
    private val data = ByteArray(200_000) { (it % 251).toByte() }

    @Test
    fun readAtMostStopsAtTheLimitOrTheEnd() {
        fun read(limit: Int) = ByteArrayInputStream(data).readAtMost(limit)
        assertArrayEquals(data, read(data.size + 1))
        assertArrayEquals(data, read(data.size))
        assertArrayEquals(data.copyOf(70_000), read(70_000))
        assertArrayEquals(ByteArray(0), read(0))
    }
}
