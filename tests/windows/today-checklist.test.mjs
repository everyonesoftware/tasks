import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
const app = name => readFileSync(new URL(`../../apps/windows/Tasks.App/${name}`, import.meta.url), 'utf8');
const code = app('MainWindow.cs');
const xaml = app('Shell.xaml');

test('Today puts the effective due label below the title, including tasks due today', () => {
  assert.match(code, /var metadata = ChecklistMetadata\(state, occurrence\);[\s\S]*?OccurrenceRow\(occurrence, metadata, checklist: true/);
  const row = code.slice(code.indexOf('private static Button Row('));
  assert.match(row, /new StackPanel \{[^\n]*Children = \{ titleText \} \}/);
  assert.match(row, /body\.Children\.Add\(label\)/);
  assert.doesNotMatch(row, /Grid\.SetColumn\(label/);
});

test('Today pending and history and Upcoming use the snapshot-relative effective due subtitle', () => {
  assert.match(code, /SyncChildren\(history\.Children, Rows\(showCompleted \? shownCompleted : \[\]\)\)/);
  assert.match(code, /SyncChildren\(view\.Rows\.Children, Rows\(pending, group.Kind\)\)/);
  const upcoming = code.slice(code.indexOf('if (listing && page == "upcoming")'), code.indexOf('if (listing && page == "routines")'));
  assert.match(upcoming, /ChecklistMetadata\(state, occurrence\)[\s\S]*?OccurrenceRow\(view.Occurrence!, view.Metadata\)/);
  assert.match(code, /CalendarChecklist\.FormatDue\(state\.Date, due\)/);
});

test('the Today checklist and search share a bounded, leading-aligned layout', () => {
  assert.match(code, /content\.MaxWidth = todayListing \? ChecklistMaxWidth : 872/);
  assert.match(code, /content\.HorizontalAlignment = todayListing \? HorizontalAlignment\.Left : HorizontalAlignment\.Stretch/);
  assert.match(code, /Find<StackPanel>\("TodayControls"\)\.MaxWidth = ChecklistMaxWidth/);
  assert.match(xaml, /<StackPanel x:Name="TodayControls"[^>]*HorizontalAlignment="Left"/);
});

test('Windows checklist uses at most two columns without widening narrow groups', () => {
  const policy = code.match(/private static int ChecklistColumns[^;]+;/)?.[0];
  assert.match(policy, /=>\s*width >= 600 && count >= 3 \? 2 : 1;/);
  assert.match(code, /ArrangeChecklistRows\(history, ChecklistColumns\(/);
  assert.match(code, /if \(columns != grid.ColumnDefinitions.Count\) ArrangeChecklistRows\(grid, columns\)/);
});

test('Today renders calendar groups with separate meters and pace, not a focus or completion banner', () => {
  assert.ok(code.includes('CalendarChecklist.Groups(state'));
  assert.ok(code.includes('group.Completed') && code.includes('group.Total') && code.includes('DeadlinePace.At'));
  assert.ok(!/x:Name="(?:CurrentCard|QuickUndo|LatestCompletion|DailyProgress)"/.test(xaml));
});

test('Today search is a toolbar toggle with a fixed field and restores unfiltered scroll', () => {
  assert.ok(xaml.includes('x:Name="SearchToggle"'));
  assert.match(xaml, /x:Name="TodaySearch"[\s\S]*?x:Name="PageScroll"/);
  assert.match(code, /TodaySearch"\)\.TextChanged/);
  assert.match(code, /checklistOffset = scroll.VerticalOffset/);
  assert.match(code, /titleSearch\.Match\(occurrence\.Title\)/);
  assert.match(code, /highlighter\.Ranges\.Add\(new TextRange \{ StartIndex = span\.Start, Length = span\.Length \}\)/);
});

test('completed history is inline and uses the same independent native checkbox as pending rows', () => {
  assert.ok(/x:Name="QueueList"[\s\S]*?x:Name="CompletedToggle"[\s\S]*?x:Name="CompletedList" Visibility="Collapsed"/.test(xaml));
  assert.match(code, /OrderByDescending\(CompletionTime\)/);
  assert.match(code, /check\.Checked \+=/);
  assert.match(code, /check\.Unchecked \+=/);
  assert.match(code, /client\.CompleteAsync\(occurrence, date, ct\)/);
  assert.match(code, /client\.UndoAsync\(occurrence, date, ct\)/);
  assert.ok(!/ContextFlyout|Set Current|Make current|Content = "Focus"/.test(code));
});
