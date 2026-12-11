package com.everyonesoftware.daymark

import org.junit.Assert.assertEquals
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
  assertEquals(DeadlinePace(1,1),deadlinePaceAt(start,deadlines,true))
  val before=date.atTime(1,59,59).atZone(zone)
  val after=before.plusSeconds(1)
  assertEquals(LocalTime.of(3,0),after.toLocalTime())
  assertEquals(2L,deadlinePaceAt(before,deadlines,true).roundedRate)
  assertEquals(2L,deadlinePaceAt(after,deadlines,true).roundedRate)
 }

 @Test fun fallBackCountsTheExtraHourAndNeverLowersThePace() {
  val date=LocalDate.of(2026,11,1)
  val first=date.atTime(1,30).atZone(zone).withEarlierOffsetAtOverlap()
  val second=first.withLaterOffsetAtOverlap()
  assertEquals(DeadlinePace(1,1),deadlinePaceAt(date.atStartOfDay(zone),List(25) {date},true))
  assertEquals(1L,deadlinePaceAt(first,List(23) {date},true).roundedRate)
  assertEquals(2L,deadlinePaceAt(second,List(23) {date},true).roundedRate)
 }
}
