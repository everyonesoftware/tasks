package com.everyonesoftware.daymark

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import android.view.KeyEvent
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.onSubscription
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference


class TasksScreenTest {
 @get:Rule val compose=createAndroidComposeRule<ComponentActivity>()
 private val date=LocalDate.now().toString()
 private val todayHeading="Today: ${LocalDate.parse(date).format(DateTimeFormatter.ofPattern("MMM d",Locale.US))}"
 private fun task(id: String="a",title: String="Read")=Task(id,title,"Hidden legacy notes","Private category","monthly",3,"2026-01-31",2,"2026-01-01T10:00:00Z")
 private fun occurrence(task: Task=task(),done: Boolean=false,due: String=date)=Occurrence("${task.id}@$due",task.id,task.title,task.notes,task.category,task.repeat,task.interval,task.priority,due,done,due<date,if(done) "${date}T12:00:00Z" else null)
 private fun fixture(tasks: List<Task> = emptyList(),today: List<Occurrence> = emptyList(),upcoming: List<Occurrence> = emptyList())=DayState(date,tasks,today,upcoming,today.count {it.completed},today.size)
 private fun ui(data: DayState)=UiState(Snapshot(data,true),session=Session("https://example.test","one","fixture"))
 @org.junit.Before fun inputMode() {InstrumentationRegistry.getInstrumentation().setInTouchMode(true)}
 private fun openEdit() {compose.onNodeWithContentDescription("Edit task").performClick()}
 private fun openTaskActions() {compose.onNodeWithContentDescription("Task actions").performClick()}
 private fun finishBy(day: String)=compose.onNodeWithContentDescription("Finish by, ${LocalDate.parse(day).format(DateTimeFormatter.ofPattern("MMM d, uuuu",Locale.US))}, End of day")
 private fun openSearch() {compose.onNodeWithContentDescription("Open search").performClick()}
 private fun allTasks() = compose.showView("All tasks")
 private fun addTask() = compose.onNodeWithContentDescription("Add task")
 private fun completedHeader() = compose.onNode(hasText("Completed today") and hasClickAction())
 private fun openCompleted() {
  compose.onNode(hasScrollAction()).performScrollToNode(hasText("Completed today") and hasClickAction())
  completedHeader().performClick()
 }
 private fun back() {compose.runOnIdle {compose.activity.onBackPressedDispatcher.onBackPressed()}}
 private fun noLegacyFields() {
  listOf("Category","Priority","Description","Notes","Hidden legacy notes","Private category","Next due date").forEach {compose.onNodeWithText(it,substring=true).assertDoesNotExist()}
 }
 @Test fun allTasksTabShowsTheCatalogAndBackReturnsToTheChecklist() {
  compose.setContent {TasksTheme {TasksScreen(ui(fixture()),Actions())}}
  compose.onNodeWithText("Nothing due today").assertIsDisplayed()
  allTasks()
  compose.assertView("All tasks")
  compose.onNodeWithText("No tasks yet").assertIsDisplayed()
  back()
  compose.onNodeWithText("Nothing due today").assertIsDisplayed()
  for (tab in listOf("Upcoming","Routines")) compose.onNode(hasText(tab) and hasClickAction()).assertDoesNotExist()
  for (action in listOf("Open search","Add task","Settings")) {
   compose.onNodeWithContentDescription(action).assertIsDisplayed()
  }
  compose.onNode(SemanticsMatcher("Refresh tasks action") {
   it.config.getOrElse(SemanticsActions.CustomActions) {emptyList()}.any {action -> action.label=="Refresh tasks"}
  }).assertIsDisplayed()
  compose.onNodeWithText("Add task").assertDoesNotExist()
 }
 @Test fun backRetracesEveryViewInTheOrderItWasShown() {
  compose.setContent {TasksTheme {TasksScreen(ui(fixture()),Actions())}}
  fun handlesBack()=compose.runOnIdle {compose.activity.onBackPressedDispatcher.hasEnabledCallbacks()}
  compose.assertView("Today")
  assertFalse(handlesBack())
  for(view in listOf("All tasks","Burndown","Today")) {
   compose.showView(view);compose.assertView(view)
  }
  compose.showView("Today") // Picking the view already shown adds nothing to retrace.
  for(view in listOf("Burndown","All tasks","Today")) {
   back();compose.assertView(view)
  }
  assertFalse(handlesBack())
  compose.onNodeWithText("Back to checklist").assertDoesNotExist()
 }
 @Test fun tabBarStaysOffTaskDetails() {
  val task=task()
  compose.setContent {TasksTheme {TasksScreen(ui(fixture(listOf(task),listOf(occurrence(task)))),Actions())}}
  compose.onNodeWithText(task.title).performClick()
  compose.onNodeWithText("Task details").assertIsDisplayed()
  compose.onNodeWithTag("view-tab-Today").assertDoesNotExist()
 }
 @Test fun allTasksListsSavedTasksAlphabeticallyAndKeepsItsSearchThroughDetails() {
  val start=LocalDate.now().plusWeeks(3).toString()
  val future=task("future","Zebra plants").copy(startDate=start)
  val completed=task("once","alpha plants").copy(repeat="once",interval=1)
  val other=task("repeat","Beta reading")
  compose.setContent {TasksTheme {TasksScreen(ui(fixture(listOf(future,other,completed),listOf(occurrence(completed,true)),listOf(occurrence(future,due=start)))),Actions())}}
  openSearch()
  compose.onNodeWithText("Find a task").performTextReplacement("checklist-only")
  allTasks()
  val first=compose.onNodeWithText(completed.title).assertIsDisplayed()
  val second=compose.onNodeWithText(other.title).assertIsDisplayed()
  val third=compose.onNodeWithText(future.title).assertIsDisplayed()
  assertTrue(first.getUnclippedBoundsInRoot().top < second.getUnclippedBoundsInRoot().top)
  assertTrue(second.getUnclippedBoundsInRoot().top < third.getUnclippedBoundsInRoot().top)
  compose.onNodeWithText("Every 3 months · Starts $start").assertExists()
  compose.onNode(isToggleable()).assertDoesNotExist()
  compose.onNodeWithContentDescription("Task actions").assertDoesNotExist()
  openSearch()
  compose.onNodeWithText("Find a task").performTextReplacement("plnats")
  compose.onNodeWithText(other.title).assertDoesNotExist()
  assertSearchHighlights(future.title,listOf(6 until 12))
  third.performClick()
  compose.onNodeWithText("Task details").assertIsDisplayed()
  compose.onNodeWithText("Mark done").assertDoesNotExist()
  compose.onNodeWithText("Undo completion").assertDoesNotExist()
  openEdit()
  compose.onNodeWithText("Save changes").assertIsDisplayed()
  back()
  back()
  compose.onNodeWithText("plnats").assertExists()
  compose.onNodeWithText(other.title).assertDoesNotExist()
  back()
  compose.onNodeWithText("checklist-only").assertExists()
 }
 @Test fun allTasksRestoresTheUnfilteredScrollAfterDetailsAndSearch() {
  val tasks=(1..30).map {task("saved-$it","Saved task ${it.toString().padStart(2,'0')}")}
  compose.setContent {TasksTheme {TasksScreen(ui(fixture(tasks)),Actions())}}
  allTasks()
  val label=tasks[22].title
  val row=compose.onNodeWithText(label)
  compose.onNode(hasScrollAction()).performScrollToNode(hasText(label))
  row.assertIsDisplayed()
  val top=row.getUnclippedBoundsInRoot().top
  row.performClick()
  compose.onNodeWithContentDescription("Back to All tasks").performClick()
  assertEquals(top,row.assertIsDisplayed().getUnclippedBoundsInRoot().top)
  openSearch()
  compose.onNode(hasScrollAction()).performScrollToNode(hasText(label))
  val searchTop=row.getUnclippedBoundsInRoot().top
  compose.onNodeWithText("Find a task").performTextReplacement("no match at all")
  compose.onNodeWithText("No tasks match your search").assertIsDisplayed()
  compose.onNodeWithContentDescription("Clear search").performClick()
  assertEquals(searchTop,row.assertIsDisplayed().getUnclippedBoundsInRoot().top)
 }
 @Test fun todayPullRefreshesOnceAndShowsProgressUntilNewDataArrives() {
  val state=mutableStateOf(ui(fixture()))
  var refreshes=0
  compose.setContent {TasksTheme {TasksScreen(state.value,Actions(onRefresh={
   refreshes++
   state.value=state.value.copy(refreshing=true)
  }))}}
  val list=compose.onNode(hasScrollAction())
  compose.onNodeWithText("Refresh").assertDoesNotExist()
  list.performTouchInput {swipeDown()}
  compose.runOnIdle {assertEquals(1,refreshes)}
  compose.onNodeWithContentDescription("Refreshing tasks").assertIsDisplayed()
  compose.onNodeWithText("Nothing due today").assertIsDisplayed()
  list.performTouchInput {swipeDown()}
  val updated=task(title="New task from server")
  compose.runOnIdle {
   assertEquals(1,refreshes)
   state.value=ui(fixture(listOf(updated),listOf(occurrence(updated))))
  }
  compose.onNodeWithContentDescription("Refreshing tasks").assertDoesNotExist()
  compose.onNodeWithText(updated.title).assertIsDisplayed()
 }
 @Test fun disconnectedTodayKeepsItsWarningAndRetriesWithAPullInsteadOfAButton() {
  val state=ui(fixture()).copy(snapshot=Snapshot(error="Connection required"))
  var refreshes=0
  compose.setContent {TasksTheme {TasksScreen(state,Actions(onRefresh={refreshes++}))}}
  compose.onNodeWithText("Connection required",substring=true).assertIsDisplayed()
  compose.onNodeWithText("Refresh").assertDoesNotExist()
  compose.onNode(hasScrollAction()).performTouchInput {swipeDown()}
  compose.runOnIdle {assertEquals(1,refreshes)}
 }
 @Test fun dueTodayShowsPaceOnlyOnce() {
  val due=task("due","Wash bedding")
  val late=task("late","Wash mirrors")
  val yesterday=LocalDate.now().minusDays(1).toString()
  val clock=DueTodayClock({LocalDate.parse(date).atTime(18,0).atZone(ZoneOffset.UTC)}) {kotlinx.coroutines.awaitCancellation()}
  compose.setContent {TasksTheme {TasksScreen(ui(fixture(listOf(due,late),listOf(occurrence(due),occurrence(late,due=yesterday)))),Actions(),paceClock=clock)}}
  compose.onNodeWithText("1 task/hr").assertIsDisplayed()
 }
 @Test fun completionRailUsesConfirmedFractionNotClockPace() {
  val today=LocalDate.parse(date)
  val rows=(1..2).map {task("fraction$it","Fraction $it")}
  val occurrences=rows.mapIndexed {i,task -> occurrence(task,done=i==0)}
  val state=mutableStateOf(ui(fixture(rows,occurrences)))
  val clock=DueTodayClock({today.atTime(18,0).atZone(ZoneOffset.UTC)}) {kotlinx.coroutines.awaitCancellation()}
  compose.setContent {TasksTheme {TasksScreen(state.value,Actions(),paceClock=clock)}}
  compose.onNodeWithText("1 task/hr").assertIsDisplayed()
  val rail=compose.onNodeWithTag("due-today-progress")
  val partial=rail.captureToImage().toPixelMap()
  val mint=Color(0xFFBEDFC7);val track=Color(0xFF3B4B50)
  assertEquals(mint,partial[partial.width*2/5,partial.height/2])
  assertEquals(track,partial[partial.width*3/5,partial.height/2])
  compose.runOnIdle {state.value=ui(fixture(rows,occurrences.map {it.copy(completed=true)}))}
  compose.onNodeWithText("All done").assertIsDisplayed()
  val full=rail.captureToImage().toPixelMap()
  assertEquals(mint,full[full.width*9/10,full.height/2])
 }
 @Test fun completedCheckboxWaitsForConfirmedUndoThenReturnsToItsDueGroup() {
  val today=LocalDate.parse(date)
  val finished=task("finished-window","Refill the bird feeder").copy(completionWindow=true)
  val checked=occurrence(finished,true).copy(deadline=today.plusDays(5).toString())
  val pending=checked.copy(completed=false,completedAt=null)
  val initial=ui(fixture(listOf(finished),listOf(checked)).copy(calendar=listOf(checked)))
  val state=mutableStateOf(initial)
  val expired=task("expired","Expired window").copy(completionWindow=true)
  val expiredRow=occurrence(expired,true,due=today.minusDays(7).toString()).copy(deadline=date)
  val superseded=task("superseded","Past fixed occurrence").copy(repeat="weekly",interval=1)
  val pastRow=occurrence(superseded,true,due=today.minusDays(8).toString())
  val currentRow=occurrence(superseded,true,due=today.minusDays(1).toString()).copy(completedAt="${today.minusDays(1)}T12:00:00Z")
  fun withHistory(value: UiState)=value.copy(snapshot=value.snapshot.copy(data=value.snapshot.data!!.let {
   it.copy(tasks=it.tasks+expired+superseded,today=it.today+expiredRow+pastRow,calendar=it.calendar.orEmpty()+currentRow)
  }))
  state.value=withHistory(initial)
  var requested: Occurrence?=null
  val clock=DueTodayClock({today.atTime(18,0).atZone(ZoneOffset.UTC)}) {kotlinx.coroutines.awaitCancellation()}
  compose.setContent {TasksTheme {TasksScreen(state.value,Actions(onUndo={requested=it;state.value=state.value.copy(busy=true)}),paceClock=clock)}}
  openCompleted()
  val list=compose.onNode(hasScrollAction())
  val undo=hasContentDescription("Undo completion of ${finished.title}")
  list.performScrollToNode(undo)
  compose.onNodeWithContentDescription("Undo completion of ${expired.title}").assertDoesNotExist()
  compose.onNodeWithContentDescription("Undo completion of ${superseded.title}").assertDoesNotExist()
  compose.onNode(undo).assertIsOn().performTouchInput {click()}
  compose.runOnIdle {assertEquals(checked,requested)}
  list.performScrollToNode(undo)
  compose.onNode(undo).assertIsOn().assertIsNotEnabled()
  compose.runOnIdle {state.value=withHistory(initial.copy(snapshot=initial.snapshot.copy(error="Undo failed")))}
  list.performScrollToNode(undo)
  compose.onNode(undo).assertIsOn().assertIsEnabled().performClick()
  compose.runOnIdle {state.value=withHistory(ui(fixture(listOf(finished),listOf(pending)).copy(calendar=listOf(pending))))}
  val restored=compose.onNodeWithContentDescription("Mark ${finished.title} done")
  restored.assertIsDisplayed().assertIsOff()
  compose.onNode(undo).assertDoesNotExist()
  compose.onNodeWithText("0 / 1").assertIsDisplayed()
  compose.onNodeWithText("1 task/day").assertIsDisplayed()
 }
 @Test fun confirmedUndoAnimatesTheSameRowIntoItsVisibleDestination() {
  val finished=task("moving","Move this task")
  val checked=occurrence(finished,true)
  val state=mutableStateOf(ui(fixture(listOf(finished),listOf(checked))))
  compose.setContent {TasksTheme {TasksScreen(state.value,Actions(onUndo={state.value=state.value.copy(busy=true)}))}}
  openCompleted()
  val undo=compose.onNodeWithContentDescription("Undo completion of ${finished.title}")
  val from=undo.getUnclippedBoundsInRoot().top
  undo.performClick()
  compose.mainClock.autoAdvance=false
  try {
   compose.runOnIdle {state.value=ui(fixture(listOf(finished),listOf(checked.copy(completed=false,completedAt=null))))}
   compose.mainClock.advanceTimeBy(96)
   val restored=compose.onNodeWithContentDescription("Mark ${finished.title} done")
   val during=restored.getUnclippedBoundsInRoot().top
   compose.mainClock.advanceTimeBy(1_000)
   val settled=restored.getUnclippedBoundsInRoot().top
   assertTrue("expected $during between $from and $settled",settled<during && during<from)
  } finally {compose.mainClock.autoAdvance=true}
 }
 @Test fun legacyHistoryDoesNotOfferUndoForAnUnverifiedRecurringCycle() {
  val weekly=task("weekly-history","Older weekly task").copy(repeat="weekly",interval=1)
  val completed=occurrence(weekly,true,due=LocalDate.parse(date).minusDays(8).toString())
  compose.setContent {TasksTheme {TasksScreen(ui(fixture(listOf(weekly),listOf(completed)).copy(calendar=null)),Actions())}}
  openCompleted()
  compose.onNodeWithText(weekly.title).assertIsDisplayed()
  compose.onNodeWithContentDescription("Undo completion of ${weekly.title}").assertDoesNotExist()
 }
 @Test fun keyboardUndoFollowsAndFocusesTheRestoredRowAboveTheViewport() {
  val finished=task("moving","Move this task")
  val checked=occurrence(finished,true)
  val other=(1..13).map {task("other$it","Other $it")}
  val open=other.map {occurrence(it)}
  val state=mutableStateOf(ui(fixture(listOf(finished)+other,open+checked)))
  val archive=mutableStateOf(true)
  compose.setContent {TasksTheme {TasksScreen(state.value,Actions(onUndo={
   state.value=ui(fixture(listOf(finished)+other,listOf(checked.copy(completed=false,completedAt=null))+open))
  }),completedSection=archive)}}
  val label="Undo completion of ${finished.title}"
  compose.onNode(hasScrollAction()).performScrollToNode(hasContentDescription(label))
  val undo=compose.onNodeWithContentDescription(label)
  val instrumentation=InstrumentationRegistry.getInstrumentation()
  instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_TAB)
  undo.performSemanticsAction(SemanticsActions.RequestFocus)
  undo.assertIsFocused()
  instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_ENTER)
  compose.onNodeWithContentDescription("Mark ${finished.title} done").assertIsDisplayed().assertIsFocused()
 }
 @Test fun dueTodayShowsRoundedRequiredPaceAndCoolsAfterConfirmedCompletion() {
  val due=(1..4).map {task("due$it","Task $it")}
  val late=task("late","Overdue task")
  val active=task("active","Window task").copy(completionWindow=true)
  val today=LocalDate.parse(date)
  val rows=due.mapIndexed {index,item -> occurrence(item,done=index<2)}+
   listOf(occurrence(late,due=today.minusDays(1).toString()),occurrence(active))
  val data=mutableStateOf(ui(fixture(due+late+active,rows)))
  var now=today.atTime(22,0)
  val scheduled=AtomicReference<Pair<LocalDateTime,Long>>()
  val ticks=Channel<Unit>(Channel.CONFLATED)
  val changes=MutableSharedFlow<Unit>(extraBufferCapacity=1)
  val clock=DueTodayClock({now.atOffset(ZoneOffset.UTC).toZonedDateTime()},changes.onSubscription {emit(Unit)}) { wait ->
   assertEquals(1,changes.subscriptionCount.value)
   scheduled.set(now to wait)
   ticks.receive()
  }
  fun advance(time: LocalDateTime) {compose.runOnIdle {now=time;assertTrue(ticks.trySend(Unit).isSuccess)}}
  compose.setContent {TasksTheme {TasksScreen(data.value,Actions(),paceClock=clock)}}
  val taskRow=compose.onNodeWithText("Task 3").assertIsDisplayed()
  val originalRow=taskRow.fetchSemanticsNode().id
  val originalBounds=taskRow.getUnclippedBoundsInRoot()
  val mint=Color(0xFFBEDFC7)
  val yellow=Color(0xFFFFD18E)
  val red=Color(0xFFFF8A8A)
  fun verifyLabel(text: String,color: Color) {
   compose.waitUntil(5_000) {compose.onAllNodesWithText(text).fetchSemanticsNodes().size==1}
   val status=compose.onNodeWithText(text).assertIsDisplayed()
   val layouts=mutableListOf<TextLayoutResult>()
   status.performSemanticsAction(SemanticsActions.GetTextLayoutResult) {assertTrue(it(layouts))}
   assertEquals(color,layouts.single().layoutInput.style.color)
   assertTrue(status.getUnclippedBoundsInRoot().left>compose.onNodeWithText(todayHeading).getUnclippedBoundsInRoot().right)
  }
  verifyLabel("1 task/hr",mint)
  compose.waitUntil(5_000) {scheduled.get()==(today.atTime(22,0) to 1L)}
  advance(today.atTime(23,0))
  verifyLabel("2 tasks/hr",yellow)
  compose.runOnIdle {now=today.atTime(23,15);assertEquals(1,changes.subscriptionCount.value);assertTrue(changes.tryEmit(Unit))}
  verifyLabel("3 tasks/hr",red)
  assertEquals(originalRow,taskRow.fetchSemanticsNode().id)
  assertEquals(originalBounds,taskRow.getUnclippedBoundsInRoot())
  compose.runOnIdle {data.value=ui(fixture(due+late+active,rows.map {if(it.taskId==due[2].id) it.copy(completed=true) else it}))}
  verifyLabel("2 tasks/hr",yellow)
  compose.onNodeWithText("3 / 4").assertIsDisplayed()
  compose.runOnIdle {data.value=ui(fixture(due+late+active,rows.map {if(it.taskId in due.map(Task::id)) it.copy(completed=true) else it}))}
  compose.onNodeWithText("All done").assertIsDisplayed()
  advance(today.plusDays(1).atStartOfDay())
  compose.waitUntil(5_000) {compose.onAllNodesWithText("All done").fetchSemanticsNodes().isEmpty()}
 }
 @Test fun rollingDeadlineGroupsUseTheSameStartedRowsForPaceAndCompletion() {
  val today=LocalDate.of(2026,12,9)
  fun row(id: String,title: String,opening: String,reset: String?,done: Boolean) = org.json.JSONObject().apply {
   put("occurrenceId","$id@$opening");put("taskId",id);put("title",title);put("notes","");put("category","Personal")
   put("repeat",if(reset==null) "once" else "weekly");put("interval",1);put("priority",0)
   put("dueDate",opening);put("deadline",reset);put("completed",done);put("overdue",false)
  }
  val daily=row("a","Daily example","2026-12-09",null,true)
  val weekly=row("b","Clean p-traps","2026-12-07","2026-12-14",false)
  val monthly=row("c","Wash blankets","2026-12-01","2027-01-15",false)
  val earlier=row("d","Checked earlier","2026-12-07","2026-12-14",true)
  val future=row("e","Not started yet","2026-12-10","2026-12-11",false)
  fun payload(done: Boolean) = org.json.JSONObject().apply {
   put("date",today.toString());put("tasks",org.json.JSONArray());put("upcoming",org.json.JSONArray(listOf(future)))
   put("today",org.json.JSONArray(listOf(daily,weekly,monthly)))
   val week=org.json.JSONObject(weekly.toString()).put("completed",done)
   put("calendar",org.json.JSONArray(listOf(daily,week,earlier,monthly)))
   put("progress",org.json.JSONObject().put("completed",1).put("total",3))
  }
  val data=mutableStateOf(ui(parseState(payload(false).toString())))
  val changes=MutableSharedFlow<Unit>().onSubscription {emit(Unit)}
  val clock=DueTodayClock({today.atTime(20,16).atZone(ZoneOffset.UTC)},changes) {kotlinx.coroutines.awaitCancellation()}
  compose.setContent {TasksTheme {TasksScreen(data.value,Actions(),paceClock=clock)}}
  compose.onNodeWithText("Soon: Dec 10 - 16").assertIsDisplayed()
  compose.onNodeWithTag("next-7-days-pace").assertIsDisplayed()
  val nextSeven=hasAnyAncestor(hasTestTag("next-7-days-pace-group"))
  compose.onNode(hasText("1 task/day") and nextSeven).assertIsDisplayed()
  compose.onNodeWithText("1 / 2").assertIsDisplayed()
  compose.onNodeWithText("Due in 4 days - Dec 13").assertIsDisplayed()
  compose.onNodeWithText("Checked earlier").assertDoesNotExist()
  compose.onNode(hasScrollAction()).performScrollToNode(hasTestTag("later-pace-group"))
  compose.onNodeWithText("Later: Dec 17 onward").assertIsDisplayed()
  compose.onNodeWithTag("later-pace").assertIsDisplayed()
  compose.onNode(hasScrollAction()).performScrollToNode(hasText("Due in 36 days - Jan 14"))
  compose.onNodeWithText("Due in 36 days - Jan 14").assertIsDisplayed()
  compose.onNodeWithText("Not started yet").assertDoesNotExist()
  compose.onNodeWithText("Open windows").assertDoesNotExist()
  compose.runOnIdle {data.value=ui(parseState(payload(true).toString()))}
  compose.onNode(hasScrollAction()).performScrollToNode(hasText("2 / 2"))
  compose.onNodeWithText("2 / 2").assertIsDisplayed()
  compose.onNode(hasText("All done") and nextSeven).assertIsDisplayed()
  compose.onNodeWithText("Clean p-traps").assertDoesNotExist()
 }
 @Test fun undatedLaterWindowKeepsItsRailWithoutClaimingAllDone() {
  val open=task("open","Undated window").copy(completionWindow=true)
  val dated=task("dated","Dated window").copy(completionWindow=true)
  val reset=LocalDate.parse(date).plusDays(40).toString()
  val rows=listOf(occurrence(open),occurrence(dated,done=true).copy(deadline=reset))
  val data=fixture(listOf(open,dated),rows).copy(calendar=rows)
  compose.setContent {TasksTheme {TasksScreen(ui(data),Actions())}}
  compose.onNodeWithTag("later-pace").assertIsDisplayed()
  compose.onNodeWithText("1 / 2").assertIsDisplayed()
  compose.onNodeWithText("No due date").assertIsDisplayed()
  compose.onNodeWithText("All done").assertDoesNotExist()
  compose.onNodeWithText("Open windows").assertDoesNotExist()
 }
 @Test fun todayGroupsShowCompletionFractionsAndStayExpanded() {
  val late=task("late","Wash mirrors");val due=task("due","Wash bedding")
  val finished=task("finished","Fold towels")
  val yesterday=LocalDate.now().minusDays(1).toString()
  compose.setContent {TasksTheme {TasksScreen(ui(fixture(listOf(late,due,finished),listOf(occurrence(late,due=yesterday),occurrence(due),occurrence(finished,true)))),Actions())}}
  val dueHeader=compose.onNode(hasText(todayHeading) and !hasClickAction(),useUnmergedTree=true)
  val lateHeader=compose.onNode(hasText("Overdue") and !hasClickAction(),useUnmergedTree=true)
  val dueRow=compose.onNodeWithText(due.title)
  val lateRow=compose.onNodeWithText(late.title)
  compose.onNodeWithText("1 / 2").assertIsDisplayed()
  compose.onNodeWithText("0 / 1").assertIsDisplayed()
  dueHeader.assertIsDisplayed()
  lateHeader.assertIsDisplayed()
  assertTrue("Overdue tasks should appear above tasks due today",lateRow.getUnclippedBoundsInRoot().top < dueRow.getUnclippedBoundsInRoot().top)
  compose.onNodeWithText("Today’s progress").assertDoesNotExist()
  compose.onNodeWithContentDescription("Open search").performClick()
  compose.onNodeWithText("Find a task").performTextReplacement("Wash")
  compose.onNodeWithText("1 / 2").assertIsDisplayed()
  dueRow.assertIsDisplayed()
  lateRow.assertIsDisplayed()
  compose.onNodeWithContentDescription("Clear search").performClick()
  dueRow.assertIsDisplayed()
  lateRow.assertIsDisplayed()
  compose.onNodeWithText(finished.title).assertDoesNotExist()
  compose.onNode(hasScrollAction()).performScrollToNode(hasText("Completed today"))
  compose.onNodeWithText("Completed today").performClick()
  compose.onNode(hasScrollAction()).performScrollToNode(hasText(finished.title))
  compose.onNodeWithText(finished.title).assertIsDisplayed()
  compose.onNodeWithText(due.title).assertExists()
 }
 @Test fun overdueAppearsFirstInTheCalendarChecklist() {
  val due=task("due","Wash bedding")
  val late=task("late","Wash mirrors")
  val rows=listOf(occurrence(due),occurrence(late,due=LocalDate.parse(date).minusDays(1).toString()))
  val data=fixture(listOf(due,late),rows).copy(calendar=rows)
  compose.setContent {TasksTheme {TasksScreen(ui(data),Actions())}}
  val overdue=compose.onNodeWithText("Overdue").assertIsDisplayed()
  val today=compose.onNodeWithText(todayHeading).assertIsDisplayed()
  assertTrue("Overdue should appear above Today",overdue.getUnclippedBoundsInRoot().top < today.getUnclippedBoundsInRoot().top)
 }
 @Test fun todayKeepsNoDueDateForAWindowWithoutAReset() {
  val window=task(title="Unbounded window").copy(completionWindow=true)
  val row=occurrence(window,due="2026-12-01")
  val data=fixture(listOf(window),listOf(row)).copy(date="2026-12-13",calendar=listOf(row))
  compose.setContent {TasksTheme {TasksScreen(ui(data),Actions())}}
  compose.onNode(hasText(window.title) and hasText("No due date")).assertIsDisplayed()
 }
 @Test fun legacyFixedRowsUseTheSnapshotDateForTodayAndOverdue() {
  val today=task("today","Due on snapshot day")
  val late=task("late","Late on snapshot day")
  val rows=listOf(occurrence(today,due="2026-12-13").copy(overdue=false),occurrence(late,due="2026-12-11").copy(overdue=true))
  val data=fixture(listOf(today,late),rows).copy(date="2026-12-13")
  compose.setContent {TasksTheme {TasksScreen(ui(data),Actions())}}
  compose.onNode(hasText(today.title) and hasText("Due today - Dec 13",substring=true)).assertIsDisplayed()
  compose.onNode(hasText(late.title) and hasText("Due 2 days ago - Dec 11",substring=true)).assertIsDisplayed()
 }
 @Test fun allTasksSubtitlesUseTheSavedScheduleIncludingWeekdays() {
  val fixed=task("fixed","Future deadline").copy(repeat="once",interval=1,startDate="2026-12-14")
  val window=task("window","Future window").copy(repeat="weekly",interval=2,startDate="2026-12-15",weekdays=listOf(2,4),completionWindow=true)
  val rows=listOf(occurrence(fixed,due="2026-12-14"),occurrence(window,due="2026-12-15").copy(deadline="2027-01-01"))
  val data=fixture(listOf(fixed,window),upcoming=rows).copy(date="2026-12-13",supportsWeekdays=true)
  compose.setContent {TasksTheme {TasksScreen(ui(data),Actions())}}
  allTasks()
  compose.onNode(hasText(fixed.title) and hasText("One time · Due 2026-12-14")).assertIsDisplayed()
  compose.onNode(hasText(window.title) and hasText("Every 2 weeks on Tue, Thu · Starts 2026-12-15")).assertIsDisplayed()
 }
 @Test fun todayShellUsesOneSettingsGearWithoutTheOldHeadingOrFocusActions() {
  val task=task();var opened=false
  compose.setContent {TasksTheme {TasksScreen(ui(fixture(listOf(task),listOf(occurrence(task)))),Actions(onSettings={opened=true}))}}
  val title=compose.onNodeWithText("Tasks").assertIsDisplayed()
  compose.assertView("Today")
  val settings=compose.onNodeWithContentDescription("Settings").assertIsDisplayed()
  val add=compose.onNodeWithContentDescription("Add task").assertIsDisplayed()
  val toggle=compose.onNodeWithContentDescription("Open search").assertIsDisplayed()
  assertTrue(title.getUnclippedBoundsInRoot().right<=add.getUnclippedBoundsInRoot().left)
  assertTrue(add.getUnclippedBoundsInRoot().right<=toggle.getUnclippedBoundsInRoot().left)
  assertTrue(toggle.getUnclippedBoundsInRoot().right<=settings.getUnclippedBoundsInRoot().left)
  compose.onNodeWithText("Add task").assertDoesNotExist()
  compose.onNodeWithText("Find a task").assertDoesNotExist()
  toggle.performClick()
  val search=compose.onNodeWithText("Find a task").assertIsDisplayed()
  assertTrue(title.getUnclippedBoundsInRoot().right < settings.getUnclippedBoundsInRoot().left)
  assertTrue(title.getUnclippedBoundsInRoot().bottom <= search.getUnclippedBoundsInRoot().top)
  for(view in listOf("Today","All tasks","Burndown")) {
   val tab=compose.onNodeWithTag("view-tab-$view").assertIsDisplayed().assertIsEnabled()
   assertTrue(search.getUnclippedBoundsInRoot().bottom < tab.getUnclippedBoundsInRoot().top)
  }
  compose.onNodeWithText("Settings").assertDoesNotExist()
  compose.onNodeWithText("One thing at a time.").assertDoesNotExist()
  compose.onNodeWithText("Focus").assertDoesNotExist()
  compose.onNodeWithContentDescription("Set ${task.title} as current").assertDoesNotExist()
  compose.onNodeWithText("Today’s progress").assertDoesNotExist()
  compose.onNodeWithContentDescription("Close search").performClick()
  compose.onNodeWithText("Find a task").assertDoesNotExist()
  settings.performClick()
  compose.runOnIdle {assertTrue(opened)}
 }
 @Test fun expiredWindowStaysInHistoryWithoutInflatingDueTodayProgress() {
  val routine=task(title="Daily window")
  val yesterday=LocalDate.now().minusDays(1).toString()
  val tomorrow=LocalDate.now().plusDays(1).toString()
  val expired=occurrence(routine,done=true,due=yesterday).copy(deadline=date)
  val active=occurrence(routine).copy(deadline=tomorrow)
  compose.setContent {TasksTheme {TasksScreen(ui(fixture(listOf(routine),listOf(active,expired))),Actions())}}
  compose.onNodeWithText("Today: ",substring=true).assertIsDisplayed()
  compose.onNodeWithText("0 / 1").assertIsDisplayed()
  val dateFormat=DateTimeFormatter.ofPattern("MMM d",Locale.US)
  compose.onNodeWithText("Due today - ${LocalDate.parse(date).format(dateFormat)}",substring=true).assertIsDisplayed()
  openCompleted()
  compose.onNodeWithText("Due 1 day ago - ${LocalDate.parse(yesterday).format(dateFormat)}",substring=true).assertIsDisplayed()
 }
 @Test fun singleTaskTitleOpensDedicatedDetailsWithoutCompleting() {
  val task=task();var completed=false
  compose.setContent {TasksTheme {TasksScreen(ui(fixture(listOf(task),listOf(occurrence(task)))),Actions(onComplete={completed=true}))}}
  noLegacyFields()
  compose.onNodeWithText(task.title).performScrollTo().performClick()
  compose.onNodeWithText("Task details").assertIsDisplayed()
  compose.onNodeWithText("One thing at a time.").assertDoesNotExist()
  compose.onNodeWithText("Starts 2026-01-31").assertExists()
  compose.onNodeWithText("Every 3 months").assertExists()
  noLegacyFields()
  compose.runOnIdle {assertFalse(completed)}
  back()
  compose.onNodeWithText(task.title).assertIsDisplayed()
 }
 @Test fun detailsRequireExplicitCompletionAndHaveNoCurrentTaskAction() {
  val a=task();val b=task("b","Walk");val item=occurrence(b)
  var completed: Occurrence?=null
  compose.setContent {TasksTheme {TasksScreen(ui(fixture(listOf(a,b),listOf(occurrence(a),item))),Actions(onComplete={completed=it}))}}
  compose.onNodeWithText("Walk").performScrollTo().performClick()
  compose.onNodeWithText("Task details").assertExists()
  compose.runOnIdle {assertNull(completed)}
  compose.onNodeWithText("Make current").assertDoesNotExist()
  compose.onNodeWithText("Mark done").performScrollTo().performClick()
  compose.runOnIdle {assertEquals(item,completed)}
 }
 @Test fun overdueRowCanBeCompletedWithoutOpeningDetails() {
  val a=task();val b=task("b","Walk");val overdue=occurrence(b,due=LocalDate.now().minusDays(2).toString())
  var completed: Occurrence?=null
  compose.setContent {TasksTheme {TasksScreen(ui(fixture(listOf(a,b),listOf(occurrence(a),overdue))),Actions(onComplete={completed=it}))}}
  compose.onNodeWithContentDescription("Mark Walk done").performScrollTo().assertIsOff().performClick()
  compose.onNodeWithText("Task details").assertDoesNotExist()
  compose.runOnIdle {assertEquals(overdue,completed)}
 }
 @Test fun findStaysVisibleDownTheChecklistAndClearingRestoresTheListPosition() {
  val tasks=(1..35).map {task("t$it","Checklist task $it")}
  val overdue=occurrence(task("overdue","Water plants"),due=LocalDate.now().minusDays(2).toString())
  compose.setContent {TasksTheme {TasksScreen(ui(fixture(tasks,tasks.map {occurrence(it)}+overdue)),Actions())}}
  compose.onNode(hasScrollAction()).performScrollToNode(hasText("Checklist task 25"))
  openSearch()
  val find=compose.onNodeWithText("Find a task").assertIsDisplayed()
  // Establish the saved position with the search field already taking up space.
  compose.onNode(hasScrollAction()).performScrollToNode(hasText("Checklist task 25"))
  val anchor=compose.onNodeWithText("Checklist task 25").assertIsDisplayed()
  val top=anchor.getUnclippedBoundsInRoot().top
  find.performTextReplacement("  PLANTS  ")
  compose.onNodeWithText(overdue.title).assertIsDisplayed()
  compose.onNodeWithText("Checklist task 25").assertDoesNotExist()
  compose.onNodeWithContentDescription("Clear search").performClick()
  anchor.assertIsDisplayed()
  assertEquals(top,anchor.getUnclippedBoundsInRoot().top)
 }
 @Test fun findLeavesRoomForMatchingRowsInAShortViewport() = assertSearchFits(230)
 @Test fun findLeavesRoomForMatchingRowsNearTheTallLayoutBoundary() = assertSearchFits(335)
 private fun assertSearchFits(height: Int) {
  val task=task(title="Water houseplants")
  val completed=task("done","Take out recycling")
  compose.setContent {TasksTheme {Box(Modifier.height(height.dp)) {
   TasksScreen(ui(fixture(listOf(task,completed),listOf(occurrence(task),occurrence(completed,true)))),Actions())
  }}}
  openSearch()
  compose.onNodeWithText("Find a task").assertIsDisplayed().performTextReplacement("houseplants")
  compose.onNodeWithContentDescription("Mark Water houseplants done").assertIsDisplayed()
  compose.onNodeWithContentDescription("Clear search").performClick()
  compose.onNodeWithContentDescription("Mark Water houseplants done").assertIsDisplayed()
  compose.onNodeWithContentDescription("Settings").assertIsDisplayed()
 }
 @Test fun findHighlightsOnlyTheMatchingSubstringAndKeepsTheOriginalAccessibleTitle() {
  val task=task(title="Water houseplants")
  compose.setContent {TasksTheme {TasksScreen(ui(fixture(listOf(task),listOf(occurrence(task)))),Actions())}}
  openSearch()
  compose.onNodeWithText("Find a task").performTextReplacement("PLANTS")
  assertSearchHighlights(task.title,listOf(11 until 17))
 }
 @Test fun findMatchesTransposedTokensInAnyOrderWithoutReorderingTheChecklist() {
  val titles=listOf("Water plants", "Plants by water", "Water windows")
  val tasks=titles.mapIndexed {i,title -> task("search$i",title)}
  compose.setContent {TasksTheme {TasksScreen(ui(fixture(tasks,tasks.map {occurrence(it)})),Actions())}}
  openSearch()
  compose.onNodeWithText("Find a task").performTextReplacement("plnats WAT")
  val first=compose.onNodeWithText(titles[0]).assertIsDisplayed()
  val second=compose.onNodeWithText(titles[1]).assertIsDisplayed()
  assertTrue(first.getUnclippedBoundsInRoot().top < second.getUnclippedBoundsInRoot().top)
  compose.onNodeWithText(titles[2]).assertDoesNotExist()
  assertSearchHighlights(titles[0],listOf(0 until 3,6 until 12))
  assertSearchHighlights(titles[1],listOf(0 until 6,10 until 13))
  compose.onNodeWithContentDescription("Clear search").performClick()
  compose.onNode(hasScrollAction()).performScrollToNode(hasText(titles[2]))
  assertSearchHighlights(titles[0],emptyList())
 }
 private fun assertSearchHighlights(title: String, expected: List<IntRange>) {
  val layouts=mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
  compose.onNodeWithText(title,useUnmergedTree=true).assertIsDisplayed()
   .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult) {get -> assertTrue(get(layouts))}
  val rendered=layouts.single().layoutInput.text
  assertEquals(title,rendered.text)
  assertEquals(expected,rendered.spanStyles.map {it.start until it.end})
 }
 @Test fun recentCompletionUsesNewestServerRecordAndCanUndoFromToday() {
  val a=task();val b=task("b","Walk");val c=task("c","Water plants")
  val older=occurrence(a,true);val newest=occurrence(b,true).copy(completedAt="${date}T12:00:00.000001Z")
  val active=occurrence(c);val state=mutableStateOf(ui(fixture(listOf(a,b,c),listOf(older,newest,active))))
  var undone: Occurrence?=null
  compose.setContent {TasksTheme {TasksScreen(state.value,Actions(onUndo={undone=it;state.value=ui(fixture(listOf(a,b,c),listOf(older,it.copy(completed=false,completedAt=null),active)))}))}}
  compose.onNodeWithText("Done: Walk").assertIsDisplayed()
  compose.onNodeWithText("Undo").assertIsDisplayed().performClick()
  compose.runOnIdle {assertEquals(newest,undone)}
  compose.onNodeWithText("Done: Read").assertIsDisplayed()
  openCompleted()
  compose.onNodeWithText("Read").assertIsDisplayed().performClick()
  compose.onNodeWithText("Task details").assertIsDisplayed()
 }

 @Test fun recentCompletionOverlaysTheChecklistAndCanBeDismissedWithoutUndoing() {
  val tasks=(1..30).map {task("t$it","Checklist task $it")}
  val done=task("done","Walk")
  val completed=occurrence(done,true)
  val data=fixture(tasks+done,tasks.map {occurrence(it)}+completed)
  var undone=false
  compose.setContent {TasksTheme {TasksScreen(ui(data),Actions(onUndo={undone=true}))}}
  val banner=compose.onNodeWithText("Done: Walk").assertIsDisplayed()
  val list=compose.onNode(hasScrollAction())
  val viewport=list.getUnclippedBoundsInRoot()
  assertTrue("Completion must overlay the checklist",banner.getUnclippedBoundsInRoot().bottom < viewport.bottom)
  assertTrue("Completion should be next to the checklist bottom",viewport.bottom-banner.getUnclippedBoundsInRoot().bottom < 80.dp)
  compose.onNode(hasScrollAction()).performScrollToNode(hasText("Checklist task 25"))
  banner.assertIsDisplayed()
  val undo=compose.onNodeWithText("Undo").assertIsDisplayed()
  val dismiss=compose.onNodeWithContentDescription("Dismiss completion notification").assertIsDisplayed()
  assertTrue(dismiss.getUnclippedBoundsInRoot().left >= undo.getUnclippedBoundsInRoot().right)
  dismiss.performClick()
  banner.assertDoesNotExist()
  assertEquals(viewport,list.getUnclippedBoundsInRoot())
  allTasks()
  back()
  banner.assertDoesNotExist()
  compose.runOnIdle {assertFalse(undone)}
  openCompleted()
  compose.onNode(hasScrollAction()).performScrollToNode(hasText("Walk"))
  compose.onNodeWithText("Walk").assertIsDisplayed()
 }

 @Test fun recentCompletionExpiresAfterThreeSecondsAndNewCompletionGetsItsOwnTimeout() {
  val a=task();val b=task("b","Walk")
  val first=occurrence(a,true);val second=occurrence(b,true).copy(completedAt="${date}T12:01:00Z")
  val state=mutableStateOf(ui(fixture(listOf(a,b),listOf(first,occurrence(b)))))
  compose.mainClock.autoAdvance=false
  compose.setContent {TasksTheme {TasksScreen(state.value,Actions())}}
  compose.mainClock.advanceTimeByFrame()
  val read=compose.onNodeWithText("Done: Read").assertIsDisplayed()
  compose.mainClock.advanceTimeBy(2_900)
  read.assertIsDisplayed()
  compose.mainClock.advanceTimeBy(400)
  read.assertDoesNotExist()

  compose.runOnIdle {state.value=ui(fixture(listOf(a,b),listOf(first,second)))}
  compose.mainClock.advanceTimeByFrame()
  val walk=compose.onNodeWithText("Done: Walk").assertIsDisplayed()
  compose.mainClock.advanceTimeBy(2_900)
  walk.assertIsDisplayed()
  compose.mainClock.advanceTimeBy(400)
  walk.assertDoesNotExist()
  completedHeader().assertIsDisplayed().assertTextContains("2")
 }
 @Test fun allTasksRemainsReachableWhenCompactChecklistScrollsToTheEnd() {
  val tasks=(1..12).map {task("compact$it","Checklist task $it")}
  val done=task("done","Walk")
  val data=fixture(tasks+done,tasks.map {occurrence(it)}+occurrence(done,true))
  compose.setContent {TasksTheme {Box(Modifier.height(360.dp)) {TasksScreen(ui(data),Actions())}}}
  compose.onNode(hasScrollAction()).performScrollToNode(hasText("Completed today"))
  val banner=compose.onNodeWithText("Done: Walk").assertIsDisplayed()
  allTasks()
  compose.assertView("All tasks")
  banner.assertDoesNotExist()
 }

 @Test fun editCancelReturnsUnchangedDetailsThenOriginWithHardwareBack() {
  val task=task();var saves=0
  compose.setContent {TasksTheme {TasksScreen(ui(fixture(listOf(task),listOf(occurrence(task)))),Actions(onSave={_,_,_ -> saves++}))}}
  allTasks()
  compose.onNodeWithText(task.title).performScrollTo().performClick()
  openEdit()
  noLegacyFields()
  compose.onNodeWithText("Task name").performTextReplacement("Discard me")
  compose.onNodeWithText("Cancel").performClick()
  compose.onNodeWithText("Discard").performClick()
  compose.onNodeWithText("Task details").assertExists()
  compose.onNodeWithText(task.title).assertExists()
  openEdit()
  compose.onNodeWithText("Task name").assertTextContains(task.title)
  compose.onNodeWithText("Task name").performTextReplacement("Discard again")
  back()
  compose.onNodeWithText("Discard").performClick()
  compose.onNodeWithText("Task details").assertExists()
  back()
  compose.assertView("All tasks")
  compose.runOnIdle {assertEquals(0,saves)}
 }
 @Test fun confirmedSaveReturnsToRefreshedDetailsPreservingHiddenFieldsAndAnchor() {
  val task=task();val state=mutableStateOf(ui(fixture(listOf(task),listOf(occurrence(task)))))
  var saved: TaskDraft?=null
  compose.setContent {TasksTheme {TasksScreen(state.value,Actions(onSave={original,draft,done ->
   assertEquals(task,original);saved=draft
   val updated=task.copy(title=draft.title)
   state.value=ui(fixture(listOf(updated),listOf(occurrence(updated))))
   done()
  }))}}
  compose.onNodeWithText(task.title).performScrollTo().performClick();openEdit()
  compose.onNodeWithText("Task name").performTextReplacement("Read more")
  compose.onNodeWithText("Save changes").performClick()
  compose.onNodeWithText("Task details").assertExists()
  compose.onNodeWithText("Read more").assertExists()
  compose.onNodeWithText("Task name").assertDoesNotExist()
  compose.runOnIdle {assertEquals(task.notes,saved?.notes);assertEquals(task.category,saved?.category);assertEquals(2,saved?.priority);assertEquals("2026-01-31",saved?.startDate);assertEquals("3",saved?.interval)}
 }
 @Test fun scheduleSaveReresolvesTodayOccurrenceAndKeepsActions() {
  val task=task();val old=occurrence(task,due=LocalDate.now().minusDays(2).toString())
  val state=mutableStateOf(ui(fixture(listOf(task),listOf(old))));var completed: Occurrence?=null
  val changed=task.copy(startDate=date);val replacement=occurrence(changed)
  compose.setContent {TasksTheme {TasksScreen(state.value,Actions(onComplete={completed=it},onSave={_,_,done ->
   state.value=ui(fixture(listOf(changed),listOf(replacement)));done()
  }))}}
  compose.onNodeWithText(task.title).performScrollTo().performClick();openEdit()
  compose.onNodeWithText("First scheduled date (YYYY-MM-DD)").performTextReplacement(date)
  compose.onNodeWithText("Save changes").performClick()
  compose.onNodeWithText("Task details").assertExists()
  finishBy(date).assertExists()
  finishBy(old.dueDate).assertDoesNotExist()
  compose.onNodeWithText("Mark done").performScrollTo().performClick()
  compose.runOnIdle {assertEquals(replacement,completed)}
 }
 @Test fun scheduleSaveFromAllTasksResolvesUpcomingRatherThanTodaysHistory() {
  val task=task();val old=occurrence(task,due=LocalDate.now().plusDays(1).toString())
  val state=mutableStateOf(ui(fixture(listOf(task),listOf(occurrence(task,true)),listOf(old))))
  val newDate=LocalDate.now().plusDays(3).toString();val changed=task.copy(startDate=newDate)
  val future=occurrence(changed,due=newDate)
  compose.setContent {TasksTheme {TasksScreen(state.value,Actions(onSave={_,_,done ->
   state.value=ui(fixture(listOf(changed),listOf(occurrence(task,true)),listOf(future)));done()
  }))}}
  allTasks();compose.onNodeWithText(task.title).performScrollTo().performClick();openEdit()
  compose.onNodeWithText("First scheduled date (YYYY-MM-DD)").performTextReplacement(future.dueDate)
  compose.onNodeWithText("Save changes").performClick()
  finishBy(future.dueDate).assertExists()
  compose.onNodeWithText("Undo completion").assertDoesNotExist()
  compose.onNodeWithText("Mark done").assertDoesNotExist()
  back();compose.assertView("All tasks")
 }
 @Test fun futureDetailsCannotCompleteEarlyAndReturnToAllTasks() {
  val task=task().copy(repeat="daily",interval=1,startDate=LocalDate.now().plusDays(2).toString());val future=occurrence(task,due=task.startDate)
  compose.setContent {TasksTheme {TasksScreen(ui(fixture(listOf(task),upcoming=listOf(future))),Actions())}}
  allTasks()
  compose.onNodeWithText(task.title).performScrollTo().performClick()
  finishBy(future.dueDate).assertExists()
  compose.onNodeWithText("Make current").assertDoesNotExist()
  val next=LocalDate.parse(future.dueDate).plusDays(1).format(DateTimeFormatter.ofPattern("MMM d, uuuu",Locale.US))
  compose.onNodeWithContentDescription("Next occurrence, $next").assertExists()
  compose.onNodeWithText("Mark done").assertDoesNotExist()
  openEdit();compose.onNodeWithText("Cancel").performClick()
  back()
  compose.assertView("All tasks")
 }
 @Test fun completedRowsOpenDetailsWithRealHistoryAndUndoOnly() {
  val task=task();val item=occurrence(task,true);var undone: Occurrence?=null
  compose.setContent {TasksTheme {TasksScreen(ui(fixture(listOf(task),listOf(item))),Actions(onUndo={undone=it}))}}
  openCompleted()
  compose.onNodeWithText(task.title).performScrollTo().performClick()
  compose.onNodeWithText("Task details").assertExists()
  compose.onNodeWithText("History").performScrollTo().performClick()
  compose.onNodeWithText("Completed ${date}T12:00:00Z").assertExists()
  compose.onNodeWithText("Make current").assertDoesNotExist()
  compose.onNodeWithText("Mark done").assertDoesNotExist()
  compose.onNodeWithText("Undo completion").performScrollTo().performClick()
  compose.runOnIdle {assertEquals(item,undone)}
 }
 @Test fun allTasksResolvesTodaysCompletedOccurrenceRatherThanFuture() {
  val task=task();val item=occurrence(task,true);var undone: Occurrence?=null
  compose.setContent {TasksTheme {TasksScreen(ui(fixture(listOf(task),listOf(item),listOf(occurrence(task,due=LocalDate.now().plusDays(1).toString())))),Actions(onUndo={undone=it}))}}
  allTasks();compose.onNodeWithText(task.title).performScrollTo().performClick()
  compose.onNodeWithText("Undo completion").performScrollTo().performClick()
  compose.runOnIdle {assertEquals(item,undone)}
 }
 @Test fun allTasksShowsCalendarOnlyCompletedWindowWithoutAnUndoAction() {
  val today=LocalDate.parse(date)
  val task=task().copy(repeat="weekly",interval=1,startDate=today.minusDays(5).toString(),completionWindow=true)
  val reset=today.plusDays(2)
  val completed=occurrence(task,true,task.startDate).copy(deadline=reset.toString(),completedAt="${today.minusDays(1)}T12:00:00Z")
  val upcoming=occurrence(task,due=reset.toString()).copy(deadline=reset.plusWeeks(1).toString())
  val data=fixture(listOf(task),upcoming=listOf(upcoming)).copy(calendar=listOf(completed),supportsCompletionWindows=true)
  compose.setContent {TasksTheme {TasksScreen(ui(data),Actions())}}
  allTasks()
  compose.onNodeWithText(task.title).performClick()
  finishBy(reset.minusDays(1).toString()).assertExists()
  compose.onNodeWithText("Completed").assertExists()
  compose.onNodeWithText("Undo completion").assertDoesNotExist()
  compose.onNodeWithText("Mark done").assertDoesNotExist()
 }
 @Test fun archiveRequiresHistoryRetentionConfirmationAndReturnsToOrigin() {
  val task=task();var archived: Task?=null
  compose.setContent {TasksTheme {TasksScreen(ui(fixture(listOf(task),listOf(occurrence(task)))),Actions(onArchive={value,done ->archived=value;done()}))}}
  compose.onNodeWithText(task.title).performScrollTo().performClick()
  openTaskActions();compose.onNodeWithText("Archive task").performClick()
  compose.onNodeWithText("Completion history is retained.",substring=true).assertExists()
  compose.runOnIdle {assertNull(archived)}
  compose.onNodeWithText("Cancel").performClick()
  compose.onNodeWithText("Task details").assertExists()
  openTaskActions();compose.onNodeWithText("Archive task").performClick()
  compose.onNodeWithText("Archive",useUnmergedTree=true).performClick()
  compose.runOnIdle {assertEquals(task,archived)}
  addTask().assertExists()
 }
 @Test fun pencilEditsOnTheTaskPageAndBackDiscardsOnlyAfterConfirmation() {
  val task=task();var saves=0
  compose.setContent {TasksTheme {TasksScreen(ui(fixture(listOf(task),listOf(occurrence(task)))),Actions(onSave={_,_,_->saves++}))}}
  compose.onNodeWithText(task.title).performClick()
  compose.onNodeWithText("Task details").assertIsDisplayed()
  compose.onNodeWithText("✎ Edit").assertDoesNotExist()
  openEdit()
  compose.onNodeWithText("Task details").assertIsDisplayed()
  compose.onNodeWithText("Edit task").assertDoesNotExist()
  compose.onNodeWithContentDescription("Edit task").assertDoesNotExist()
  compose.onNodeWithText("Mark done").assertDoesNotExist()
  val save=compose.onNodeWithText("Save changes").assertIsDisplayed()
  val preview=compose.onNodeWithText("What’ll happen").performScrollTo().assertIsDisplayed()
  val timing=compose.onNodeWithText("When can I finish it?")
  save.assertIsDisplayed()
  assertTrue(timing.getUnclippedBoundsInRoot().bottom<preview.getUnclippedBoundsInRoot().top)
  assertTrue(preview.getUnclippedBoundsInRoot().bottom<save.getUnclippedBoundsInRoot().top)
  compose.onNodeWithText("Task name").performScrollTo().performTextReplacement("Draft only")
  back()
  compose.onNodeWithText("Discard changes?").assertIsDisplayed()
  compose.onNodeWithText("Keep editing").performClick()
  compose.onNodeWithText("Task name").assertTextContains("Draft only")
  back()
  compose.onNodeWithText("Discard").performClick()
  compose.onNodeWithText(task.title).assertIsDisplayed()
  compose.onNodeWithContentDescription("Edit task").assertIsDisplayed()
  compose.onNodeWithText("Mark done").performScrollTo().assertIsDisplayed()
  compose.runOnIdle {assertEquals(0,saves)}
 }
 @Test fun reselectingTheSavedDeadlineDoesNotCreateAChange() {
  val task=task()
  val data=fixture(listOf(task),listOf(occurrence(task))).copy(supportsCompletionWindows=true)
  compose.setContent {TasksTheme {TasksScreen(ui(data),Actions())}}
  compose.onNodeWithText(task.title).performClick();openEdit()
  compose.onNodeWithText("Due that day").performScrollTo().assertIsSelected().performClick()
  back()
  compose.onNodeWithText("Discard changes?").assertDoesNotExist()
  compose.onNodeWithContentDescription("Edit task").assertIsDisplayed()
 }
 @Test fun keyboardPencilTransfersFocusToNameAndRestoresItOnCancel() {
  val task=task()
  compose.setContent {TasksTheme {TasksScreen(ui(fixture(listOf(task),listOf(occurrence(task)))),Actions())}}
  compose.onNodeWithText(task.title).performClick()
  val pencil=compose.onNodeWithContentDescription("Edit task")
  val instrumentation=InstrumentationRegistry.getInstrumentation()
  repeat(6) {if(!pencil.fetchSemanticsNode().config[SemanticsProperties.Focused]) instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_TAB)}
  pencil.assertIsFocused()
  instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_ENTER)
  compose.onNodeWithText("Task name").assertIsFocused()
  back()
  pencil.assertIsFocused()
 }
 @Test fun idleEditorSurvivesRefreshOfflineAndFailedSaveWithSubmissionLockout() {
  val task=task();val online=ui(fixture(listOf(task),listOf(occurrence(task))));val state=mutableStateOf(online);var saves=0
  compose.setContent {TasksTheme {TasksScreen(state.value,Actions(onSave={_,_,_ ->saves++;state.value=state.value.copy(snapshot=Snapshot(error="Write not confirmed"))}))}}
  compose.onNodeWithText(task.title).performScrollTo().performClick();openEdit()
  compose.onNodeWithText("Task name").performTextReplacement("Unsaved draft")
  compose.runOnIdle {state.value=state.value.copy(busy=true)}
  compose.onNodeWithText("Save changes").assertIsNotEnabled()
  compose.runOnIdle {state.value=online.copy(snapshot=Snapshot(error="Connection required"))}
  compose.onNodeWithText("Save changes").assertIsNotEnabled()
  compose.onNodeWithText("Task name").assertTextContains("Unsaved draft")
  compose.runOnIdle {state.value=online}
  compose.onNodeWithText("Save changes").performClick()
  compose.onNodeWithText("Task details").assertExists()
  compose.onNodeWithText("Save changes").assertIsNotEnabled()
  compose.onNodeWithText("Write not confirmed").assertIsDisplayed()
  compose.onNodeWithText("Refresh").assertIsDisplayed()
  compose.onNodeWithText("Task name").assertTextContains("Unsaved draft")
  compose.runOnIdle {assertEquals(1,saves)}
 }
 @Test fun focusedEditorKeepsFocusAndDraftThroughRefresh() {
  val task=task();val online=ui(fixture(listOf(task),listOf(occurrence(task))));val state=mutableStateOf(online);var saves=0
  compose.setContent {TasksTheme {TasksScreen(state.value,Actions(onSave={_,_,_ ->saves++}))}}
  compose.onNodeWithText(task.title).performScrollTo().performClick();openEdit()
  compose.onNodeWithText("Task name").performClick().performTextReplacement("Typing")
  compose.onNodeWithText("Task name").assertIsFocused()
  compose.runOnIdle {state.value=online.copy(refreshing=true)}
  compose.onNodeWithText("Task name").assertIsEnabled().assertIsFocused().performTextInput(" during refresh")
  compose.onNodeWithText("Save changes").assertIsEnabled()
  compose.runOnIdle {state.value=online}
  compose.onNodeWithText("Task name").assertIsFocused().assertTextContains("Typing during refresh")
  compose.runOnIdle {assertEquals(0,saves);state.value=online.copy(busy=true)}
  compose.onNodeWithText("Task name").assertIsNotEnabled()
 }
 @Test fun accountTransitionClearsDraftAndDetailNavigation() {
  val task=task();val data=fixture(listOf(task),listOf(occurrence(task)));val state=mutableStateOf(ui(data))
  compose.setContent {TasksTheme {TasksScreen(state.value,Actions())}}
  compose.onNodeWithText(task.title).performScrollTo().performClick();openEdit()
  compose.onNodeWithText("Task name").performTextReplacement("Other account secret")
  compose.runOnIdle {state.value=ui(data).copy(session=Session("https://example.test","two","other"))}
  compose.onNodeWithText("Task name").assertDoesNotExist()
  addTask().assertExists()
  compose.onNodeWithText(task.title).performScrollTo().performClick();openEdit()
  compose.onNodeWithText("Task name").assertTextContains(task.title)
 }
 @Test fun signOutDestroysEditorAndReLoginDoesNotRestoreDraft() {
  val task=task();val signedIn=ui(fixture(listOf(task),listOf(occurrence(task))));val state=mutableStateOf(signedIn)
  compose.setContent {TasksTheme {TasksApp(state.value,Actions())}}
  compose.onNodeWithText(task.title).performScrollTo().performClick();openEdit()
  compose.onNodeWithText("Task name").performTextReplacement("Forget me")
  compose.runOnIdle {state.value=UiState()}
  compose.onNodeWithText("Connect your server.").assertExists()
  compose.runOnIdle {state.value=signedIn}
  compose.onNodeWithText("Task details").assertDoesNotExist()
 }
 @Test fun addUsesSimplifiedPageValidatesAndSavesToNewDetails() {
  val state=mutableStateOf(ui(fixture()));var saved: TaskDraft?=null
  compose.setContent {TasksTheme {TasksScreen(state.value,Actions(onSave={original,draft,done ->
   assertNull(original);saved=draft
   val created=task("new",draft.title).copy(notes=draft.notes,category=draft.category,priority=draft.priority,repeat=draft.repeat,interval=draft.interval.toInt(),startDate=draft.startDate)
   state.value=ui(fixture(listOf(created),listOf(occurrence(created)))).copy(savedTaskId=created.id)
   done()
  }))}}
  addTask().performClick()
  compose.onNodeWithText("New task").assertExists();noLegacyFields()
  compose.onNodeWithText("Add task").performClick()
  compose.onNodeWithText("Enter a title of 1–200 characters.").assertExists()
  compose.onNodeWithText("Cancel").performClick()
  compose.onNodeWithText("Nothing due today").assertExists()
  addTask().assertIsDisplayed().performClick()
  compose.onNodeWithText("Task name").performTextReplacement("A new task")
  compose.onNodeWithText("Add task").performClick()
  compose.onNodeWithText("Task details").assertExists()
  compose.onNodeWithText("A new task").assertExists()
  compose.runOnIdle {assertEquals("",saved?.notes);assertEquals("Personal",saved?.category);assertEquals(0,saved?.priority)}
 }
 @Test fun addYearlyTaskPreviewsAndSubmitsItsCompletionWindow() {
  var saved: TaskDraft?=null
  val reset=LocalDate.parse(date).plusDays(22)
  val start=reset.minusYears(1)
  val actualReset=start.plusYears(1)
  val spokenReset=actualReset.format(DateTimeFormatter.ofPattern("MMM d, uuuu",Locale.US))
  val data=fixture().copy(supportsCompletionWindows=true,calendar=emptyList(),supportsYearlyCompletionWindows=true)
  compose.setContent {TasksTheme {TasksScreen(ui(data),Actions(onSave={_,draft,_->saved=draft}))}}
  addTask().performClick()
  compose.onNodeWithText("Task name").performTextReplacement("Annual example")
  compose.onNodeWithText("One time").performScrollTo().performClick()
  compose.onNodeWithText("Every year").performClick()
  compose.onNodeWithText("First scheduled date (YYYY-MM-DD)").performScrollTo().performTextReplacement(start.toString())
  compose.onNodeWithText("Overdue").performScrollTo().assertIsDisplayed()
  compose.onNodeWithText("Any time before it repeats").performScrollTo().performClick()
  finishBy(actualReset.minusDays(1).toString()).performScrollTo().assertIsDisplayed()
  compose.onNodeWithContentDescription("Resets, $spokenReset").performScrollTo().assertIsDisplayed()
  compose.onNodeWithText("Later").performScrollTo().assertIsDisplayed()
  compose.onNodeWithText("Add task").performClick()
  compose.runOnIdle {assertEquals(true,saved?.json(supportsYearlyCompletionWindows=true)?.getBoolean("completionWindow"))}
 }
 @Test fun editExistingMonthlyTaskKeepsFixedDateUntilWindowIsSelected() {
  var saved: TaskDraft?=null
  val start=LocalDate.parse(date).minusDays(9)
  val monthly=task(title="Wash vacuum filter").copy(repeat="monthly",interval=1,startDate=start.toString())
  val data=fixture(listOf(monthly),listOf(occurrence(monthly,due=start.toString()))).copy(supportsCompletionWindows=true)
  compose.setContent {TasksTheme {TasksScreen(ui(data),Actions(onSave={_,draft,_->saved=draft}))}}
  compose.onNodeWithText("Wash vacuum filter").performClick()
  openEdit()
  finishBy(start.toString()).performScrollTo().assertIsDisplayed()
  compose.onNodeWithText("Due that day").performScrollTo().assertIsSelected()
  compose.onNodeWithText("Any time before it repeats").performScrollTo().performClick().assertIsSelected()
  finishBy(start.plusMonths(1).minusDays(1).toString()).performScrollTo().assertIsDisplayed()
  compose.onNodeWithText("Later").performScrollTo().assertIsDisplayed()
  compose.onNodeWithText("Save changes").performClick()
  compose.runOnIdle {assertEquals(true,saved?.completionWindow)}
 }
 @Test fun createWeekStripPreviewsAndSavesExplicitDays() {
  var saved: TaskDraft?=null
  compose.setContent {TasksTheme {TasksScreen(ui(fixture().copy(supportsWeekdays=true)),Actions(onSave={_,draft,_->saved=draft}))}}
  addTask().performClick()
  compose.onNodeWithContentDescription("Wednesday").assertDoesNotExist()
  compose.onNodeWithText("Task name").performTextReplacement("Water garden")
  val start=compose.onNodeWithText("First scheduled date (YYYY-MM-DD)")
  start.performScrollTo().performTextReplacement("2026-12-08")
  compose.onNodeWithText("One time").performScrollTo().performClick()
  compose.onNodeWithText("Every week").performClick()
  compose.onNodeWithContentDescription("Tuesday").performScrollTo().assertIsOn()
  start.performScrollTo().performTextReplacement("2026-12-09")
  compose.onNodeWithContentDescription("Tuesday").assertIsOff()
  compose.onNodeWithContentDescription("Wednesday").assertIsOn().performClick().assertIsOff()
  compose.onNodeWithText("Add task").performClick()
  compose.onNodeWithText("Select at least one weekday.").assertIsDisplayed()
  compose.runOnIdle {assertNull(saved)}
  start.performScrollTo().performTextReplacement("2026-12-08")
  compose.onNodeWithContentDescription("Tuesday").assertIsOff()
  for(day in listOf("Friday","Monday","Wednesday")) compose.onNodeWithContentDescription(day).performScrollTo().performClick().assertIsOn()
  compose.onNodeWithText("First 3: Wed, Dec 9 · Fri, Dec 11 · Mon, Dec 14").performScrollTo().assertIsDisplayed()
  val interval=compose.onNodeWithText("Repeat interval (1–365)")
  interval.performScrollTo().performTextReplacement("0")
  compose.onNodeWithText("First 3:",substring=true).assertDoesNotExist()
  interval.performTextReplacement("2")
  compose.onNodeWithText("Every 2 weeks on Mon, Wed, Fri").performScrollTo().assertIsDisplayed()
  compose.onNodeWithText("First 3: Wed, Dec 9 · Fri, Dec 11 · Mon, Dec 21").performScrollTo().assertIsDisplayed()
  compose.onNodeWithText("Add task").performClick()
  compose.runOnIdle {assertEquals("[1,3,5]",saved?.json()?.getJSONArray("weekdays")?.toString())}
 }
 @Test fun editWeeklyPreviewLabelsOnlyAvailableDates() {
  val task=task().copy(repeat="weekly",interval=1,startDate="9999-12-31",weekdays=listOf(3,4,5))
  val state=ui(fixture(listOf(task),listOf(occurrence(task))).copy(supportsWeekdays=true))
  compose.setContent {TasksTheme {TasksScreen(state,Actions())}}
  compose.onNodeWithText(task.title).performScrollTo().performClick();openEdit()
  val start=compose.onNodeWithText("First scheduled date (YYYY-MM-DD)")
  compose.onNodeWithText("Next 1: Fri, Dec 31").performScrollTo().assertIsDisplayed()
  start.performScrollTo().performTextReplacement("9999-12-30")
  compose.onNodeWithText("Next 2: Thu, Dec 30 · Fri, Dec 31").performScrollTo().assertIsDisplayed()
  start.performScrollTo().performTextReplacement("9999-12-29")
  compose.onNodeWithText("Next 3: Wed, Dec 29 · Thu, Dec 30 · Fri, Dec 31").performScrollTo().assertIsDisplayed()
  start.performScrollTo().performTextReplacement("9999-12-31")
  compose.onNodeWithContentDescription("Friday").performScrollTo().performClick().assertIsOff()
  compose.onNodeWithText("Every week on Wed, Thu").performScrollTo().assertIsDisplayed()
  compose.onNodeWithText("Next ",substring=true).assertDoesNotExist()
 }
 @Test fun editLegacyWeekdayReopensSavedPatternAndPreviewsFromToday() {
  val today=LocalDate.parse(date)
  val anchor=today.minusDays(today.dayOfWeek.value-1L).minusWeeks(1)
  val task=task().copy(repeat="weekly",interval=2,startDate=anchor.plusDays(2).toString())
  val state=mutableStateOf(ui(fixture(listOf(task),listOf(occurrence(task))).copy(supportsWeekdays=true)))
  val format=java.time.format.DateTimeFormatter.ofPattern("EEE, MMM d",java.util.Locale.US)
  fun preview(vararg offsets: Long)="Next 3: "+offsets.joinToString(" · "){anchor.plusDays(it).format(format)}
  compose.setContent {TasksTheme {TasksScreen(state.value,Actions(onSave={original,draft,done ->
   assertEquals(task.id,original?.id)
   val saved=org.json.JSONObject(draft.preservingHidden(task).json().toString())
   saved.put("id",task.id).put("createdAt",task.createdAt)
   val data=parseState("""{"date":"$date","supportsWeekdays":true,"tasks":[$saved],"today":[],"upcoming":[],"progress":{"completed":0,"total":0}}""")
   state.value=ui(data);done()
  }))}}
  compose.onNodeWithText(task.title).performScrollTo().performClick();openEdit()
  compose.onNodeWithContentDescription("Wednesday").performScrollTo().assertIsOn()
  compose.onNodeWithText(preview(16,30,44)).performScrollTo().assertIsDisplayed()
  compose.onNodeWithContentDescription("Monday").performScrollTo().performClick()
  compose.onNodeWithContentDescription("Friday").performClick()
  compose.onNodeWithText("Save changes").performClick()
  compose.onNodeWithText("Task details").assertExists();openEdit()
  for(day in listOf("Monday","Wednesday","Friday")) compose.onNodeWithContentDescription(day).performScrollTo().assertIsOn()
  compose.onNodeWithText(preview(14,16,18)).performScrollTo().assertIsDisplayed()
 }
 @Test fun legacyServerOffersStartWeekdayOnlyAndAllowsWeeklySave() {
  var saved: TaskDraft?=null
  val state=ui(fixture())
  compose.setContent {TasksTheme {TasksScreen(state,Actions(onSave={_,draft,_->saved=draft}))}}
  addTask().performClick()
  compose.onNodeWithText("Task name").performTextReplacement("Legacy routine")
  compose.onNodeWithText("First scheduled date (YYYY-MM-DD)").performScrollTo().performTextReplacement("2026-12-08")
  compose.onNodeWithText("One time").performScrollTo().performClick()
  compose.onNodeWithText("Every week").performClick()
  compose.onNodeWithContentDescription("Monday").performScrollTo().assertIsOff().assertIsNotEnabled()
  compose.onNodeWithContentDescription("Tuesday").assertIsOn().assertIsNotEnabled()
  compose.onNodeWithText("This server repeats on the start date’s weekday. Update the server to choose other days.").performScrollTo().assertIsDisplayed()
  compose.onNodeWithText("Add task").performClick()
  compose.runOnIdle {
   assertEquals("weekly",saved?.repeat)
   assertEquals(false,saved?.json(supportsWeekdays=false)?.has("weekdays"))
  }
 }
 @Test fun oneTimeSelectionAfterInvalidRecurringIntervalSavesNormalizedPayloadAndReopens() {
  val task=task();val state=mutableStateOf(ui(fixture(listOf(task),listOf(occurrence(task)))))
  var payload: TaskDraft?=null
  compose.setContent {TasksTheme {TasksScreen(state.value,Actions(onSave={_,draft,done ->
   payload=draft
   val updated=task.copy(repeat=draft.repeat,interval=draft.json().getInt("interval"))
   state.value=ui(fixture(listOf(updated),listOf(occurrence(updated))));done()
  }))}}
  compose.onNodeWithText(task.title).performScrollTo().performClick();openEdit()
  for(invalid in listOf("", "0")) {
   compose.onNodeWithText("Repeat interval (1–365)").performTextReplacement(invalid)
   compose.onNodeWithText("Every month").performClick();compose.onNodeWithText("One time").performClick()
   compose.onNodeWithText("Repeat interval (1–365)").assertDoesNotExist()
   compose.onNodeWithText("Save changes").performClick()
   compose.onNodeWithText("Task details").assertExists()
   compose.runOnIdle {assertEquals("1",payload?.interval);assertEquals(1,payload?.json()?.getInt("interval"))}
   openEdit();compose.onNodeWithText("One time").performClick();compose.onNodeWithText("Every month").performClick()
  }
 }
 @Test fun acknowledgedCreateFailureLocksDraftAndReconnectOpensOnlyExactIdentity() {
  val initial=ui(fixture());val state=mutableStateOf(initial);var saves=0
  val other=task("other","Unrelated");val exact=task("exact","Acknowledged")
  compose.setContent {TasksTheme {TasksScreen(state.value,Actions(onSave={_,_,_ ->
   saves++;state.value=initial.copy(snapshot=Snapshot(error="Readback failed"),savedTaskId=exact.id)
  }))}}
  addTask().performClick()
  compose.onNodeWithText("Task name").performTextReplacement(exact.title)
  compose.onNodeWithText("Add task").performClick()
  compose.onNodeWithText("Add task").assertIsNotEnabled()
  compose.runOnIdle {state.value=ui(fixture(listOf(other),listOf(occurrence(other)))).copy(savedTaskId=exact.id)}
  compose.onNodeWithText("Created task is not available. Retry refresh or return to the list.").assertIsDisplayed()
  compose.onNodeWithText("Refresh").assertIsDisplayed()
  compose.onNodeWithText("Add task").assertIsNotEnabled()
  compose.onNodeWithText("Task details").assertDoesNotExist()
  compose.runOnIdle {state.value=ui(fixture(listOf(other,exact),listOf(occurrence(other),occurrence(exact)))).copy(savedTaskId=exact.id)}
  compose.onNodeWithText("Task details").assertExists()
  compose.onNodeWithText(exact.title).assertExists()
  compose.onNodeWithText(other.title).assertDoesNotExist()
  compose.runOnIdle {assertEquals(1,saves)}
 }
 @Test fun pendingCreateCanReturnToListAndStartIndependentDraft() {
  val initial=ui(fixture());val state=mutableStateOf(initial);var saves=0
  compose.setContent {TasksTheme {TasksScreen(state.value,Actions(onFinishCreateEditor={state.value=state.value.copy(savedTaskId=null)},onSave={_,_,_ ->
   saves++;state.value=initial.copy(savedTaskId="missing")
  }))}}
  addTask().performClick();compose.onNodeWithText("Task name").performTextReplacement("First")
  compose.onNodeWithText("Add task").performClick()
  compose.onNodeWithText("Cancel").performClick()
  addTask().performClick();compose.onNodeWithText("Task name").performTextReplacement("Second")
  compose.onNodeWithText("Add task").assertIsEnabled().performClick()
  compose.runOnIdle {assertEquals(2,saves)}
 }
 @Test fun accountSwitchCannotReconcilePreviousAccountsPendingCreate() {
  val initial=ui(fixture());val state=mutableStateOf(initial)
  compose.setContent {TasksTheme {TasksScreen(state.value,Actions(onSave={_,_,_ ->state.value=initial.copy(snapshot=Snapshot(error="Readback failed"),savedTaskId="same-id")}))}}
  addTask().performClick();compose.onNodeWithText("Task name").performTextReplacement("First account draft")
  compose.onNodeWithText("Add task").performClick()
  val other=task("same-id","Other account task")
  compose.runOnIdle {state.value=ui(fixture(listOf(other),listOf(occurrence(other)))).copy(session=Session("https://example.test","two","other"),savedTaskId="same-id")}
  compose.onNodeWithText("Task details").assertDoesNotExist()
  compose.onNodeWithText("Task name").assertDoesNotExist()
  addTask().assertIsDisplayed().performClick()
  compose.onNodeWithText("First account draft").assertDoesNotExist()
  compose.onNodeWithText("Add task").assertIsEnabled()
 }
 @Test fun completedDisclosureSurvivesRefreshDetailsAndSettingsAndResetsDate() {
  val task=task();val data=fixture(listOf(task),listOf(occurrence(task,true)));val state=mutableStateOf(ui(data))
  compose.setContent {TasksTheme {TasksApp(state.value,Actions())}}
  compose.onNodeWithText(task.title).assertDoesNotExist()
  openCompleted()
  compose.runOnIdle {state.value=state.value.copy(busy=true)}
  compose.runOnIdle {state.value=state.value.copy(busy=false,settings=true)}
  compose.runOnIdle {state.value=state.value.copy(settings=false)}
  completedHeader().assertIsDisplayed()
  compose.onNodeWithText(task.title).assertIsDisplayed()
  allTasks();compose.onNodeWithText(task.title).performScrollTo().performClick();back()
  back()
  completedHeader().assertIsDisplayed()
  compose.onNodeWithText(task.title).assertIsDisplayed()
  compose.runOnIdle {state.value=state.value.copy(snapshot=Snapshot(data.copy(date=LocalDate.now().plusDays(1).toString()),true))}
  completedHeader().assertIsDisplayed()
  compose.onNodeWithText(task.title).assertDoesNotExist()
 }

 @Test fun staleSnapshotAndOfflineListsCannotSubmitMutations() {
  val task=task();val staleDate=LocalDate.now().minusDays(1).toString()
  val data=fixture(listOf(task),listOf(occurrence(task,due=staleDate))).copy(date=staleDate)
  val state=mutableStateOf(ui(data))
  compose.setContent {TasksTheme {TasksScreen(state.value,Actions())}}
  addTask().assertIsNotEnabled()
  compose.onNodeWithText(task.title).performScrollTo().performClick()
  compose.onNodeWithContentDescription("Edit task").assertIsNotEnabled()
  compose.onNodeWithContentDescription("Task actions").assertIsNotEnabled()
  compose.runOnIdle {state.value=state.value.copy(snapshot=Snapshot(error="Connection failed"))}
  compose.onNodeWithText(task.title).assertDoesNotExist()
  back()
  addTask().assertIsNotEnabled()
 }
}
