package com.everyonesoftware.daymark

import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.*
import org.junit.Assert.*
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch

class NativeBurndownRefreshTest {
 @get:Rule val compose=createAndroidComposeRule<ComponentActivity>()
 private val fixture=NativeConnectionFlowTest.FixtureServer()
 @After fun close() {fixture.chartGate?.countDown();fixture.close()}

 private fun start(records: PrivateRecords): TasksViewModel {
  val session=Session(fixture.endpoint,"fixture","fixture-token")
  ProtectedSessionVault(records,KeystoreTokenCipher()).save(session)
  lateinit var model: TasksViewModel
  compose.runOnUiThread {model=TasksViewModel(compose.activity.application,records);model.refresh()}
  compose.setContent {val state by model.state.collectAsState();TasksTheme {TasksApp(state,model.actions)}}
  await {model.state.value.snapshot.online}
  compose.onNodeWithContentDescription("Burndown").performClick()
  awaitMetric(8)
  return model
 }

 @Test fun expiryRetiresPrivateStateEvenWhenSavedSessionRemovalFails() {
  val backing=TestRecords()
  lateinit var model: TasksViewModel
  var stateOnRemoval: UiState?=null
  var removals=0
  val records=object : PrivateRecords by backing {
   override fun remove(key: String) {
    if(key=="sessionEnvelope") {
     stateOnRemoval=model.state.value
     if(++removals==1) error("Simulated preferences commit failure")
    }
    backing.remove(key)
   }
  }
  model=start(records)
  fixture.chartExpired=true
  val result=runBlocking {withContext(Dispatchers.Main) {
   runCatching {model.actions.onBurndown(BurndownRange.DAY,java.time.ZoneId.systemDefault())}
  }}
  assertNull("Chart expiry must not throw when saved sign-in removal fails", result.exceptionOrNull())
  assertEquals(BurndownResult.Expired,result.getOrThrow())
  await {compose.onAllNodesWithText("Connect your server.").fetchSemanticsNodes().isNotEmpty()}
  await {compose.onAllNodesWithText("Retry removing saved sign-in").fetchSemanticsNodes().isNotEmpty()}
  assertNull(checkNotNull(stateOnRemoval).session)
  assertNull(checkNotNull(stateOnRemoval).snapshot.data)
  assertTrue(backing.entries().containsKey("sessionEnvelope"))
  compose.onNodeWithTag("server").assertIsEnabled()
  compose.onNodeWithText("available now").assertDoesNotExist()
  compose.onNodeWithText("Retry removing saved sign-in").performScrollTo().performClick()
  await {compose.onAllNodesWithText("Retry removing saved sign-in").fetchSemanticsNodes().isEmpty()}
  assertFalse(backing.entries().containsKey("sessionEnvelope"))
  assertEquals(2,removals)
 }

 @Test fun successfulPollsUpdateNowWithoutResettingInspectionOrLeavingChartAtMidnight() {
  val model=start(TestRecords())
  val earlier=compose.onNodeWithContentDescription("Earlier point")
  earlier.performScrollTo().performClick()
  compose.onNodeWithText("Start of recorded history").assertIsDisplayed()
  val gate=CountDownLatch(1)
  fixture.chartGate=gate
  fixture.chartAvailable=6
  compose.runOnIdle {model.refresh()}
  try {
   await {fixture.requests.count {it.startsWith("GET /api/burndown?")}==2}
   metric(8).assertExists()
   compose.onNodeWithText("Start of recorded history").assertIsDisplayed()
  } finally {gate.countDown();fixture.chartGate=null}
  awaitMetric(6)
  compose.onNodeWithText("Start of recorded history").assertIsDisplayed()
  compose.onNodeWithContentDescription("Later point").performClick()
  compose.onNodeWithText("Now · 6 available",substring=true).assertIsDisplayed()

  val today=compose.onNode(hasText("Today") and hasAnyAncestor(hasTestTag("burndown-range")))
  today.performScrollTo().performClick()
  awaitMetric(6)
  today.assertIsSelected()
  fixture.snapshotDate=LocalDate.parse(fixture.snapshotDate).plusDays(1).toString()
  fixture.chartAvailable=4
  compose.runOnIdle {model.refresh()}
  awaitMetric(4)
  assertEquals(fixture.snapshotDate,model.state.value.snapshot.data?.date)
  compose.onNodeWithText("Now · 4 available",substring=true).performScrollTo().assertIsDisplayed()
  today.assertIsSelected()
  assertTrue(fixture.requests.last {it.startsWith("GET /api/burndown?")}.startsWith("GET /api/burndown?range=day&zone="))
 }

 @Test fun heldPollKeepsTodayControlsSteadyAndQueuesCompletion() {
  fixture.checklistTask=true
  val records=TestRecords()
  ProtectedSessionVault(records,KeystoreTokenCipher()).save(Session(fixture.endpoint,"fixture","fixture-token"))
  lateinit var model: TasksViewModel
  compose.runOnUiThread {model=TasksViewModel(compose.activity.application,records);model.refresh()}
  compose.setContent {val state by model.state.collectAsState();TasksTheme {TasksApp(state,model.actions)}}
  await {model.state.value.snapshot.online}
  val box=compose.onNodeWithContentDescription("Mark Fixture task done")
  val add=compose.onNodeWithContentDescription("Add task")
  val position=box.getUnclippedBoundsInRoot()
  val gate=CountDownLatch(1)
  fixture.stateGate=gate
  compose.runOnIdle {model.refresh()}
  try {
   await {fixture.requests.count {it.startsWith("GET /api/state?")}==2}
   box.assertIsEnabled().assertIsOff()
   add.assertIsEnabled()
   assertEquals(position,box.getUnclippedBoundsInRoot())
   compose.onNodeWithContentDescription("Refreshing tasks").assertDoesNotExist()
   box.performTouchInput {click()}
   assertTrue(fixture.requests.none {it.startsWith("POST /api/occurrences/complete")})
  } finally {gate.countDown();fixture.stateGate=null}
  await {model.state.value.snapshot.data?.today?.single()?.completed==true}
  assertEquals(1,fixture.requests.count {it.startsWith("POST /api/occurrences/complete")})
 }

 @Test fun queuedArchiveDoesNotDeleteTaskRenamedDuringRefresh() {
  val model=confirmArchiveDuringRefresh {fixture.taskTitle="Renamed fixture task"}
  assertEquals("No DELETE may use a stale title confirmation",0,archiveRequests())
  assertFalse(fixture.archived)
  assertEquals("fixture",model.state.value.snapshot.data?.tasks?.single()?.id)
  assertEquals("Renamed fixture task",model.state.value.snapshot.data?.tasks?.single()?.title)
  compose.onNodeWithText("The task was renamed. Cancel and confirm its current title to archive it.").assertIsDisplayed()
  compose.onNodeWithText("Archive").assertIsNotEnabled()
  compose.onNodeWithText("Cancel").performClick()
  compose.onNodeWithText("Renamed fixture task").assertIsDisplayed()
 }

 @Test fun queuedArchiveStillDeletesTaskWithConfirmedTitle() {
  val model=confirmArchiveDuringRefresh {}
  assertEquals(1,archiveRequests())
  assertTrue(fixture.archived)
  assertTrue(model.state.value.snapshot.data?.tasks?.isEmpty()==true)
  compose.onNodeWithText("Archive task?").assertDoesNotExist()
  compose.onNodeWithContentDescription("Open search").assertIsDisplayed()
 }

 private fun confirmArchiveDuringRefresh(beforeRelease: ()->Unit): TasksViewModel {
  fixture.checklistTask=true
  val records=TestRecords()
  ProtectedSessionVault(records,KeystoreTokenCipher()).save(Session(fixture.endpoint,"fixture","fixture-token"))
  lateinit var model: TasksViewModel
  compose.runOnUiThread {model=TasksViewModel(compose.activity.application,records);model.refresh()}
  compose.setContent {val state by model.state.collectAsState();TasksTheme {TasksApp(state,model.actions)}}
  await {model.state.value.snapshot.online}
  compose.onNodeWithText("Fixture task").performClick()
  compose.onNodeWithContentDescription("Task actions").performClick()
  compose.onNodeWithText("Archive task").performClick()
  val gate=CountDownLatch(1)
  fixture.stateGate=gate
  compose.runOnIdle {model.refresh()}
  try {
   await {fixture.requests.count {it.startsWith("GET /api/state?")}==2}
   compose.onNodeWithText("“Fixture task” will leave your active lists. Completion history is retained.").assertIsDisplayed()
   compose.onNodeWithText("Archive").performClick()
   await {model.state.value.busy}
   assertEquals(0,archiveRequests())
   beforeRelease()
  } finally {gate.countDown();fixture.stateGate=null}
  await {!model.state.value.busy}
  return model
 }

 private fun archiveRequests()=fixture.requests.count {it.startsWith("DELETE /api/tasks/")}

 private fun await(condition: ()->Boolean)=compose.waitUntil(7000,condition)
 private fun metricMatcher(value: Int)=hasText(value.toString()) and hasAnyAncestor(hasTestTag("burndown-metric"))
 private fun metric(value: Int)=compose.onNode(metricMatcher(value))
 private fun awaitMetric(value: Int)=await {compose.onAllNodes(metricMatcher(value)).fetchSemanticsNodes().isNotEmpty()}

 private class TestRecords : PrivateRecords {
  private val data=ConcurrentHashMap(mapOf("autoCheck" to "false"))
  override fun entries()=data.toMap()
  override fun put(key: String,value: String) {data[key]=value}
  override fun remove(key: String) {data.remove(key)}
 }
}
