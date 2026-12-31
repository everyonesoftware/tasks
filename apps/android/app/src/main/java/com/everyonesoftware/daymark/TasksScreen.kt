package com.everyonesoftware.daymark

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.pullToRefresh
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first

import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

private val Slate = Color(0xFF202B30)
private val Panel = Color(0xFF2B393F)
private val Mint = Color(0xFFBEDFC7)
private val BehindRed = Color(0xFFFF8A8A)
private val PaceYellow = Color(0xFFFFD18E)
private val ChecklistTrack = Color(0xFF3B4B50)
private val Muted = Color(0xFFA4B4B4)
private val Focus = Color(0xFF30453E)
private val Ink = Color(0xFFEDF2ED)
private val Weekdays = listOf("Monday","Tuesday","Wednesday","Thursday","Friday","Saturday","Sunday")
private val CompactWeekdays = listOf("M","Tu","W","Th","F","Sa","Su")
private val PreviewDateFormat = DateTimeFormatter.ofPattern("EEE, MMM d", Locale.US)
private val ChecklistDateFormat = DateTimeFormatter.ofPattern("MMM d", Locale.US)
private const val CompletionNoticeMillis = 3_000L

internal class CompletionNotices {
 private var dismissed by mutableStateOf(emptySet<Pair<String,String?>>())
 fun key(item: Occurrence) = item.occurrenceId to item.completedAt
 fun isDismissed(item: Occurrence) = key(item) in dismissed
 fun dismiss(item: Occurrence) { dismissed=dismissed+key(item) }
}

private data class ChecklistUndo(val occurrenceId: String,val source: DayState,val keyboard: Boolean)

private enum class TaskListPage(val label: String) { TODAY("Today"), ALL("All tasks"), BURNDOWN("Burndown") }

private class TaskListViewState {
 var searchOpen by mutableStateOf(false)
 var query by mutableStateOf("")
  private set
 val list = LazyListState()
 var results by mutableStateOf(LazyListState())
  private set

 fun search(value: String) {
  if(query.trim()!=value.trim()) results=LazyListState()
  query=value
 }
}

@Composable fun TasksTheme(content: @Composable () -> Unit) {
 MaterialTheme(colorScheme=darkColorScheme(primary=Mint,onPrimary=Color(0xFF1F392B),background=Slate,onBackground=Ink,surface=Panel,onSurface=Ink,surfaceVariant=Color(0xFF344B41),onSurfaceVariant=Muted,outline=Color(0xFF647579)),
  typography=Typography(bodyLarge=TextStyle(fontSize=16.sp,lineHeight=24.sp),bodyMedium=TextStyle(fontSize=16.sp,lineHeight=24.sp),bodySmall=TextStyle(fontSize=14.sp,lineHeight=21.sp),labelLarge=TextStyle(fontSize=16.sp,lineHeight=22.sp,fontWeight=FontWeight.Medium),labelMedium=TextStyle(fontSize=14.sp,lineHeight=20.sp),headlineLarge=TextStyle(fontSize=32.sp,lineHeight=39.sp,fontFamily=FontFamily.Serif),titleLarge=TextStyle(fontSize=18.sp,lineHeight=26.sp,fontWeight=FontWeight.Medium)),content=content)
}
private fun schedule(repeat: String, interval: Int): String = when(repeat) {
 "once" -> "One time"
 "daily" -> if(interval==1) "Every day" else "Every $interval days"
 "weekly" -> if(interval==1) "Every week" else "Every $interval weeks"
 "monthly" -> if(interval==1) "Every month" else "Every $interval months"
 "yearly" -> if(interval==1) "Every year" else "Every $interval years"
 else -> repeat
}

private fun savedScheduleLabel(task: Task, supportsWeekdays: Boolean): String {
 val repeat=schedule(task.repeat,task.interval)
 if(task.repeat!="weekly") return repeat
 val weekdays=TaskDraft.fromTask(task,supportsWeekdays).selectedWeekdays.sorted().joinToString(", ") {Weekdays[it-1].take(3)}
 return if(weekdays.isEmpty()) repeat else "$repeat on $weekdays"
}

// A clock change source emits once after subscribing, then on each clock or zone change.
internal class DueTodayClock(val now: () -> ZonedDateTime, val changes: Flow<Unit>?=null, val waitForTick: suspend (Long) -> Unit)
private val SystemDueTodayClock = DueTodayClock(ZonedDateTime::now) {delay(it.coerceAtLeast(16L))}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun TasksScreen(state: UiState, actions: Actions, completedSection: MutableState<Boolean>? = null, completionNotices: CompletionNotices? = null, paceClock: DueTodayClock = SystemDueTodayClock) {
 // Deliberately memory-only: task IDs, editor fields and list position are never saveable.
 key(state.session?.endpoint,state.session?.username,state.session?.token) {
  // Every view shown, oldest first, so Back can retrace them.
  var history by remember { mutableStateOf(listOf(TaskListPage.TODAY)) }
  val shown=history.last()
  val burndown=shown==TaskListPage.BURNDOWN
  // Burndown covers the list it was opened from, which keeps that list's search and scroll.
  val page=history.last {it!=TaskListPage.BURNDOWN}
  val isToday=page==TaskListPage.TODAY
  var viewMenu by remember { mutableStateOf(false) }
  var selectedId by remember { mutableStateOf<String?>(null) }
  var occurrenceId by remember { mutableStateOf<String?>(null) }
  var editor by remember { mutableStateOf(false) }
  var original by remember { mutableStateOf<Task?>(null) }
  var originalDraft by remember { mutableStateOf<TaskDraft?>(null) }
  var draft by remember { mutableStateOf(TaskDraft()) }
  var discardChanges by remember { mutableStateOf(false) }
  var archiving by remember { mutableStateOf<Task?>(null) }
  var createSubmitted by remember { mutableStateOf(false) }
  val pendingCreate=editor && original==null && createSubmitted && state.savedTaskId!=null
  val data=state.snapshot.data.takeIf { state.snapshot.online }
  val writable=state.snapshot.online && !state.busy && data?.date==LocalDate.now().toString()
  val day=data?.date
  val checklistDate=remember(day) {day?.let(LocalDate::parse)}
  val windowTaskIds=remember(data?.tasks) {data?.tasks.orEmpty().filter {it.completionWindow}.map {it.id}.toSet()}
  fun dueSubtitle(item: Occurrence)=item.relativeDueSubtitle(checkNotNull(checklistDate),item.taskId in windowTaskIds)
  val expanded=completedSection ?: remember(day) { mutableStateOf(false) }
  val todayView=remember(day) {TaskListViewState()}
  val allView=remember(day) {TaskListViewState()}
  val view=if(isToday) todayView else allView
  val query=view.query
  val search=remember(query) {TaskTitleSearch(query)}
  var matchesExpanded by remember(day,todayView.query.trim()) { mutableStateOf(true) }
  var focusSearch by remember {mutableStateOf(false)}
  val focusManager=LocalFocusManager.current
  val keyboardController=LocalSoftwareKeyboardController.current
  val grouped=remember(data) {data?.checklistGroups().orEmpty()}
  val done=remember(data) {data?.today.orEmpty().filter {it.completed}.sortedByDescending {item ->
   item.completedAt?.let {runCatching {Instant.parse(it)}.getOrNull()}
  }}
  val notices=completionNotices ?: remember(day) { CompletionNotices() }
  val latest=done.firstOrNull()
  val recent=latest?.takeUnless(notices::isDismissed)
  val showingNotice=isToday && !burndown && !editor && selectedId==null
  val noticeVisible by rememberUpdatedState(showingNotice)
  LaunchedEffect(recent?.let(notices::key)) {
   if(recent!=null) {
    snapshotFlow { noticeVisible }.first { it }
    delay(CompletionNoticeMillis)
    notices.dismiss(recent)
   }
  }
  val taskIds=remember(data) {data?.tasks.orEmpty().map {it.id}.toSet()}
  val currentOccurrenceIds=remember(data) {
   // Legacy history can omit a newer completed cycle. Only offer inline Undo when
   // the row is known to return: it cannot recur, opens today, or is in an active window.
   val current=data?.run {calendar ?: today.filter {it.isCurrentLegacyRow(date)}}.orEmpty()
   current.mapTo(hashSetOf()) {it.occurrenceId}
  }
  fun canAct(item: Occurrence)=data!=null && item.isOpenOn(data.date) && item.taskId in taskIds
  val searching=!search.isEmpty
  var checklistUndo by remember(day,page,query) {mutableStateOf<ChecklistUndo?>(null)}
  fun leaveSearchInput() {focusSearch=false;focusManager.clearFocus();keyboardController?.hide()}
  fun closeSearch() {leaveSearchInput();view.searchOpen=false;view.search("")}
  fun showPage(value: TaskListPage) {leaveSearchInput();if(value!=history.last()) history=history+value}
  fun previousPage() {leaveSearchInput();history=history.dropLast(1)}
  val task=data?.tasks?.find { it.id==selectedId }
  fun open(id: String, occurrence: String?=null) {leaveSearchInput();selectedId=id;occurrenceId=occurrence}
  fun edit(value: Task?) {
   if(value==null) actions.onFinishCreateEditor()
   createSubmitted=false
   original=value
   draft=value?.let { TaskDraft.fromTask(it,data?.supportsWeekdays==true) } ?: TaskDraft()
   originalDraft=draft.takeIf {value!=null}
   editor=true
  }
  fun closeEditor() {
   createSubmitted=false;editor=false;original=null;originalDraft=null;draft=TaskDraft();discardChanges=false
  }
  fun back() {
   if(state.busy) return
   if(!editor) { selectedId=null;occurrenceId=null;return }
   if(originalDraft!=null && draft!=originalDraft) discardChanges=true
   else { if(original==null) actions.onFinishCreateEditor();closeEditor() }
  }
  BackHandler(enabled=history.size>1 || editor || selectedId!=null || view.searchOpen || expanded.value) {
   if(editor || selectedId!=null) back()
   else if(shown==TaskListPage.TODAY && view.searchOpen) closeSearch()
   else if(history.size>1) previousPage()
   else if(view.searchOpen) closeSearch()
   else expanded.value=false
  }
  LaunchedEffect(data,pendingCreate,state.savedTaskId) {
   val expectedWindow=draft.completionWindow.takeIf {draft.canUseCompletionWindow}
   if(pendingCreate && data?.tasks?.any {it.id==state.savedTaskId && (expectedWindow==null || it.completionWindow==expectedWindow)}==true) {
    selectedId=state.savedTaskId;occurrenceId=null
    closeEditor()
    actions.onFinishCreateEditor()
   }
  }
  if(editor || selectedId!=null) {
   TaskPage(page.label,editor,editor && original==null,state.busy,writable && task!=null,state.refreshing,onBack=::back,
    onEdit={task?.let {edit(it)}},onArchive={archiving=task}) {
    if(editor) TaskEditor(original,draft,{draft=it},state.busy,writable && !pendingCreate && (original==null || task!=null),state.snapshot.error,pendingCreate,data?.supportsWeekdays,data?.supportsCompletionWindows==true,data?.supportsYearlyCompletionWindows==true,data?.date?.let(LocalDate::parse) ?: LocalDate.now(),calendarAvailable=data?.calendar!=null,onRefresh=actions.onRefresh,onDismiss=::back,onSave={ value ->
     val editingTask=original
     if(editingTask==null) createSubmitted=true
     actions.onSave(editingTask,value) {
      if(editingTask!=null) {occurrenceId=null;closeEditor()}
     }
    }) else TaskDetails(task,data,occurrenceId,writable,state.busy,state.snapshot.error,page,actions)
   }
   if(discardChanges) AlertDialog(onDismissRequest={discardChanges=false},title={Text("Discard changes?")},
    text={Text("The saved task will stay as it was.")},
    dismissButton={TextButton(onClick={discardChanges=false}) {Text("Keep editing")}},
    confirmButton={TextButton(onClick=::closeEditor,enabled=!state.busy) {Text("Discard")}})
  } else BoxWithConstraints(Modifier.fillMaxSize().imePadding()) {
  val activeListState=if(searching) view.results else view.list
  val pullState=rememberPullToRefreshState()
  val canRefresh=state.session!=null && !state.busy && !state.refreshing
  val appHeader: @Composable () -> Unit = {
    val compact=maxWidth<220.dp+130.dp*LocalDensity.current.fontScale
    val taskActions: @Composable () -> Unit = {
     TooltipAction("Add task",writable && !burndown) {leaveSearchInput();edit(null)}
     if(data!=null || burndown) IconButton(onClick={if(view.searchOpen) closeSearch() else {focusSearch=true;view.searchOpen=true}},
      enabled=!burndown,colors=IconButtonDefaults.iconButtonColors(contentColor=Mint)) {
      HeaderActionGlyph(if(view.searchOpen) "Close search" else "Open search")
     }
    }
    Column {
     Row(Modifier.fillMaxWidth().padding(start=if(compact) 8.dp else 12.dp,end=8.dp),verticalAlignment=Alignment.CenterVertically) {
      Icon(painterResource(R.drawable.ic_tasks),contentDescription=null,modifier=Modifier.size(40.dp),tint=Color.Unspecified)
      Box(Modifier.weight(1f)) {
       Row(Modifier.clip(RoundedCornerShape(8.dp))
         .clickable(role=Role.DropdownList,onClickLabel="Change view") {leaveSearchInput();viewMenu=true}
         .testTag("view-switcher").heightIn(min=48.dp).padding(horizontal=8.dp),
        verticalAlignment=Alignment.CenterVertically) {
        Text(shown.label,style=MaterialTheme.typography.titleLarge,fontSize=24.sp,
         fontWeight=FontWeight.SemiBold,maxLines=1,overflow=TextOverflow.Ellipsis,
         modifier=Modifier.weight(1f,fill=false))
        Canvas(Modifier.padding(start=8.dp).size(12.dp,6.dp)) {
         drawPath(Path().apply {
          moveTo(0f,0f);lineTo(size.width,0f);lineTo(size.width/2,size.height);close()
         },Mint)
        }
       }
       DropdownMenu(expanded=viewMenu,onDismissRequest={viewMenu=false}) {
        for(option in TaskListPage.entries) DropdownMenuItem(
         text={Text(option.label)},
         // The row's text already names the view, so the icon stays silent.
         leadingIcon={Box(Modifier.clearAndSetSemantics {}) {HeaderActionGlyph(option.label)}},
         onClick={viewMenu=false;showPage(option)},
         enabled=option==TaskListPage.TODAY || data!=null,
         colors=MenuDefaults.itemColors(leadingIconColor=Mint),
         modifier=Modifier.background(if(option==shown) Focus else Color.Transparent)
          .testTag("view-option-${option.label}").semantics {selected=option==shown})
       }
      }
      if(!compact) taskActions()
      IconButton(onClick=actions.onSettings,enabled=!state.busy) {
       Icon(painterResource(R.drawable.ic_settings_gear),contentDescription="Settings",tint=Mint)
      }
     }
     if(compact) Row(Modifier.fillMaxWidth().padding(end=8.dp),horizontalArrangement=Arrangement.End) {taskActions()}
    }
  }
  Scaffold(containerColor=Slate,contentWindowInsets=WindowInsets.safeDrawing) { padding ->
   Box(Modifier.fillMaxSize().padding(padding)) {
   Column(Modifier.fillMaxSize()) {
    appHeader()
    if(burndown) {
     BurndownPage(state, actions)
     return@Column
    }
    key(page) {AnimatedVisibility(visible=view.searchOpen && data!=null,enter=expandVertically(expandFrom=Alignment.Top),exit=shrinkVertically(shrinkTowards=Alignment.Top)) {
     val focus=remember {FocusRequester()}
     OutlinedTextField(query,view::search,label={Text("Find a task")},singleLine=true,shape=RoundedCornerShape(12.dp),
      modifier=Modifier.fillMaxWidth().padding(horizontal=16.dp).focusRequester(focus),trailingIcon={
       if(query.isNotEmpty()) IconButton(onClick={view.search("")},modifier=Modifier.semantics {contentDescription="Clear search"}) {Text("×",fontSize=24.sp)}
      })
     LaunchedEffect(focusSearch) {if(focusSearch) {focus.requestFocus();focusSearch=false}}
     }
    }
    if(state.busy && !state.refreshing) LinearProgressIndicator(Modifier.fillMaxWidth())
    if(!writable && !state.busy || state.snapshot.error!=null) Row(Modifier.fillMaxWidth().padding(horizontal=16.dp),verticalAlignment=Alignment.CenterVertically) {
     val message=state.snapshot.error ?: "Connection required"
     Text(if(state.session!=null) "$message\nPull down to retry." else message,color=Mint,modifier=Modifier.weight(1f))
     if(!isToday) TextButton(onClick=actions.onRefresh,enabled=!state.busy) {Text("Refresh")}
    }
    fun matching(items: List<Occurrence>)=items.mapNotNull {item ->
     val highlights=if(searching) search.match(item.title) else emptyList()
     highlights?.let {item to it}
    }
    val completedRows=remember(done,search,searching) {matching(done)}
    val waitingRows=remember(grouped,search,searching) {grouped.mapValues {(_,items) -> matching(items.filterNot {it.completed})}}
    val catalogRows=remember(data?.tasks,search,isToday) {
     if(isToday) emptyList() else data?.tasks.orEmpty()
      .sortedWith(compareBy<Task,String>(String.CASE_INSENSITIVE_ORDER) {it.title}.thenBy {it.id})
      .mapNotNull {item -> search.match(item.title)?.let {item to it}}
    }
    val undoFocus=remember {FocusRequester()}
    val inputMode=LocalInputModeManager.current
    LaunchedEffect(state.snapshot,state.busy) {
     val undo=checklistUndo ?: return@LaunchedEffect
     if(state.busy) return@LaunchedEffect
     if(state.snapshot.error!=null || data==null) {checklistUndo=null;return@LaunchedEffect}
     if(data===undo.source) return@LaunchedEffect
     // Reuse the list's exact visible order, not the task's position in the server payload.
     var index=0
     val destination=DueGroup.entries.firstNotNullOfOrNull {group ->
      val rows=waitingRows[group] ?: return@firstNotNullOfOrNull null
      if(searching && rows.isEmpty()) return@firstNotNullOfOrNull null
      val offset=rows.indexOfFirst {it.first.occurrenceId==undo.occurrenceId}
      if(offset>=0) index+1+offset else {index+=1+rows.size;null}
     }
     if(destination!=null) {
      withFrameNanos {}
      val layout=activeListState.layoutInfo
      val row=layout.visibleItemsInfo.find {it.key==undo.occurrenceId}
      if(row==null || row.offset<layout.viewportStartOffset || row.offset+row.size>layout.viewportEndOffset) {
       activeListState.animateScrollToItem(destination)
      }
      if(undo.keyboard) undoFocus.requestFocus()
     }
     checklistUndo=null
    }
    val pullModifier=Modifier.pullToRefresh(state.refreshing,pullState,enabled=canRefresh,onRefresh=actions.onRefresh)
     .semantics {if(canRefresh) customActions=listOf(CustomAccessibilityAction("Refresh tasks") {actions.onRefresh();true})}
    Box(Modifier.weight(1f).fillMaxWidth().then(pullModifier)) {
    LazyColumn(Modifier.fillMaxSize(),state=activeListState,
     contentPadding=PaddingValues(horizontal=16.dp,vertical=6.dp)) {
    if(data!=null) when(page) {
     TaskListPage.TODAY -> {
      if(if(searching) waitingRows.values.all {it.isEmpty()} && completedRows.isEmpty() else grouped.isEmpty()) item {
       Text(if(searching) "No tasks match your search" else "Nothing due today",color=Muted)
      }
      for(group in DueGroup.entries) {
       val all=grouped[group] ?: continue
       val rows=waitingRows[group].orEmpty()
       if(searching && rows.isEmpty()) continue
       item(key="due-group:${group.name}") {
        val deadlines=remember(all,group,windowTaskIds) {
         if(group.paceTag==null) emptyList() else all.filterNot {it.completed}.mapNotNull {it.calendarDueDate(it.taskId in windowTaskIds)}
        }
        DueGroupHeader(group.heading(checkNotNull(checklistDate)),all.count {it.completed},all.size,paceDate=data.date,paceGroup=group,deadlines=deadlines,paceClock=paceClock)
       }
       items(rows,key={it.first.occurrenceId}) {(item,highlights) ->
        val checkbox=if(checklistUndo?.let {it.occurrenceId==item.occurrenceId && it.keyboard}==true) Modifier.focusRequester(undoFocus) else Modifier
        ChecklistRow(item,highlights,dueSubtitle(item),writable && canAct(item),actions,modifier=Modifier.animateItem(),checkboxModifier=checkbox) {open(item.taskId,item.occurrenceId)}
       }
      }
      if(completedRows.isNotEmpty()) {
       val isOpen=if(searching) matchesExpanded else expanded.value
       item(key="completed-group") {
        DueGroupHeader("Completed today",done.size,done.size,isOpen) {
         if(searching) matchesExpanded=!isOpen else expanded.value=!isOpen
        }
       }
       if(isOpen) items(completedRows,key={it.first.occurrenceId}) {(item,highlights) ->
        val undo: (()->Unit)?=if(canAct(item) && item.occurrenceId in currentOccurrenceIds) {{
         checklistUndo=ChecklistUndo(item.occurrenceId,data,inputMode.inputMode==InputMode.Keyboard)
         actions.onUndo(item)
        }} else null
        ChecklistRow(item,highlights,dueSubtitle(item),writable,actions,modifier=Modifier.animateItem(),onUndo=undo) {open(item.taskId,item.occurrenceId)}
       }
       item(key="completed-padding") {Spacer(Modifier.height(12.dp))}
      }
     }
     TaskListPage.ALL -> {
      val rows=catalogRows
      item(key="catalog-heading") {
       Row(Modifier.fillMaxWidth().padding(bottom=8.dp),verticalAlignment=Alignment.CenterVertically) {
        val noun=if(searching) (if(rows.size==1) "match" else "matches") else (if(rows.size==1) "task" else "tasks")
        Text("${rows.size} $noun",color=Muted,style=MaterialTheme.typography.bodySmall)
       }
      }
      if(rows.isEmpty()) item {Text(if(searching) "No tasks match your search" else "No tasks yet",color=Muted)}
      items(rows,key={"catalog:${it.first.id}"}) {(item,highlights) ->
       val label=savedScheduleLabel(item,data.supportsWeekdays)
       val date=if(item.repeat=="once") "Due" else "Starts"
       TaskRow(item.title,highlights,"$label · $date ${item.startDate}") {open(item.id)}
      }
     }
     TaskListPage.BURNDOWN -> Unit // Returned above.
    }
    }
    PullToRefreshDefaults.Indicator(state=pullState,isRefreshing=state.refreshing,
     modifier=Modifier.align(Alignment.TopCenter).semantics {if(state.refreshing) contentDescription="Refreshing tasks"},
     containerColor=Panel,color=Mint)
    }
   }
   AnimatedVisibility(visible=recent!=null && showingNotice,modifier=Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal=16.dp,vertical=8.dp),
    enter=EnterTransition.None,exit=fadeOut(tween(200))) {
    latest?.let { item ->
     RecentCompletion(item,canAct(item),writable && recent!=null,{if(recent!=null) actions.onUndo(item)},{notices.dismiss(item)})
    }
   }
   }
  }
  }
  archiving?.let { value ->
   val archiveError=state.snapshot.error ?: when {
    data==null -> null
    task?.id!=value.id -> "This task is no longer available to archive."
    task.title!=value.title -> "The task was renamed. Cancel and confirm its current title to archive it."
    else -> null
   }
   AlertDialog(onDismissRequest={if(!state.busy) archiving=null},title={Text("Archive task?")},text={Column {Text("“${value.title}” will leave your active lists. Completion history is retained.");archiveError?.let {Text(it,color=MaterialTheme.colorScheme.error)}}},
    confirmButton={TextButton(onClick={actions.onArchive(value) {archiving=null;selectedId=null}},enabled=writable && task?.id==value.id && task.title==value.title) {Text("Archive")}},
    dismissButton={TextButton(onClick={archiving=null},enabled=!state.busy) {Text("Cancel")}})
  }
 }
}

@Composable private fun TaskRow(title: String, highlights: List<IntRange>, metadata: String, onOpen: ()->Unit) {
 Column {
  Row(Modifier.fillMaxWidth().clickable(role=Role.Button,onClick=onOpen).padding(vertical=10.dp),verticalAlignment=Alignment.CenterVertically) {
   Column(Modifier.weight(1f)) {
    TaskTitle(title,highlights)
    Text(metadata,style=MaterialTheme.typography.bodySmall,color=Muted)
   }
   Text("›",color=Mint,fontSize=24.sp,modifier=Modifier.padding(start=12.dp,end=4.dp).clearAndSetSemantics {})
  }
  HorizontalDivider(color=ChecklistTrack)
 }
}
@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun TooltipAction(label: String, enabled: Boolean, modifier: Modifier=Modifier, onClick: ()->Unit) {
 TooltipBox(positionProvider=TooltipDefaults.rememberPlainTooltipPositionProvider(),
  tooltip={PlainTooltip {Text(label)}},state=rememberTooltipState()) {
  IconButton(onClick=onClick,enabled=enabled,modifier=modifier,
   colors=IconButtonDefaults.iconButtonColors(contentColor=Mint,containerColor=Color.Transparent)) {HeaderActionGlyph(label)}
 }
}
@Composable private fun HeaderActionGlyph(label: String) {
 val color=LocalContentColor.current
 Canvas(Modifier.size(24.dp).semantics {contentDescription=label}) {
  fun point(x: Float,y: Float)=Offset(size.width*x,size.height*y)
  fun line(x: Float,y: Float,x2: Float,y2: Float)=drawLine(color,point(x,y),point(x2,y2),2.dp.toPx())
  when(label) {
   "Today" -> {
    for(y in listOf(.24f,.5f)) {line(.14f,y,.21f,y+.07f);line(.21f,y+.07f,.34f,y-.08f)}
    for(y in listOf(.24f,.5f,.76f)) line(.48f,y,.84f,y)
   }
   "Add task" -> {line(.5f,.2f,.5f,.8f);line(.2f,.5f,.8f,.5f)}
   "All tasks" -> for(y in listOf(.24f,.5f,.76f)) {drawCircle(color,1.2.dp.toPx(),point(.2f,y));line(.36f,y,.84f,y)}
   "Burndown" -> {
    line(.16f,.17f,.16f,.82f);line(.16f,.82f,.84f,.82f)
    line(.30f,.30f,.44f,.30f);line(.44f,.30f,.55f,.56f);line(.55f,.56f,.70f,.56f);line(.70f,.56f,.84f,.70f)
   }
   "Edit task" -> {
    val outline=listOf(point(.16f,.84f),point(.23f,.61f),point(.66f,.18f),point(.82f,.34f),point(.39f,.77f),point(.16f,.84f))
    outline.zipWithNext {a,b -> drawLine(color,a,b,1.7.dp.toPx(),cap=StrokeCap.Round)}
    line(.55f,.29f,.71f,.45f)
   }
   "Close search" -> {line(.25f,.25f,.75f,.75f);line(.75f,.25f,.25f,.75f)}
   else -> {drawCircle(color,size.minDimension*.25f,point(.44f,.44f),style=Stroke(2.dp.toPx()));line(.63f,.63f,.82f,.82f)}
  }
 }
}
@Composable private fun rememberDeadlinePace(date: String, hourly: Boolean, deadlines: List<LocalDate>, clock: DueTodayClock): State<DeadlinePace?> {
 val lifecycle=LocalLifecycleOwner.current.lifecycle
 val context=LocalContext.current.applicationContext
 val changes=clock.changes ?: remember(context) {deviceClockChanges(context)}
 fun reading()=clock.now().takeIf {it.toLocalDate().toString()==date}?.let {
  deadlinePaceAt(it,deadlines,hourly)
 }
 return key(date,hourly,deadlines,clock) {
  val initial=remember {reading()}
  produceState(initial,lifecycle) {
   lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
    changes.collectLatest {
     while(true) {
      val pace=reading()
      value=pace
      if(pace==null) break // The next day gets its own task counts and clock.
      clock.waitForTick(pace.waitMillis)
     }
    }
   }
  }
 }
}

internal fun deviceClockChanges(context: Context): Flow<Unit> = callbackFlow {
 val receiver=object : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {trySend(Unit)}
 }
 val filter=IntentFilter(Intent.ACTION_TIME_CHANGED).apply {addAction(Intent.ACTION_TIMEZONE_CHANGED)}
 ContextCompat.registerReceiver(context,receiver,filter,ContextCompat.RECEIVER_NOT_EXPORTED)
 trySend(Unit)
 awaitClose {context.unregisterReceiver(receiver)}
}

@Composable private fun DueGroupHeader(label: String, completed: Int, total: Int, expanded: Boolean=false, paceDate: String?=null, paceGroup: DueGroup?=null, deadlines: List<LocalDate> = emptyList(), paceClock: DueTodayClock=SystemDueTodayClock, onToggle: (()->Unit)?=null) {
 val hourly=paceGroup==DueGroup.TODAY
 val tag=paceGroup?.paceTag
 val pace=if(paceDate!=null && tag!=null && (deadlines.isNotEmpty() || completed==total)) rememberDeadlinePace(paceDate,hourly,deadlines,paceClock) else null
 Column(if(tag!=null) Modifier.testTag("$tag-group") else Modifier) {
  val disclosure=if(onToggle==null) Modifier else Modifier.clickable(role=Role.Button,onClickLabel=if(expanded) "Collapse $label" else "Expand $label",onClick=onToggle)
   .semantics {stateDescription=if(expanded) "Expanded" else "Collapsed"}
  Row(Modifier.fillMaxWidth().then(disclosure).heightIn(min=48.dp).padding(horizontal=4.dp),
   verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
   Row(Modifier.weight(1f),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
    Text(label,style=MaterialTheme.typography.labelLarge,modifier=Modifier.weight(1f,fill=false))
    Surface(shape=RoundedCornerShape(18.dp),color=Color(0xFF38494F)) {
     Text(if(onToggle==null) "$completed / $total" else completed.toString(),style=MaterialTheme.typography.labelMedium,modifier=Modifier.padding(horizontal=8.dp,vertical=1.dp))
    }
   }
   if(onToggle!=null) {
    Canvas(Modifier.size(18.dp)) {
     val edge=if(expanded) .65f else .35f
     val tip=1f-edge
     drawLine(Muted,Offset(size.width*.22f,size.height*edge),Offset(size.width*.5f,size.height*tip),2.dp.toPx())
     drawLine(Muted,Offset(size.width*.5f,size.height*tip),Offset(size.width*.78f,size.height*edge),2.dp.toPx())
    }
   }
   if(pace!=null) DeadlinePaceLabel(pace,hourly,Modifier.widthIn(max=112.dp))
  }
  ChecklistProgress(completed,total,if(tag==null) Modifier else Modifier.padding(vertical=5.dp).testTag(tag))
 }
}

private fun deadlinePaceColor(rate: Long,hourly: Boolean): Color = when {
 rate<=(if(hourly) 1L else 2L) -> Mint
 rate<=(if(hourly) 2L else 4L) -> PaceYellow
 else -> BehindRed
}

@Composable private fun DeadlinePaceLabel(pace: State<DeadlinePace?>, hourly: Boolean, modifier: Modifier) {
 val rate by remember(pace) {derivedStateOf(structuralEqualityPolicy()) {pace.value?.roundedRate}}
 val value=rate ?: return
 val unit=if(hourly) "hr" else "day"
 Text(when(value) {
  0L -> "All done"
  1L -> "1 task/$unit"
  else -> "$value tasks/$unit"
 },color=deadlinePaceColor(value,hourly),style=MaterialTheme.typography.labelMedium,textAlign=TextAlign.End,
  modifier=modifier.semantics {liveRegion=LiveRegionMode.Polite})
}

@Composable private fun ChecklistProgress(completed: Int,total: Int,modifier: Modifier=Modifier) {
 val fraction=if(total>0) completed.toFloat()/total else 0f
 Canvas(modifier.fillMaxWidth().height(6.dp).progressSemantics(fraction)) {
  drawRoundRect(ChecklistTrack,cornerRadius=CornerRadius(size.height/2))
  val fill=size.width*fraction
  if(fill>0f) drawRoundRect(Mint,topLeft=Offset(if(layoutDirection==LayoutDirection.Rtl) size.width-fill else 0f,0f),
   size=Size(fill,size.height),cornerRadius=CornerRadius(minOf(fill,size.height)/2))
 }
}

private fun shortChecklistDate(value: String) = runCatching {LocalDate.parse(value).format(ChecklistDateFormat)}.getOrDefault(value)

private fun Occurrence.relativeDueSubtitle(snapshotDate: LocalDate, completionWindow: Boolean): String {
 val due=runCatching {calendarDueDate(completionWindow)}.getOrNull() ?: return "No due date"
 val days=due.toEpochDay()-snapshotDate.toEpochDay()
 val relative=when {
  days==0L -> "today"
  days==1L -> "in 1 day"
  days == -1L -> "1 day ago"
  days>0L -> "in $days days"
  else -> "${-days} days ago"
 }
 return "Due $relative - ${due.format(ChecklistDateFormat)}"
}

@Composable private fun ChecklistRow(item: Occurrence, highlights: List<IntRange>, dueText: String, enabled: Boolean, actions: Actions, modifier: Modifier=Modifier, checkboxModifier: Modifier=Modifier, onUndo: (()->Unit)?=null, onOpen: ()->Unit) {
 Column(modifier) {
  Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
   if(item.completed && onUndo!=null) Checkbox(true,{onUndo()},enabled=enabled,modifier=Modifier.semantics {contentDescription="Undo completion of ${item.title}"})
   else if(item.completed) Box(Modifier.size(48.dp),contentAlignment=Alignment.Center) {
    Checkbox(true,null,modifier=Modifier.clearAndSetSemantics {})
   } else Checkbox(false,{actions.onComplete(item)},enabled=enabled,modifier=checkboxModifier.semantics {contentDescription="Mark ${item.title} done"})
   Column(Modifier.weight(1f).clickable(role=Role.Button,onClick=onOpen).heightIn(min=56.dp).padding(vertical=7.dp),verticalArrangement=Arrangement.Center) {
    TaskTitle(item.title,highlights)
    Text(dueText,style=MaterialTheme.typography.bodySmall,color=Muted)
   }
  }
  HorizontalDivider(color=Color(0xFF3B4B50))
 }
}
@Composable private fun TaskTitle(title: String, highlights: List<IntRange>) {
 val highlightStyle=SpanStyle(color=MaterialTheme.colorScheme.onPrimary,background=MaterialTheme.colorScheme.primary)
 val marked=remember(title,highlights,highlightStyle) {
  buildAnnotatedString {append(title);highlights.forEach {addStyle(highlightStyle,it.first,it.last+1)}}
 }
 Text(marked,style=MaterialTheme.typography.titleLarge)
}

@Composable private fun RecentCompletion(item: Occurrence, canUndo: Boolean, writable: Boolean, onUndo: ()->Unit, onDismiss: ()->Unit) {
 Surface(color=Focus,shape=RoundedCornerShape(8.dp),shadowElevation=6.dp) {
  Row(Modifier.fillMaxWidth().padding(start=10.dp,end=4.dp),verticalAlignment=Alignment.CenterVertically) {
   Text("Done: ${item.title}",style=MaterialTheme.typography.bodySmall,maxLines=2,overflow=TextOverflow.Ellipsis,modifier=Modifier.weight(1f).padding(vertical=6.dp).semantics { liveRegion=LiveRegionMode.Polite })
   if(canUndo) TextButton(onClick=onUndo,enabled=writable) {Text("Undo")}
   IconButton(onClick=onDismiss,modifier=Modifier.semantics { contentDescription="Dismiss completion notification" }) {Text("×",fontSize=24.sp,color=Mint)}
  }
 }
}

@Composable private fun TaskPage(origin: String, editing: Boolean, creating: Boolean, busy: Boolean, canEdit: Boolean, refreshing: Boolean, onBack: ()->Unit, onEdit: ()->Unit, onArchive: ()->Unit, content: @Composable ()->Unit) {
 var menuOpen by remember {mutableStateOf(false)}
 var restorePencilFocus by remember {mutableStateOf(false)}
 val pencilFocus=remember {FocusRequester()}
 val keyboard=LocalInputModeManager.current.inputMode==InputMode.Keyboard
 LaunchedEffect(editing,canEdit) {
  if(!editing && canEdit && restorePencilFocus) {
   restorePencilFocus=false
   if(keyboard) pencilFocus.requestFocus()
  }
 }
 Surface(Modifier.fillMaxSize().safeDrawingPadding().imePadding(),color=Slate) {
  Column {
   Row(Modifier.fillMaxWidth().padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically) {
    val colors=IconButtonDefaults.iconButtonColors(contentColor=Mint)
    IconButton(onClick=onBack,enabled=!busy,modifier=Modifier.semantics {contentDescription=if(editing) "Cancel editing" else "Back to $origin"},colors=colors) {
     Text("←",modifier=Modifier.clearAndSetSemantics {},fontSize=24.sp)
    }
    Text(if(creating) "New task" else "Task details",style=MaterialTheme.typography.titleLarge,modifier=Modifier.weight(1f))
    if(!editing) {
     IconButton(onClick={restorePencilFocus=true;onEdit()},enabled=canEdit,modifier=Modifier.focusRequester(pencilFocus),colors=colors) {HeaderActionGlyph("Edit task")}
     Box {
      IconButton(onClick={menuOpen=true},enabled=canEdit,modifier=Modifier.semantics {contentDescription="Task actions"},colors=colors) {
       Text("⋮",modifier=Modifier.clearAndSetSemantics {},fontSize=22.sp)
      }
      DropdownMenu(expanded=menuOpen && canEdit,onDismissRequest={menuOpen=false}) {
       DropdownMenuItem(text={Text("Archive task")},onClick={menuOpen=false;onArchive()})
      }
     }
    }
   }
   HorizontalDivider(color=ChecklistTrack)
   Box {
    content()
    if(refreshing) LinearProgressIndicator(Modifier.align(Alignment.TopCenter).fillMaxWidth().semantics {contentDescription="Refreshing tasks"})
   }
  }
 }
}

@Composable private fun TaskDetails(task: Task?, data: DayState?, selectedOccurrence: String?, writable: Boolean, busy: Boolean, error: String?, origin: TaskListPage, actions: Actions) {
 var historyOpen by remember(task?.id) {mutableStateOf(false)}
 Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),verticalArrangement=Arrangement.spacedBy(14.dp)) {
  if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
  if(task==null) Text(error ?: "Task is no longer available. Refresh to reconnect.") else {
   val savedSchedule=TaskDraft.fromTask(task,data?.supportsWeekdays==true)
   Text(task.title,style=MaterialTheme.typography.headlineLarge)
   Text("Schedule",style=MaterialTheme.typography.titleLarge)
   Surface(color=Panel,shape=RoundedCornerShape(12.dp)) {
    Column(Modifier.fillMaxWidth().padding(14.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
     Text(savedScheduleLabel(task,data?.supportsWeekdays==true),color=Mint)
     Text("Starts ${task.startDate}",color=Muted,style=MaterialTheme.typography.bodySmall)
    }
   }
   val occurrence=data?.let {if(origin==TaskListPage.ALL) it.catalogOccurrence(task) else it.detailsOccurrence(task.id,selectedOccurrence)}
   if(data!=null && occurrence!=null) {
    val opens=LocalDate.parse(occurrence.dueDate)
    val reset=occurrence.deadline?.let(LocalDate::parse)
    val window=task.completionWindow || reset!=null
    // The server's upcoming list is bounded. A historical occurrence may predate the saved schedule.
    val next=if(window) reset else savedSchedule.schedulePreview(opens,data.calendar!=null)?.takeIf {it.opens==opens}?.next
    val placement=when {
     occurrence.completed -> "Completed"
     occurrence.dueDate>data.date -> "Upcoming"
     !occurrence.isOpenOn(data.date) -> "Window expired"
     occurrence.overdue -> "Overdue"
     window -> "Open window"
     else -> "Due today"
    }
    SchedulePreviewCard(SchedulePreview(opens,if(window) reset?.minusDays(1) else opens,next,placement,window),"This occurrence",confirmed=true)
   }
   HorizontalDivider(color=ChecklistTrack)
   Row(Modifier.fillMaxWidth().clickable {historyOpen=!historyOpen}.semantics {stateDescription=if(historyOpen) "Expanded" else "Collapsed"}.heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically) {
    Text("History",style=MaterialTheme.typography.titleLarge,modifier=Modifier.weight(1f))
    Text(if(historyOpen) "⌃" else "⌄",color=Mint,modifier=Modifier.clearAndSetSemantics {})
   }
   if(historyOpen) {
    if(task.createdAt.isNotBlank()) Text("Created ${task.createdAt}",style=MaterialTheme.typography.bodySmall,color=Muted)
    val available=data?.today.orEmpty().filter {it.taskId==task.id && it.completed}
    available.forEach {Text("Completed ${it.completedAt ?: "occurrence due ${it.dueDate}"}",style=MaterialTheme.typography.bodySmall)}
    Text("Only history available in the current server snapshot is shown. Full completion history is not available here.",style=MaterialTheme.typography.bodySmall,color=Muted)
   }
   error?.let {Text(it,color=MaterialTheme.colorScheme.error)}
   // Calendar can show a completed window that is no longer actionable from Today.
   val actionable=data?.today?.find {it.taskId==task.id && it.occurrenceId==occurrence?.occurrenceId && it.isOpenOn(data.date)}
   if(actionable!=null) {
    if(actionable.completed) OutlinedButton(onClick={actions.onUndo(actionable)},enabled=writable) {Text("Undo completion")}
    else Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End) {Button(onClick={actions.onComplete(actionable)},enabled=writable) {Text("Mark done")} }
   }
  }
  if(!writable) TextButton(onClick=actions.onRefresh,enabled=!busy) {Text("Refresh")}
 }
}

@Composable private fun TaskEditor(task: Task?, draft: TaskDraft, update: (TaskDraft)->Unit, busy: Boolean, writable: Boolean, networkError: String?, pendingCreate: Boolean, supportsWeekdays: Boolean?, supportsCompletionWindows: Boolean, supportsYearly: Boolean, today: LocalDate, calendarAvailable: Boolean, onRefresh: ()->Unit, onDismiss: ()->Unit, onSave: (TaskDraft)->Unit) {
 var submitted by remember {mutableStateOf(false)}
 val fieldsEnabled=!busy && !pendingCreate
 val window=draft.canUseCompletionWindow && draft.completionWindow==true
 val error=draft.error(supportsWeekdays==true,supportsCompletionWindows,supportsYearly)
 val preview=remember(draft,today,calendarAvailable) {draft.schedulePreview(today,calendarAvailable)}
 val context=LocalContext.current
 val nameFocus=remember {FocusRequester()}
 val keyboard=LocalInputModeManager.current.inputMode==InputMode.Keyboard
 LaunchedEffect(Unit) {if(task!=null && keyboard) nameFocus.requestFocus()}
 val fields: @Composable ()->Unit = {
  OutlinedTextField(draft.title,{update(draft.copy(title=it.take(200)))},label={Text("Task name")},modifier=Modifier.fillMaxWidth().focusRequester(nameFocus),enabled=fieldsEnabled,singleLine=true)
  Text("Schedule",style=MaterialTheme.typography.titleLarge)
  ChoiceField("Repeat",schedule(draft.repeat,1),listOf("once","daily","weekly","monthly","yearly").map {it to schedule(it,1)},fieldsEnabled) {
   update(draft.copy(repeat=it,interval=if(it=="once") "1" else draft.interval,
    completionWindow=if(it=="yearly" && draft.repeat!="yearly" && draft.completionWindow==true)
     false.takeIf {supportsCompletionWindows} else draft.completionWindow))
  }
  if(draft.repeat!="once") OutlinedTextField(draft.interval,{update(draft.copy(interval=it))},label={Text("Repeat interval (1–365)")},keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number),modifier=Modifier.fillMaxWidth(),enabled=fieldsEnabled,singleLine=true)
  Row(verticalAlignment=Alignment.CenterVertically) {
   OutlinedTextField(draft.startDate,{update(draft.copy(startDate=it))},label={Text("First scheduled date (YYYY-MM-DD)")},keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Ascii),modifier=Modifier.weight(1f),enabled=fieldsEnabled,singleLine=true)
   TextButton(enabled=fieldsEnabled,onClick={
    val initial=draft.date ?: today
    android.app.DatePickerDialog(context,{_,year,month,day -> update(draft.copy(startDate=LocalDate.of(year,month+1,day).toString()))},initial.year,initial.monthValue-1,initial.dayOfMonth).show()
   }) {Text("Pick date")}
  }
  if(draft.repeat=="weekly") {
   val chosen=draft.selectedWeekdays
   WeekStrip(chosen,fieldsEnabled && supportsWeekdays==true,window) {day,checked ->
    update(draft.copy(weekdays=if(checked) chosen+day else chosen-day))
   }
   if(supportsWeekdays==false) Text("This server repeats on the start date’s weekday. Update the server to choose other days.",style=MaterialTheme.typography.bodySmall,color=Muted)
  }
  val canSelectWindow=draft.canUseCompletionWindow && supportsCompletionWindows && (draft.repeat!="yearly" || supportsYearly)
  Text("When can I finish it?",style=MaterialTheme.typography.titleLarge)
  Column(Modifier.selectableGroup(),verticalArrangement=Arrangement.spacedBy(6.dp)) {
   DeadlineOption("Due that day","Finish by the end of the scheduled day.",!window,fieldsEnabled) {
    update(draft.copy(completionWindow=if(supportsCompletionWindows && draft.canUseCompletionWindow) false else null))
   }
   DeadlineOption("Any time before it repeats","Start on the scheduled day. Finish by the end of the day before the next repeat.",window,fieldsEnabled && canSelectWindow) {
    update(draft.copy(completionWindow=true))
   }
  }
  if(!canSelectWindow) Text(if(draft.repeat=="once") "Completion windows require a repeating task." else "Update your Tasks server to use a completion window for this schedule.",style=MaterialTheme.typography.bodySmall,color=Muted)
  if(draft.repeat=="weekly") {
   val days=draft.selectedWeekdays.sorted()
   val interval=draft.interval.toIntOrNull()?.takeIf {it in 1..365}
   val summary=when {
    interval==null -> "Enter an interval from 1 to 365"
    days.isEmpty() -> "No weekdays selected"
    else -> schedule("weekly",interval)+" on "+days.joinToString(", ") {Weekdays[it-1].take(3)}
   }
   val dates=draft.weeklyPreview(if(task==null) null else LocalDate.now())
   Surface(color=Panel,shape=RoundedCornerShape(8.dp)) {
    Column(Modifier.fillMaxWidth().padding(12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
     Text(summary,color=Mint)
     if(dates.isNotEmpty()) Text("${if(task==null) "First" else "Next"} ${dates.size}${if(window) " window starts" else ""}: "+dates.joinToString(" · ") {it.format(PreviewDateFormat)},style=MaterialTheme.typography.bodySmall,color=Muted)
    }
   }
  }
  if(task!=null) Text("Changes apply to the entire task schedule, not just this occurrence. Previous completions are retained.",style=MaterialTheme.typography.bodySmall,color=Muted)
  SchedulePreviewCard(preview,"What’ll happen")
 }
 Column(Modifier.fillMaxSize()) {
  Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(20.dp),verticalArrangement=Arrangement.spacedBy(14.dp)) {fields()}
  HorizontalDivider(color=ChecklistTrack)
  Column(Modifier.fillMaxWidth().padding(horizontal=20.dp,vertical=6.dp)) {
   val connectionMessage=when {
    pendingCreate -> "Created task is not available. Retry refresh or return to the list."
    networkError!=null -> networkError
    !writable && !busy -> "Connection required. Your unsaved changes stay here until you leave."
    else -> null
   }
   if(connectionMessage!=null) Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
    Text(connectionMessage,color=if(networkError!=null) MaterialTheme.colorScheme.error else Mint,style=MaterialTheme.typography.bodySmall,modifier=Modifier.weight(1f).semantics {liveRegion=LiveRegionMode.Polite})
    TextButton(onClick=onRefresh,enabled=!busy) {Text("Refresh")}
   } else if(submitted) error?.let {Text(it,color=MaterialTheme.colorScheme.error,modifier=Modifier.semantics {liveRegion=LiveRegionMode.Polite})}
   if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
   Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp,Alignment.End),verticalAlignment=Alignment.CenterVertically) {
    TextButton(onClick=onDismiss,enabled=!busy) {Text("Cancel")}
    Button(onClick={submitted=true;if(error==null) onSave(draft)},enabled=writable) {Text(if(task==null) "Add task" else "Save changes")}
   }
  }
 }
}
@Composable private fun DeadlineOption(title: String, detail: String, selected: Boolean, enabled: Boolean, choose: ()->Unit) {
 Surface(color=if(selected) Mint.copy(alpha=.12f) else Panel,shape=RoundedCornerShape(12.dp),border=androidx.compose.foundation.BorderStroke(1.dp,if(selected) Mint else MaterialTheme.colorScheme.outline)) {
  Row(Modifier.fillMaxWidth().selectable(selected,enabled,Role.RadioButton,onClick={if(!selected) choose()}).padding(12.dp),horizontalArrangement=Arrangement.spacedBy(10.dp),verticalAlignment=Alignment.CenterVertically) {
   RadioButton(selected,onClick=null,enabled=enabled)
   Column {
    Text(title,color=if(enabled) MaterialTheme.colorScheme.onSurface else Muted)
    Text(detail,style=MaterialTheme.typography.bodySmall,color=Muted)
   }
  }
 }
}

@Composable private fun SchedulePreviewCard(preview: SchedulePreview?, title: String, confirmed: Boolean=false) {
 val format=remember {DateTimeFormatter.ofPattern("MMM d, uuuu",Locale.US)}
 Surface(color=Panel,shape=RoundedCornerShape(12.dp),border=androidx.compose.foundation.BorderStroke(1.dp,Mint.copy(alpha=.5f))) {
  Column(Modifier.fillMaxWidth().padding(14.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
   Text(title,style=MaterialTheme.typography.titleMedium,color=Mint)
   if(preview==null) Text("Enter a valid date and repeat schedule to see what happens.",color=Muted)
   else {
    val milestones: @Composable (Modifier)->Unit = {pointWidth ->
     PreviewPoint(if(preview.window) "Opens" else "Starts",preview.opens.format(format),pointWidth)
     PreviewPoint("Finish by",preview.finishBy?.format(format) ?: "No scheduled cutoff",pointWidth,if(preview.finishBy!=null) "End of day" else null)
     PreviewPoint(if(preview.window) "Resets" else "Next occurrence",preview.next?.format(format) ?: if(confirmed) "—" else "None scheduled",pointWidth)
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
     if(maxWidth<245.dp*LocalDensity.current.fontScale) {
      Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {milestones(Modifier.fillMaxWidth())}
     } else Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
      milestones(Modifier.weight(1f))
     }
    }
    Surface(color=Slate,shape=RoundedCornerShape(8.dp),modifier=Modifier.fillMaxWidth()) {
     Column(Modifier.padding(10.dp),verticalArrangement=Arrangement.spacedBy(2.dp)) {
      Text(preview.placement,style=MaterialTheme.typography.titleSmall,color=if(preview.placement=="Overdue") PaceYellow else Mint)
      if(!confirmed) Text(when {
       preview.window && preview.next!=null -> "If missed, this occurrence expires at reset. It does not carry over as overdue."
       preview.window -> "This window stays open until completed."
       preview.next!=null -> "If missed, it stays in Overdue until done or the next occurrence starts."
       else -> "If missed, it stays in Overdue until done or rescheduled."
      },style=MaterialTheme.typography.bodySmall,color=Muted)
     }
    }
   }
  }
 }
}

@Composable private fun PreviewPoint(label: String, value: String, modifier: Modifier, detail: String?=null) {
 Column(modifier.clearAndSetSemantics {contentDescription=listOfNotNull(label,value,detail).joinToString(", ")},verticalArrangement=Arrangement.spacedBy(3.dp)) {
  HorizontalDivider(thickness=2.dp,color=Mint.copy(alpha=.65f))
  Text(label,style=MaterialTheme.typography.labelMedium,color=Muted)
  Text(value,style=MaterialTheme.typography.bodySmall,fontWeight=FontWeight.SemiBold)
  detail?.let {Text(it,style=MaterialTheme.typography.labelMedium,color=Muted)}
 }
}

@Composable private fun WeekStrip(selected: Set<Int>, enabled: Boolean, window: Boolean, onToggle: (Int,Boolean)->Unit) {
 val border=MaterialTheme.colorScheme.outline
 Column(verticalArrangement=Arrangement.spacedBy(4.dp)) {
  Text(if(window) "Reset on" else "Repeat on",style=MaterialTheme.typography.bodySmall,color=Muted)
  Surface(shape=RoundedCornerShape(8.dp),color=Panel,border=androidx.compose.foundation.BorderStroke(1.dp,border)) {
   BoxWithConstraints(Modifier.fillMaxWidth()) {
    val compact=maxWidth<(360f*LocalDensity.current.fontScale).dp
    Row(Modifier.fillMaxWidth()) {
     Weekdays.forEachIndexed { index, name ->
      val day=index+1
      val checked=day in selected
      Column(Modifier.weight(1f).heightIn(min=50.dp)
       .background(if(checked) Focus else Panel)
       .drawBehind { if(index>0) drawLine(border,Offset(0f,0f),Offset(0f,size.height),1.dp.toPx()) }
       .toggleable(value=checked,enabled=enabled,role=Role.Checkbox,onValueChange={onToggle(day,it)})
       .semantics { contentDescription=name }
       .padding(vertical=6.dp),
       horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(3.dp,Alignment.CenterVertically)) {
       Text(if(compact) CompactWeekdays[index] else name.take(3),modifier=Modifier.clearAndSetSemantics {},
        style=MaterialTheme.typography.bodySmall,fontWeight=FontWeight.SemiBold,maxLines=1,color=if(checked) Mint else Muted)
       Canvas(Modifier.size(14.dp)) {
        if(checked) {
         drawCircle(Mint)
         drawLine(Focus,Offset(size.width*.27f,size.height*.52f),Offset(size.width*.43f,size.height*.67f),1.5.dp.toPx())
         drawLine(Focus,Offset(size.width*.43f,size.height*.67f),Offset(size.width*.75f,size.height*.34f),1.5.dp.toPx())
        } else drawCircle(border,radius=(size.minDimension-1.dp.toPx())/2,style=androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()))
       }
      }
     }
    }
   }
  }
 }
}
@Composable private fun ChoiceField(label: String, value: String, choices: List<Pair<String,String>>, enabled: Boolean, onChoose: (String)->Unit) {
 var open by remember {mutableStateOf(false)}
 Column {
  Text(label,style=MaterialTheme.typography.bodySmall,color=Muted)
  Box {
   OutlinedButton(onClick={open=true},enabled=enabled,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)) {Text(value)}
   DropdownMenu(expanded=open,onDismissRequest={open=false}) {choices.forEach {(key,text)->DropdownMenuItem(text={Text(text)},onClick={open=false;onChoose(key)})}}
  }
 }
}
