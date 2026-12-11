package com.everyonesoftware.daymark

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class SchedulePreviewTest {
 @Test fun monthlyFixedDateAndWindowHaveDifferentDeadlines() {
  val today=LocalDate.parse("2026-12-10")
  val task=TaskDraft(title="Filter",repeat="monthly",startDate="2026-12-01")
  assertEquals("Overdue",task.schedulePreview(today,calendarAvailable=true)?.placement)
  val window=task.copy(completionWindow=true).schedulePreview(today,calendarAvailable=true)!!
  assertEquals(LocalDate.parse("2026-12-31"),window.finishBy)
  assertEquals(LocalDate.parse("2027-01-01"),window.next)
  assertEquals("Days 8–30",window.placement)
  assertEquals("Not on Today yet",task.schedulePreview(today.minusDays(10),calendarAvailable=true)?.placement)
 }

 @Test fun previewUsesTheLegacyOpenWindowsGroupWhenCalendarIsUnavailable() {
  val today=LocalDate.parse("2026-12-10")
  val draft=TaskDraft(title="Filter",repeat="monthly",startDate="2026-12-01",completionWindow=true)
  val window=draft.schedulePreview(today,calendarAvailable=false)!!
  assertEquals("Open windows",window.placement)
  assertEquals(LocalDate.parse("2026-12-01"),window.opens)
  assertEquals(LocalDate.parse("2026-12-31"),window.finishBy)
  assertEquals(LocalDate.parse("2027-01-01"),window.next)
  assertEquals("Open windows",draft.schedulePreview(window.finishBy!!,calendarAvailable=false)?.placement)
  assertEquals("Due today",draft.schedulePreview(window.finishBy,calendarAvailable=true)?.placement)
  val fixed=draft.copy(completionWindow=false)
  assertEquals("Not on Today yet",fixed.schedulePreview(window.opens.minusDays(1),calendarAvailable=false)?.placement)
  assertEquals("Due today",fixed.schedulePreview(window.opens,calendarAvailable=false)?.placement)
  assertEquals("Overdue",fixed.schedulePreview(today,calendarAvailable=false)?.placement)
 }

 @Test fun yearlyWindowRequiresCapabilityAndResetsOnTheNextAnchor() {
  val draft=TaskDraft(title="Annual",repeat="yearly",startDate="2024-02-29",completionWindow=true)
  assertNotNull(draft.error())
  assertTrue(draft.json(supportsYearlyCompletionWindows=true).getBoolean("completionWindow"))
  val atReset=draft.schedulePreview(LocalDate.parse("2027-02-28"),calendarAvailable=true)!!
  assertEquals(LocalDate.parse("2027-02-28"),atReset.opens)
  assertEquals(LocalDate.parse("2028-02-28"),atReset.finishBy)
  assertEquals(LocalDate.parse("2028-02-29"),atReset.next)
 }

 @Test fun weeklyWindowFindsThePreviousActiveWeekAndRespectsTheInterval() {
  val draft=TaskDraft(title="Weekly",repeat="weekly",interval="2",startDate="2026-12-08",weekdays=setOf(1,3,5),completionWindow=true)
  val preview=draft.schedulePreview(LocalDate.parse("2026-12-14"),calendarAvailable=true)!!
  assertEquals(LocalDate.parse("2026-12-11"),preview.opens)
  assertEquals(LocalDate.parse("2026-12-20"),preview.finishBy)
  assertEquals(LocalDate.parse("2026-12-21"),preview.next)
  assertEquals("Next 7 days",preview.placement)
 }
}
