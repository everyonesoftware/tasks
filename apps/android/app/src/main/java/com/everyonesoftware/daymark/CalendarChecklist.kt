package com.everyonesoftware.daymark

import java.time.LocalDate

internal enum class DueGroup(val label: String,val paceTag: String?=null) {
 TODAY("Due today","due-today-progress"), WEEK("Next 7 days","next-7-days-pace"), MONTH("Days 8–30","days-8-30-pace"),
 OVERDUE("Overdue"), OPEN_WINDOW("Open windows");
}

// A reset is exclusive: a window resetting on Monday is due by the end of Sunday.
internal fun Occurrence.calendarDueDate(): LocalDate = deadline?.let {LocalDate.parse(it).minusDays(1)} ?: LocalDate.parse(dueDate)

internal fun legacyDueGroup(hasDeadline: Boolean, overdue: Boolean): DueGroup = when {
 hasDeadline -> DueGroup.OPEN_WINDOW
 overdue -> DueGroup.OVERDUE
 else -> DueGroup.TODAY
}

internal fun rollingDueGroup(day: LocalDate, due: LocalDate?, isWindow: Boolean, completed: Boolean): DueGroup? = when {
 due==day -> DueGroup.TODAY
 due!=null && due>day && due<=day.plusDays(7) -> DueGroup.WEEK
 due!=null && due>day && due<=day.plusDays(30) -> DueGroup.MONTH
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
