package com.everyonesoftware.daymark

import androidx.activity.ComponentActivity
import android.view.KeyEvent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList

class BurndownScreenTest {
 @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
 private val session = Session("https://tasks.example.test", "first", "first-token")
 private val snapshot = Snapshot(DayState(LocalDate.now().toString(), emptyList(), emptyList(), emptyList(), 0, 0), true)
 private fun launchChart() = compose.onNodeWithContentDescription("Burndown").assertIsEnabled().performClick()
 private fun show(text: String) = compose.onNodeWithText(text).performScrollTo().assertIsDisplayed()
 private val history = BurndownHistory(1_798_054_800_000, 1_798_058_400_000, 1_798_055_700_000, listOf(
  BurndownPoint(1_798_055_700_000, 8, "baseline"), BurndownPoint(1_798_056_600_000, 7, "completed"),
  BurndownPoint(1_798_058_400_000, 7, "now")
 ))

 @Test fun chartActionSitsAfterAddAndBackReturnsToTheSameTodaySearch() {
  compose.setContent { TasksTheme { TasksApp(UiState(snapshot=snapshot, session=session), Actions()) } }
  val add = compose.onNodeWithContentDescription("Add task").getUnclippedBoundsInRoot()
  val chart = compose.onNodeWithContentDescription("Burndown").getUnclippedBoundsInRoot()
  val search = compose.onNodeWithContentDescription("Open search").getUnclippedBoundsInRoot()
  check(add.right <= chart.left && chart.right <= search.left)
  fun assertBrandFits() {
   val layout = mutableListOf<TextLayoutResult>()
   compose.onNodeWithText("Tasks").performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layout) }
   check(layout.single().lineCount == 1 && !layout.single().hasVisualOverflow) { "The Tasks wordmark must fit on one line" }
  }
  assertBrandFits()
  compose.onNodeWithContentDescription("Open search").performClick()
  compose.onNode(hasSetTextAction()).performTextInput("keep this search")
  launchChart()
  assertBrandFits()
  compose.onNodeWithText("How many tasks could you complete at any given time?").assertIsDisplayed()
  compose.onNodeWithContentDescription("Back to Today").performClick()
  compose.onNode(hasSetTextAction()).assertTextContains("keep this search")
 }

 @Test fun defaultsToSevenDaysAndInspectsActualPriorPointsOrUnrecordedTime() {
  val requests = CopyOnWriteArrayList<Pair<BurndownRange, ZoneId>>()
  compose.setContent { TasksTheme { TasksApp(UiState(snapshot=snapshot, session=session), Actions(onBurndown={ range, zone ->
   requests.add(range to zone)
   BurndownResult.Ready(history)
  })) } }
  launchChart()
  compose.waitUntil(5000) { requests.isNotEmpty() }
  check(requests.single() == (BurndownRange.WEEK to ZoneId.systemDefault()))
  show("available now")
  compose.onNodeWithContentDescription("Later point").performScrollTo().assertIsNotEnabled()
  val earlier = compose.onNodeWithContentDescription("Earlier point")
  val instrumentation = InstrumentationRegistry.getInstrumentation()
  instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_TAB)
  earlier.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
  instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_ENTER)
  show("Tasks completed")
  earlier.assertIsFocused()
  instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_ENTER)
  show("Start of recorded history")
  compose.onNodeWithContentDescription("Later point").assertIsFocused()
  instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_ENTER)
  show("Tasks completed")
  val plot = compose.onNodeWithTag("burndown-plot").performScrollTo()
  plot.performTouchInput { click(Offset(width * .35f, centerY)) }
  show("Start of recorded history")
  plot.performScrollTo().performTouchInput { click(Offset(width * .1f, centerY)) }
  show("No history recorded at this time.")
  compose.onNode(hasText("Today") and hasAnyAncestor(hasTestTag("burndown-range"))).performScrollTo().performClick()
  compose.waitUntil(5000) { requests.size == 2 }
  check(requests.last().first == BurndownRange.DAY)
 }

 @Test fun distinguishesLoadingOlderServerFailureRetryAndZero() {
  val first = CompletableDeferred<BurndownResult>()
  val replies = java.util.concurrent.ConcurrentLinkedQueue<suspend () -> BurndownResult>()
  replies.add { first.await() }
  replies.add { BurndownResult.Failed }
  replies.add { BurndownResult.Ready(history.copy(recordedFrom=history.to, points=listOf(BurndownPoint(history.to, 0, "baseline")))) }
  compose.setContent { TasksTheme { TasksApp(UiState(snapshot=snapshot, session=session), Actions(onBurndown={ _, _ -> replies.remove().invoke() })) } }
  launchChart()
  show("Loading burndown…")
  first.complete(BurndownResult.Unavailable)
  show("Burndown is not available on this server.")
  compose.onNodeWithText("available now").assertDoesNotExist()
  compose.onNodeWithText("Retry").performScrollTo().performClick()
  show("Could not load burndown.")
  compose.onNodeWithText("Retry").performScrollTo().performClick()
  show("available now")
  compose.onNode(hasText("0") and hasAnyAncestor(hasTestTag("burndown-metric"))).assertIsDisplayed()
 }

 @Test fun invalidatesHeldResponsesOnDisconnectAndAccountReplacement() {
  val sameAccount = mutableStateOf(UiState(snapshot=snapshot, session=session))
  val held = CompletableDeferred<BurndownResult>()
  val requests = CopyOnWriteArrayList<BurndownRange>()
  compose.setContent { TasksTheme { TasksApp(sameAccount.value, Actions(onBurndown={ range, _ ->
   requests.add(range)
   if (requests.size == 1) BurndownResult.Ready(history) else held.await()
  })) } }
  launchChart()
  show("available now")
  compose.onNode(hasText("Today") and hasAnyAncestor(hasTestTag("burndown-range"))).performScrollTo().performClick()
  compose.waitUntil(5000) { requests.size == 2 }
  compose.runOnIdle { sameAccount.value = sameAccount.value.copy(snapshot=Snapshot()) }
  show("Connection required")
  held.complete(BurndownResult.Ready(history))
  compose.onNodeWithText("available now").assertDoesNotExist()
  compose.runOnIdle { sameAccount.value = UiState(snapshot=snapshot, session=session.copy(username="second", token="second-token")) }
  compose.onNodeWithText("How many tasks could you complete at any given time?").assertDoesNotExist()
  compose.onNodeWithText("available now").assertDoesNotExist()
  compose.runOnIdle { sameAccount.value = UiState() }
  compose.onNodeWithText("Connect your server.").assertIsDisplayed()
 }
}
