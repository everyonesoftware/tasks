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
test('only Upcoming and Routines retain trailing row actions, with no right-click entry point', () => {
  const row = code.slice(code.indexOf('private Border OccurrenceRow'), code.indexOf('private CheckBox CompletionCheckbox'));
  assert.match(row, /if \(!checklist\) return TaskRow\(button, occurrence.Title, occurrence.TaskId, occurrence\)/);
  assert.match(row, /Children.Add\(CompletionCheckbox\(occurrence.*\)\);\s*layout.Children.Add\(button\)/);
  assert.match(code, /TaskRow\(row, task.Title, task.Id, occurrence\)/);
  assert.match(row, /Grid\.SetColumn\(options, 1\);\s*layout\.Children\.Add\(button\);\s*layout\.Children\.Add\(options\);/);
  assert.match(code, /options\.Flyout = menu/);
  assert.doesNotMatch(code, /ContextFlyout|button.Flyout = menu|client.Select/);
});
test('list commands target the exact task and occurrence from the opening snapshot', () => {
  const menu = code.slice(code.indexOf('private void AttachTaskMenu'), code.indexOf('private Task EditAsync'));
  assert.match(menu, /if \(IsMenuTargetLive\(\)\) OpenDetails\(taskId, occurrence\?\.OccurrenceId\)/);
  assert.match(menu, /if \(IsMenuTargetLive\(\)\) await EditAsync\(taskId, occurrence\?\.OccurrenceId\)/);
  assert.match(menu, /if \(IsMenuTargetLive\(\)\) await ArchiveAsync\(taskId\)/);
  assert.match(menu, /ReferenceEquals\(session, client.Session\).*task.Id == taskId\)[^\r\n]*\s*&& button.IsLoaded && options.IsLoaded && options.Flyout == menu/);
});
test('Mark Done only completes the eligible occurrence that opened a live context menu', () => {
  const menu = code.slice(code.indexOf('private void AttachTaskMenu'), code.indexOf('private Task EditAsync'));
  assert.match(menu, /Text = "Mark Done", IsEnabled = CanMarkDone\(\)/);
  assert.match(menu, /bool CanMarkDone\(\) => occurrence is not null\s*&& TaskActions.CanComplete\(client.State, occurrence, date\)/);
  assert.match(menu, /Today == date/);
  assert.match(menu, /if \(!IsMenuTargetLive\(\) \|\| occurrence is null\) return;\s*await RunAsync\(ct => ChangeCompletionAsync\(session, occurrence, date, undo: false, ct\), "Task completed\."\)/);
  assert.match(code, /if \(!proceedAfterRefreshFailure && activeRefresh is \{ \} pending && !await pending.Task\) return;[\s\S]*?await action\(lifetime.Token\)/);
  assert.match(code, /item.OccurrenceId == invoked.OccurrenceId\s*&&\s*item.TaskId == invoked.TaskId && item.DueDate == invoked.DueDate && item.Deadline == invoked.Deadline/);
  assert.match(code, /TaskActions.CanComplete\(state, occurrence, date\)\)\)[\s\S]*?client.CompleteAsync\(occurrence, date, ct\)/);
  assert.match(menu, /menu.Items.Add\(markDone\)/);
});
test('the task context menu displays actions in order, with Delete last', () => {
  const menu = code.slice(code.indexOf('private void AttachTaskMenu'), code.indexOf('private Task EditAsync'));
  const labels = new Map(Array.from(menu.matchAll(/var (\w+) = new MenuFlyoutItem \{ Text = "([^"]+)"/g), ([, item, label]) => [item, label]));
  const order = Array.from(menu.matchAll(/menu\.Items\.Add\((\w+)\);/g), ([, item]) => labels.get(item));
  assert.deepEqual(order, ['Mark Done', 'View', 'Edit', 'Delete']);
});
test('Delete from the menu or details archives only after explicit dialog approval', () => {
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
