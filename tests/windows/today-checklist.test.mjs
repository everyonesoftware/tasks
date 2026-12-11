import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
const app = name => readFileSync(new URL(`../../apps/windows/Tasks.App/${name}`, import.meta.url), 'utf8');
const code = app('MainWindow.cs');
const xaml = app('Shell.xaml');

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
