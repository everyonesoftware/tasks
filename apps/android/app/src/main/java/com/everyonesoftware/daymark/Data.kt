package com.everyonesoftware.daymark
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.time.ZoneId
import kotlin.coroutines.resume
data class Task(val id: String, val title: String, val notes: String, val category: String, val repeat: String, val interval: Int, val startDate: String, val priority: Int, val createdAt: String = "", val weekdays: List<Int>? = null, val completionWindow: Boolean = false) : java.io.Serializable
data class Occurrence(val occurrenceId: String, val taskId: String, val title: String, val notes: String, val category: String, val repeat: String, val interval: Int, val priority: Int, val dueDate: String, val completed: Boolean, val overdue: Boolean, val completedAt: String? = null, val deadline: String? = null)
data class DayState(val date: String, val tasks: List<Task>, val today: List<Occurrence>, val upcoming: List<Occurrence>, val completed: Int, val total: Int, val supportsWeekdays: Boolean = false, val supportsCompletionWindows: Boolean = false, val calendar: List<Occurrence>? = null, val supportsYearlyCompletionWindows: Boolean = false)
fun DayState.detailsOccurrence(taskId: String, selectedOccurrence: String?): Occurrence? {
 val candidates=today+upcoming
 return candidates.find {it.taskId==taskId && it.occurrenceId==selectedOccurrence}
  ?: calendar?.let {items ->
   items.find {it.taskId==taskId && it.occurrenceId==selectedOccurrence}
    ?: items.filter {it.taskId==taskId && it.isOpenOn(date)}.maxByOrNull {it.dueDate}
  }
  ?: candidates.firstOrNull {it.taskId==taskId}
}
internal fun DayState.catalogOccurrence(task: Task): Occurrence? {
 // Legacy Today may include history without the current cycle, so completed
 // repeats need positive evidence before being selected as the current one.
 val current=calendar ?: today.filter { !it.completed || it.isCurrentLegacyRow(date) }
 return current.filter {it.taskId==task.id && it.dueDate>=task.startDate && it.isOpenOn(date)}.maxByOrNull {it.dueDate}
  ?: upcoming.firstOrNull {it.taskId==task.id && it.dueDate>date && it.dueDate>=task.startDate}
}
data class Snapshot(val data: DayState? = null, val online: Boolean = false, val error: String? = null, val expired: Boolean = false)
fun Occurrence.isOpenOn(date: String): Boolean = dueDate<=date && (deadline==null || date<deadline)
fun Snapshot.actionOccurrence(captured: Occurrence, completed: Boolean, date: String): Occurrence? {
 val state=data ?: return null
 if(!online || state.date!=date || captured.completed!=completed || state.tasks.none {it.id==captured.taskId}) return null
 return state.today.find {it.occurrenceId==captured.occurrenceId && it.taskId==captured.taskId && it.dueDate==captured.dueDate && it.isOpenOn(date) && it.completed==completed}
}
interface Store { fun read(key: String): String?; fun write(key: String, value: String) }
class MemoryStore : Store { private val values = mutableMapOf<String,String>(); override fun read(key: String) = values[key]; override fun write(key: String, value: String) { values[key] = value } }
fun parseState(raw: String): DayState {
 val root = org.json.JSONObject(raw)
 fun tasks() = root.getJSONArray("tasks").let { a -> (0 until a.length()).map { i -> a.getJSONObject(i).let { t ->
  val repeat=t.getString("repeat")
  val weekdays=if(!t.has("weekdays")) null else t.getJSONArray("weekdays").let { days ->
   require(repeat=="weekly" && days.length() in 1..7)
   (0 until days.length()).map { days.get(it) }.map { day ->
    require(day is Int && day in 1..7);day
   }.also { require(it==it.distinct().sorted()) }
  }
  Task(t.getString("id"), t.getString("title"), t.getString("notes"), t.getString("category"), repeat, t.getInt("interval"), t.getString("startDate"), t.getInt("priority"), t.getString("createdAt"), weekdays, t.opt("completionWindow")==true)
 } } }
 fun occurrences(key: String) = root.getJSONArray(key).let { a -> (0 until a.length()).map { i -> a.getJSONObject(i).let { t ->
  Occurrence(t.getString("occurrenceId"), t.getString("taskId"), t.getString("title"), t.getString("notes"), t.getString("category"), t.getString("repeat"), t.getInt("interval"), t.getInt("priority"), t.getString("dueDate"), t.getBoolean("completed"), t.getBoolean("overdue"), if(t.isNull("completedAt")) null else t.getString("completedAt"), if(t.isNull("deadline")) null else t.getString("deadline"))
 } } }
 return DayState(root.getString("date"), tasks(), occurrences("today"), occurrences("upcoming"), root.getJSONObject("progress").getInt("completed"), root.getJSONObject("progress").getInt("total"), supportsWeekdays=root.opt("supportsWeekdays")==true, supportsCompletionWindows=root.opt("supportsCompletionWindows")==true,calendar=if(root.has("calendar")) occurrences("calendar") else null,supportsYearlyCompletionWindows=root.opt("supportsYearlyCompletionWindows")==true)
}
class TasksRepository(val baseUrl: String, private val store: Store, private val token: String = "") {
 private val gate=Mutex()
 private val client = okhttp3.OkHttpClient.Builder().connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS).readTimeout(12, java.util.concurrent.TimeUnit.SECONDS).followRedirects(false).build()
 var snapshot = Snapshot(); private set
 var savedTaskId: String? = null; private set
 fun finishCreateEditor() { savedTaskId=null }
 suspend fun burndown(range: BurndownRange, zone: ZoneId): BurndownResult = suspendCancellableCoroutine { waiting ->
  val url = (baseUrl.trimEnd('/') + "/api/burndown").toHttpUrl().newBuilder()
   .addQueryParameter("range", range.wire).addQueryParameter("zone", zone.id).build()
  val call = client.newCall(Request.Builder().url(url).header("Authorization", "Bearer $token")
   .header("Cache-Control", "no-store").build())
  waiting.invokeOnCancellation { call.cancel() }
  call.enqueue(object : Callback {
   override fun onFailure(call: Call, e: IOException) = waiting.resume(BurndownResult.Failed)
   override fun onResponse(call: Call, response: Response) {
    val result = try {
     response.use {
      when (it.code) {
       401 -> BurndownResult.Expired
       404, 405, 501 -> BurndownResult.Unavailable
       200 -> {
        val source = it.body.source()
        check(!source.request(16L * 1024 * 1024 + 1))
        BurndownResult.Ready(parseBurndown(source.readUtf8()))
       }
       else -> BurndownResult.Failed
      }
     }
    } catch (_: Exception) { BurndownResult.Failed }
    waiting.resume(result)
   }
  })
 }
 suspend fun write(method: String, path: String, body: org.json.JSONObject?, date: String): Boolean = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { gate.withLock {
  if (!snapshot.online || snapshot.data?.date != date) return@withLock false
  if(method=="POST" && path=="/api/tasks" && savedTaskId!=null) return@withLock false
  if(body?.has("weekdays")==true && snapshot.data?.supportsWeekdays!=true) return@withLock false
  if(body?.has("completionWindow")==true && snapshot.data?.supportsCompletionWindows!=true) return@withLock false
  if(body?.optString("repeat")=="yearly" && body.opt("completionWindow")==true && snapshot.data?.supportsYearlyCompletionWindows!=true) return@withLock false
  if(method in listOf("PUT","DELETE") && path.startsWith("/api/tasks/")) {
   val id=java.net.URLDecoder.decode(path.removePrefix("/api/tasks/"),"UTF-8")
   if(snapshot.data?.tasks?.none {it.id==id}!=false) return@withLock false
  }
  if(path.startsWith("/api/occurrences/")) {
   val action=path.removePrefix("/api/occurrences/")
   val state=snapshot.data ?: return@withLock false
   val item=state.today.find { it.taskId==body?.optString("taskId") && it.dueDate==body.optString("dueDate") }
   if(action !in listOf("complete","undo") || body?.optString("date")!=date || item==null || !item.isOpenOn(date) || item.completed!=(action=="undo") || state.tasks.none {it.id==item.taskId}) return@withLock false
  }
  try {
   val request = okhttp3.Request.Builder().url(baseUrl.trimEnd('/') + path).method(method,
    body?.toString()?.toRequestBody("application/json; charset=utf-8".toMediaType())).build()
   client.newCall(request.newBuilder().header("Authorization", "Bearer $token").build()).execute().use { response ->
    if(response.code == 401) { snapshot=Snapshot(expired=true); return@withLock false }
    check(response.isSuccessful) { "Server returned ${response.code}" }
    if (path.startsWith("/api/occurrences/")) {
     val raw = response.body!!.string()
     val data = parseState(raw)
      snapshot = Snapshot(data, true)
    } else {
     if(method=="POST" && path=="/api/tasks") savedTaskId=response.body?.string()?.let {org.json.JSONObject(it).optString("id").takeIf(String::isNotBlank)}
     refreshLocked(date)
     if(body?.has("completionWindow")==true && snapshot.online) {
      val id=if(method=="POST") savedTaskId else java.net.URLDecoder.decode(path.removePrefix("/api/tasks/"),"UTF-8")
      check(snapshot.data?.tasks?.find {it.id==id}?.completionWindow==body.getBoolean("completionWindow"))
     }
    }
   }
   snapshot.online && (method!="POST" || path!="/api/tasks" || snapshot.data?.tasks?.any {it.id==savedTaskId}==true)
  } catch (e: Exception) {
   if (e is kotlinx.coroutines.CancellationException) throw e
   snapshot = Snapshot(error = "Write not confirmed. Connection required.")
   false
  }
 } }
 suspend fun refresh(date: String) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {gate.withLock {refreshLocked(date)}}
 private fun refreshLocked(date: String) {
  try {
   val request = okhttp3.Request.Builder().url(baseUrl.trimEnd('/') + "/api/state?date=$date").build()
   client.newCall(request.newBuilder().header("Authorization", "Bearer $token").build()).execute().use { response ->
    if(response.code == 401) { snapshot=Snapshot(expired=true); return }
    check(response.isSuccessful) { "Server returned ${response.code}" }
    val raw = response.body!!.string()
    val data = parseState(raw)
    snapshot = Snapshot(data, true)
   }
  } catch (e: Exception) {
   if (e is kotlinx.coroutines.CancellationException) throw e
   snapshot = Snapshot(error = "Connection required. No tasks are stored on this device.")
  }
 }
}
