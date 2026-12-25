import test from 'node:test';
import assert from 'node:assert/strict';
import * as checklist from '../../apps/web/interactions.mjs';
import * as dates from '../../apps/web/state.mjs';
import * as display from '../../apps/web/checklist.mjs';

const day='2026-12-13';
const row=(id,dueDate,fields={})=>({occurrenceId:`${id}@${dueDate}`,taskId:id,title:id,dueDate,repeat:'daily',completed:false,...fields});
const overdue=row('old','2026-11-01',{overdue:true});
const today=row('today',day);
const window=(id,deadline,fields)=>row(id,'2026-11-30',{deadline,...fields});
const early=window('early','2026-12-14',{completed:true});
const seven=window('seven','2026-12-21');
const eight=window('eight','2026-12-22');
const thirty=window('thirty','2027-01-13');
const thirtyOne=window('thirty-one','2027-01-14');
const noReset=row('unbounded','2026-11-30');
const future=row('future','2026-12-14');
const expired=window('expired',day,{completed:true});
const doneOld={...overdue,completed:true};
const state={date:day,tasks:[{id:'unbounded',completionWindow:true}],calendar:[thirty,seven,eight,thirtyOne,noReset,today,overdue,early,expired,future],today:[today,overdue,expired],upcoming:[future]};

test('rolling checklist uses started calendar occurrences and inclusive final days',()=>{
  const groups=checklist.checklistGroups?.(state)?.map(g=>[g.key,g.rows.map(({row,due})=>[row.taskId,due])]);
  assert.deepEqual(groups,[['overdue',[['old','2026-11-01']]],['today',[['today',day],['early',day]]],['soon',[['seven','2026-12-20']]],['later',[['eight','2026-12-21'],['thirty','2027-01-12'],['thirty-one','2027-01-13'],['unbounded',null]]]]);
});

test('legacy fallback is used only when calendar is omitted',()=>{
  assert.deepEqual(checklist.checklistGroups?.({...state,calendar:[]}),[]);
  const groups=checklist.checklistGroups?.({...state,calendar:undefined,today:[today,expired,seven,overdue,doneOld,noReset,thirtyOne,early]});
  assert.deepEqual(groups?.map(g=>[g.key,g.rows.map(({row})=>row.taskId)]),[['overdue',['old']],['today',['today','early']],['soon',['seven']],['later',['thirty-one','unbounded']]]);
});

test('Later keeps its rail but shows no pace when only undated work remains',()=>{
  const snapshot={...state,calendar:[noReset,{...thirtyOne,completed:true}]};
  const {html,paces}=display.checklistMarkup(snapshot,{query:'',groupOpen:()=>true,archiveOpen:false,writable:true,now:new Date(2026,11,13,12)});
  assert.match(html,/Later: Dec 21 onward/);
  assert.match(html,/<progress class="completion-rail" max="2" value="1"/);
  assert.match(html,/unbounded/);
  assert.doesNotMatch(html,/All done|data-pace="later"/);
  assert.deepEqual(paces,[]);
});

test('yearly window preview matches Later',()=>{
  const draft={repeat:'yearly',interval:1,startDate:day,completionWindow:true};
  assert.match(display.scheduleTimeline(draft,day),/<dt>On Today<\/dt><dd>Later: Dec 21 onward<\/dd>/);
});

test('a legacy undated window that opens today keeps its Later rail on completion and Undo',()=>{
  const current={...row('unbounded',day),repeat:'yearly'};
  const older={...noReset,completed:true,repeat:'yearly'};
  const options={query:'',groupOpen:()=>true,archiveOpen:true,writable:true,now:new Date(2026,11,13,12)};
  for (const completed of [false,true,false]) {
    const snapshot={...state,calendar:undefined,today:[older,{...current,completed}]};
    const {html}=display.checklistMarkup(snapshot,options);
    assert.match(html,new RegExp(`<progress class="completion-rail" max="1" value="${Number(completed)}"`));
    assert.equal(checklist.occurrenceActions(snapshot,current.occurrenceId,true,false,day).undo,completed);
  }
});

test('historical completion without a current destination cannot be undone',()=>{
  const historic=row('today','2026-12-12',{completed:true});
  assert.equal(checklist.occurrenceActions({...state,today:[historic,today]},historic.occurrenceId,true,false,day).undo,false);
  assert.equal(checklist.occurrenceActions({...state,calendar:undefined,today:[historic]},historic.occurrenceId,true,false,day).undo,false);
  assert.equal(checklist.occurrenceActions({...state,today:[early]},early.occurrenceId,true,false,day).undo,true);
  assert.equal(checklist.occurrenceActions(state,seven.occurrenceId,true,false,day).complete,true);
});

test('rolling pace uses the tightest cumulative deadline and local zoned midnight',()=>{
  const noon=new Date(2026,11,13,12);
  assert.equal(checklist.deadlinePace?.(noon,[day,day],true).rate,1);
  assert.equal(checklist.deadlinePace?.(noon,[...Array(4).fill('2026-12-14'),'2026-12-20'],false).rate,3);
  assert.equal(checklist.deadlinePace?.(noon,[],true).rate,0);
  const previous=process.env.TZ;
  try {
    process.env.TZ='America/Los_Angeles';
    assert.equal(checklist.deadlinePace?.(new Date(2026,2,8),[],true).wait,23*3600000);
    assert.equal(checklist.deadlinePace?.(new Date(2026,10,1),[],true).wait,25*3600000);
  } finally { if(previous===undefined) delete process.env.TZ; else process.env.TZ=previous; }
});

test('matching returns ranges in the original title and supports literal symbols',()=>{
  assert.deepEqual(checklist.matchRanges?.('🦊 Straẞe and shelves','SHELV str'),[[3,6],[14,19]]);
  assert.deepEqual(checklist.matchRanges?.('🦊 A+b','🦊'),[[0,2]]);
  assert.deepEqual(checklist.matchRanges?.('A+b','+'),[[1,2]]);
  assert.deepEqual(checklist.matchRanges?.('shelves','shleves'),[[0,7]]);
  assert.deepEqual(checklist.matchRanges?.('shelves','wallet'),null);
  assert.deepEqual(checklist.matchRanges?.('shelves',' '),[]);
});

test('schedule timeline retains the monthly anchor and reports the immediate weekly successor',()=>{
  const schedule={repeat:'monthly',interval:1,startDate:'2026-01-31',completionWindow:true};
  assert.deepEqual(dates.scheduleAround?.(schedule,'2026-02-27'), {current:'2026-01-31',next:'2026-02-28'});
  assert.deepEqual(dates.scheduleAround?.(schedule,'2026-02-28'), {current:'2026-02-28',next:'2026-03-31'});
  const weekly={repeat:'weekly',interval:2,startDate:'2026-12-10',weekdays:[1,3,5]};
  assert.deepEqual(dates.scheduleAround?.(weekly,'2026-12-09'), {current:null,next:'2026-12-11'});
  assert.deepEqual(dates.scheduleAround?.(weekly,'2026-12-21'), {current:'2026-12-21',next:'2026-12-23'});
});

test('Today rows show relative calendar days and the absolute due date',()=>{
  const yesterday=row('yesterday','2026-12-12');
  const snapshot={...state,calendar:[...state.calendar,yesterday],today:[...state.today,yesterday]};
  const options={query:'',groupOpen:()=>true,archiveOpen:true,writable:true,now:new Date(2026,11,13,12)};
  for (const data of [snapshot,{...snapshot,calendar:undefined,today:[...snapshot.today,seven]}]) {
    const {html}=display.checklistMarkup(data,options);
    assert.ok(html.includes('<small>Due today - <time datetime="2026-12-13">Dec 13</time></small>'),'due-today subtitle');
    assert.match(html,/<small>Due 1 day ago - <time datetime="2026-12-12">Dec 12<\/time><\/small>/);
    assert.match(html,/<small>Due 42 days ago - <time datetime="2026-11-01">Nov 1<\/time><\/small>/);
    assert.match(html,/<small>Due in 7 days - <time datetime="2026-12-20">Dec 20<\/time><\/small>/);
  }
  assert.match(display.checklistMarkup(snapshot,options).html,/<small>No scheduled reset<\/small>/);
});

test('catalog renders one saved task, not its occurrences, and marks matching title spans only',()=>{
  const daily={id:'daily',title:'Replace 🦊 <filter>',repeat:'daily',interval:2,startDate:day,completionWindow:true};
  const once={id:'once',title:'Current filter',repeat:'once',interval:1,startDate:'2026-12-12'};
  const finished={...row(once.id,once.startDate,{repeat:'once'}),completed:true};
  const snapshot={date:day,tasks:[daily,once],calendar:[finished],today:[],upcoming:[future,future]};
  const html=display.catalogMarkup(snapshot,'fitler');
  assert.deepEqual([...html.matchAll(/data-task-open="([^"]+)"/g)].map(match=>match[1]),['once','daily']);
  assert.match(html,/One time · Completed · Originally due/);
  assert.match(html,/Replace 🦊 &lt;<mark>filter<\/mark>&gt;/);
  assert.match(html,/Every 2 days · Started <time[^>]*>[^<]+<\/time> · Completion window/);
  assert.doesNotMatch(html,/<button[^>]+(?:data-complete|data-undo|data-menu-trigger)/);
  assert.match(display.catalogMarkup(snapshot,'other things'),/No tasks match your search\./);
  assert.match(display.catalogMarkup({...snapshot,tasks:[]},''),/No tasks yet\./);
});
