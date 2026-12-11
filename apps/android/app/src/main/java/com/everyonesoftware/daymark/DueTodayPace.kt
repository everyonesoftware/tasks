package com.everyonesoftware.daymark

import java.time.Duration
import java.time.LocalDate
import java.time.ZonedDateTime

internal data class DeadlinePace(val roundedRate: Long, val waitMillis: Long)

private const val MillisPerHour = 3_600_000L
private const val MillisPerDay = 24 * MillisPerHour

// A deadline is inclusive through its local day. Only unfinished, already-started rows are passed in.
internal fun deadlinePaceAt(now: ZonedDateTime, deadlines: List<LocalDate>, hourly: Boolean): DeadlinePace {
 fun remaining(due: LocalDate)=Duration.between(now,due.plusDays(1).atStartOfDay(now.zone)).toMillis().coerceAtLeast(1)
 var wait=remaining(now.toLocalDate())
 if(deadlines.isEmpty()) return DeadlinePace(0,wait)
 val unit=if(hourly) MillisPerHour else MillisPerDay
 // At each deadline, all earlier items in this group must also be done. The peak ratio is the required pace.
 val targets=deadlines.sorted().mapIndexed {index, due -> (index+1L)*unit to remaining(due)}
 val rate=targets.maxOf {(work,time) -> (work-1)/time+1}
 // Wake only when the rounded text changes or the dated snapshot expires.
 for((work,time) in targets) {
  val nextRateAt=(work-1)/rate
  wait=minOf(wait,time-nextRateAt)
 }
 return DeadlinePace(rate,wait)
}
