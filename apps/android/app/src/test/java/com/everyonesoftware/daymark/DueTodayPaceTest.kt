package com.everyonesoftware.daymark

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class DueTodayPaceTest {
 private val today=LocalDate.of(2026,12,9)
 private val evening=today.atTime(22,0).atZone(ZoneOffset.UTC)
 private val twoDueToday=listOf(today,today)

 @Test fun waitsUntilTheNextRoundedPaceRatherThanAVisualThreshold() {
  val after=evening.plusNanos(1_000_000)
  assertEquals(3_600_000L,deadlinePaceAt(after,twoDueToday,true).waitMillis)
 }

 @Test fun wakesWhenTheRoundedRateChanges() {
  val atOne=deadlinePaceAt(evening,twoDueToday,true)
  val overOne=deadlinePaceAt(evening.plusNanos(1_000_000),twoDueToday,true)
  assertEquals(1L,atOne.roundedRate)
  assertEquals(1L,atOne.waitMillis)
  assertEquals(2L,overOne.roundedRate)
 }

 @Test fun waitsForMidnightWhenNoOtherChangeIsLeft() {
  val beforeMidnight=evening.plusHours(2).minusNanos(100_000_000)
  assertEquals(DeadlinePace(0,100),deadlinePaceAt(beforeMidnight,emptyList(),true))
  assertEquals(100L,deadlinePaceAt(beforeMidnight,listOf(today.plusDays(30)),false).waitMillis)
 }

 @Test fun aNearDeadlineCannotBeAveragedOverTheWholeRange() {
  val noon=evening.withHour(12)
  val tomorrow=today.plusDays(1)
  val far=today.plusDays(7)
  val mixed=listOf(far,tomorrow,tomorrow,tomorrow,tomorrow,tomorrow)
  val pace=deadlinePaceAt(noon,mixed,false)
  assertEquals(4L,pace.roundedRate)
  val afterCompletion=deadlinePaceAt(noon,mixed-tomorrow,false)
  assertEquals(3L,afterCompletion.roundedRate)
 }
}
