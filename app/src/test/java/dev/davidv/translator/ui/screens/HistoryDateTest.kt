package dev.davidv.translator.ui.screens

import java.util.Calendar
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Test

class HistoryDateTest {
  @Test
  fun onlyRecordedDatesCanBeActive() {
    val days = setOf(20261227, 20261229)
    assertEquals(20261229, resolveHistoryDate(HISTORY_TODAY, 20261230, days))
    assertEquals(20261227, resolveHistoryDate(20261227, 20261230, days))
    assertEquals(20261229, resolveHistoryDate(20261228, 20261230, days))
    assertEquals(HISTORY_ALL, resolveHistoryDate(HISTORY_ALL, 20261230, days))
    assertEquals(HISTORY_ALL, resolveHistoryDate(HISTORY_TODAY, 20261230, emptySet()))
  }

  @Test
  fun usesDeviceMidnightAndExcludesTheFollowingDay() {
    val zone = TimeZone.getTimeZone("Asia/Shanghai")
    val day = historyDate(2026, Calendar.DECEMBER, 31)
    val range = historyDayRange(day, zone)
    assertEquals(20261230, historyDateAt(range.first - 1, zone))
    assertEquals(day, historyDateAt(range.first, zone))
    assertEquals(day, historyDateAt(range.last, zone))
    assertEquals(20270101, historyDateAt(range.last + 1, zone))
  }

  @Test
  fun localDateFollowsDaylightSavingTime() {
    val zone = TimeZone.getTimeZone("America/New_York")
    fun hours(date: Int) = historyDayRange(date, zone).let { (it.last + 1 - it.first) / 3_600_000L }
    assertEquals(23L, hours(20260308))
    assertEquals(25L, hours(20261101))
  }
}
