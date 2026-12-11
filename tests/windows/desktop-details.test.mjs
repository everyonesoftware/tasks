import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
const app = name => readFileSync(new URL(`../../apps/windows/Tasks.App/${name}`, import.meta.url), 'utf8');
const code = app('MainWindow.cs');
const editor = app('TaskEditor.cs');
test('details relies on the native header checkbox and a delete-only menu after Edit', () => {
  const body = code.slice(code.indexOf('private void RenderDetails()'), code.indexOf('private static Button Row'));
  assert.ok(body.includes('CompletionCheckbox(occurrence'));
  assert.ok(body.indexOf('Children.Add(edit)') < body.indexOf('Children.Add(options)'));
  assert.equal((body.match(/menu\.Items\.Add\(/g) ?? []).length, 1);
  assert.match(body, /Text = "Delete task"/);
  assert.match(body, /ArchiveAsync\(task.Id\)/);
  assert.ok(!/Make current|AddDetailActions|Content = "Undo"/.test(body));
});
test('changed edit Back and Cancel share an explicit discard confirmation', () => {
  assert.ok(code.includes('Title = "Discard changes?"'));
  assert.match(code, /ContentDialogButton\.Close/);
  assert.match(editor, /DismissAsync\(\)[\s\S]*?await cancelEdit\(\);/);
  assert.match(editor, /back\.Click[^\r\n]*DismissAsync\(\)/);
  assert.match(editor, /cancel\.Click[^\r\n]*DismissAsync\(\)/);
});
test('all editors have a live What’ll happen timeline after the schedule and before Save', () => {
  assert.ok(editor.includes('What’ll happen'));
  assert.match(editor, /week,\s*deadline,\s*timeline,\s*error,\s*actions/);
  assert.match(editor, /AutomationProperties\.SetLiveSetting\(timelineText, AutomationLiveSetting\.Polite\)/);
  assert.match(editor, /draft\.PreviewTimeline\(/);
});
