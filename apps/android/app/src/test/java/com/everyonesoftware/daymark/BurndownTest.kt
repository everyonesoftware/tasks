package com.everyonesoftware.daymark

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.time.ZoneId

class BurndownTest {
 @Test fun sendsAuthenticatedRangeAndDeviceZoneWithoutReadingOrWritingStorage() = runBlocking {
  MockWebServer().use { server ->
   val store = object : Store {
    override fun read(key: String): String? = error("No chart storage")
    override fun write(key: String, value: String): Unit = error("No chart storage")
   }
   val repo = TasksRepository(server.url("/").toString(), store, "test-session")
   for (range in BurndownRange.entries) {
    server.enqueue(MockResponse().setBody(fixture))
    val result = repo.burndown(range, ZoneId.of("America/Los_Angeles")) as BurndownResult.Ready
    assertEquals(7, result.history.current.available)
    val request = server.takeRequest()
    assertEquals("GET", request.method)
    val expectedRange = if (range == BurndownRange.WEEK) "week" else "day"
    assertEquals("/api/burndown?range=$expectedRange&zone=America%2FLos_Angeles", request.path)
    assertTrue("Session must use the existing bearer header", request.getHeader("Authorization") == "Bearer test-session")
    assertEquals("no-store", request.getHeader("Cache-Control"))
   }
  }
 }

 @Test fun distinguishesOldServerUnauthorizedAndRetryableFailuresWithoutRedirecting() = runBlocking {
  MockWebServer().use { server ->
   val repo = TasksRepository(server.url("/").toString(), MemoryStore(), "test-session")
   val cases = listOf(404 to BurndownResult.Unavailable, 405 to BurndownResult.Unavailable,
    501 to BurndownResult.Unavailable, 401 to BurndownResult.Expired,
    503 to BurndownResult.Failed, 302 to BurndownResult.Failed)
   for ((code, expected) in cases) {
    server.enqueue(MockResponse().setResponseCode(code).setHeader("Location", server.url("/wrong")))
    assertEquals(expected, repo.burndown(BurndownRange.WEEK, ZoneId.of("UTC")))
   }
   assertEquals(cases.size, server.requestCount)
  }
 }

 @Test fun rejectsMalformedOrDisorderedPayloadInsteadOfGuessingAZeroCount() = runBlocking {
  MockWebServer().use { server ->
   val repo = TasksRepository(server.url("/").toString(), MemoryStore(), "test-session")
   for (raw in listOf("{}", "{broken", fixture.replace("\"available\":8", "\"available\":\"8\""),
     fixture.replace("\"available\":8", "\"available\":8.5"), fixture.replace("\"available\":7", "\"available\":-7"),
     fixture.replace("\"at\":2500", "\"at\":2000"), fixture.replace("\"at\":3000", "\"at\":2999"),
     fixture.replace("\"recordedFrom\":2000", "\"recordedFrom\":1800"))) {
    server.enqueue(MockResponse().setBody(raw))
    assertEquals(raw, BurndownResult.Failed, repo.burndown(BurndownRange.WEEK, ZoneId.of("UTC")))
   }
  }
 }

 @Test fun selectsOnlyTheMostRecentPointAtOrBeforeTheProbeLeavingEarlyHistoryBlank() {
  val history = parseBurndown(fixture)
  assertNull(history.pointIndexAt(1999))
  assertEquals(0, history.pointIndexAt(2000))
  assertEquals(0, history.pointIndexAt(2499))
  assertEquals(1, history.pointIndexAt(2500))
  assertEquals(1, history.pointIndexAt(2999))
  assertEquals(2, history.pointIndexAt(3000))
 }

 @Test fun acceptsAZeroCountAtASingleBaselineAndKeepsUnknownReasonsNeutral() {
  val zero = parseBurndown("""{"from":3000,"to":3000,"recordedFrom":3000,"points":[{"at":3000,"available":0,"reason":"baseline"}]}""")
  assertEquals(0, zero.current.available)
  assertEquals(0, zero.pointIndexAt(3000))
  val history = parseBurndown(fixture.replace("completed", "future-event"))
  assertEquals("Availability changed", history.points[1].reasonLabel())
  assertEquals("Tasks completed", parseBurndown(fixture).points[1].reasonLabel())
 }

 companion object {
  private val fixture = """{"from":1000,"to":3000,"recordedFrom":2000,"points":[{"at":2000,"available":8,"reason":"baseline"},{"at":2500,"available":7,"reason":"completed"},{"at":3000,"available":7,"reason":"now"}]}"""
 }
}
