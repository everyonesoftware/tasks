package com.everyonesoftware.daymark

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

class CalendarChecklistTest {
 private val date=LocalDate.of(2026,12,9)
 private fun entry(id: String, opening: String, reset: String?=null, done: Boolean=false) =
  Occurrence("$id@$opening",id,id,"","Personal","once",1,0,opening,done,false,deadline=reset)

 @Test fun firstMatchingPeriodWinsAndOnlyCurrentOccurrencesCount() {
  val entries=listOf(
   entry("today","2026-12-09"),entry("endsToday","2026-12-08","2026-12-10"),
   entry("monday","2026-12-07"),entry("sunday","2026-12-07","2026-12-14",done=true),
   entry("nextMonday","2026-12-01","2026-12-15"),entry("lastOfMonth","2026-12-01","2027-01-01"),
   entry("priorMonth","2026-11-30"),entry("nextMonth","2026-12-01","2027-01-02"),
   entry("closedPriorMonth","2026-11-29",done=true),entry("closedNextMonth","2026-12-01","2027-01-03",done=true),
   entry("notStarted","2026-12-10"),entry("expired","2026-12-07","2026-12-09")
  )
  val state=DayState(date.toString(),emptyList(),emptyList(),emptyList(),0,0,calendar=entries)
  val groups=state.checklistGroups()
  assertEquals(listOf("today","endsToday"),groups.getValue(DueGroup.TODAY).map {it.taskId})
  assertEquals(listOf("monday","sunday"),groups.getValue(DueGroup.WEEK).map {it.taskId})
  assertEquals(listOf("nextMonday","lastOfMonth"),groups.getValue(DueGroup.MONTH).map {it.taskId})
  assertEquals(listOf("priorMonth"),groups.getValue(DueGroup.OVERDUE).map {it.taskId})
  assertEquals(listOf("nextMonth"),groups.getValue(DueGroup.OPEN_WINDOW).map {it.taskId})
  assertEquals(1,groups.getValue(DueGroup.WEEK).count {it.completed})
 }

 @Test fun markerWaitUsesActualWeekOrMonthWidthAndDoesNotSkipMidnight() {
  val midnight=date.atStartOfDay(ZoneOffset.UTC)
  val week=dueTodayPaceAt(midnight,700,1,1,PacePeriod.WEEK)
  val month=dueTodayPaceAt(midnight,310,1,1,PacePeriod.MONTH)
  assertEquals(200,week.pixel)
  assertEquals(80,month.pixel)
  assertEquals(864_000L,week.waitMillis)
  assertEquals(8_640_000L,month.waitMillis)
  assertEquals(1_000L,dueTodayPaceAt(midnight.plusDays(1).minusSeconds(1),1,1,1,PacePeriod.MONTH).waitMillis)
 }

 @Test fun calendarPeriodStartsUseLocalMondayAndRealZonedDurations() {
  val newYear=LocalDate.of(2027,1,1)
  assertEquals(LocalDate.of(2026,12,28),PacePeriod.WEEK.start(newYear))
  assertEquals(LocalDate.of(2027,1,4),PacePeriod.WEEK.endFrom(PacePeriod.WEEK.start(newYear)))
  val springMonday=LocalDate.of(2026,3,2).atStartOfDay(ZoneId.of("America/New_York"))
  assertEquals(36_000L,dueTodayPaceAt(springMonday,16700,1,1,PacePeriod.WEEK).waitMillis)
 }
}
