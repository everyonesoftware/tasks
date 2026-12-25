package com.everyonesoftware.daymark

import org.junit.Assert.*
import org.junit.Test

class TaskActionTest {
 @Test fun refreshedDetailsReplaceRemovedOccurrenceWithActualOriginsSchedule() {
  val data=parseState(RepositoryTest.FIXTURE);val old=data.today.single()
  val today=old.copy(occurrenceId="new-today",dueDate=data.date)
  val future=old.copy(occurrenceId="new-upcoming",dueDate="2026-11-20")
  val refreshed=data.copy(today=listOf(today),upcoming=listOf(future))
  assertEquals(today,refreshed.detailsOccurrence(old.taskId,old.occurrenceId))
  assertEquals(today,refreshed.catalogOccurrence(data.tasks.single()))
  assertEquals(future,refreshed.copy(today=emptyList()).detailsOccurrence(old.taskId,old.occurrenceId))
  assertNull(refreshed.detailsOccurrence("unrelated",old.occurrenceId))
 }
 @Test fun detailsRetainStillValidSelectedOccurrence() {
  val data=parseState(RepositoryTest.FIXTURE);val selected=data.today.single()
  assertEquals(selected,data.detailsOccurrence(selected.taskId,selected.occurrenceId))
 }
 @Test fun catalogPrefersCalendarOnlyCurrentWindowWithoutGrantingMutationEligibility() {
  val data=parseState(RepositoryTest.FIXTURE)
  val today=java.time.LocalDate.parse(data.date)
  val item=data.today.single()
  val completed=item.copy(occurrenceId="current-window",dueDate=today.minusDays(2).toString(),deadline=today.plusDays(2).toString(),completed=true)
  val future=item.copy(occurrenceId="future-window",dueDate=today.plusDays(2).toString())
  val state=data.copy(today=emptyList(),upcoming=listOf(future),calendar=listOf(completed))
  assertEquals(completed,state.catalogOccurrence(data.tasks.single().copy(startDate=completed.dueDate)))
  assertEquals(completed,state.detailsOccurrence(item.taskId,completed.occurrenceId))
  assertEquals(future,state.detailsOccurrence(item.taskId,future.occurrenceId))
  assertNull(Snapshot(state,true).actionOccurrence(completed,true,data.date))
 }
 @Test fun activationResolvesLatestSnapshotAndRejectsStaleFutureRemovedOrChangedStatus() {
  val data=parseState(RepositoryTest.FIXTURE)
  val item=data.today.single()
  val snapshot=Snapshot(data,true)
  assertEquals(item,snapshot.actionOccurrence(item,false,data.date))
  assertNull(snapshot.actionOccurrence(item,false,"2026-11-15"))
  assertNull(snapshot.actionOccurrence(item.copy(dueDate="2026-11-15"),false,data.date))
  assertNull(snapshot.copy(online=false).actionOccurrence(item,false,data.date))
  assertNull(snapshot.copy(data=data.copy(tasks=emptyList())).actionOccurrence(item,false,data.date))
  assertNull(snapshot.copy(data=data.copy(today=listOf(item.copy(completed=true)))).actionOccurrence(item,false,data.date))
  assertNull(snapshot.actionOccurrence(item,true,data.date))
  val latest=item.copy(title="Updated on server")
  assertEquals(latest,snapshot.copy(data=data.copy(today=listOf(latest))).actionOccurrence(item,false,data.date))
 }
}
