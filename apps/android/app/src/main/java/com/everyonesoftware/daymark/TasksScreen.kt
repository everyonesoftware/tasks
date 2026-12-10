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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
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
import androidx.compose.ui.unit.IntOffset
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
private const val CompactNavigationKey = "compact-navigation"

internal class CompletionNotices {
 private var dismissed by mutableStateOf(emptySet<Pair<String,String?>>())
 fun key(item: Occurrence) = item.occurrenceId to item.completedAt
 fun isDismissed(item: Occurrence) = key(item) in dismissed
 fun dismiss(item: Occurrence) { dismissed=dismissed+key(item) }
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

// A clock change source emits once after subscribing, then on each clock or zone change.
internal class DueTodayClock(val now: () -> ZonedDateTime, val changes: Flow<Unit>?=null, val waitForTick: suspend (Long) -> Unit)
private val SystemDueTodayClock = DueTodayClock(ZonedDateTime::now) {delay(it.coerceAtLeast(16L))}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun TasksScreen(state: UiState, actions: Actions, completedSection: MutableState<Boolean>? = null, completionNotices: CompletionNotices? = null, paceClock: DueTodayClock = SystemDueTodayClock) {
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
  var searchOpen by remember(day) { mutableStateOf(false) }
  var query by remember(day) { mutableStateOf("") }
  val search=remember(query) {TaskTitleSearch(query)}
  var matchesExpanded by remember(day,query.trim()) { mutableStateOf(true) }
  val listState=remember(page,day) { LazyListState() }
  val searchState=remember(day,query.trim()) { LazyListState() }
  val grouped=remember(data) {data?.checklistGroups().orEmpty()}
  val done=remember(data) {data?.today.orEmpty().filter {it.completed}.sortedByDescending {item ->
   item.completedAt?.let {runCatching {Instant.parse(it)}.getOrNull()}
  }}
  val notices=completionNotices ?: remember(day) { CompletionNotices() }
  val latest=done.firstOrNull()
  val recent=latest?.takeUnless(notices::isDismissed)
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
  val searching=page=="Today" && !search.isEmpty
  fun closeSearch() {searchOpen=false;query=""}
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
  BackHandler(enabled=editor || selectedId!=null || (page=="Today" && (searchOpen || expanded.value))) {
   if(editor || selectedId!=null) back() else if(searchOpen) closeSearch() else expanded.value=false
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
  val activeListState=if(searching) searchState else listState
  val isToday=page=="Today"
  val pullState=rememberPullToRefreshState()
  val canRefresh=state.session!=null && !state.busy
  val footer: @Composable () -> Unit = {
   NavigationBar(containerColor=Color(0xFF192328)) {
     listOf("Today" to "◉","Upcoming" to "▦","Routines" to "↻").forEach { (label,symbol) ->
      NavigationBarItem(selected=page==label,onClick={page=label},icon={Text(symbol,fontSize=22.sp)},label={Text(label,fontSize=14.sp)},colors=NavigationBarItemDefaults.colors(selectedIconColor=Mint,selectedTextColor=Mint,indicatorColor=Color(0xFF344B41),unselectedIconColor=Muted,unselectedTextColor=Muted))
     }
   }
  }
  val appHeader: @Composable () -> Unit = {
    Row(Modifier.fillMaxWidth().padding(start=16.dp,end=12.dp),verticalAlignment=Alignment.CenterVertically) {
     Icon(painterResource(R.drawable.ic_tasks),contentDescription=null,modifier=Modifier.size(44.dp),tint=Color.Unspecified)
     Text("Tasks",style=MaterialTheme.typography.titleLarge,fontSize=24.sp,fontWeight=FontWeight.SemiBold,modifier=Modifier.weight(1f))
     if(page=="Today") {
      IconButton(onClick={edit(null)},enabled=writable,colors=IconButtonDefaults.iconButtonColors(contentColor=Mint)) {HeaderActionGlyph("Add task")}
      if(data!=null) IconButton(onClick={if(searchOpen) closeSearch() else searchOpen=true},colors=IconButtonDefaults.iconButtonColors(contentColor=Mint)) {
       HeaderActionGlyph(if(searchOpen) "Close search" else "Open search")
      }
     }
     IconButton(onClick=actions.onSettings,enabled=!state.busy) {
      Icon(painterResource(R.drawable.ic_settings_gear),contentDescription="Settings",tint=Mint)
     }
    }
  }
  Scaffold(containerColor=Slate,contentWindowInsets=WindowInsets.safeDrawing,bottomBar={if(!compact) footer()}) { padding ->
   Box(Modifier.fillMaxSize().padding(padding)) {
   Column(Modifier.fillMaxSize()) {
    appHeader()
    if(page=="Today") AnimatedVisibility(visible=searchOpen && data!=null,enter=expandVertically(expandFrom=Alignment.Top),exit=shrinkVertically(shrinkTowards=Alignment.Top)) {
     val focus=remember {FocusRequester()}
     OutlinedTextField(query,{query=it},label={Text("Find a task")},singleLine=true,shape=RoundedCornerShape(12.dp),
      modifier=Modifier.fillMaxWidth().padding(horizontal=16.dp).focusRequester(focus),trailingIcon={
       if(query.isNotEmpty()) IconButton(onClick={query=""},modifier=Modifier.semantics {contentDescription="Clear search"}) {Text("×",fontSize=24.sp)}
      })
     LaunchedEffect(searchOpen) {if(searchOpen) focus.requestFocus()}
    } else {
     Row(Modifier.fillMaxWidth().padding(horizontal=16.dp),horizontalArrangement=Arrangement.End) {
      TextButton(onClick={edit(null)},enabled=writable) {Text("Add task")}
     }
    }
    if(state.busy && !(isToday && state.refreshing)) LinearProgressIndicator(Modifier.fillMaxWidth())
    if(!writable && !state.busy || state.snapshot.error!=null) Row(Modifier.fillMaxWidth().padding(horizontal=16.dp),verticalAlignment=Alignment.CenterVertically) {
     val message=state.snapshot.error ?: "Connection required"
     Text(if(isToday && canRefresh) "$message\nPull down to retry." else message,color=Mint,modifier=Modifier.weight(1f))
     if(!isToday) TextButton(onClick=actions.onRefresh,enabled=!state.busy) {Text("Refresh")}
    }
    fun matching(items: List<Occurrence>)=items.mapNotNull {item ->
     val highlights=if(searching) search.match(item.title) else emptyList()
     highlights?.let {item to it}
    }
    val completedRows=remember(done,search,searching) {matching(done)}
    val waitingRows=remember(grouped,search,searching) {grouped.mapValues {(_,items) -> matching(items.filterNot {it.completed})}}
    val pullModifier=if(isToday) Modifier.pullToRefresh(state.refreshing,pullState,enabled=canRefresh,onRefresh=actions.onRefresh)
     .semantics {if(canRefresh) customActions=listOf(CustomAccessibilityAction("Refresh tasks") {actions.onRefresh();true})}
    else Modifier
    Box(Modifier.weight(1f).fillMaxWidth().then(pullModifier)) {
    LazyColumn(Modifier.fillMaxSize(),state=activeListState,
     contentPadding=PaddingValues(horizontal=16.dp,vertical=6.dp),verticalArrangement=Arrangement.spacedBy(if(page=="Today") 0.dp else 20.dp)) {
    if(page!="Today") item {Text(if(page=="Upcoming") "Not for today." else "Your routines.",style=MaterialTheme.typography.headlineLarge)}
    if(data!=null) when(page) {
     "Today" -> {
      if(if(searching) waitingRows.values.all {it.isEmpty()} && completedRows.isEmpty() else grouped.isEmpty()) item {
       Text(if(searching) "No tasks match your search" else "Nothing due today",color=Muted)
      }
      for(group in DueGroup.entries) {
       val all=grouped[group] ?: continue
       val rows=waitingRows[group].orEmpty()
       if(searching && rows.isEmpty()) continue
       item(key="due-group:${group.name}") {
        DueGroupHeader(group.label,all.count {it.completed},all.size,paceDate=data.date.takeIf {group.period!=null},pacePeriod=group.period ?: PacePeriod.DAY,paceClock=paceClock)
       }
       items(rows,key={it.first.occurrenceId}) {(item,highlights) ->
        val dueText=when {
         data.calendar==null -> null
         group==DueGroup.OPEN_WINDOW && item.deadline==null -> "No due date"
         else -> "Due ${item.calendarDueDate().format(ChecklistDateFormat)}"
        }
        ChecklistRow(item,highlights,writable && canAct(item),actions,dueText) {open(item.taskId,item.occurrenceId)}
       }
      }
      if(completedRows.isNotEmpty()) {
       val isOpen=if(searching) matchesExpanded else expanded.value
       item(key="completed-group") {
        DueGroupHeader("Completed today",done.size,done.size,isOpen) {
         if(searching) matchesExpanded=!isOpen else expanded.value=!isOpen
        }
       }
       if(isOpen) items(completedRows,key={"done:${it.first.occurrenceId}"}) {(item,highlights) ->
        ChecklistRow(item,highlights,false,actions) {open(item.taskId,item.occurrenceId)}
       }
       item(key="completed-padding") {Spacer(Modifier.height(12.dp))}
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
    if(page!="Today" && state.snapshot.online && state.snapshot.error==null && (writable || state.busy)) item {
     TextButton(onClick=actions.onRefresh,enabled=!state.busy) {Text("Refresh")}
    }
    if(compact) {
     item(key=CompactNavigationKey) {footer()}
    }
    }
    if(isToday) PullToRefreshDefaults.Indicator(state=pullState,isRefreshing=state.refreshing,
     modifier=Modifier.align(Alignment.TopCenter).semantics {if(state.refreshing) contentDescription="Refreshing tasks"},
     containerColor=Panel,color=Mint)
    }
   }
   AnimatedVisibility(visible=recent!=null && showingNotice,modifier=Modifier.align(Alignment.BottomCenter).offset {
    // When the compact tabs scroll into view, follow their top without remeasuring the checklist.
    val overlap=if(compact) activeListState.layoutInfo.let { layout ->
     layout.visibleItemsInfo.find {it.key==CompactNavigationKey}?.let {(layout.viewportEndOffset-it.offset).coerceAtLeast(0)} ?: 0
    } else 0
    IntOffset(0,-overlap)
   }.fillMaxWidth().padding(horizontal=16.dp,vertical=8.dp),
    enter=EnterTransition.None,exit=fadeOut(tween(200))) {
    latest?.let { item ->
     RecentCompletion(item,canAct(item),writable && recent!=null,{if(recent!=null) actions.onUndo(item)},{notices.dismiss(item)})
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
@Composable private fun HeaderActionGlyph(label: String) {
 val color=LocalContentColor.current
 Canvas(Modifier.size(24.dp).semantics {contentDescription=label}) {
  fun point(x: Float,y: Float)=Offset(size.width*x,size.height*y)
  fun line(x: Float,y: Float,x2: Float,y2: Float)=drawLine(color,point(x,y),point(x2,y2),2.dp.toPx())
  when(label) {
   "Add task" -> {line(.5f,.2f,.5f,.8f);line(.2f,.5f,.8f,.5f)}
   "Close search" -> {line(.25f,.25f,.75f,.75f);line(.75f,.25f,.25f,.75f)}
   else -> {drawCircle(color,size.minDimension*.25f,point(.44f,.44f),style=Stroke(2.dp.toPx()));line(.63f,.63f,.82f,.82f)}
  }
 }
}
@Composable private fun rememberCalendarPace(date: String, period: PacePeriod, travelPixels: Int, completed: Int, total: Int, clock: DueTodayClock): State<DueTodayPace?> {
 val lifecycle=LocalLifecycleOwner.current.lifecycle
 val context=LocalContext.current.applicationContext
 val changes=clock.changes ?: remember(context) {deviceClockChanges(context)}
 fun reading()=clock.now().takeIf {it.toLocalDate().toString()==date}?.let {
  dueTodayPaceAt(it,travelPixels,completed,total,period)
 }
 return key(date,period,travelPixels,completed,total,clock) {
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

private fun deviceClockChanges(context: Context): Flow<Unit> = callbackFlow {
 val receiver=object : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {trySend(Unit)}
 }
 val filter=IntentFilter(Intent.ACTION_TIME_CHANGED).apply {addAction(Intent.ACTION_TIMEZONE_CHANGED)}
 ContextCompat.registerReceiver(context,receiver,filter,ContextCompat.RECEIVER_NOT_EXPORTED)
 trySend(Unit)
 awaitClose {context.unregisterReceiver(receiver)}
}

@Composable private fun DueGroupHeader(label: String, completed: Int, total: Int, expanded: Boolean=false, paceDate: String?=null, pacePeriod: PacePeriod=PacePeriod.DAY, paceClock: DueTodayClock=SystemDueTodayClock, onToggle: (()->Unit)?=null) {
 var widthPx by remember {mutableIntStateOf(0)}
 val hourly=pacePeriod==PacePeriod.DAY
 val inset=with(LocalDensity.current) {2.dp.roundToPx()}.coerceAtMost(widthPx/2)
 val pace=paceDate?.let {rememberCalendarPace(it,pacePeriod,if(hourly) widthPx else widthPx-2*inset,completed,total,paceClock)}
 Column {
  val disclosure=if(onToggle==null) Modifier else Modifier.clickable(role=Role.Button,onClickLabel=if(expanded) "Collapse $label" else "Expand $label",onClick=onToggle)
   .semantics {stateDescription=if(expanded) "Expanded" else "Collapsed"}
  Row(Modifier.fillMaxWidth().then(disclosure).heightIn(min=48.dp).padding(horizontal=4.dp),
   verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
   Text(label,style=MaterialTheme.typography.labelLarge)
   Surface(shape=RoundedCornerShape(18.dp),color=Color(0xFF38494F)) {
    Text(if(onToggle==null) "$completed / $total" else completed.toString(),style=MaterialTheme.typography.labelMedium,modifier=Modifier.padding(horizontal=8.dp,vertical=1.dp))
   }
   if(onToggle!=null) {
    Spacer(Modifier.weight(1f))
    Canvas(Modifier.size(18.dp)) {
     val edge=if(expanded) .65f else .35f
     val tip=1f-edge
     drawLine(Muted,Offset(size.width*.22f,size.height*edge),Offset(size.width*.5f,size.height*tip),2.dp.toPx())
     drawLine(Muted,Offset(size.width*.5f,size.height*tip),Offset(size.width*.78f,size.height*edge),2.dp.toPx())
    }
   }
   if(pace!=null && hourly) HourlyPaceLabel(pace,Modifier.weight(1f))
   else if(pace!=null) {
    val behind by remember(pace) {
     derivedStateOf(structuralEqualityPolicy()) {pace.value?.behind}
    }
    val deficit=behind
    if(deficit!=null) Text(when {
     total>0 && completed==total -> "Complete"
     deficit==0 -> "On track"
     deficit==1 -> "1 task behind"
     else -> "$deficit tasks behind"
    },color=if(deficit==0) Mint else BehindRed,style=MaterialTheme.typography.labelMedium,
     textAlign=TextAlign.End,modifier=Modifier.weight(1f).semantics {liveRegion=LiveRegionMode.Polite})
   }
  }
  if(pace==null) ChecklistProgress(completed,total)
  else if(hourly) Canvas(Modifier.fillMaxWidth().padding(vertical=5.dp).height(6.dp).onSizeChanged {widthPx=it.width}.testTag("due-today-progress")) {
   drawRoundRect(ChecklistTrack,cornerRadius=CornerRadius(size.height/2))
   val reading=pace.value ?: return@Canvas
   val fill=reading.pixel.toFloat().coerceAtMost(size.width)
   val rate=reading.tasksPerHour ?: return@Canvas
   if(fill>0f) drawRoundRect(hourlyPaceColor(rate),
    topLeft=Offset(if(layoutDirection==LayoutDirection.Rtl) size.width-fill else 0f,0f),
    size=Size(fill,size.height),cornerRadius=CornerRadius(minOf(fill,size.height)/2))
  }
  else Box(Modifier.fillMaxWidth().height(16.dp).onSizeChanged {widthPx=it.width}.testTag(when(pacePeriod) {
   PacePeriod.DAY -> "due-today-progress"
   PacePeriod.WEEK -> "due-week-progress"
   PacePeriod.MONTH -> "due-month-progress"
  }),contentAlignment=Alignment.Center) {
   ChecklistProgress(completed,total)
   Canvas(Modifier.matchParentSize()) {
    val reading=pace.value ?: return@Canvas
    val position=(inset+reading.pixel).toFloat()
    val x=if(layoutDirection==LayoutDirection.Rtl) size.width-position else position
    val start=Offset(x,1.dp.toPx())
    val end=Offset(x,size.height-1.dp.toPx())
    drawLine(Slate,start,end,4.dp.toPx(),cap=StrokeCap.Round)
    drawLine(if(reading.behind==0) Mint else BehindRed,start,end,2.dp.toPx(),cap=StrokeCap.Round)
   }
  }
 }
}

private fun hourlyPaceColor(rate: Long): Color = when {
 rate<=1L -> Mint
 rate==2L -> PaceYellow
 else -> BehindRed
}

@Composable private fun HourlyPaceLabel(pace: State<DueTodayPace?>, modifier: Modifier) {
 val rate by remember(pace) {derivedStateOf(structuralEqualityPolicy()) {pace.value?.tasksPerHour}}
 val value=rate ?: return
 Text(when(value) {
  0L -> "All done"
  1L -> "1 task/hr"
  else -> "$value tasks/hr"
 },color=hourlyPaceColor(value),style=MaterialTheme.typography.labelMedium,textAlign=TextAlign.End,
  modifier=modifier.semantics {liveRegion=LiveRegionMode.Polite})
}

@Composable private fun ChecklistProgress(completed: Int,total: Int) {
 LinearProgressIndicator(progress={completed.toFloat()/total},modifier=Modifier.fillMaxWidth().height(6.dp),color=Mint,trackColor=ChecklistTrack)
}

private fun shortChecklistDate(value: String) = runCatching {LocalDate.parse(value).format(ChecklistDateFormat)}.getOrDefault(value)

@Composable private fun ChecklistRow(item: Occurrence, highlights: List<IntRange>, enabled: Boolean, actions: Actions, dueText: String?=null, onOpen: ()->Unit) {
 Column {
  Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
   if(item.completed) Box(Modifier.size(48.dp),contentAlignment=Alignment.Center) {
    Checkbox(true,null,modifier=Modifier.clearAndSetSemantics {})
   } else Checkbox(false,{actions.onComplete(item)},enabled=enabled,modifier=Modifier.semantics {contentDescription="Mark ${item.title} done"})
   Column(Modifier.weight(1f).clickable(role=Role.Button,onClick=onOpen).heightIn(min=56.dp).padding(vertical=7.dp),verticalArrangement=Arrangement.Center) {
    val highlightStyle=SpanStyle(color=MaterialTheme.colorScheme.onPrimary,background=MaterialTheme.colorScheme.primary)
    val title=remember(item.title,highlights,highlightStyle) {
     buildAnnotatedString {
      append(item.title)
      highlights.forEach {addStyle(highlightStyle,it.first,it.last+1)}
     }
    }
    Text(title,style=MaterialTheme.typography.titleLarge)
    val reset=item.deadline?.let {"Resets ${shortChecklistDate(it)}"}
    val timing=if(item.completed) "Completed · ${reset ?: shortChecklistDate(item.dueDate)}"
     else reset ?: if(item.overdue) "Overdue · ${shortChecklistDate(item.dueDate)}" else "Due today"
    Text(dueText ?: "$timing · ${schedule(item.repeat,item.interval)}",style=MaterialTheme.typography.bodySmall,color=Muted)
   }
  }
  HorizontalDivider(color=Color(0xFF3B4B50))
 }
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
