package com.everyonesoftware.daymark

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

class DueTodayWallClockTest {
 private val zone=ZoneId.of("America/New_York")

 @Test fun springForwardUsesTheShorterDayAndDoesNotJumpAtTheClockChange() {
  val date=LocalDate.of(2026,3,8)
  val start=date.atStartOfDay(zone)
  assertEquals(100, dueTodayPaceAt(start,600,0,23).pixel)
  assertEquals(1L, dueTodayPaceAt(start,600,0,23).waitMillis)
  val before=date.atTime(1,59,59).atZone(zone)
  val after=before.plusSeconds(1)
  assertEquals(LocalTime.of(3,0),after.toLocalTime())
  assertTrue(dueTodayPaceAt(after,1_000,0,23).pixel-dueTodayPaceAt(before,1_000,0,23).pixel in 0..1)
 }

 @Test fun fallBackCountsTheExtraHourAndDoesNotCoolTheRail() {
  val date=LocalDate.of(2026,11,1)
  val first=date.atTime(1,30).atZone(zone).withEarlierOffsetAtOverlap()
  val second=first.withLaterOffsetAtOverlap()
  assertEquals(100,dueTodayPaceAt(date.atStartOfDay(zone),600,0,25).pixel)
  val a=dueTodayPaceAt(first,600,0,23)
  val b=dueTodayPaceAt(second,600,0,23)
  assertEquals(97,a.pixel)
  assertEquals(102,b.pixel)
 }
}
