package com.everyonesoftware.daymark

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private const val SoonEnd = 7L
private val GroupDateFormat = DateTimeFormatter.ofPattern("MMM d",Locale.US)

internal enum class DueGroup(val label: String,val paceTag: String?=null) {
 OVERDUE("Overdue"),
 TODAY("Today","due-today-progress"), WEEK("Soon","next-7-days-pace"), LATER("Later","later-pace");

 fun heading(today: LocalDate): String = when(this) {
  TODAY -> "$label: ${today.format(GroupDateFormat)}"
  WEEK -> "$label: ${groupRange(today.plusDays(1),today.plusDays(SoonEnd))}"
  LATER -> "$label: ${today.plusDays(SoonEnd+1).coerceAtMost(LocalDate.of(9999,12,31)).format(GroupDateFormat)} onward"
  else -> label
 }
}

private fun groupRange(start: LocalDate,end: LocalDate): String =
 "${start.format(GroupDateFormat)} - ${if(start.month==end.month) end.dayOfMonth.toString() else end.format(GroupDateFormat)}"

// A reset is exclusive: a window resetting on Monday is due by the end of Sunday.
internal fun Occurrence.calendarDueDate(isWindow: Boolean): LocalDate? =
 deadline?.let {LocalDate.parse(it).minusDays(1)} ?: if(isWindow) null else LocalDate.parse(dueDate)

internal fun legacyFixedDueGroup(overdue: Boolean): DueGroup = if(overdue) DueGroup.OVERDUE else DueGroup.TODAY

// Legacy Today may contain an older completion without the latest cycle.
internal fun Occurrence.isCurrentLegacyRow(date: String) = repeat=="once" || dueDate==date || deadline!=null

internal fun rollingDueGroup(day: LocalDate, due: LocalDate?, isWindow: Boolean, completed: Boolean): DueGroup? = when {
 due==day -> DueGroup.TODAY
 due!=null && due>day && due<=day.plusDays(SoonEnd) -> DueGroup.WEEK
 due!=null && due>day -> DueGroup.LATER
 due==null && isWindow -> DueGroup.LATER
 !isWindow && !completed -> DueGroup.OVERDUE
 else -> null
}

internal fun DayState.checklistGroups(): Map<DueGroup,List<Occurrence>> {
 val current=calendar ?: today
 if(current.isEmpty()) return emptyMap()
 val day=LocalDate.parse(date)
 val windowTaskIds=tasks.filter {it.completionWindow}.map {it.id}.toSet()
 return current.asSequence().filter {it.isOpenOn(date)}
  .mapNotNull {item ->
   val isWindow=item.deadline!=null || item.taskId in windowTaskIds
   val group=if(calendar==null && !isWindow) legacyFixedDueGroup(item.overdue)
    else rollingDueGroup(day,item.calendarDueDate(isWindow),isWindow,item.completed)
   if(group==null || (item.completed && (group==DueGroup.OVERDUE || (calendar==null && !item.isCurrentLegacyRow(date))))) null else group to item
  }.groupBy({it.first},{it.second}).mapValues { (group,items) ->
   if(group!=DueGroup.LATER) items else items.sortedBy {item ->
    item.calendarDueDate(item.taskId in windowTaskIds) ?: LocalDate.MAX
   }
  }
}
