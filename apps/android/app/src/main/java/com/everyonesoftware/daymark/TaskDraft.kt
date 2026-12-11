package com.everyonesoftware.daymark
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import org.json.JSONArray
import org.json.JSONObject
// Null follows the start date automatically; an empty set is a manual, invalid selection.
data class TaskDraft(val title: String = "", val notes: String = "", val category: String = "Personal", val repeat: String = "once", val interval: String = "1", val startDate: String = LocalDate.now().toString(), val priority: Int = 0, val weekdays: Set<Int>? = null, val completionWindow: Boolean? = null) {
 internal val date: LocalDate? get() = startDate.takeIf {Regex("\\d{4}-\\d{2}-\\d{2}").matches(it)}?.let { runCatching { LocalDate.parse(it) }.getOrNull()?.takeIf {it.year>=1} }
 private val startWeekday: Set<Int> get() = date?.let {setOf(it.dayOfWeek.value)}.orEmpty()
 val selectedWeekdays: Set<Int> get() = weekdays ?: startWeekday
 val canUseCompletionWindow get() = repeat in listOf("daily", "weekly", "monthly", "yearly")

 fun preservingHidden(task: Task?): TaskDraft = if(task==null) this else copy(notes=task.notes,category=task.category,priority=task.priority)
 fun error(supportsWeekdays: Boolean = true, supportsCompletionWindows: Boolean = true, supportsYearlyCompletionWindows: Boolean = false): String? = when {
  title.trim().isEmpty() || title.trim().length > 200 -> "Enter a title of 1–200 characters."
  notes.length > 2000 -> "Notes must be at most 2000 characters."
  category.length > 60 -> "Category must be at most 60 characters."
  repeat !in listOf("once", "daily", "weekly", "monthly", "yearly") -> "Choose a repeat schedule."
  repeat!="once" && interval.toIntOrNull() !in 1..365 -> "Repeat interval must be 1–365."
  date==null -> "Use a valid start date (YYYY-MM-DD)."
  repeat=="weekly" && selectedWeekdays.isEmpty() -> "Select at least one weekday."
  repeat=="weekly" && selectedWeekdays.any {it !in 1..7} -> "Choose valid weekdays."
  repeat=="weekly" && !supportsWeekdays && selectedWeekdays!=startWeekday -> "Update the server to save these weekdays, or reopen the editor to use the start date’s weekday."
  repeat=="yearly" && completionWindow==true && !supportsYearlyCompletionWindows -> "Update your Tasks server before saving a yearly completion window."
  canUseCompletionWindow && completionWindow!=null && !supportsCompletionWindows -> "Update your Tasks server before saving a completion window."
  priority !in 0..2 -> "Choose a priority."
  else -> null
 }
 fun json(supportsWeekdays: Boolean = true, supportsCompletionWindows: Boolean = true, supportsYearlyCompletionWindows: Boolean = false): JSONObject {
  require(error(supportsWeekdays,supportsCompletionWindows,supportsYearlyCompletionWindows) == null)
  return JSONObject().put("title", title.trim()).put("notes", notes).put("category", category.trim().ifEmpty { "Personal" }).put("repeat", repeat).put("interval", if(repeat=="once") 1 else interval.toInt()).put("startDate", startDate).put("priority", priority).apply {
   if(repeat=="weekly" && supportsWeekdays) put("weekdays",JSONArray(selectedWeekdays.sorted()))
   if(canUseCompletionWindow && completionWindow!=null) put("completionWindow",completionWindow)
  }
 }

 fun weeklyPreview(floor: LocalDate?): List<LocalDate> {
  val start=date ?: return emptyList()
  val step=interval.toLongOrNull()?.takeIf {it in 1..365} ?: return emptyList()
  val days=selectedWeekdays.sorted()
  if(days.isEmpty()) return emptyList()
  val anchor=start.minusDays(start.dayOfWeek.value-1L)
  val lower=maxOf(start,floor ?: start)
  val upper=LocalDate.of(9999,12,31)
  if(lower>upper) return emptyList()
  val firstWeek=ChronoUnit.WEEKS.between(anchor,lower)
  return generateSequence(firstWeek-firstWeek%step) {it+step}
   .flatMap { week -> days.asSequence().map { anchor.plusWeeks(week).plusDays(it-1L) } }
   .takeWhile {it<=upper}
   .filter {it>=lower}.take(3).toList()
 }

 companion object {
  fun fromTask(task: Task, supportsWeekdays: Boolean): TaskDraft {
   val draft=TaskDraft(task.title,task.notes,task.category,task.repeat,task.interval.toString(),task.startDate,task.priority,task.weekdays?.toSet(),task.completionWindow.takeIf {it})
   return if(task.repeat=="weekly" && supportsWeekdays) draft.copy(weekdays=draft.selectedWeekdays) else draft
  }
 }
}
