package com.theundefined.eanalizer.domain

import com.theundefined.eanalizer.domain.TestData.at
import com.theundefined.eanalizer.domain.TestData.rec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EneaCsvParserTest {
    @Test
    fun loadsValidFile() {
        val r = TestData.records
        assertEquals(5, r.size)
        assertEquals(1.0, r[0].poborPrzed, 1e-9)
        assertEquals(at(2024, 5, 1, 4), r[0].timestamp)
        assertEquals(rec(at(2024, 5, 4, 10), 0.2, 5.0, 0.0, 4.8), r[4])
    }

    @Test
    fun handlesBomNullBytesAndCrLf() {
        val withJunk =
            "﻿" + TestData.ENEA_CSV.replace("\n", "\r\n").map { "$it\u0000" }.joinToString("")
        assertEquals(TestData.records, EneaCsvParser.parse(withJunk))
    }

    @Test
    fun invalidStructureGivesEmptyList() {
        val csv =
            "tariff,zone_name,day_type,start_hour,end_hour,price_per_kwh\nG11,stala,all,0,24,0.97\n"
        assertTrue(EneaCsvParser.parse(csv).isEmpty())
        assertTrue(EneaCsvParser.parse("").isEmpty())
    }

    @Test
    fun dropsBadRows() {
        val header = TestData.ENEA_CSV.lineSequence().first()
        val csv =
            header +
                "\n" +
                "\"=\"\"xxxx\"\"\";\"1,0\";\"0,0\";\"1,0\";\"0,0\"\n" +
                "\"=\"\"2024-05-01 05:59\"\"\";\"abc\";\"0,0\";\"1,0\";\"0,0\"\n" +
                "\"=\"\"2024-05-01 06:59\"\"\";\"1,0\"\n" +
                "\"=\"\"2024-05-01 07:59\"\"\";\"1,25\";\"0,5\";\"0,75\";\"0,0\"\n" +
                "\"=\"\"2024-05-01 08:59\"\"\";\"1,0\";\"---\";\"1,0\";\"0,0\"\n"
        assertEquals(listOf(rec(at(2024, 5, 1, 7), 1.25, 0.5, 0.75, 0.0)), EneaCsvParser.parse(csv))
    }

    @Test
    fun parsesTimestampVariants() {
        assertEquals(at(2024, 5, 1, 4), EneaCsvParser.parseTimestamp("=\"2024-05-01 04:59\""))
        assertEquals(at(2024, 5, 1, 23), EneaCsvParser.parseTimestamp("2024-05-01 23:59:59"))
        assertEquals(null, EneaCsvParser.parseTimestamp("=\"\""))
    }

    @Test
    fun mergeSortsAndDedupesKeepingLast() {
        val a = listOf(rec(at(2024, 1, 2), 1.0), rec(at(2024, 1, 1), 1.0))
        val b = listOf(rec(at(2024, 1, 2), 9.0), rec(at(2024, 1, 3), 1.0))
        val m = mergeRecords(listOf(a, b))
        assertEquals(listOf(at(2024, 1, 1), at(2024, 1, 2), at(2024, 1, 3)), m.map { it.timestamp })
        assertEquals(9.0, m[1].poborPrzed, 0.0)
    }

    /** Rows of 2025-10-26 (autumn DST switch) with both 02:00 hours. */
    private fun autumnDay(first: String, second: String): List<HourlyRecord> {
        val header = TestData.ENEA_CSV.lineSequence().first()
        fun row(hour: String, kwh: String) =
            "\"=\"\"2025-10-26 $hour:59\"\"\";\"$kwh\";\"0,0\";\"$kwh\";\"0,0\"\n"
        val rows = row("01", "0,1") + row("02", first) + row("02", second) + row("03", "0,4")
        return EneaCsvParser.parse(header + "\n" + rows)
    }

    @Test
    fun mergeKeepsBothHoursOfAutumnDstSwitch() {
        val m = mergeRecords(listOf(autumnDay("0,2", "0,3")))
        assertEquals(listOf(1, 2, 2, 3), m.map { it.timestamp.hour })
        assertEquals(listOf(0.1, 0.2, 0.3, 0.4), m.map { it.pobor })
        // Equal volumes are still two separate hours.
        assertEquals(4, mergeRecords(listOf(autumnDay("0,2", "0,2"))).size)
    }

    @Test
    fun mergeCountsTheSameFileOnce() {
        val day = autumnDay("0,2", "0,3")
        assertEquals(day, mergeRecords(listOf(day, day)))
        // A newer file replaces both 02:00 hours.
        val newer = autumnDay("0,5", "0,6")
        assertEquals(newer, mergeRecords(listOf(day, newer)))
    }

    @Test
    fun mergeDropsOtherRepeatsWithinOneFile() {
        val hours = listOf(at(2025, 10, 26, 3), at(2025, 10, 19, 2), at(2025, 3, 30, 2))
        for (ts in hours) {
            val file = listOf(rec(ts, 1.0), rec(ts, 2.0))
            assertEquals(listOf(rec(ts, 2.0)), mergeRecords(listOf(file)))
        }
    }

    @Test
    fun decodesFileEncodings() {
        val csv = TestData.ENEA_CSV + "ąę"
        fun bom(vararg b: Int) = b.map { it.toByte() }.toByteArray()
        fun decode(b: ByteArray) = EneaCsvParser.decode(b)
        assertEquals(csv, decode(csv.toByteArray(Charsets.UTF_8)))
        assertEquals(csv, decode(bom(0xEF, 0xBB, 0xBF) + csv.toByteArray(Charsets.UTF_8)))
        assertEquals(csv, decode(bom(0xFF, 0xFE) + csv.toByteArray(Charsets.UTF_16LE)))
        assertEquals(csv, decode(bom(0xFE, 0xFF) + csv.toByteArray(Charsets.UTF_16BE)))
        assertEquals(csv, decode(csv.toByteArray(Charsets.UTF_16LE)))
        assertEquals(csv, decode(csv.toByteArray(charset("windows-1250"))))
        assertEquals(
            TestData.records,
            EneaCsvParser.parse(decode(csv.toByteArray(Charsets.UTF_16LE)))
        )
        assertEquals("", decode(ByteArray(0)))
    }
}
