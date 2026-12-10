package com.everyonesoftware.daymark

import java.time.Duration
import java.time.LocalDate
import java.time.ZonedDateTime

internal data class DeadlinePace(val pixel: Int, val roundedRate: Long, val waitMillis: Long)

private const val MillisPerHour = 3_600_000L
private const val MillisPerDay = 24 * MillisPerHour
private const val RailMaxRate = 6L

// A deadline is inclusive through its local day. Only unfinished, already-started rows are passed in.
internal fun deadlinePaceAt(now: ZonedDateTime, width: Int, deadlines: List<LocalDate>, hourly: Boolean): DeadlinePace {
 fun remaining(due: LocalDate)=Duration.between(now,due.plusDays(1).atStartOfDay(now.zone)).toMillis().coerceAtLeast(1)
 var wait=remaining(now.toLocalDate())
 if(deadlines.isEmpty()) return DeadlinePace(0,0,wait)
 val unit=if(hourly) MillisPerHour else MillisPerDay
 // At each deadline, all earlier items in this group must also be done. The peak ratio is the required pace.
 val targets=deadlines.sorted().mapIndexed {index, due -> (index+1L)*unit to remaining(due)}
 val rate=targets.maxOf {(work,time) -> (work-1)/time+1}
 val pixel=targets.maxOf {(work,time) ->
  val denominator=RailMaxRate*time
  if(work>=denominator) width else (work*width/denominator).toInt()
 }
 // Wake only when any target crosses the next visible threshold, or the dated snapshot expires.
 for((work,time) in targets) {
  val nextRateAt=(work-1)/rate
  val nextPixelAt=if(pixel<width) work*width/(RailMaxRate*(pixel+1L)) else 0L
  wait=minOf(wait,time-maxOf(nextRateAt,nextPixelAt))
 }
 return DeadlinePace(pixel,rate,wait)
}
