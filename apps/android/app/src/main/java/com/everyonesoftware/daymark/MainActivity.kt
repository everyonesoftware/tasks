package com.everyonesoftware.daymark

import android.app.Application
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import androidx.lifecycle.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

data class UiState(val snapshot: Snapshot=Snapshot(),val busy: Boolean=false,val baseUrl: String=DEFAULT_BASE_URL,val session: Session?=null,val settings: Boolean=false,val notice: String?=null,val installedName: String="",val installedCode: Long=0,val autoCheck: Boolean=true,val update: UpdateState=UpdateState(),val savedTaskId: String?=null,val refreshing: Boolean=false,
 val snapshotRevision: Long=0,val savedSignInRemovalFailed: Boolean=false)
class Actions(
 val onRefresh: ()->Unit={},val onComplete: (Occurrence)->Unit={},val onUndo: (Occurrence)->Unit={},
 val onSave: (Task?,TaskDraft,()->Unit)->Unit={_,_,_->},val onFinishCreateEditor: ()->Unit={},val onArchive: (Task,()->Unit)->Unit={_,_->},val onConnection: (String)->Unit={},
 val onLogin: (String,String,String,Boolean)->Unit={_,_,_,_->},val onSettings: ()->Unit={},val onTest: ()->Unit={},val onSignOut: ()->Unit={},val onCheckUpdates: ()->Unit={},val onDownload: ()->Unit={},val onCancelDownload: ()->Unit={},val onInstall: ()->Unit={},val onAutoCheck: (Boolean)->Unit={},
 val onBurndown: suspend (BurndownRange, ZoneId)->BurndownResult={_,_->BurndownResult.Failed},val onRetryRemoveSavedSignIn: ()->Unit={}
)
class TasksViewModel internal constructor(application: Application, private val records: PrivateRecords): AndroidViewModel(application) {
 constructor(application: Application): this(application, AndroidRecords(application))
 private val manager=ConnectionManager(ProtectedSessionVault(records,KeystoreTokenCipher()),AuthApi())
 private val packages=AndroidPackages(application)
 private val updater=UpdateService(GithubTransport(),android.os.Build.VERSION.SDK_INT)
 private val updateDir=File(application.cacheDir,"updates")
 private var repository: TasksRepository?=null

 private var updateJob: Job?=null
 private var taskJob: Job?=null
 private var refreshJob: Job?=null
 private val mutable=MutableStateFlow(UiState(session=manager.session,autoCheck=records.entries()["autoCheck"]!="false"))
 val state=mutable.asStateFlow()
 init {
  updateDir.deleteRecursively()
  manager.session?.let { if(validateBaseUrl(it.endpoint,BuildConfig.DEBUG)==null) manager.clear() else repository=TasksRepository(it.endpoint,MemoryStore(),it.token) }
  mutable.value=mutable.value.copy(session=manager.session)
  readInstalled()
  if(mutable.value.autoCheck) checkUpdates()
 }
 private fun readInstalled() { val info=packages.installedInfo();mutable.value=mutable.value.copy(installedName=info.versionName.orEmpty(),installedCode=packages.installed().versionCode) }
 private fun publish(finishOperation: Boolean=true) {
  val snapshot=repository?.snapshot ?: Snapshot()
  if(snapshot.expired) { expireSession();return }
  val previous=mutable.value
  // Identical task payloads can still have a later server-side Burndown Now.
  val revision=if(snapshot.online && snapshot!==previous.snapshot) previous.snapshotRevision+1 else previous.snapshotRevision
  mutable.value=previous.copy(snapshot=snapshot,busy=previous.busy && !finishOperation,refreshing=false,session=manager.session,baseUrl=manager.session?.endpoint.orEmpty(),savedTaskId=repository?.savedTaskId,snapshotRevision=revision)
 }
 private fun expireSession() {
  repository=null
  manager.forgetExpiredSession()
  mutable.value=mutable.value.copy(session=null,snapshot=Snapshot(),settings=false,busy=true,refreshing=false,notice=null,savedTaskId=null)
  discardDownload()
  removeExpiredSignIn()
 }
 private fun retryRemoveSavedSignIn() {
  val state=mutable.value
  if(state.busy || state.session!=null || !state.savedSignInRemovalFailed) return
  mutable.value=state.copy(busy=true)
  removeExpiredSignIn()
 }
 private fun removeExpiredSignIn() {
  viewModelScope.launch {
   // Keep sign-in gated until this attempt ends so it cannot delete a replacement session.
   val removed=withContext(Dispatchers.IO) {
    try {manager.removeSavedSession();true}
    catch(e: Exception) {if(e is CancellationException) throw e;false}
   }
   mutable.value=mutable.value.copy(busy=false,savedSignInRemovalFailed=!removed,
    notice=if(removed) "Your session expired. Sign in again." else "Your session expired. Could not remove the saved sign-in from this device.")
  }
 }
 private suspend fun loadBurndown(range: BurndownRange, zone: ZoneId): BurndownResult {
  val repo=repository ?: return BurndownResult.Failed
  if(!mutable.value.snapshot.online) return BurndownResult.Failed
  val result=repo.burndown(range,zone)
  currentCoroutineContext().ensureActive()
  if(repository!==repo) return BurndownResult.Failed
  if(result==BurndownResult.Expired) {
   taskJob?.cancel()
   refreshJob?.cancel()
   expireSession()
  }
  return if(mutable.value.snapshot.online || result==BurndownResult.Expired) result else BurndownResult.Failed
 }
 fun refresh(manual: Boolean=false) {
  readInstalled()
  if(mutable.value.busy || manager.session==null) return
  val repo=repository ?: return
  if(manual) mutable.value=mutable.value.copy(refreshing=true)
  if(refreshJob?.isActive==true) return
  refreshJob=viewModelScope.launch {
   try {repo.refresh(LocalDate.now().toString())} finally {if(repository===repo) publish(finishOperation=false)}
  }
 }
 private data class TaskWrite(val method: String,val path: String,val body: JSONObject?)
 private fun write(success: ()->Unit={},request: (Snapshot,String)->TaskWrite?) {
  val repo=repository ?: return
  val date=LocalDate.now().toString()
  if(mutable.value.busy || !mutable.value.snapshot.online || mutable.value.snapshot.data?.date!=date) return
  val read=refreshJob
  mutable.value=mutable.value.copy(busy=true)
  taskJob=viewModelScope.launch {
   val confirmed=try {
    // Hold the user's intent, not a payload derived from the old snapshot.
    read?.join()
    if(repository!==repo || !repo.snapshot.online || repo.snapshot.data?.date!=date || LocalDate.now().toString()!=date) return@launch
    val mutation=request(repo.snapshot,date) ?: return@launch
    repo.write(mutation.method,mutation.path,mutation.body,date)
   } finally {if(repository===repo) publish()}
   if(confirmed && repository===repo) success()
  }
 }
 private fun occurrence(action: String,item: Occurrence) = write {snapshot,date ->
  val latest=snapshot.actionOccurrence(item,action=="undo",date) ?: return@write null
  TaskWrite("POST","/api/occurrences/$action",JSONObject().put("taskId",latest.taskId).put("dueDate",latest.dueDate).put("date",date))
 }

 private fun archiveTask(task: Task,success: ()->Unit) = write(success) {snapshot,_ ->
  val latest=snapshot.data?.tasks?.find {it.id==task.id && it.title==task.title} ?: return@write null
  TaskWrite("DELETE","/api/tasks/${encode(latest.id)}",null)
 }

 private fun saveTask(task: Task?,draft: TaskDraft,success: ()->Unit) = write(success) {snapshot,_ ->
  val data=snapshot.data ?: return@write null
  val latest=task?.let { original -> data.tasks.find {it.id==original.id} ?: return@write null }
  val payload=draft.preservingHidden(latest)
  if(payload.error(data.supportsWeekdays,data.supportsCompletionWindows,data.supportsYearlyCompletionWindows)!=null) return@write null
  TaskWrite(if(latest==null) "POST" else "PUT",if(latest==null) "/api/tasks" else "/api/tasks/${encode(latest.id)}",payload.json(data.supportsWeekdays,data.supportsCompletionWindows,data.supportsYearlyCompletionWindows))
 }
 private fun login(url: String,user: String,password: String,confirmed: Boolean) {
  if(mutable.value.busy || validateBaseUrl(url,BuildConfig.DEBUG)==null) return
  val previous=manager.session
  mutable.value=mutable.value.copy(busy=true,notice=null)
  taskJob=viewModelScope.launch {
   refreshJob?.join()
   if(manager.session!==previous) return@launch
   try {
    manager.connect(url,user,password,confirmed)
    discardDownload()
    val session=manager.session!!;repository=TasksRepository(session.endpoint,MemoryStore(),session.token)
    mutable.value=mutable.value.copy(session=session,snapshot=Snapshot(),settings=false,notice=null,savedTaskId=null,savedSignInRemovalFailed=false)
    repository!!.refresh(LocalDate.now().toString());publish()
   } catch(e: Exception) { if(e is CancellationException) throw e;mutable.value=mutable.value.copy(busy=false,refreshing=false,notice=e.message?.takeIf {e is AuthFailure} ?: "Could not authenticate this connection. Saved connection is unchanged.") }
  }
 }
 private fun testConnection() {
  if(mutable.value.busy) return
  val repo=repository
  mutable.value=mutable.value.copy(busy=true,notice=null)
  taskJob=viewModelScope.launch {
   refreshJob?.join()
   if(repository!==repo) return@launch
   try {manager.test();repository?.refresh(LocalDate.now().toString());publish();if(mutable.value.session!=null) mutable.value=mutable.value.copy(notice=if(mutable.value.snapshot.online) "Connection verified." else "Connection required.")}
   catch(e: Exception) {if(e is CancellationException) throw e;if(e is AuthFailure && e.status==401) {expireSession();return@launch};mutable.value=mutable.value.copy(snapshot=Snapshot(),busy=false,refreshing=false,notice="Connection required. Saved connection is unchanged.");repository=manager.session?.let {TasksRepository(it.endpoint,MemoryStore(),it.token)} }
  }
 }
 private fun signOut() {
  taskJob?.cancel();refreshJob?.cancel();discardDownload();repository=null
  val session=manager.session;manager.clear()
  mutable.value=mutable.value.copy(session=null,snapshot=Snapshot(),busy=false,refreshing=false,notice=null,savedTaskId=null)
  viewModelScope.launch {val revoked=session==null || runCatching {AuthApi().logout(session)}.isSuccess;if(!revoked) mutable.value=mutable.value.copy(notice="Signed out on this device. Remote revocation could not be confirmed.")}
 }
 private fun checkUpdates() {
  if(updateJob?.isActive==true) return
  mutable.value=mutable.value.copy(update=UpdateState(UpdateStatus.CHECKING))
  updateJob=viewModelScope.launch {mutable.value=mutable.value.copy(update=updater.check(packages.installed().versionCode))}
 }
 private fun cancelDownload() { discardDownload(userRequested=true) }
 private fun discardDownload(userRequested: Boolean=false) {
  val previous=mutable.value.update
  updateDir.deleteRecursively()
  if(previous.status !in setOf(UpdateStatus.DOWNLOADING,UpdateStatus.READY)) return
  updateJob?.cancel()
  mutable.value=mutable.value.copy(update=if(userRequested) UpdateState(UpdateStatus.CANCELLED,previous.release) else UpdateState())
 }
 private fun download() {
  if(updateJob?.isActive==true) return
  val release=mutable.value.update.release ?: return
  mutable.value=mutable.value.copy(update=UpdateState(UpdateStatus.DOWNLOADING,release))
  updateJob=viewModelScope.launch {
   try {updater.download(release,updateDir,packages.installed(),packages::inspect) {count -> mutable.value=mutable.value.copy(update=UpdateState(UpdateStatus.DOWNLOADING,release,count))};mutable.value=mutable.value.copy(update=UpdateState(UpdateStatus.READY,release,release.size))}
   catch(e: Exception) {if(e is CancellationException) throw e;mutable.value=mutable.value.copy(update=UpdateState(UpdateStatus.FAILED,error="Download or APK verification failed. Nothing was installed."))}
  }
 }
 private fun install() {
  if(mutable.value.update.status!=UpdateStatus.READY) return
  val file=File(updateDir,"Tasks.apk");val manifest=mutable.value.update.release?.manifest ?: return
  viewModelScope.launch {
   try {withContext(Dispatchers.IO) {val digest=java.security.MessageDigest.getInstance("SHA-256");file.inputStream().use {stream -> val buffer=ByteArray(16384);while(true) {val n=stream.read(buffer);if(n<0) break;digest.update(buffer,0,n)}};verifyApk(manifest,digest.digest().joinToString("") {"%02x".format(it)},packages.inspect(file),packages.installed())};packages.beginInstall(file)}
   catch(_: Exception) {updateDir.deleteRecursively();mutable.value=mutable.value.copy(update=UpdateState(UpdateStatus.FAILED,error="Installation could not be started safely."))}
  }
 }
 val actions=Actions(onRefresh={refresh(manual=true)},onComplete={occurrence("complete",it)},onUndo={occurrence("undo",it)},onSave=::saveTask,onFinishCreateEditor={repository?.finishCreateEditor();mutable.value=mutable.value.copy(savedTaskId=null)},onArchive=::archiveTask,onLogin=::login,onSettings={mutable.value=mutable.value.copy(settings=!mutable.value.settings)},onTest=::testConnection,onSignOut=::signOut,onCheckUpdates=::checkUpdates,onDownload=::download,onCancelDownload=::cancelDownload,onInstall=::install,onAutoCheck={enabled -> records.put("autoCheck",enabled.toString());mutable.value=mutable.value.copy(autoCheck=enabled)},onBurndown=::loadBurndown,onRetryRemoveSavedSignIn=::retryRemoveSavedSignIn)
 private fun encode(value: String)=java.net.URLEncoder.encode(value,"UTF-8").replace("+","%20")
}
class MainActivity: ComponentActivity() {
 private lateinit var model: TasksViewModel
 override fun onCreate(savedInstanceState: Bundle?) {
  super.onCreate(savedInstanceState)
  enableEdgeToEdge(statusBarStyle=SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),navigationBarStyle=SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
  model=ViewModelProvider(this)[TasksViewModel::class.java]
  setContent {val state by model.state.collectAsStateWithLifecycle();TasksTheme {TasksApp(state,model.actions)}}
  lifecycleScope.launch {repeatOnLifecycle(Lifecycle.State.STARTED) {while(true) {delay(30_000);model.refresh()}}}
 }
 override fun onResume() {super.onResume();if(::model.isInitialized) model.refresh()}
}
