package com.everyonesoftware.daymark

import java.time.LocalDate
import java.time.temporal.ChronoUnit

internal data class SchedulePreview(val opens: LocalDate, val finishBy: LocalDate?, val next: LocalDate?, val placement: String, val window: Boolean)

internal fun TaskDraft.schedulePreview(today: LocalDate, calendarAvailable: Boolean): SchedulePreview? {
 val start=date ?: return null
 val limit=LocalDate.of(9999,12,31)
 val window=canUseCompletionWindow && completionWindow==true
 val step=if(repeat=="once") 1L else interval.toLongOrNull()?.takeIf {it in 1..365} ?: return null
 val floor=maxOf(start,today)
 val (opens,next)=when(repeat) {
  "once" -> start to null
  "daily","monthly","yearly" -> {
   val months=step*(if(repeat=="yearly") 12 else 1)
   fun at(index: Long)=if(repeat=="daily") start.plusDays(index*step) else start.plusMonths(index*months)
   var index=if(repeat=="daily") ChronoUnit.DAYS.between(start,floor)/step else
    ChronoUnit.MONTHS.between(start.withDayOfMonth(1),floor.withDayOfMonth(1))/months
   if(index>0 && at(index)>floor) index--
   at(index) to at(index+1).takeIf {it<=limit}
  }
  "weekly" -> {
   val days=selectedWeekdays.sorted()
   if(days.isEmpty() || days.any {it !in 1..7}) return null
   val anchor=start.minusDays(start.dayOfWeek.value-1L)
   val week=ChronoUnit.WEEKS.between(anchor,floor)/step*step
   val candidates=listOf(week-step,week,week+step).filter {it>=0}.flatMap {w ->
    days.map {anchor.plusWeeks(w).plusDays(it-1L)}
   }.filter {it in start..limit}
   val current=candidates.lastOrNull {it<=today} ?: candidates.firstOrNull() ?: return null
   current to candidates.firstOrNull {it>current}
  }
  else -> return null
 }
 val finish=if(window) next?.minusDays(1) else opens
 val placement=when {
  today<opens -> "Not on Today yet"
  !calendarAvailable -> legacyDueGroup(window && next!=null,!window && opens<today).label
  else -> checkNotNull(rollingDueGroup(today,finish,window,completed=false)).label
 }
 return SchedulePreview(opens,finish,next,placement,window)
}
