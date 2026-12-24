package com.everyonesoftware.daymark

import org.json.JSONObject

// Keep the query values independent of the displayed labels.
enum class BurndownRange(val wire: String, val label: String) { DAY("day", "Today"), WEEK("week", "7 days") }

data class BurndownPoint(val at: Long, val available: Int, val reason: String) {
 fun reasonLabel(): String = when (reason) {
  "baseline" -> "Start of recorded history"
  "opened" -> "Tasks opened"
  "completed" -> "Tasks completed"
  "reopened" -> "Tasks reopened"
  "archived" -> "Tasks archived"
  "schedule" -> "Schedule changed"
  "mixed" -> "Multiple changes at this time"
  "now" -> "Latest recorded count"
  else -> "Availability changed"
 }
}

data class BurndownHistory(val from: Long, val to: Long, val recordedFrom: Long, val points: List<BurndownPoint>) {
 val current get() = points.last()

 fun pointIndexAt(at: Long): Int? {
  val index = points.binarySearchBy(at, selector = BurndownPoint::at)
  return (if (index >= 0) index else -index - 2).takeIf { it >= 0 }
 }

 internal fun fractionAt(at: Long): Double = if (from == to) 1.0 else (at.toDouble() - from) / (to.toDouble() - from)
 internal fun timeAt(fraction: Float): Long = when {
  fraction <= 0f -> from
  fraction >= 1f -> to
  else -> (from + (to.toDouble() - from) * fraction).toLong()
 }
}

sealed interface BurndownResult {
 data class Ready(val history: BurndownHistory) : BurndownResult
 data object Unavailable : BurndownResult
 data object Expired : BurndownResult
 data object Failed : BurndownResult
}

internal fun parseBurndown(raw: String): BurndownHistory {
 val root = JSONObject(raw)
 val from = root.exactLong("from")
 val to = root.exactLong("to")
 val recordedFrom = root.exactLong("recordedFrom")
 require(recordedFrom in from..to)
 val array = root.getJSONArray("points")
 require(array.length() > 0)
 val points = List(array.length()) { i ->
  val point = array.getJSONObject(i)
  val count = point.exactLong("available")
  val reason = point.get("reason")
  require(count in 0..Int.MAX_VALUE.toLong() && reason is String)
  BurndownPoint(point.exactLong("at"), count.toInt(), reason)
 }
 require(points.first().at == recordedFrom && points.first().reason == "baseline" && points.last().at == to)
 require((1 until points.size).all { points[it - 1].at < points[it].at })
 return BurndownHistory(from, to, recordedFrom, points)
}

private fun JSONObject.exactLong(key: String): Long = when (val value = get(key)) {
 is Int -> value.toLong()
 is Long -> value
 else -> error("Expected an integer")
}
