package com.everyonesoftware.daymark

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class CalendarChecklistTest {
 private val date=LocalDate.of(2026,12,9)
 private fun entry(id: String, opening: String, reset: String?=null, done: Boolean=false) =
  Occurrence("$id@$opening",id,id,"","Personal","once",1,0,opening,done,false,deadline=reset)

 @Test fun rollingBucketsOnlyContainStartedOccurrencesAndNeverOverlap() {
  val entries=listOf(
   entry("today","2026-12-09"),entry("endsToday","2026-12-08","2026-12-10"),
   entry("overdueThisWeek","2026-12-07"),entry("tomorrow","2026-12-09","2026-12-11"),
   entry("daySeven","2026-12-07","2026-12-17",done=true),entry("dayEight","2026-12-01","2026-12-18"),
   entry("priorMonth","2026-11-30"),entry("dayThirty","2026-12-01","2027-01-09"),
   entry("dayThirtyOne","2026-12-01","2027-01-10"),entry("closedPriorMonth","2026-11-29",done=true),
   entry("notStarted","2026-12-10"),entry("expired","2026-12-07","2026-12-09")
  )
  val state=DayState(date.toString(),emptyList(),emptyList(),listOf(entry("nextDailyCycle","2026-12-10")),0,0,calendar=entries)
  val groups=state.checklistGroups()
  assertEquals(listOf("today","endsToday"),groups.getValue(DueGroup.TODAY).map {it.taskId})
  assertEquals(listOf("tomorrow","daySeven"),groups.getValue(DueGroup.WEEK).map {it.taskId})
  assertEquals(listOf("dayEight","dayThirty"),groups.getValue(DueGroup.MONTH).map {it.taskId})
  assertEquals(listOf("overdueThisWeek","priorMonth"),groups.getValue(DueGroup.OVERDUE).map {it.taskId})
  assertEquals(listOf("dayThirtyOne"),groups.getValue(DueGroup.OPEN_WINDOW).map {it.taskId})
  assertEquals(1,groups.getValue(DueGroup.WEEK).count {it.completed})
 }

 @Test fun aStartedWindowMovesFromLaterToNextSevenAndThenToday() {
  val window=entry("window","2026-12-01","2026-12-18")
  fun groups(on: LocalDate)=DayState(on.toString(),emptyList(),emptyList(),emptyList(),0,0,calendar=listOf(window)).checklistGroups()
  assertEquals(mapOf(DueGroup.MONTH to listOf(window)),groups(date))
  assertEquals(mapOf(DueGroup.WEEK to listOf(window)),groups(date.plusDays(1)))
  assertEquals(mapOf(DueGroup.TODAY to listOf(window)),groups(date.plusDays(8)))
  assertTrue(groups(date.plusDays(9)).isEmpty())
 }
}
