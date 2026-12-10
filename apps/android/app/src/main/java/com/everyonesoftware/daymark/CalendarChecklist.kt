package com.everyonesoftware.daymark

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters.previousOrSame

internal enum class PacePeriod {
 DAY,WEEK,MONTH;

 fun start(date: LocalDate): LocalDate = when(this) {
  DAY -> date
  WEEK -> date.with(previousOrSame(DayOfWeek.MONDAY))
  MONTH -> date.withDayOfMonth(1)
 }

 fun endFrom(start: LocalDate): LocalDate = when(this) {
  DAY -> start.plusDays(1)
  WEEK -> start.plusWeeks(1)
  MONTH -> start.plusMonths(1)
 }
}

internal enum class DueGroup(val label: String,val period: PacePeriod?=null) {
 TODAY("Due today",PacePeriod.DAY), WEEK("Due this week",PacePeriod.WEEK), MONTH("Due this month",PacePeriod.MONTH),
 OVERDUE("Overdue"), OPEN_WINDOW("Open windows");
}

// A reset is exclusive: a window resetting on Monday is due by the end of Sunday.
internal fun Occurrence.calendarDueDate(): LocalDate = deadline?.let {LocalDate.parse(it).minusDays(1)} ?: LocalDate.parse(dueDate)

internal fun DayState.checklistGroups(): Map<DueGroup,List<Occurrence>> {
 val current=calendar ?: return today.filter {it.deadline==null || it.isOpenOn(date)}.groupBy {item -> when {
  item.deadline!=null -> DueGroup.OPEN_WINDOW
  item.overdue -> DueGroup.OVERDUE
  else -> DueGroup.TODAY
 }}
 if(current.isEmpty()) return emptyMap()
 val day=LocalDate.parse(date)
 val bounds=DueGroup.entries.mapNotNull {group -> group.period?.let {period ->
  val start=period.start(day)
  Triple(group,start,period.endFrom(start))
 }}
 val windowTaskIds=tasks.filter {it.completionWindow}.map {it.id}.toSet()
 return current.asSequence().filter {it.isOpenOn(date)}
  .mapNotNull {item ->
   val isWindow=item.deadline!=null || item.taskId in windowTaskIds
   if(isWindow && item.deadline==null) return@mapNotNull if(item.completed) null else DueGroup.OPEN_WINDOW to item
   val due=item.calendarDueDate()
   val period=bounds.firstOrNull {(_,start,end) -> due>=start && due<end}?.first
   val group=period ?: if(item.completed) null else if(isWindow) DueGroup.OPEN_WINDOW else DueGroup.OVERDUE
   group?.let {it to item}
  }.groupBy({it.first},{it.second})
}
