import {escapeHTML as esc, scheduleAround, weekdayOf} from './state.mjs';
import {checklistGroups, groupHeading, deadlinePace, occurrenceActions, matchRanges, effectiveDue, formatDay, rollingGroup, calendarDaysBetween} from './interactions.mjs';

const icons={
  plus:'<path d="M5 12h14M12 5v14"/>',
  search:'<circle cx="10.5" cy="10.5" r="6"/><path d="m15 15 5 5"/>',
  close:'<path d="m6 6 12 12M18 6 6 18"/>',
  settings:'<path d="M10 3h4l.7 2.5 1.8 1 2.5-.6 2 3.5-1.8 1.9v2l1.8 1.9-2 3.5-2.5-.6-1.8 1L14 21h-4l-.7-2.5-1.8-1-2.5.6-2-3.5 1.8-1.9v-2L3 9.4l2-3.5 2.5.6 1.8-1z"/><circle cx="12" cy="12" r="3"/>',
  list:'<path d="M9 5h12M9 12h12M9 19h12M3 5h1m-1 7h1m-1 7h1"/>',
  next:'<path d="m9 6 6 6-6 6"/>',
  more:'<circle cx="5" cy="12" r="1"/><circle cx="12" cy="12" r="1"/><circle cx="19" cy="12" r="1"/>',
  down:'<path d="m7 10 5 5 5-5"/>',
  back:'<path d="M19 12H5m6-6-6 6 6 6"/>',
  edit:'<path d="m4 16 12-12a2 2 0 0 1 3 3L7 19l-4 1 1-4zm10-10 3 3"/>',
};
export const icon=name=>`<svg aria-hidden="true" viewBox="0 0 24 24">${icons[name]}</svg>`;
export const time=date=>`<time datetime="${esc(date)}">${formatDay(date)}</time>`;
function dueTiming(due,date) {
  if (!due) return 'No scheduled reset';
  const offset=calendarDaysBetween(date,due), count=Math.abs(offset);
  const days=`${count} ${count===1?'day':'days'}`;
  const relative=offset===0?'today':offset<0?`${days} ago`:`in ${days}`;
  return `Due ${relative} - ${time(due)}`;
}
const days=['Mon','Tue','Wed','Thu','Fri','Sat','Sun'];
export const schedule=task=>task.repeat==='once' ? 'Does not repeat' : `Every ${task.interval===1 ? '' : `${task.interval} `}${({daily:'day',weekly:'week',monthly:'month',yearly:'year'})[task.repeat]}${task.interval===1 ? '' : 's'}`;

function highlighted(title,spans) {
  let end=0,out='';
  for (const [from,to] of spans) { out+=`${esc(title.slice(end,from))}<mark>${esc(title.slice(from,to))}</mark>`; end=to; }
  return out+esc(title.slice(end));
}
const fullDate=new Intl.DateTimeFormat(undefined,{timeZone:'UTC',month:'short',day:'numeric',year:'numeric'});
const catalogDate=value=>`<time datetime="${esc(value)}">${fullDate.format(new Date(`${value}T00:00:00Z`))}</time>`;
export function catalogMarkup(state,query) {
  const completions=new Set((state.calendar ?? state.today).filter(row=>row.repeat==='once' && row.completed).map(row=>row.occurrenceId));
  const matching=state.tasks.flatMap(task=>{
    const spans=matchRanges(task.title,query);
    return spans ? [{task,spans}] : [];
  }).sort((a,b)=>a.task.title.localeCompare(b.task.title) || a.task.id.localeCompare(b.task.id));
  const rows=matching.map(({task,spans})=>{
    const start=catalogDate(task.startDate);
    const timing=task.repeat==='once'
      ? `One time · ${completions.has(`${task.id}@${task.startDate}`)?'Completed · Originally due':'Due'} ${start}`
      : `${esc(repeatSummary(task))} · ${task.startDate>state.date?'Starts':'Started'} ${start}${task.completionWindow?' · Completion window':''}`;
    return `<article class="catalog-row" data-row="${esc(task.id)}"><button type="button" class="row-copy row-open" data-task-open="${esc(task.id)}" data-focus-key="task-${esc(task.id)}"><span><strong>${highlighted(task.title,spans)}</strong><small>${timing}</small></span>${icon('next')}</button></article>`;
  }).join('');
  const filtering=Boolean(query.trim()), count=matching.length;
  const noun=filtering?(count===1?'match':'matches'):(count===1?'task':'tasks');
  return `<section id="all-tasks-page" class="task-page" aria-labelledby="all-tasks-heading"><div class="page-top"><button type="button" class="task-back" data-back-checklist>${icon('back')} Back to checklist</button></div><div class="catalog-heading"><h1 id="all-tasks-heading" tabindex="-1" data-focus-key="heading">All tasks</h1><span class="count" role="status">${count} ${noun}</span></div>${rows || `<p class="checklist-empty">${filtering?'No tasks match your search.':'No tasks yet.'}</p>`}</section>`;
}
export function taskCheck(row,state,writable) {
  const {complete,undo}=occurrenceActions(state,row.occurrenceId,true,false,state.date);
  const box=`<span class="check-box" aria-hidden="true">${row.completed?'✓':''}</span>`;
  if (!undo && !complete) return row.completed ? `<span class="task-check readonly" title="Completion can’t be undone">${box}<span class="sr-only">Completed; can’t be undone</span></span>` : '';
  return `<button class="task-check" type="button" role="checkbox" aria-checked="${row.completed}" aria-label="${row.completed?'Restore':'Complete'} ${esc(row.title)}" data-${row.completed?'undo':'complete'}="${esc(row.occurrenceId)}" data-focus-key="check-${esc(row.occurrenceId)}" ${writable?'':'disabled'}>${box}</button>`;
}
function checklistRow(row,due,spans,state,writable) {
  return `<div class="checklist-row${row.completed?' done-row':''}" data-row="${esc(row.occurrenceId)}">${taskCheck(row,state,writable)}<button type="button" class="row-copy row-open" data-pick="${esc(row.occurrenceId)}" data-focus-key="pick-${esc(row.occurrenceId)}" aria-label="${esc(row.title)}"><strong>${highlighted(row.title,spans)}</strong><small>${dueTiming(due,state.date)}</small></button></div>`;
}
// Go's RFC3339 precision can exceed milliseconds. Break an equal-millisecond tie
// with equally padded fractional seconds, rather than treating .1Z as older than Z.
const instant=row=>{
  const text=typeof row.completedAt==='string' ? row.completedAt : '';
  return [Date.parse(text)||0,(text.match(/\.(\d+)/)?.[1] ?? '').padEnd(9,'0')];
};
export function completedRows(state) {
  return state.today.filter(row=>row.completed).map(row=>({row,at:instant(row)}))
    .sort((a,b)=>b.at[0]-a.at[0] || b.at[1].localeCompare(a.at[1])).map(entry=>entry.row);
}
export function pacePresentation(now,dates,hourly) {
  const {rate,wait}=deadlinePace(now,dates,hourly);
  const tone=rate>=(hourly?3:5)?'high':rate>=(hourly?2:3)?'steady':'';
  return {text:rate?`${rate} ${rate===1?'task':'tasks'}/${hourly?'hr':'day'}`:'All done',tone,wait};
}
export function checklistMarkup(state,{query,groupOpen,archiveOpen,writable,now}) {
  const groups=checklistGroups(state), paces=[];
  let hits=0;
  const pending=groups.map(({key,rows})=>{
    const title=groupHeading(key,state.date), unfinished=rows.filter(({row})=>!row.completed);
    const total=rows.length, count=total-unfinished.length, paced=['today','soon','later'].includes(key);
    const visible=unfinished.flatMap(({row,due})=>{
      const spans=matchRanges(row.title,query);
      if (!spans) return [];
      hits++; return [checklistRow(row,due,spans,state,writable)];
    });
    const open=groupOpen(key);
    let pace='', rail='';
    if (paced) {
      const hourly=key==='today', dates=unfinished.map(({due})=>due).filter(due=>due!==null);
      if (dates.length || !unfinished.length) {
        const info=pacePresentation(now,dates,hourly);
        pace=`<span class="pace ${info.tone}" data-pace="${key}">${info.text}</span>`;
        paces.push({key,dates,hourly});
      }
      rail=`<progress class="completion-rail" max="${total}" value="${count}" aria-label="${esc(title)} completion"></progress>`;
    }
    return `<section class="due-group" data-group="${key}" aria-labelledby="heading-${key}"><div class="group-head"><h2 id="heading-${key}"><button type="button" class="group-toggle" data-group-toggle="${key}" data-focus-key="group-${key}" aria-expanded="${open}" aria-controls="group-${key}">${esc(title)}${icon('down')}</button></h2><span class="count" aria-label="${paced?`${count} of ${total} complete`:`${unfinished.length} remaining`}">${paced?`${count} / ${total}`:unfinished.length}</span>${pace}</div>${rail}<div id="group-${key}" ${open?'':'hidden'}>${visible.join('')}</div></section>`;
  }).join('');
  const history=completedRows(state), windows=new Set(state.tasks.filter(t=>t.completionWindow).map(t=>t.id));
  const done=history.flatMap(row=>{
    const spans=matchRanges(row.title,query);
    if (!spans) return [];
    hits++;
    return [checklistRow(row,effectiveDue(row,windows.has(row.taskId)),spans,state,writable)];
  });
  const archive=history.length ? `<details id="completed" class="completed" ${archiveOpen?'open':''}><summary data-focus-key="completed">Completed today <span class="count">${history.length}</span>${icon('down')}</summary>${done.join('')}</details>` : '';
  const empty=query.trim() && !hits ? '<p class="checklist-empty">No tasks match your search.</p>' : !groups.length && !history.length ? `<p class="checklist-empty">${state.tasks.length?'No tasks due.':'No tasks yet.'}</p>${state.tasks.length?'':'<button class="primary" data-add>Add your first task</button>'}` : '';
  return {html:`<section id="checklist" aria-label="Today" tabindex="-1" data-focus-key="checklist">${pending}${archive}${empty}</section>`,paces};
}

// Reuse rendered groups and rows by key, not snapshot object
// identity. Markup remains the source of truth for labels and action eligibility.
function nodeKey(node) {
  return node.nodeType===1
    ? `${node.localName}:${node.id || node.getAttribute('data-group') || node.getAttribute('data-row') || ''}`
    : node.nodeType;
}
export function reconcileChildren(parent,next) {
  const available=new Map();
  for (const child of parent.childNodes) {
    const key=nodeKey(child);
    if (!available.has(key)) available.set(key,[]);
    available.get(key).push(child);
  }
  const pairs=[...next.childNodes].map(child=>[available.get(nodeKey(child))?.shift(),child]);
  // Remove obsolete nodes before ordering survivors, so a deletion before a
  // focused row does not require detaching or moving the focused row itself.
  for (const unused of available.values()) for (const child of unused) child.remove();
  let at=parent.firstChild;
  for (const [current,nextChild] of pairs) {
    const child=current ?? nextChild;
    if (child!==at) {
      if (current && parent.moveBefore) parent.moveBefore(child,at);
      else parent.insertBefore(child,at);
    }
    if (current && !child.isEqualNode(nextChild)) {
      if (child.nodeType!==1) child.nodeValue=nextChild.nodeValue;
      else {
        for (const {name} of [...child.attributes]) if (!nextChild.hasAttribute(name)) child.removeAttribute(name);
        for (const {name,value} of nextChild.attributes) if (child.getAttribute(name)!==value) child.setAttribute(name,value);
        reconcileChildren(child,nextChild);
      }
    }
    at=child.nextSibling;
  }
}
export function reconcileChecklist(view,html) {
  if (view.firstElementChild?.id!=='checklist') { view.innerHTML=html; return; }
  const template=document.createElement('template');
  template.innerHTML=html;
  reconcileChildren(view,template.content);
}

function scheduleList(items) {
  return `<dl>${items.map(([label,value])=>`<div><dt>${label}</dt><dd>${value}</dd></div>`).join('')}</dl>`;
}
const repeatSummary=task=>schedule(task)+(task.repeat==='weekly' ? ` · ${(task.weekdays ?? [weekdayOf(task.startDate)]).map(day=>days[day-1]).join(', ')}` : '');
export function detailSchedule(task,row) {
  const source=task ?? row, window=Boolean(row?.deadline || task?.completionWindow);
  const repeat=task?repeatSummary(task):schedule(source);
  const occurrence=row?.dueDate;
  const around=task && occurrence ? scheduleAround(task,occurrence) : null;
  const next=row?.deadline ?? (around?.current===occurrence ? around?.next : null);
  const due=row ? effectiveDue(row,window) : null;
  return scheduleList([
    ['Repeat',esc(repeat)],
    ...(occurrence && window ? [['Opens',time(occurrence)]] : []),
    ...(occurrence ? [[window?'Finish by':'Due',due ? time(due)+(window?' · End of day':'') : 'No scheduled reset']] : task ? [['Starts',time(task.startDate)]] : []),
    ...(next ? [['Next occurrence',time(next)]] : []),
  ]);
}
export function scheduleTimeline(draft,date) {
  const around=scheduleAround(draft,date), opening=around.current ?? around.next;
  if (!opening) return '<p class="muted">Enter a valid date and repeat schedule.</p>';
  const next=around.current ? around.next : scheduleAround(draft,opening).next;
  const window=draft.completionWindow===true;
  const due=effectiveDue({dueDate:opening,deadline:window?next:undefined},window);
  const placement=opening>date ? 'Not shown until its first occurrence opens.' : groupHeading(rollingGroup(date,due,window),date);
  return scheduleList([
    ['Opens',time(opening)],
    [window?'Finish by':'Due',due ? `${time(due)} · End of day` : 'No scheduled reset'],
    ['Next occurrence',next?time(next):draft.repeat==='once'?'Does not repeat':'No scheduled occurrence'],
    ['If missed',window?'This window expires when the next one opens.':'The task becomes overdue until its schedule advances.'],
    ['On Today',esc(placement)],
  ]);
}
