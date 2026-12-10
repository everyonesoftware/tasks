package com.everyonesoftware.daymark

import java.time.Duration
import java.time.ZonedDateTime

internal data class DueTodayPace(val pixel: Int, val behind: Int, val waitMillis: Long)

private const val MillisPerMinute = 60_000L
private const val MillisPerDay = 24 * 60 * MillisPerMinute

internal fun dueTodayPaceAt(now: ZonedDateTime, travelPixels: Int, completed: Int, total: Int, period: PacePeriod=PacePeriod.DAY): DueTodayPace {
 val first=period.start(now.toLocalDate())
 val start=first.atStartOfDay(now.zone)
 val end=period.endFrom(first).atStartOfDay(now.zone)
 val reading=dueTodayPace(Duration.between(start,now).toMillis(),travelPixels,completed,total,Duration.between(start,end).toMillis())
 // Membership is based on a dated server snapshot. Recheck at midnight even if the longer meter would wait.
 val nextDay=now.toLocalDate().plusDays(1).atStartOfDay(now.zone)
 return reading.copy(waitMillis=minOf(reading.waitMillis,Duration.between(now,nextDay).toMillis().coerceAtLeast(1)))
}

internal fun dueTodayPace(elapsedMillis: Long, travelPixels: Int, completed: Int, total: Int, dayMillis: Long=MillisPerDay): DueTodayPace {
 val pixel=(elapsedMillis*travelPixels/dayMillis).toInt()
 val nextPixel=if(travelPixels==0) dayMillis
  else ((pixel+1L)*dayMillis+travelPixels-1)/travelPixels

 // Preserve the whole-minute pace target. Only wake for it when the visible deficit changes.
 val wholeMinute=elapsedMillis-elapsedMillis%MillisPerMinute
 val target=(wholeMinute*total+dayMillis-1)/dayMillis
 val effectiveTarget=maxOf(target,completed.toLong())
 val nextTask=if(effectiveTarget>=total) dayMillis
  else (effectiveTarget*dayMillis/total/MillisPerMinute+1)*MillisPerMinute
 return DueTodayPace(pixel,(target.toInt()-completed).coerceAtLeast(0),minOf(nextPixel,nextTask,dayMillis)-elapsedMillis)
}
