package com.everyonesoftware.daymark

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private const val SoonEnd = 7L
private const val LaterEnd = 30L
private val GroupDateFormat = DateTimeFormatter.ofPattern("MMM d",Locale.US)

internal enum class DueGroup(val label: String,val paceTag: String?=null) {
 OVERDUE("Overdue"),
 TODAY("Today","due-today-progress"), WEEK("Soon","next-7-days-pace"), MONTH("Later","days-8-30-pace"),
 OPEN_WINDOW("Open windows");

 fun heading(today: LocalDate): String = when(this) {
  TODAY -> "$label: ${today.format(GroupDateFormat)}"
  WEEK -> "$label: ${groupRange(today.plusDays(1),today.plusDays(SoonEnd))}"
  MONTH -> "$label: ${groupRange(today.plusDays(SoonEnd+1),today.plusDays(LaterEnd))}"
  else -> label
 }
}

private fun groupRange(start: LocalDate,end: LocalDate): String =
 "${start.format(GroupDateFormat)} - ${if(start.month==end.month) end.dayOfMonth.toString() else end.format(GroupDateFormat)}"

// A reset is exclusive: a window resetting on Monday is due by the end of Sunday.
internal fun Occurrence.calendarDueDate(): LocalDate = deadline?.let {LocalDate.parse(it).minusDays(1)} ?: LocalDate.parse(dueDate)

internal fun legacyDueGroup(hasDeadline: Boolean, overdue: Boolean): DueGroup = when {
 hasDeadline -> DueGroup.OPEN_WINDOW
 overdue -> DueGroup.OVERDUE
 else -> DueGroup.TODAY
}

internal fun rollingDueGroup(day: LocalDate, due: LocalDate?, isWindow: Boolean, completed: Boolean): DueGroup? = when {
 due==day -> DueGroup.TODAY
 due!=null && due>day && due<=day.plusDays(SoonEnd) -> DueGroup.WEEK
 due!=null && due>day && due<=day.plusDays(LaterEnd) -> DueGroup.MONTH
 completed -> null
 isWindow -> DueGroup.OPEN_WINDOW
 else -> DueGroup.OVERDUE
}

internal fun DayState.checklistGroups(): Map<DueGroup,List<Occurrence>> {
 val current=calendar ?: return today.filter {it.deadline==null || it.isOpenOn(date)}
  .groupBy {legacyDueGroup(it.deadline!=null,it.overdue)}
 if(current.isEmpty()) return emptyMap()
 val day=LocalDate.parse(date)
 val windowTaskIds=tasks.filter {it.completionWindow}.map {it.id}.toSet()
 return current.asSequence().filter {it.isOpenOn(date)}
  .mapNotNull {item ->
   val isWindow=item.deadline!=null || item.taskId in windowTaskIds
   val due=if(isWindow && item.deadline==null) null else item.calendarDueDate()
   rollingDueGroup(day,due,isWindow,item.completed)?.let {it to item}
  }.groupBy({it.first},{it.second})
}
