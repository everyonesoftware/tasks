import test from 'node:test';
import assert from 'node:assert/strict';
import * as weekly from '../../apps/web/state.mjs';

test('weekly preview skips dates before start and anchors multiweek intervals on Monday', () => {
  assert.deepEqual(weekly.nextWeeklyDates?.('2026-12-10', '2026-12-10', 2, [1,3,5]),
    ['2026-12-11','2026-12-21','2026-12-23']);
  assert.deepEqual(weekly.nextWeeklyDates?.('2026-12-10', '2026-12-15', 2, [1,3,5]),
    ['2026-12-21','2026-12-23','2026-12-25']);
  assert.deepEqual(weekly.nextWeeklyDates?.('2026-12-10', '2026-12-23', 2, [1,3,5]),
    ['2026-12-23','2026-12-25','2027-01-04']);
});

test('weekly preview accepts only valid drafts and stops at the supported date boundary', () => {
  assert.deepEqual(weekly.nextWeeklyDates?.('9999-12-31', '9999-12-30', 1, [5]), ['9999-12-31']);
  for (const draft of [
    ['2026-02-30','2026-12-01',1,[1]], ['','2026-12-01',1,[1]], ['2026-12-01','',1,[1]],
    ['0000-12-01','0001-12-01',1,[1]], ['2026-12-01','2026-12-01',1,[]],
    ['2026-12-01','2026-12-01',0,[1]], ['2026-12-01','2026-12-01',1.5,[1]],
    ['2026-12-01','2026-12-01',366,[1]], ['2026-12-01','2026-12-01',1,[0]],
  ]) assert.deepEqual(weekly.nextWeeklyDates?.(...draft), [], JSON.stringify(draft));
});

test('the start date derives a legacy ISO weekday without a local-time offset', () => {
  assert.equal(weekly.weekdayOf?.('2026-12-06'), 7);
  assert.equal(weekly.weekdayOf?.('2026-12-07'), 1);
  assert.equal(weekly.weekdayOf?.('0001-01-01'), 1);
  assert.equal(weekly.weekdayOf?.('2026-02-29'), null);
});

test('state accepts optional weekly days on tasks and does not require them on occurrences', () => {
  const date = '2026-12-01';
  const task = {id:'weekly',title:'Task',notes:'',category:'Personal',repeat:'weekly',interval:2,startDate:date,priority:0};
  const state = {date,tasks:[],today:[],upcoming:[{...task,taskId:task.id,occurrenceId:'weekly@2026-12-02',dueDate:'2026-12-02',completed:false,overdue:false}],progress:{completed:0,total:0}};
  const read = row => weekly.readCachedState(JSON.stringify({state:{...state,tasks:[row]},savedAt:'saved'}),date);
  assert.ok(read(task));
  assert.ok(read({...task,weekdays:[1,3,5]}));
  for (const weekdays of [[],null,[0],[8],['1'],[1,1],[5,3],[1.5]]) assert.equal(read({...task,weekdays}),null,JSON.stringify(weekdays));
  assert.equal(read({...task,repeat:'daily',weekdays:[1]}),null);
});
