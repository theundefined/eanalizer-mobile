package com.theundefined.eanalizer.domain

import java.time.DayOfWeek
import java.time.LocalDateTime

/**
 * One hour of meter data (kWh). `*Przed` = before hourly balancing (raw), `pobor`/`oddanie` = after
 * balancing (net). [timestamp] is floored to the full hour.
 */
data class HourlyRecord(
    val timestamp: LocalDateTime,
    val poborPrzed: Double,
    val oddaniePrzed: Double,
    val pobor: Double,
    val oddanie: Double,
)

/**
 * Concatenates parsed files sorted by time. An hour present in several files is taken only from the
 * last one. Within one file the last row of an hour wins, except the hour repeated by the autumn
 * DST switch: both of its rows are kept, each has its own volumes. (eanalizer keeps every repeat
 * within a file; here files may be spreadsheet re-exports with accidentally repeated rows.)
 */
fun mergeRecords(files: List<List<HourlyRecord>>): List<HourlyRecord> {
    val byTs = HashMap<LocalDateTime, List<HourlyRecord>>()
    for (file in files) {
        for ((ts, rows) in file.groupBy { it.timestamp }) {
            byTs[ts] = rows.takeLast(if (isRepeatedDstHour(ts)) 2 else 1)
        }
    }
    return byTs.toSortedMap().values.flatten()
}

/** 02:00 on the last Sunday of October, which occurs twice in local time. */
private fun isRepeatedDstHour(ts: LocalDateTime): Boolean =
    ts.hour == 2 && ts.monthValue == 10 && ts.dayOfMonth >= 25 && ts.dayOfWeek == DayOfWeek.SUNDAY
