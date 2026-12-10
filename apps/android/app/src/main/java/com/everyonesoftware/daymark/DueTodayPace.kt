package com.everyonesoftware.daymark

import java.time.Duration
import java.time.ZonedDateTime

internal data class DueTodayPace(val pixel: Int, val behind: Int, val waitMillis: Long, val tasksPerHour: Long?=null)

private const val MillisPerMinute = 60_000L
private const val MillisPerDay = 24 * 60 * MillisPerMinute
private const val MillisPerHour = 60 * MillisPerMinute
private const val RailMaxRate = 6L

internal fun dueTodayPaceAt(now: ZonedDateTime, travelPixels: Int, completed: Int, total: Int, period: PacePeriod=PacePeriod.DAY): DueTodayPace {
 val first=period.start(now.toLocalDate())
 val start=first.atStartOfDay(now.zone)
 val end=period.endFrom(first).atStartOfDay(now.zone)
 val reading=if(period==PacePeriod.DAY) {
  hourlyPace(Duration.between(now,end).toMillis().coerceAtLeast(1),travelPixels,total-completed)
 } else dueTodayPace(Duration.between(start,now).toMillis(),travelPixels,completed,total,Duration.between(start,end).toMillis())
 // Membership is based on a dated server snapshot. Recheck at midnight even if the longer meter would wait.
 val nextDay=now.toLocalDate().plusDays(1).atStartOfDay(now.zone)
 return reading.copy(waitMillis=minOf(reading.waitMillis,Duration.between(now,nextDay).toMillis().coerceAtLeast(1)))
}

internal fun hourlyPace(remainingMillis: Long, width: Int, remainingTasks: Int): DueTodayPace {
 if(remainingTasks<=0) return DueTodayPace(0,0,remainingMillis,tasksPerHour=0)
 val work=remainingTasks*MillisPerHour
 val rate=(work-1)/remainingMillis+1
 val nextRateAt=(work-1)/rate
 val denominator=RailMaxRate*remainingMillis
 if(width==0 || work>=denominator) return DueTodayPace(width,0,remainingMillis-nextRateAt,tasksPerHour=rate)

 val scaledWork=work*width
 val pixel=(scaledWork/denominator).toInt()
 val nextPixelAt=scaledWork/(RailMaxRate*(pixel+1L))
 return DueTodayPace(pixel,0,remainingMillis-maxOf(nextRateAt,nextPixelAt),tasksPerHour=rate)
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
