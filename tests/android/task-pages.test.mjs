import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
const screen = readFileSync(new URL('../../apps/android/app/src/main/java/com/everyonesoftware/daymark/TasksScreen.kt', import.meta.url), 'utf8');
test('navigation and calendar completion bars retain the slate and mint palette', () => {
 assert.ok(screen.includes('NavigationBarItemDefaults.colors(selectedIconColor=Mint,selectedTextColor=Mint,indicatorColor=Color(0xFF344B41),unselectedIconColor=Muted,unselectedTextColor=Muted)'), 'explicit navigation palette');
 assert.ok(screen.includes('private val ChecklistTrack = Color(0xFF3B4B50)'));
 const progress=screen.slice(screen.indexOf('private fun ChecklistProgress'),screen.indexOf('private fun shortChecklistDate'));
 assert.match(progress,/drawRoundRect\(Mint,/,'mint completion fill');
 assert.match(progress,/drawRoundRect\(ChecklistTrack,/,'slate completion track');
});
test('the shared task editor offers explicit deadline modes and previews their outcome', () => {
 const editor=screen.slice(screen.indexOf('private fun TaskEditor'),screen.indexOf('private fun DeadlineOption'));
 for (const label of ['Due that day','Any time before it repeats','First scheduled date (YYYY-MM-DD)','What’ll happen']) assert.ok(editor.includes(label),label);
 assert.ok(editor.indexOf('SchedulePreviewCard(preview')>editor.indexOf('Any time before it repeats'), 'preview follows the schedule controls');
 assert.ok(editor.indexOf('SchedulePreviewCard(preview')<editor.indexOf('"Save changes"'), 'preview is above the submit actions');
 assert.ok(editor.includes('selectableGroup()'));
});
test('entering Yearly clears a carried completion window without changing other repeat selections', () => {
 const repeatChoice=screen.slice(screen.indexOf('ChoiceField("Repeat",'),screen.indexOf('if(draft.repeat!="once") OutlinedTextField'));
 assert.match(repeatChoice, /completionWindow\s*=\s*if\s*\(it=="yearly" && draft\.repeat!="yearly" && draft\.completionWindow==true\)\s*false\.takeIf \{\s*supportsCompletionWindows\s*\}\s*else draft\.completionWindow/,
  'enter Yearly fixed-date, without sending the window flag to servers that do not support it');
});
test('new and edit submit actions keep distinct labels', () => {
 assert.match(screen, /Text\(if\(.+\) "Add task" else "Save changes"\)/);
 assert.ok(!screen.includes('"Save task"'));
});
test('task refresh does not mark the workspace busy and queued writes wait for readback', () => {
 const model=readFileSync(new URL('../../apps/android/app/src/main/java/com/everyonesoftware/daymark/MainActivity.kt', import.meta.url), 'utf8');
 const refresh=model.slice(model.indexOf(' fun refresh('),model.indexOf(' private fun write('));
 const write=model.slice(model.indexOf(' private fun write('),model.indexOf(' private fun occurrence('));
 assert.doesNotMatch(refresh,/busy\s*=\s*true/,'read-only refresh must not disable task controls');
 assert.match(refresh,/manual.*copy\(refreshing=true\)/,'only an explicit refresh shows feedback');
 assert.match(write,/join\(\)[\s\S]*repo\.write\(/,'queued mutations wait for the readback');
 assert.ok(screen.includes('state.snapshot.online && !state.busy'), 'task controls stay gated during mutations');
});
test('task activation opens a dedicated page, never a task dialog', () => {
 assert.ok(screen.includes('TaskPage('));
 assert.ok(!screen.includes('TaskDialog('));
 assert.ok(screen.includes('BackHandler('));
});
test('acknowledged create stays bound to editor until exact readback', () => {
 assert.match(screen, /createSubmitted/);
 assert.match(screen, /savedTaskId/);
 assert.match(screen, /data\?\.tasks\?\.any \{it\.id==state\.savedTaskId && \(expectedWindow==null \|\| it\.completionWindow==expectedWindow\)\}/);
 assert.match(screen, /Created task is not available/);
 assert.match(screen, /onFinishCreateEditor/);
});
test('a read-only occurrence computes its next date from the saved recurrence, not the list horizon', () => {
 const details=screen.slice(screen.indexOf('private fun TaskDetails('),screen.indexOf('private fun TaskEditor('));
 assert.match(details,/savedSchedule\.schedulePreview\(opens,[^)]*\)\?\.takeIf \{it\.opens==opens\}\?\.next/);
 assert.ok(!details.includes('data.today+data.upcoming'));
});
test('tapping the selected deadline option does not update the draft', () => {
 assert.match(screen,/\.selectable\(selected,enabled,Role\.RadioButton,onClick=\{if\(!selected\) choose\(\)\}\)/);
});
test('write recovery remains visible with the pinned submit actions', () => {
 const editor=screen.slice(screen.indexOf('private fun TaskEditor('),screen.indexOf('private fun DeadlineOption'));
 const footer=editor.slice(editor.indexOf('HorizontalDivider(color=ChecklistTrack)'));
 assert.ok(footer.includes('networkError') && footer.includes('pendingCreate') && footer.includes('Text("Refresh")'));
});
