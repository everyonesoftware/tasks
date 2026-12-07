package com.everyonesoftware.daymark
class FocusOrder(private val store: Store = MemoryStore(), private val key: String = "focus") {
 var currentId: String? = null
  private set
 fun pick(id: String) { currentId = id; overridden = true; order = listOf(id) + order.filterNot { it == id }; save() }
 fun clearCurrent() { currentId = null }
 private var day = store.read("$key:date") ?: ""
 private var order = runCatching { org.json.JSONArray(store.read("$key:order") ?: "[]").let { a -> (0 until a.length()).map { a.getString(it) } } }.getOrDefault(emptyList())
 private var overridden = order.isNotEmpty()
 private fun save() { store.write("$key:date", day); store.write("$key:order", if(overridden) org.json.JSONArray(order).toString() else "[]") }
 fun arrange(date: String, ids: List<String>): List<String> {
  if (day != date) { day = date; overridden = false; clearCurrent() }
  if (currentId !in ids) clearCurrent()
  order = if(overridden) order.filter { it in ids } + ids.filter { it !in order } else ids
  save()
  return order
 }
 fun notNow(id: String) { overridden = true; order = order.filterNot { it == id } + id; currentId = order.firstOrNull()?.takeUnless {it == id}; save() }
}
