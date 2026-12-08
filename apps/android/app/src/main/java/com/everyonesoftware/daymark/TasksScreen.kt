package com.everyonesoftware.daymark

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import java.time.LocalDate
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

private val Slate = Color(0xFF202B30)
private val Panel = Color(0xFF2B393F)
private val Mint = Color(0xFFBEDFC7)
private val Muted = Color(0xFFA4B4B4)
private val Focus = Color(0xFF30453E)
private val Ink = Color(0xFFEDF2ED)
private val Weekdays = listOf("Monday","Tuesday","Wednesday","Thursday","Friday","Saturday","Sunday")
private val CompactWeekdays = listOf("M","Tu","W","Th","F","Sa","Su")
private val PreviewDateFormat = DateTimeFormatter.ofPattern("EEE, MMM d", Locale.US)
private val ChecklistDateFormat = DateTimeFormatter.ofPattern("MMM d", Locale.US)
private const val CompletionNoticeMillis = 10_000L

internal class CompletionNotices {
 private var dismissed by mutableStateOf(emptySet<Pair<String,String?>>())
 fun key(item: Occurrence) = item.occurrenceId to item.completedAt
 fun isDismissed(item: Occurrence) = key(item) in dismissed
 fun dismiss(item: Occurrence) { dismissed=dismissed+key(item) }
}

private enum class DueGroup(val label: String) {
 TODAY("Due today"), OVERDUE("Overdue"), OPEN_WINDOW("Open windows");

 companion object {
  fun of(item: Occurrence) = when {
   item.deadline!=null -> OPEN_WINDOW
   item.overdue -> OVERDUE
   else -> TODAY
  }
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

@Composable internal fun TasksScreen(state: UiState, actions: Actions, completedSection: MutableState<Boolean>? = null, completionNotices: CompletionNotices? = null) {
 // Deliberately memory-only: task IDs, editor fields and list position are never saveable.
 key(state.session?.endpoint,state.session?.username,state.session?.token) {
  var page by remember { mutableStateOf("Today") }
  var selectedId by remember { mutableStateOf<String?>(null) }
  var occurrenceId by remember { mutableStateOf<String?>(null) }
  var editor by remember { mutableStateOf(false) }
  var original by remember { mutableStateOf<Task?>(null) }
  var draft by remember { mutableStateOf(TaskDraft()) }
  var archiving by remember { mutableStateOf<Task?>(null) }
  var createSubmitted by remember { mutableStateOf(false) }
  val pendingCreate=editor && original==null && createSubmitted && state.savedTaskId!=null
  val data=state.snapshot.data.takeIf { state.snapshot.online }
  val writable=state.snapshot.online && !state.busy && data?.date==LocalDate.now().toString()
  val day=data?.date
  val expanded=completedSection ?: remember(day) { mutableStateOf(false) }
  var query by remember(day) { mutableStateOf("") }
  val search=remember(query) {TaskTitleSearch(query)}
  var collapsed by remember(day) { mutableStateOf(emptySet<DueGroup>()) }
  var collapsedMatches by remember(day,query.trim()) { mutableStateOf(emptySet<DueGroup>()) }
  val listState=remember(page,day) { LazyListState() }
  val searchState=remember(day,query.trim()) { LazyListState() }
  val completedState=remember(day) { LazyListState() }
  val waiting=remember(data) {data?.today.orEmpty().filterNot {it.completed}}
  val done=remember(data) {data?.today.orEmpty().filter {it.completed}.sortedByDescending {item ->
   item.completedAt?.let {runCatching {Instant.parse(it)}.getOrNull()}
  }}
  val notices=completionNotices ?: remember(day) { CompletionNotices() }
  val recent=done.firstOrNull()?.takeUnless(notices::isDismissed)
  val showingNotice=page=="Today" && !editor && selectedId==null
  val noticeVisible by rememberUpdatedState(showingNotice)
  LaunchedEffect(recent?.let(notices::key)) {
   if(recent!=null) {
    snapshotFlow { noticeVisible }.first { it }
    delay(CompletionNoticeMillis)
    notices.dismiss(recent)
   }
  }
  val taskIds=remember(data) {data?.tasks.orEmpty().map {it.id}.toSet()}
  fun canAct(item: Occurrence)=data!=null && item.isOpenOn(data.date) && item.taskId in taskIds
  val showCompleted=page=="Today" && expanded.value && data!=null
  val task=data?.tasks?.find { it.id==selectedId }
  fun open(id: String, occurrence: String?=null) { selectedId=id;occurrenceId=occurrence }
  fun edit(value: Task?) {
   if(value==null) actions.onFinishCreateEditor()
   createSubmitted=false
   original=value
   draft=value?.let { TaskDraft.fromTask(it,data?.supportsWeekdays==true) } ?: TaskDraft()
   editor=true
  }
  fun back() { if(!state.busy) { if(editor) { if(original==null) actions.onFinishCreateEditor();createSubmitted=false;editor=false;original=null;draft=TaskDraft() } else { selectedId=null;occurrenceId=null } } }
  BackHandler(enabled=editor || selectedId!=null || showCompleted) {
   if(editor || selectedId!=null) back() else expanded.value=false
  }
  LaunchedEffect(data,pendingCreate,state.savedTaskId) {
   val expectedWindow=draft.completionWindow.takeIf {draft.canUseCompletionWindow}
   if(pendingCreate && data?.tasks?.any {it.id==state.savedTaskId && (expectedWindow==null || it.completionWindow==expectedWindow)}==true) {
    selectedId=state.savedTaskId;occurrenceId=null
    editor=false;original=null;draft=TaskDraft();createSubmitted=false
    actions.onFinishCreateEditor()
   }
  }
  if(editor || selectedId!=null) {
   Surface(Modifier.fillMaxSize().safeDrawingPadding(),color=Slate) {
    if(editor) TaskEditorPage(original,draft,{draft=it},state.busy,state.editorBusy,writable && !pendingCreate && (original==null || task!=null),state.snapshot.error,pendingCreate,data?.supportsWeekdays,data?.supportsCompletionWindows==true,onRefresh=actions.onRefresh,onDismiss=::back,onSave={ value ->
     if(original==null) createSubmitted=true
     actions.onSave(original,value) {
      if(original!=null) {occurrenceId=null;editor=false;original=null;draft=TaskDraft()}
     }
    }) else TaskDetailsPage(task,data,occurrenceId,writable,state.busy,state.snapshot.error,page,onBack=::back,onEdit={task?.let { edit(it) }},onArchive={archiving=task},actions=actions)
   }
  } else BoxWithConstraints(Modifier.fillMaxSize().imePadding()) {
  // In short windows, keep the footer scrollable so the pinned search still leaves room for results.
  val compact=maxHeight<420.dp*maxOf(1f,LocalDensity.current.fontScale) && page=="Today" && data!=null
  val footer: @Composable () -> Unit = {
   Column {
    recent?.takeIf { showingNotice }?.let { latest ->
     Box(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).padding(horizontal=16.dp,vertical=4.dp)) {
      RecentCompletion(latest,canAct(latest),writable,{actions.onUndo(latest)},{notices.dismiss(latest)})
     }
    }
    NavigationBar(containerColor=Color(0xFF192328)) {
     listOf("Today" to "◉","Upcoming" to "▦","Routines" to "↻").forEach { (label,symbol) ->
      NavigationBarItem(selected=page==label,onClick={page=label},icon={Text(symbol,fontSize=22.sp)},label={Text(label,fontSize=14.sp)},colors=NavigationBarItemDefaults.colors(selectedIconColor=Mint,selectedTextColor=Mint,indicatorColor=Color(0xFF344B41),unselectedIconColor=Muted,unselectedTextColor=Muted))
     }
    }
   }
  }
  val appHeader: @Composable () -> Unit = {
    Row(Modifier.fillMaxWidth().padding(start=16.dp,end=12.dp),verticalAlignment=Alignment.CenterVertically) {
     Icon(painterResource(R.drawable.ic_tasks),contentDescription=null,modifier=Modifier.size(44.dp),tint=Color.Unspecified)
     Text("Tasks",style=MaterialTheme.typography.titleLarge,fontSize=24.sp,fontWeight=FontWeight.SemiBold,modifier=Modifier.weight(1f))
     IconButton(onClick=actions.onSettings,enabled=!state.busy) {
      Icon(painterResource(R.drawable.ic_settings_gear),contentDescription="Settings",tint=Mint)
     }
    }
  }
  val todayOverview: @Composable (DayState) -> Unit = { info ->
    Column(verticalArrangement=Arrangement.spacedBy(4.dp)) {
      if(!showCompleted) {
       Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
        Text("Today’s progress",style=MaterialTheme.typography.bodySmall,modifier=Modifier.weight(1f))
        Text("${info.completed} of ${info.total} complete",style=MaterialTheme.typography.bodySmall,color=Muted)
       }
       LinearProgressIndicator(progress={if(info.total==0) 0f else info.completed.toFloat()/info.total},modifier=Modifier.fillMaxWidth().height(6.dp),color=Mint,trackColor=Color(0xFF3B4B50))
      }
      Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
       TextButton(onClick={expanded.value=!showCompleted}) {
        Text(if(showCompleted) "← Back to checklist" else if(done.isEmpty()) "Completed today" else "Completed today (${done.size})",style=MaterialTheme.typography.labelMedium)
       }
       if(!showCompleted) TextButton(onClick={edit(null)},enabled=writable) {Text("Add task")}
      }
    }
  }
  Scaffold(containerColor=Slate,contentWindowInsets=WindowInsets.safeDrawing,bottomBar={if(!compact) footer()}) { padding ->
   Column(Modifier.fillMaxSize().padding(padding)) {
    if(!compact) appHeader()
    if(page=="Today" && data!=null) Column(Modifier.fillMaxWidth().padding(horizontal=16.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
     if(!showCompleted) OutlinedTextField(query,{query=it},label={Text("Find a task")},singleLine=true,shape=RoundedCornerShape(12.dp),
      modifier=Modifier.fillMaxWidth(),trailingIcon={
       if(query.isNotEmpty()) IconButton(onClick={query=""},modifier=Modifier.semantics {contentDescription="Clear search"}) {Text("×",fontSize=24.sp)}
      })
     if(!compact || showCompleted) todayOverview(data)
    } else {
     Row(Modifier.fillMaxWidth().padding(horizontal=16.dp),horizontalArrangement=Arrangement.End) {
      TextButton(onClick={edit(null)},enabled=writable) {Text("Add task")}
     }
    }
    if(state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if(!writable && !state.busy || state.snapshot.error!=null) Row(Modifier.fillMaxWidth().padding(horizontal=16.dp),verticalAlignment=Alignment.CenterVertically) {
     Text(state.snapshot.error ?: "Connection required",color=Mint,modifier=Modifier.weight(1f))
     TextButton(onClick=actions.onRefresh,enabled=!state.busy) {Text("Refresh")}
    }
    val searching=page=="Today" && !search.isEmpty
    val matches=remember(waiting,search,page,showCompleted) {
     if(showCompleted || page!="Today") emptyMap() else waiting.mapNotNull {item ->
      val highlights=if(searching) search.match(item.title) else emptyList()
      highlights?.let {item to it}
     }.groupBy {DueGroup.of(it.first)}
    }
    LazyColumn(Modifier.weight(1f).fillMaxWidth(),state=when {showCompleted -> completedState; searching -> searchState; else -> listState},
     contentPadding=PaddingValues(horizontal=16.dp,vertical=6.dp),verticalArrangement=Arrangement.spacedBy(if(page=="Today") 0.dp else 20.dp)) {
    if(page!="Today") item {Text(if(page=="Upcoming") "Not for today." else "Your routines.",style=MaterialTheme.typography.headlineLarge)}
    if(data!=null) when(page) {
     "Today" -> {
      if(showCompleted) {
       if(done.isEmpty()) item {Text("No tasks completed yet",color=Muted)}
       items(done,key={"done:${it.occurrenceId}"}) {item -> TaskRow(item.title,item.deadline?.let {"Completed · Resets $it"} ?: "Completed · ${item.dueDate}") {open(item.taskId,item.occurrenceId)} }
      } else {
      if(matches.isEmpty()) item {
       Text(when {
        searching -> "No tasks match your search"
        done.isEmpty() -> "Nothing due today"
        else -> "All tasks complete"
       },color=Muted)
      }
      for(group in DueGroup.entries) {
       val rows=matches[group] ?: continue
       val isOpen=group !in (if(searching) collapsedMatches else collapsed)
       item(key="due-group:${group.name}") {
        DueGroupHeader(group.label,rows.size,isOpen) {
         if(searching) collapsedMatches=if(isOpen) collapsedMatches+group else collapsedMatches-group
         else collapsed=if(isOpen) collapsed+group else collapsed-group
        }
       }
       if(isOpen) items(rows,key={it.first.occurrenceId}) {(item,highlights) ->
        ChecklistRow(item,highlights,writable && canAct(item),actions) {open(item.taskId,item.occurrenceId)}
       }
      }
      }
     }
     "Upcoming" -> {
      if(data.upcoming.isEmpty()) item {Text("No upcoming tasks",color=Muted)}
      items(data.upcoming,key={it.occurrenceId}) {item -> TaskRow(item.title,item.deadline?.let {"Opens ${item.dueDate} · Resets $it"} ?: "${item.dueDate} · ${schedule(item.repeat,item.interval)}") {open(item.taskId,item.occurrenceId)} }
     }
     "Routines" -> {
      if(data.tasks.isEmpty()) item {Text("No tasks yet",color=Muted)}
      items(data.tasks,key={it.id}) {item -> TaskRow(item.title,"${schedule(item.repeat,item.interval)} · Starts ${item.startDate}") {open(item.id)} }
     }
    }
    if(state.snapshot.online && !showCompleted && !searching && state.snapshot.error==null && (writable || state.busy)) item {
     TextButton(onClick=actions.onRefresh,enabled=!state.busy) {Text("Refresh")}
    }
    if(compact && data!=null) {
     if(!showCompleted) item(key="compact-overview") {todayOverview(data)}
     item(key="compact-app-header") {appHeader()}
     item(key="compact-navigation") {footer()}
    }
    }
   }
  }
  }
  archiving?.let { value ->
   AlertDialog(onDismissRequest={if(!state.busy) archiving=null},title={Text("Archive task?")},text={Column {Text("“${value.title}” will leave your active lists. Completion history is retained.");state.snapshot.error?.let {Text(it,color=MaterialTheme.colorScheme.error)}}},
    confirmButton={TextButton(onClick={actions.onArchive(value) {archiving=null;selectedId=null}},enabled=writable && task!=null) {Text("Archive")}},
    dismissButton={TextButton(onClick={archiving=null},enabled=!state.busy) {Text("Cancel")}})
  }
 }
}

@Composable private fun TaskRow(title: String, metadata: String, onOpen: ()->Unit) {
 Column(Modifier.fillMaxWidth().clickable(onClick=onOpen).padding(vertical=12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
  Text(title,style=MaterialTheme.typography.titleLarge)
  Text(metadata,style=MaterialTheme.typography.bodySmall,color=Muted)
  HorizontalDivider(color=Color(0xFF3B4B50),modifier=Modifier.padding(top=10.dp))
 }
}
@Composable private fun DueGroupHeader(label: String, count: Int, expanded: Boolean, onToggle: ()->Unit) {
 Column {
  Row(Modifier.fillMaxWidth().clickable(role=Role.Button,onClickLabel=if(expanded) "Collapse $label" else "Expand $label",onClick=onToggle)
   .semantics {stateDescription=if(expanded) "Expanded" else "Collapsed"}.heightIn(min=48.dp).padding(horizontal=4.dp),
   verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
   Text(label,style=MaterialTheme.typography.labelLarge)
   Surface(shape=RoundedCornerShape(18.dp),color=Color(0xFF38494F)) {
    Text(count.toString(),style=MaterialTheme.typography.labelMedium,modifier=Modifier.padding(horizontal=8.dp,vertical=1.dp))
   }
   Spacer(Modifier.weight(1f))
   Canvas(Modifier.size(18.dp)) {
    val edge=if(expanded) .65f else .35f
    val tip=1f-edge
    drawLine(Muted,Offset(size.width*.22f,size.height*edge),Offset(size.width*.5f,size.height*tip),2.dp.toPx())
    drawLine(Muted,Offset(size.width*.5f,size.height*tip),Offset(size.width*.78f,size.height*edge),2.dp.toPx())
   }
  }
  HorizontalDivider(color=Color(0xFF3B4B50))
 }
}

private fun shortChecklistDate(value: String) = runCatching {LocalDate.parse(value).format(ChecklistDateFormat)}.getOrDefault(value)

@Composable private fun ChecklistRow(item: Occurrence, highlights: List<IntRange>, enabled: Boolean, actions: Actions, onOpen: ()->Unit) {
 Column {
  Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
   Checkbox(false,{actions.onComplete(item)},enabled=enabled,modifier=Modifier.semantics {contentDescription="Mark ${item.title} done"})
   Column(Modifier.weight(1f).clickable(role=Role.Button,onClick=onOpen).heightIn(min=56.dp).padding(vertical=7.dp),verticalArrangement=Arrangement.Center) {
    val highlightStyle=SpanStyle(color=MaterialTheme.colorScheme.onPrimary,background=MaterialTheme.colorScheme.primary)
    val title=remember(item.title,highlights,highlightStyle) {
     buildAnnotatedString {
      append(item.title)
      highlights.forEach {addStyle(highlightStyle,it.first,it.last+1)}
     }
    }
    Text(title,style=MaterialTheme.typography.titleLarge)
    val timing=item.deadline?.let {"Resets ${shortChecklistDate(it)}"} ?: if(item.overdue) "Overdue · ${shortChecklistDate(item.dueDate)}" else "Due today"
    Text("$timing · ${schedule(item.repeat,item.interval)}",style=MaterialTheme.typography.bodySmall,color=Muted)
   }
  }
  HorizontalDivider(color=Color(0xFF3B4B50))
 }
}
@Composable private fun RecentCompletion(item: Occurrence, canUndo: Boolean, writable: Boolean, onUndo: ()->Unit, onDismiss: ()->Unit) {
 Surface(color=Focus,shape=RoundedCornerShape(8.dp)) {
  Row(Modifier.fillMaxWidth().padding(start=10.dp,end=4.dp),verticalAlignment=Alignment.CenterVertically) {
   Text("Just completed: ${item.title}",style=MaterialTheme.typography.bodySmall,maxLines=2,overflow=TextOverflow.Ellipsis,modifier=Modifier.weight(1f).padding(vertical=6.dp).semantics { liveRegion=LiveRegionMode.Polite })
   if(canUndo) TextButton(onClick=onUndo,enabled=writable) {Text("Undo")}
   IconButton(onClick=onDismiss,modifier=Modifier.semantics { contentDescription="Dismiss completion notification" }) {Text("×",fontSize=24.sp,color=Mint)}
  }
 }
}

@Composable private fun TaskDetailsPage(task: Task?, data: DayState?, selectedOccurrence: String?, writable: Boolean, busy: Boolean, error: String?, origin: String, onBack: ()->Unit, onEdit: ()->Unit, onArchive: ()->Unit, actions: Actions) {
 Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(22.dp),verticalArrangement=Arrangement.spacedBy(18.dp)) {
  Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
   TextButton(onClick=onBack,enabled=!busy) {Text("← $origin")}
   Text("Task details",style=MaterialTheme.typography.titleLarge,modifier=Modifier.weight(1f))
   TextButton(onClick=onEdit,enabled=writable && task!=null,modifier=Modifier.semantics {contentDescription="Edit task"}) {Text("✎ Edit")}
  }
  if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
  if(task==null) Text(error ?: "Task is no longer available. Refresh to reconnect.") else {
   Text(task.title,style=MaterialTheme.typography.headlineLarge)
   Text(schedule(task.repeat,task.interval),color=Mint)
   Text("Starts ${task.startDate}",color=Muted)
   val occurrence=data?.detailsOccurrence(task.id,selectedOccurrence,origin)
   if(occurrence!=null) Text(occurrence.deadline?.let {"Resets $it"} ?: "${if(occurrence.overdue) "Overdue" else "Due"} ${occurrence.dueDate}",color=Muted)
   Text("History",style=MaterialTheme.typography.titleLarge)
   if(task.createdAt.isNotBlank()) Text("Created ${task.createdAt}",style=MaterialTheme.typography.bodySmall,color=Muted)
   val available=data?.today.orEmpty().filter {it.taskId==task.id && it.completed}
   available.forEach {Text("Completed ${it.completedAt ?: "occurrence due ${it.dueDate}"}",style=MaterialTheme.typography.bodySmall)}
   Text("Only history available in the current server snapshot is shown. Full completion history is not available here.",style=MaterialTheme.typography.bodySmall,color=Muted)
   error?.let {Text(it,color=MaterialTheme.colorScheme.error)}
   if(occurrence!=null && occurrence.isOpenOn(data!!.date)) {
    if(occurrence.completed) OutlinedButton(onClick={actions.onUndo(occurrence)},enabled=writable) {Text("Undo completion")}
    else Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End) {Button(onClick={actions.onComplete(occurrence)},enabled=writable) {Text("Mark done")} }
   }
   TextButton(onClick=onArchive,enabled=writable) {Text("Archive task")}
  }
  if(!writable) TextButton(onClick=actions.onRefresh,enabled=!busy) {Text("Refresh")}
 }
}

@Composable private fun TaskEditorPage(task: Task?, draft: TaskDraft, update: (TaskDraft)->Unit, busy: Boolean, fieldBusy: Boolean, writable: Boolean, networkError: String?, pendingCreate: Boolean, supportsWeekdays: Boolean?, supportsCompletionWindows: Boolean, onRefresh: ()->Unit, onDismiss: ()->Unit, onSave: (TaskDraft)->Unit) {
 var submitted by remember {mutableStateOf(false)}
 val fieldsEnabled=!fieldBusy && !pendingCreate
 val window=draft.canUseCompletionWindow && draft.completionWindow==true
 val error=draft.error(supportsWeekdays==true,supportsCompletionWindows)
 Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(22.dp),verticalArrangement=Arrangement.spacedBy(14.dp)) {
  TextButton(onClick=onDismiss,enabled=!busy) {Text(if(task==null) "← Back" else "← Task details")}
  Text(if(task==null) "New task" else "Edit task",style=MaterialTheme.typography.headlineLarge)
  OutlinedTextField(draft.title,{update(draft.copy(title=it.take(200)))},label={Text("Task name")},modifier=Modifier.fillMaxWidth(),enabled=fieldsEnabled,singleLine=true)
  ChoiceField("Repeat",schedule(draft.repeat,1),listOf("once","daily","weekly","monthly","yearly").map {it to schedule(it,1)},fieldsEnabled) {update(draft.copy(repeat=it,interval=if(it=="once") "1" else draft.interval))}
  if(draft.repeat!="once") OutlinedTextField(draft.interval,{update(draft.copy(interval=it))},label={Text("Repeat interval (1–365)")},keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number),modifier=Modifier.fillMaxWidth(),enabled=fieldsEnabled,singleLine=true)
  if(draft.canUseCompletionWindow && (supportsCompletionWindows || draft.completionWindow!=null)) {
   Column {
    Row(Modifier.fillMaxWidth().heightIn(min=48.dp).toggleable(value=window,enabled=fieldsEnabled,role=Role.Checkbox,onValueChange={update(draft.copy(completionWindow=it))}),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
     Checkbox(checked=window,onCheckedChange=null,enabled=fieldsEnabled)
     Text("Complete any time before reset")
    }
    Text("The first scheduled date opens the window. Finish before the next scheduled date starts a new one.",style=MaterialTheme.typography.bodySmall,color=Muted)
   }
  }
  if(draft.repeat=="weekly") {
   val chosen=draft.selectedWeekdays
   WeekStrip(chosen,fieldsEnabled && supportsWeekdays==true,window) {day,checked ->
    update(draft.copy(weekdays=if(checked) chosen+day else chosen-day))
   }
   if(supportsWeekdays==false) Text("This server repeats on the start date’s weekday. Update the server to choose other days.",style=MaterialTheme.typography.bodySmall,color=Muted)
  }
  OutlinedTextField(draft.startDate,{update(draft.copy(startDate=it))},label={Text("Start date (YYYY-MM-DD)")},keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Ascii),modifier=Modifier.fillMaxWidth(),enabled=fieldsEnabled,singleLine=true)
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
  Text(if(task==null) "A task name and a schedule." else "Changes apply to the entire task schedule, not just this occurrence. Previous completions are retained.",style=MaterialTheme.typography.bodySmall,color=Muted)
  if(submitted) error?.let {Text(it,color=MaterialTheme.colorScheme.error)}
  networkError?.let {Text(it,color=MaterialTheme.colorScheme.error)}
  if(pendingCreate) Text("Created task is not available. Retry refresh or return to the list.",color=Mint)
  if(pendingCreate || networkError!=null) TextButton(onClick=onRefresh,enabled=!busy) {Text("Refresh")}
  if(!writable && networkError==null && !busy) Text("Connection required. Your unsaved changes stay here until you leave.",color=Mint)
  if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
  Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End,verticalAlignment=Alignment.CenterVertically) {
   TextButton(onClick=onDismiss,enabled=!busy) {Text("Cancel")}
   Button(onClick={submitted=true;if(error==null) onSave(draft)},enabled=writable) {Text(if(task==null) "Add task" else "Save changes")}
  }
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
