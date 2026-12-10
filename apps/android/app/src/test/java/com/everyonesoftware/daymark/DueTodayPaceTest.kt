package com.everyonesoftware.daymark

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class DueTodayPaceTest {
 private val today=LocalDate.of(2026,12,9)
 private val evening=today.atTime(22,0).atZone(ZoneOffset.UTC)
 private val twoDueToday=listOf(today,today)

 @Test fun waitsForTheNextPixelUsingMeasuredTravelWidth() {
  val after=evening.plusNanos(1_000_000)
  assertEquals(71_287L,deadlinePaceAt(after,600,twoDueToday,true).waitMillis)
  assertEquals(35_820L,deadlinePaceAt(after,1200,twoDueToday,true).waitMillis)
  assertEquals(100,deadlinePaceAt(after,600,twoDueToday,true).pixel)
 }

 @Test fun wakesWhenTheRoundedRateChangesBeforeTheBarMoves() {
  val atOne=deadlinePaceAt(evening,1,twoDueToday,true)
  val overOne=deadlinePaceAt(evening.plusNanos(1_000_000),1,twoDueToday,true)
  assertEquals(1L,atOne.roundedRate)
  assertEquals(1L,atOne.waitMillis)
  assertEquals(2L,overOne.roundedRate)
  assertEquals(atOne.pixel,overOne.pixel)
 }

 @Test fun waitsForMidnightWhenNoOtherChangeIsLeft() {
  val beforeMidnight=evening.plusHours(2).minusNanos(100_000_000)
  assertEquals(DeadlinePace(0,0,100),deadlinePaceAt(beforeMidnight,1000,emptyList(),true))
  assertEquals(100L,deadlinePaceAt(beforeMidnight,1,listOf(today.plusDays(30)),false).waitMillis)
 }

 @Test fun aNearDeadlineCannotBeAveragedOverTheWholeRange() {
  val noon=evening.withHour(12)
  val tomorrow=today.plusDays(1)
  val far=today.plusDays(7)
  val mixed=listOf(far,tomorrow,tomorrow,tomorrow,tomorrow,tomorrow)
  val pace=deadlinePaceAt(noon,600,mixed,false)
  assertEquals(4L,pace.roundedRate)
  assertEquals(333,pace.pixel)
  val afterCompletion=deadlinePaceAt(noon,600,mixed-tomorrow,false)
  assertEquals(3L,afterCompletion.roundedRate)
  assertEquals(266,afterCompletion.pixel)
 }
}
