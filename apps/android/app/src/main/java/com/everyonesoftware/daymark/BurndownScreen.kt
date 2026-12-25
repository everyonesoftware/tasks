package com.everyonesoftware.daymark

import android.text.format.DateFormat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val ChartPanel = Color(0xFF243238)
private val ChartBorder = Color(0xFF3B4B50)
private val RangeTrack = Color(0xFF192328)
private val ChartProbe = Color(0xFFFFD18E)
private val PlotHeight = 178.dp
private val ChartDate = DateTimeFormatter.ofPattern("MMM d", Locale.US)
private val PointDate = DateTimeFormatter.ofPattern("EEE, MMM d", Locale.US)

@Composable
internal fun BurndownPage(state: UiState, actions: Actions, origin: String, onBack: () -> Unit) {
 var range by remember { mutableStateOf(BurndownRange.WEEK) }
 var retry by remember { mutableIntStateOf(0) }
 val online = state.session != null && state.snapshot.online
 val context = LocalContext.current.applicationContext
 val lifecycle = LocalLifecycleOwner.current.lifecycle
 val changes = remember(context) { deviceClockChanges(context) }
 val load by rememberUpdatedState(actions.onBurndown)
 val snapshotRevision by rememberUpdatedState(state.snapshotRevision)
 Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
  .verticalScroll(rememberScrollState()).padding(horizontal=16.dp, vertical=10.dp)) {
  TextButton(onClick=onBack, modifier=Modifier.semantics { contentDescription="Back to $origin" }, contentPadding=PaddingValues(end=12.dp)) {
   Text("←  $origin")
  }
  Text("Burndown", style=MaterialTheme.typography.headlineLarge.copy(fontFamily=FontFamily.Default, fontWeight=FontWeight.SemiBold),
   modifier=Modifier.semantics { heading() })
  Text("How many tasks could you complete at any given time?", color=MaterialTheme.colorScheme.onSurfaceVariant,
   modifier=Modifier.padding(top=6.dp))
  Surface(Modifier.fillMaxWidth().padding(top=14.dp), shape=RoundedCornerShape(14.dp), color=ChartPanel, border=BorderStroke(1.dp,ChartBorder)) {
   Column(Modifier.padding(13.dp), verticalArrangement=Arrangement.spacedBy(10.dp)) {
    if (!online) {
     BurndownStatus("Connection required", actions.onRefresh, enabled=!state.busy)
    } else key(range, retry) {
     var loaded by remember { mutableStateOf<Pair<ZoneId,BurndownResult>?>(null) }
     LaunchedEffect(lifecycle, changes) {
      lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
       try {
        changes.combine(snapshotFlow { snapshotRevision }) { _, _ -> ZoneId.systemDefault() }.collectLatest { zone ->
         // Refresh in place for an unchanged range and zone, even when the task payload is equal.
         if (loaded?.first != zone) loaded = null
         val result = load(range, zone)
         ensureActive()
         loaded = zone to result
        }
       } finally { loaded = null }
      }
     }
     val (zone, result) = loaded ?: (ZoneId.systemDefault() to null)
     val history = (result as? BurndownResult.Ready)?.history
     FlowRow(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.spacedBy(8.dp, Alignment.End), verticalArrangement=Arrangement.spacedBy(4.dp)) {
      Box(Modifier.weight(1f).align(Alignment.CenterVertically)) {
       if (history != null) {
        FlowRow(Modifier.testTag("burndown-metric"), horizontalArrangement=Arrangement.spacedBy(6.dp)) {
         Text(history.current.available.toString(), fontSize=32.sp, fontWeight=FontWeight.SemiBold,
          color=MaterialTheme.colorScheme.primary, modifier=Modifier.align(Alignment.CenterVertically))
         Text("available now", style=MaterialTheme.typography.bodySmall, modifier=Modifier.align(Alignment.CenterVertically))
        }
       }
      }
      BurndownRanges(range, onChange={ range=it }, modifier=Modifier.align(Alignment.CenterVertically))
     }
     when (result) {
      is BurndownResult.Ready -> key(zone) { BurndownChart(result.history, range, zone) }
      BurndownResult.Unavailable -> BurndownStatus("Burndown is not available on this server.", onRetry={ retry++ })
      BurndownResult.Failed -> BurndownStatus("Could not load burndown.", onRetry={ retry++ })
      BurndownResult.Expired -> BurndownStatus("Your session expired.")
      null -> BurndownStatus("Loading burndown…")
     }
    }
   }
  }
  Text("Counts unfinished tasks you can check off, including overdue tasks and open windows. Each step marks a change in availability.",
   style=MaterialTheme.typography.bodySmall, color=MaterialTheme.colorScheme.onSurfaceVariant,
   modifier=Modifier.padding(top=12.dp, bottom=8.dp))
 }
}

@Composable
private fun BurndownStatus(message: String, onRetry: (() -> Unit)? = null, enabled: Boolean = true) {
 Column(Modifier.semantics { liveRegion=LiveRegionMode.Polite }) {
  Text(message)
  if (onRetry != null) TextButton(onClick=onRetry, enabled=enabled) { Text("Retry") }
 }
}

@Composable
private fun BurndownRanges(range: BurndownRange, onChange: (BurndownRange) -> Unit, modifier: Modifier) {
 Surface(modifier.testTag("burndown-range"), shape=RoundedCornerShape(8.dp), color=RangeTrack, border=BorderStroke(1.dp,ChartBorder)) {
  Row(Modifier.padding(3.dp).selectableGroup(), horizontalArrangement=Arrangement.spacedBy(2.dp)) {
   BurndownRange.entries.forEach { item ->
    val selected = item == range
    val scheme = MaterialTheme.colorScheme
    Box(Modifier.background(if (selected) scheme.surfaceVariant else Color.Transparent, RoundedCornerShape(5.dp))
     .selectable(selected=selected, role=Role.RadioButton, onClick={ onChange(item) })
     .heightIn(min=48.dp).padding(horizontal=9.dp), contentAlignment=Alignment.Center) {
     Text(item.label, style=MaterialTheme.typography.labelMedium, color=if (selected) scheme.primary else scheme.onSurfaceVariant)
    }
   }
  }
 }
}

@Composable
private fun BurndownChart(history: BurndownHistory, range: BurndownRange, zone: ZoneId) {
 // Null follows the moving Now endpoint; an explicit timestamp keeps a historical inspection.
 var inspected by remember { mutableStateOf<Long?>(null) }
 val index = history.pointIndexAt(inspected ?: history.to)
 val selected = index?.let(history.points::get)
 val canStepEarlier = index != null && index > 0
 val canStepLater = (index ?: -1) < history.points.lastIndex
 val earlierFocus = remember { FocusRequester() }
 val laterFocus = remember { FocusRequester() }
 val keyboard = LocalInputModeManager.current.inputMode == InputMode.Keyboard
 var refocus by remember { mutableIntStateOf(0) }
 LaunchedEffect(refocus) {
  if (refocus < 0) earlierFocus.requestFocus() else if (refocus > 0) laterFocus.requestFocus()
  refocus = 0
 }
 val scheme = MaterialTheme.colorScheme
 val clock = if (DateFormat.is24HourFormat(LocalContext.current)) "HH:mm" else "h:mm a"
 val clockFormat = remember(clock) { DateTimeFormatter.ofPattern(clock, Locale.US) }
 val peak = remember(history) { history.points.maxOf { it.available } }
 val step = (peak.toLong() + 3).div(4).coerceAtLeast(1L)
 val ceiling = step * 4
 val xLabels = remember(history, range, zone, clockFormat) {
  val formatter = if (range == BurndownRange.WEEK) ChartDate else clockFormat
  listOf(0f, 1f/3f, 2f/3f).map { fraction -> formatter.format(Instant.ofEpochMilli(history.timeAt(fraction)).atZone(zone)) } + "Now"
 }
 Text("Tasks available", style=MaterialTheme.typography.bodySmall, color=scheme.onSurfaceVariant)
 Row(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.spacedBy(7.dp)) {
  Column(Modifier.height(PlotHeight), horizontalAlignment=Alignment.End, verticalArrangement=Arrangement.SpaceBetween) {
   for (i in 4 downTo 0) Text((i * step).toString(), fontSize=12.sp, color=scheme.onSurfaceVariant)
  }
  Column(Modifier.weight(1f)) {
   Canvas(Modifier.fillMaxWidth().height(PlotHeight).testTag("burndown-plot").semantics {
    contentDescription="Available tasks ${if (range == BurndownRange.WEEK) "over the last seven days" else "today"}. Use Earlier point and Later point to inspect changes."
   }.pointerInput(history) {
    detectTapGestures { point ->
     if (size.width > 0) inspected = history.timeAt((point.x / size.width).coerceIn(0f,1f)).takeUnless { it == history.to }
    }
   }) {
    val inset = 8.dp.toPx()
    val bottom = size.height - inset
    fun x(at: Long) = (size.width * history.fractionAt(at)).toFloat()
    fun y(available: Int) = bottom - ((bottom-inset) * available / ceiling)
    for (i in 0..4) {
     val row = bottom - (bottom-inset) * i/4
     drawLine(ChartBorder, Offset(0f,row), Offset(size.width,row), 1.dp.toPx())
    }
    val start = history.points.first()
    val line = Path().apply {
     moveTo(x(start.at), y(start.available))
     for (i in 1 until history.points.size) {
      val previous = history.points[i-1]
      val point = history.points[i]
      lineTo(x(point.at), y(previous.available))
      if (point.available != previous.available) lineTo(x(point.at), y(point.available))
     }
    }
    val fill = Path().apply {
     addPath(line)
     lineTo(x(history.to), bottom)
     lineTo(x(history.recordedFrom), bottom)
     close()
    }
    drawPath(fill, scheme.primary.copy(alpha=.12f))
    drawPath(line, scheme.primary, style=Stroke(width=2.dp.toPx(), cap=StrokeCap.Round))
    if (selected != null) {
     val point = Offset(x(selected.at), y(selected.available))
     drawLine(ChartProbe.copy(alpha=.65f), Offset(point.x,inset), Offset(point.x,bottom), 1.dp.toPx())
     drawCircle(ChartProbe, 4.dp.toPx(), point)
    }
   }
   BoxWithConstraints(Modifier.fillMaxWidth()) {
    val labels = if (maxWidth < 220.dp * LocalDensity.current.fontScale || history.from == history.to)
     xLabels.first().let { if (history.from == history.to) listOf("Now") else listOf(it,"Now") } else xLabels
    Row(Modifier.fillMaxWidth(), horizontalArrangement=if (labels.size==1) Arrangement.End else Arrangement.SpaceBetween) {
     labels.forEach { Text(it, style=MaterialTheme.typography.bodySmall, color=scheme.onSurfaceVariant) }
    }
   }
  }
 }
 if (history.recordedFrom > history.from) {
  Text("Earlier history was not recorded.", style=MaterialTheme.typography.bodySmall, color=scheme.onSurfaceVariant)
 }
 HorizontalDivider(color=ChartBorder)
 Row(Modifier.fillMaxWidth(), verticalAlignment=Alignment.CenterVertically) {
  Column(Modifier.weight(1f).semantics { liveRegion=LiveRegionMode.Polite }) {
   if (selected != null) {
    val time = Instant.ofEpochMilli(selected.at).atZone(zone)
    val timeLabel = if (selected.at == history.to) "Now" else clockFormat.format(time)
    Text("${PointDate.format(time)} · $timeLabel · ${selected.available} available",
     style=MaterialTheme.typography.bodySmall, fontWeight=FontWeight.SemiBold, color=scheme.primary)
    Text(selected.reasonLabel(), style=MaterialTheme.typography.bodySmall, color=scheme.onSurfaceVariant)
   } else Text("No history recorded at this time.", style=MaterialTheme.typography.bodySmall)
  }
  ChartStep(earlier=true, enabled=canStepEarlier, focus=earlierFocus) {
   val next = checkNotNull(index) - 1
   inspected = history.points[next].at
   if (keyboard && next == 0) refocus = 1
  }
  ChartStep(earlier=false, enabled=canStepLater, focus=laterFocus) {
   val next = (index ?: -1) + 1
   inspected = history.points[next].at.takeUnless { next == history.points.lastIndex }
   if (keyboard && next == history.points.lastIndex && next > 0) refocus = -1
  }
 }
}

@Composable
private fun ChartStep(earlier: Boolean, enabled: Boolean, focus: FocusRequester, onClick: () -> Unit) {
 IconButton(onClick=onClick, enabled=enabled, modifier=Modifier.focusRequester(focus),
  colors=IconButtonDefaults.iconButtonColors(contentColor=MaterialTheme.colorScheme.primary)) {
  val color = LocalContentColor.current
  Canvas(Modifier.size(20.dp).semantics { contentDescription=if (earlier) "Earlier point" else "Later point" }) {
   val outer = size.width * if (earlier) .62f else .38f
   val inner = size.width * if (earlier) .38f else .62f
   val middle = Offset(inner,size.height * .5f)
   drawLine(color,Offset(outer,size.height * .22f),middle,2.dp.toPx(),cap=StrokeCap.Round)
   drawLine(color,middle,Offset(outer,size.height * .78f),2.dp.toPx(),cap=StrokeCap.Round)
  }
 }
}
