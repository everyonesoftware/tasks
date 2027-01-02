package com.everyonesoftware.daymark

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import java.net.ServerSocket
import java.net.Socket
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Isolated, on-emulator HTTP fixtures. Never contacts a user server. */
class NativeConnectionFlowTest {
 private val context=InstrumentationRegistry.getInstrumentation().targetContext
 private val fixture=FixtureServer()
 init {context.getSharedPreferences("daymark",Context.MODE_PRIVATE).edit().clear().putString("autoCheck","false").commit()}
 @get:Rule val compose=createAndroidComposeRule<MainActivity>()
 @After fun close() {fixture.close();context.getSharedPreferences("daymark",Context.MODE_PRIVATE).edit().clear().commit()}
 @Test fun realLoginBearerKeystoreFailureExpiryAndSignout() {
  compose.onNodeWithTag("server").performTextInput(fixture.endpoint)
  compose.onNodeWithTag("username").performTextInput("fixture")
  compose.onNodeWithTag("password").performTextInput("fixture-password")
  compose.onNodeWithText("Sign in").performScrollTo().performClick()
  compose.waitUntil(20000) {compose.onAllNodesWithContentDescription("Open search").fetchSemanticsNodes().isNotEmpty()}
  compose.onNode(hasScrollAction()).performScrollToNode(hasText("Fixture task"))
  val prefs=context.getSharedPreferences("daymark",Context.MODE_PRIVATE)
  assertEquals(setOf("autoCheck","sessionEnvelope"),prefs.all.keys)
  assertFalse(prefs.getString("sessionEnvelope","")!!.contains("fixture-token"))
  assertFalse(prefs.all.values.any {it.toString().contains("Fixture task") || it.toString().contains("fixture-password")})
  assertEquals("fixture-token",ProtectedSessionVault(AndroidRecords(context),KeystoreTokenCipher()).load()?.token)
  assertTrue(fixture.requests.any {it.contains("Authorization: Bearer fixture-token",true)})
  compose.onNodeWithContentDescription("Settings").performClick()
  compose.onNodeWithText("Download cancelled.").assertDoesNotExist()
  compose.onNodeWithText("Edit connection").performScrollTo().performClick()
  compose.onNodeWithTag("password").performTextInput("wrong-password")
  compose.onNodeWithText("Test & save").performScrollTo().performClick()
  compose.waitUntil(20000) {compose.onAllNodesWithText("Sign-in expired or credentials not accepted.").fetchSemanticsNodes().isNotEmpty()}
  assertEquals("fixture-token",ProtectedSessionVault(AndroidRecords(context),KeystoreTokenCipher()).load()?.token)
  compose.onNodeWithText("Cancel").performClick()
  fixture.expired=true
  compose.onNodeWithText("Test").performScrollTo().performClick()
  compose.waitUntil(20000) {compose.onAllNodesWithText("Connect your server.").fetchSemanticsNodes().isNotEmpty()}
  compose.waitUntil(5000) {compose.onAllNodesWithText("Your session expired. Sign in again.").fetchSemanticsNodes().isNotEmpty()}
  compose.onNodeWithText("Fixture task").assertDoesNotExist()
  assertNull(ProtectedSessionVault(AndroidRecords(context),KeystoreTokenCipher()).load())
 }
 @Test fun tabBarMakesRoomForTheKeyboard() {
  compose.onNodeWithTag("server").performTextInput(fixture.endpoint)
  compose.onNodeWithTag("username").performTextInput("fixture")
  compose.onNodeWithTag("password").performTextInput("fixture-password")
  compose.onNodeWithText("Sign in").performScrollTo().performClick()
  fun tabs()=compose.onAllNodesWithTag("view-tab-Today").fetchSemanticsNodes().size
  compose.waitUntil(20000) {tabs()==1}
  compose.onNodeWithContentDescription("Open search").performClick()
  compose.waitUntil(10000) {tabs()==0}
  compose.onNodeWithContentDescription("Close search").performClick()
  compose.waitUntil(10000) {tabs()==1}
 }
 @Test fun keystoreUsesRandomIvAndTamperingFailsClosed() {
  val cipher=KeystoreTokenCipher();val first=cipher.encrypt("test-token");val second=cipher.encrypt("test-token")
  assertNotEquals(first,second);assertEquals("test-token",cipher.decrypt(first))
  val bytes=android.util.Base64.decode(first,android.util.Base64.NO_WRAP);bytes[bytes.lastIndex]=(bytes.last().toInt() xor 1).toByte()
  assertTrue(runCatching {cipher.decrypt(android.util.Base64.encodeToString(bytes,android.util.Base64.NO_WRAP))}.isFailure)
 }
 @Test fun readsBurndownWithTheSignedInSessionAndClearsItOnChartUnauthorized() {
  compose.onNodeWithTag("server").performTextInput(fixture.endpoint)
  compose.onNodeWithTag("username").performTextInput("fixture")
  compose.onNodeWithTag("password").performTextInput("fixture-password")
  compose.onNodeWithText("Sign in").performScrollTo().performClick()
  compose.waitUntil(20000) {compose.onAllNodesWithContentDescription("Open search").fetchSemanticsNodes().isNotEmpty()}
  compose.showView("Burndown")
  compose.waitUntil(5000) { fixture.requests.any { it.startsWith("GET /api/burndown?range=week&zone=") } }
  compose.waitUntil(5000) { compose.onAllNodesWithText("available now").fetchSemanticsNodes().isNotEmpty() }
  compose.onNode(hasText("8") and hasAnyAncestor(hasTestTag("burndown-metric"))).assertIsDisplayed()
  fixture.chartExpired=true
  compose.onNode(hasText("Today") and hasAnyAncestor(hasTestTag("burndown-range"))).performScrollTo().performClick()
  compose.waitUntil(5000) {compose.onAllNodesWithText("Connect your server.").fetchSemanticsNodes().isNotEmpty()}
  compose.waitUntil(5000) {compose.onAllNodesWithText("Your session expired. Sign in again.").fetchSemanticsNodes().isNotEmpty()}
  assertTrue(fixture.requests.any { it.startsWith("GET /api/burndown?range=day&zone=") })
  compose.onNodeWithText("available now").assertDoesNotExist()
  assertNull(ProtectedSessionVault(AndroidRecords(context),KeystoreTokenCipher()).load())
 }
 internal class FixtureServer {
  private val socket=ServerSocket(0)
  val endpoint="http://127.0.0.1:${socket.localPort}"
  val requests=CopyOnWriteArrayList<String>()
  @Volatile var expired=false
  @Volatile var chartExpired=false
  @Volatile var chartAvailable=8
  @Volatile var snapshotDate=LocalDate.now().toString()
  @Volatile var chartGate: CountDownLatch?=null
  @Volatile var stateGate: CountDownLatch?=null
  @Volatile var checklistTask=false
  @Volatile var taskTitle="Fixture task"
  @Volatile var archived=false
  @Volatile var completed=false
  private val baseline=System.currentTimeMillis()-3600000
  private val worker=thread(isDaemon=true,name="tasks-test-fixture") {
   while(!socket.isClosed) {try {socket.accept().use(::respond)} catch(_: Exception) {if(socket.isClosed) break} }
  }
  private fun respond(client: Socket) {
   client.soTimeout=5000
   val input=client.getInputStream().bufferedReader();val lines=mutableListOf<String>();while(true) {val line=input.readLine() ?: break;if(line.isEmpty()) break;lines+=line}
   val length=lines.firstOrNull {it.startsWith("Content-Length:",true)}?.substringAfter(':')?.trim()?.toInt() ?: 0
   val buffer=CharArray(length);var read=0;while(read<length) {val n=input.read(buffer,read,length-read);if(n<0) break;read+=n}
   val request=lines.joinToString("\n");requests+=request
   val body=String(buffer);val path=lines.firstOrNull().orEmpty().split(' ').getOrNull(1).orEmpty()
   val authenticated=lines.any {it.equals("Authorization: Bearer fixture-token",true)} && !expired
   val (code,response)=when {
    path=="/api/auth/login" && body.contains("fixture-password") -> 200 to """{"username":"fixture","token":"fixture-token","expiresAt":"2099-01-01T00:00:00Z"}"""
    path=="/api/auth/login" -> 401 to "{}"
    !authenticated -> 401 to "{}"
    path=="/api/auth/session" -> 200 to """{"username":"fixture","expiresAt":"2099-01-01T00:00:00Z"}"""
    path.startsWith("/api/state") -> {check(stateGate?.await(10,TimeUnit.SECONDS)!=false);200 to state()}
    lines.firstOrNull()=="DELETE /api/tasks/fixture HTTP/1.1" && checklistTask && !archived -> {archived=true;204 to ""}
    path=="/api/occurrences/complete" && checklistTask -> {completed=true;200 to state()}
    path.startsWith("/api/burndown?") -> {
     check(chartGate?.await(10,TimeUnit.SECONDS)!=false)
     if(chartExpired) 401 to "{}" else 200 to burndown()
    }
    path=="/api/auth/logout" -> 204 to ""
    else -> 404 to "{}"
   }
   val bytes=response.toByteArray();client.getOutputStream().apply {write("HTTP/1.1 $code OK\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray());write(bytes);flush()}
  }
  private fun state(): String {
   val date=snapshotDate
   val title=org.json.JSONObject.quote(taskTitle)
   val tasks=if(checklistTask && !archived) """[{"id":"fixture","title":$title,"notes":"","category":"Test","repeat":"once","interval":1,"priority":0,"startDate":"$date","createdAt":"${date}T00:00:00Z"}]""" else "[]"
   val today=if(archived) "[]" else """[{"occurrenceId":"fixture@$date","taskId":"fixture","title":$title,"notes":"","category":"Test","repeat":"once","interval":1,"priority":0,"dueDate":"$date","completed":$completed,"completedAt":null,"overdue":false}]"""
   return """{"date":"$date","tasks":$tasks,"today":$today,"upcoming":[],"progress":{"completed":${if(completed) 1 else 0},"total":${if(archived) 0 else 1}}}"""
  }
  private fun burndown(): String {
   val now=System.currentTimeMillis()
   return """{"from":${now-604800000},"to":$now,"recordedFrom":$baseline,"points":[{"at":$baseline,"available":9,"reason":"baseline"},{"at":$now,"available":$chartAvailable,"reason":"completed"}]}"""
  }
  fun close() {socket.close();worker.join(1000)}
 }
}
