package com.everyonesoftware.daymark

import java.time.LocalDate

internal enum class DueGroup(val label: String,val paceTag: String?=null) {
 TODAY("Due today","due-today-progress"), WEEK("Next 7 days","next-7-days-pace"), MONTH("Days 8–30","days-8-30-pace"),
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
 val weekEnd=day.plusDays(7)
 val monthEnd=day.plusDays(30)
 val windowTaskIds=tasks.filter {it.completionWindow}.map {it.id}.toSet()
 return current.asSequence().filter {it.isOpenOn(date)}
  .mapNotNull {item ->
   val isWindow=item.deadline!=null || item.taskId in windowTaskIds
   if(isWindow && item.deadline==null) return@mapNotNull if(item.completed) null else DueGroup.OPEN_WINDOW to item
   val due=item.calendarDueDate()
   val group=when {
    due==day -> DueGroup.TODAY
    due>day && due<=weekEnd -> DueGroup.WEEK
    due>weekEnd && due<=monthEnd -> DueGroup.MONTH
    item.completed -> null
    isWindow -> DueGroup.OPEN_WINDOW
    else -> DueGroup.OVERDUE
   }
   group?.let {it to item}
  }.groupBy({it.first},{it.second})
}
