package com.everyonesoftware.daymark

import org.junit.Assert.assertEquals
import org.junit.Test

class DueTodayPaceTest {
 @Test fun waitsForTheNextPixelUsingMeasuredTravelWidth() {
  assertEquals(86_400L, dueTodayPace(43_200_000, 1000, 1, 1).waitMillis)
  assertEquals(17_280L, dueTodayPace(43_200_000, 5000, 1, 1).waitMillis)
  assertEquals(1L, dueTodayPace(43_286_399, 1000, 1, 1).waitMillis)
  assertEquals(500, dueTodayPace(43_286_399, 1000, 1, 1).pixel)
  assertEquals(501, dueTodayPace(43_286_400, 1000, 1, 1).pixel)
 }

 @Test fun updatesTheTextEarlierIfTheNextTaskTargetComesFirst() {
  val noon=dueTodayPace(43_200_000, 100, 2, 4)
  val afterNoon=dueTodayPace(43_260_000, 100, 2, 4)
  assertEquals(0,noon.behind)
  assertEquals(60_000L,noon.waitMillis)
  assertEquals(1,afterNoon.behind)
  assertEquals(noon.pixel,afterNoon.pixel)
  assertEquals(804_000L,afterNoon.waitMillis)
 }

 @Test fun waitsForMidnightWhenNoOtherChangeIsLeft() {
  val beforeMidnight=dueTodayPace(86_399_900, 1000, 4, 4)
  assertEquals(999,beforeMidnight.pixel)
  assertEquals(0,beforeMidnight.behind)
  assertEquals(100L,beforeMidnight.waitMillis)
 }
}
