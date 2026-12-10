package com.everyonesoftware.daymark

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

class DueTodayWallClockTest {
 private val zone=ZoneId.of("America/New_York")

 @Test fun springForwardStillMovesOnlyOnePixelPerElapsedStep() {
  val date=LocalDate.of(2026,3,8)
  val start=date.atStartOfDay(zone)
  assertEquals(82_800L, dueTodayPaceAt(start,1_000,1,1).waitMillis)
  val before=date.atTime(1,59,59).atZone(zone)
  val after=before.plusSeconds(1)
  assertEquals(LocalTime.of(3,0),after.toLocalTime())
  assertTrue(dueTodayPaceAt(after,1_000,1,1).pixel-dueTodayPaceAt(before,1_000,1,1).pixel in 0..1)
 }

 @Test fun fallBackDoesNotRewindTheMarkerOrDeficit() {
  val date=LocalDate.of(2026,11,1)
  val first=date.atTime(1,30).atZone(zone).withEarlierOffsetAtOverlap()
  val second=first.withLaterOffsetAtOverlap()
  assertEquals(90_000L,dueTodayPaceAt(date.atStartOfDay(zone),1_000,1,1).waitMillis)
  val a=dueTodayPaceAt(first,1_000,0,100)
  val b=dueTodayPaceAt(second,1_000,0,100)
  assertEquals(40,b.pixel-a.pixel)
  assertTrue(b.behind>a.behind)
 }
}
