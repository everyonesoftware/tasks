import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
const code = readFileSync(new URL('../../apps/windows/Tasks.App/MainWindow.cs', import.meta.url), 'utf8');
const xaml = readFileSync(new URL('../../apps/windows/Tasks.App/Shell.xaml', import.meta.url), 'utf8');

test('Today has a fixed, native search field above the scrolling checklist', () => {
  const pinned = xaml.indexOf('<StackPanel x:Name="TodayControls"');
  const search = xaml.indexOf('<TextBox x:Name="TodaySearch"');
  const scroll = xaml.indexOf('<ScrollViewer x:Name="PageScroll"');
  const list = xaml.indexOf('x:Name="QueueList"');
  assert.ok(pinned >= 0 && search > pinned && scroll > search && list > scroll);
  assert.match(code, /TodaySearch"\)\.TextChanged/);
  assert.match(code, /checklistOffset = scroll.VerticalOffset/);
});

test('checklist checkbox and Focus are native sibling actions on the exact row', () => {
  assert.match(code, /var check = new CheckBox/);
  assert.match(code, /check\.Checked \+=/);
  assert.match(code, /client\.CompleteAsync\(occurrence, date, ct\)/);
  assert.match(code, /Content = "Focus"/);
  assert.match(code, /layout\.Children\.Insert\(0, check\)/);
  assert.match(code, /layout\.Children\.Insert\(2, focus\)/);
  assert.match(code, /ClearCurrent\(\)/);
});

test('Today uses the title match for both filtering and highlighting', () => {
  assert.match(code, /var titleSearch = new TaskTitleSearch\(search\);/);
  assert.match(code, /if \(titleSearch\.Match\(occurrence\.Title\) is \{ \} highlights\)\s+checklist\.Children\.Add\(OccurrenceRow\(occurrence, Metadata\(occurrence\), checklist: true, highlights: highlights\)\);/);
  assert.match(code, /var button = Row\(occurrence\.Title, metadata, highlights\);/);
  assert.match(code, /titleText\.TextHighlighters\.Add\(highlighter\);/);
  assert.match(code, /highlighter\.Ranges\.Add\(new TextRange \{ StartIndex = span\.Start, Length = span\.Length \}\)/);
});

test('recent server-confirmed completion and guarded Undo are accessible above the list', () => {
  assert.match(xaml, /x:Name="LatestCompletion"/);
  assert.match(xaml, /x:Name="QuickUndo"/);
  assert.ok(xaml.indexOf('x:Name="QuickUndo"') < xaml.indexOf('x:Name="PageScroll"'));
  assert.match(code, /Just completed:/);
  assert.match(code, /QuickUndo"\)\.Click/);
  assert.match(code, /client\.UndoAsync\(occurrence, date, ct\)/);
});
