import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
const code = readFileSync(new URL('../../apps/windows/Tasks.App/MainWindow.cs', import.meta.url), 'utf8');
const xaml = readFileSync(new URL('../../apps/windows/Tasks.App/Shell.xaml', import.meta.url), 'utf8');
test('completed disclosure is counted, keyboard accessible, and refresh-safe without storing task data', () => {
  assert.ok(xaml.includes('x:Name="CompletedToggle"'));
  assert.ok(code.includes('completedDisclosure.Update('));
  assert.ok(code.includes('else completedDisclosure.Toggle();'));
  assert.ok(code.includes('Completed today, {completed.Length}'));
  assert.ok(code.includes('history.Visibility = Visible(showCompleted)'));
});
test('checklist rows keep a separate checkbox and catalog rows only open details', () => {
  const row = code.slice(code.indexOf('private Border OccurrenceRow'), code.indexOf('private CheckBox CompletionCheckbox'));
  assert.match(row, /Children.Add\(CompletionCheckbox\(occurrence.*\)\);\s*layout.Children.Add\(button\)/);
  const catalog = readFileSync(new URL('../../apps/windows/Tasks.App/MainWindow.Catalog.cs', import.meta.url), 'utf8');
  assert.doesNotMatch(code + catalog, /ContextFlyout|AttachTaskMenu|Mark Done|client.Select/);
  assert.doesNotMatch(catalog, /CheckBox|\.Flyout|ArchiveTaskAsync|CompleteAsync/);
  assert.match(catalog, /page != Catalog[\s\S]*?client.State is not \{ \} latest[\s\S]*?item.TaskId == task.Id[\s\S]*?OpenDetails\(task.Id, occurrence\?\.OccurrenceId\)/);
});
test('completion and undo revalidate the exact eligible occurrence after any pending refresh', () => {
  assert.match(code, /if \(!proceedAfterRefreshFailure && activeRefresh is \{ \} pending && !await pending.Task\) return;[\s\S]*?await action\(lifetime.Token\)/);
  assert.match(code, /item.OccurrenceId == invoked.OccurrenceId\s*&&\s*item.TaskId == invoked.TaskId && item.DueDate == invoked.DueDate && item.Deadline == invoked.Deadline/);
  assert.match(code, /TaskActions.CanComplete\(state, occurrence, date\)\)\)[\s\S]*?client.CompleteAsync\(occurrence, date, ct\)/);
});
test('Delete from details archives only after explicit dialog approval', () => {
  const archive = code.slice(code.indexOf('private async Task ArchiveAsync'), code.indexOf('private async Task<bool> RunAsync'));
  assert.match(code, /delete\.Click \+= async[\s\S]*?await ArchiveAsync\(task\.Id\)/);
  assert.match(archive, /PrimaryButtonText = "Delete", CloseButtonText = "Cancel", DefaultButton = ContentDialogButton\.Close/);
  assert.match(archive, /Its completion history will be kept/);
  assert.match(archive, /if \(await dialog\.ShowAsync\(\) == ContentDialogResult\.Primary && !closed && dialog\.IsPrimaryButtonEnabled\)\s*\{[\s\S]*?await RunAsync\(ct =>\s*\{\s*if \(Today != date \|\| !ReferenceEquals\(session, client.Session\) \|\|[\s\S]*?item.Id == taskId && item.Title == task.Title[\s\S]*?return client\.ArchiveTaskAsync\(taskId, date, ct\);\s*\}, "Task deleted\.", editorSubmission: true\)/);
  assert.equal(Array.from(code.matchAll(/client\.ArchiveTaskAsync\(/g)).length, 1);
});
test('Edit uses the guarded draft editor', () => {
  const workspace = readFileSync(new URL('../../apps/windows/Tasks.Core/TaskWorkspace.cs', import.meta.url), 'utf8');
  assert.match(code, /workspace.SaveAsync\(client, payload, date/);
  assert.match(workspace, /client\.EditWorkspaceTaskAsync\(/);
  assert.match(code, /client\.ArchiveTaskAsync\(/);
  assert.match(code, /workspace.BeginEdit\(client.State\)/);
  assert.match(workspace, /ConfirmSaved\(client.State, savedId, payload.CompletionWindow\)/);
  assert.match(code, /editorSubmission: true/);
});