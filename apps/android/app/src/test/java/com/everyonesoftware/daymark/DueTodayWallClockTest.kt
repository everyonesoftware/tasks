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
  val deadlines=List(23) {date}
  assertEquals(100,deadlinePaceAt(start,600,deadlines,true).pixel)
  assertEquals(1L,deadlinePaceAt(start,600,deadlines,true).waitMillis)
  val before=date.atTime(1,59,59).atZone(zone)
  val after=before.plusSeconds(1)
  assertEquals(LocalTime.of(3,0),after.toLocalTime())
  assertTrue(deadlinePaceAt(after,1_000,deadlines,true).pixel-deadlinePaceAt(before,1_000,deadlines,true).pixel in 0..1)
 }

 @Test fun fallBackCountsTheExtraHourAndDoesNotCoolTheRail() {
  val date=LocalDate.of(2026,11,1)
  val first=date.atTime(1,30).atZone(zone).withEarlierOffsetAtOverlap()
  val second=first.withLaterOffsetAtOverlap()
  assertEquals(100,deadlinePaceAt(date.atStartOfDay(zone),600,List(25) {date},true).pixel)
  val a=deadlinePaceAt(first,600,List(23) {date},true)
  val b=deadlinePaceAt(second,600,List(23) {date},true)
  assertEquals(97,a.pixel)
  assertEquals(102,b.pixel)
 }
}
