export function createCompletedDisclosure() {
  let date = '', open = false;
  return {
    read(nextDate, observed) {
      if (nextDate && date !== nextDate) { date = nextDate; open = false; }
      else if (observed !== undefined) open = Boolean(observed);
      return open;
    },
    reset() { date = ''; open = false; }
  };
}

const dayMs = 86_400_000;
export const calendarDaysBetween = (from,to) => (Date.parse(to)-Date.parse(from))/dayMs;
export function plusDays(date, days) {
  const time = Date.parse(`${date}T00:00:00Z`) + dayMs * days;
  if (!Number.isFinite(time)) return null;
  const result = new Date(time).toISOString().slice(0,10);
  return /^\d{4}-\d\d-\d\d$/.test(result) && !result.startsWith('0000') ? result : null;
}
export const shortDate = new Intl.DateTimeFormat('en-US',{timeZone:'UTC',month:'short',day:'numeric'});
export const formatDay = date => shortDate.format(new Date(`${date}T00:00:00Z`));
const range = (a,b) => `${formatDay(a)} - ${a.slice(0,7)===b.slice(0,7) ? Number(b.slice(8)) : formatDay(b)}`;
export function groupHeading(key,date) {
  if (key === 'today') return `Today: ${formatDay(date)}`;
  if (key === 'soon') {
    const a=plusDays(date,1), b=plusDays(date,7) ?? '9999-12-31';
    return a ? `Soon: ${range(a,b)}` : 'Soon';
  }
  if (key === 'later') return `Later: ${formatDay(plusDays(date,8) ?? '9999-12-31')} onward`;
  return 'Overdue';
}
const isOpen = (row,date) => row.dueDate <= date && (!row.deadline || date < row.deadline);
// Legacy Today may contain an older completion without the latest cycle.
const isCurrentLegacyRow = (row,date) => row.repeat==='once' || row.dueDate===date || Boolean(row.deadline);
export const effectiveDue = (row,window) => row.deadline ? plusDays(row.deadline,-1) : window ? null : row.dueDate;
export function rollingGroup(day,due,window) {
  if (due===null) return window ? 'later' : null;
  const offset=calendarDaysBetween(day,due);
  if (offset === 0) return 'today';
  if (offset > 0 && offset <= 7) return 'soon';
  if (offset > 7) return 'later';
  return window ? null : 'overdue';
}
export function checklistGroups(state) {
  const {date,calendar,today}=state;
  const windows=new Set(state.tasks?.filter(t=>t.completionWindow).map(t=>t.id));
  const keys=['overdue','today','soon','later'];
  const buckets=Object.fromEntries(keys.map(key=>[key,[]]));
  const seen=new Set();
  for (const row of calendar ?? today) {
    if (!isOpen(row,date) || seen.has(row.occurrenceId)) continue;
    seen.add(row.occurrenceId);
    const window=Boolean(row.deadline || windows.has(row.taskId));
    const due=effectiveDue(row,window);
    const key=rollingGroup(date,due,window);
    if (!key || (row.completed && (key==='overdue' || (!calendar && !isCurrentLegacyRow(row,date))))) continue;
    buckets[key].push({row,due});
  }
  return keys.filter(key=>buckets[key].length).map(key=>({key,rows:buckets[key].sort((a,b)=>(a.due ?? '9999-12-32').localeCompare(b.due ?? '9999-12-32'))}));
}

// Legacy Today can contain an older history row without its newer completed cycle.
export function actionableOccurrence(state,id,date) {
  if (state?.date !== date) return null;
  const entry=(state.calendar ?? state.today).find(row=>row.occurrenceId===id && isOpen(row,date));
  if (!entry?.completed) return entry ?? null;
  if (!state.today.some(row=>row.occurrenceId===id && row.completed)) return null;
  if (state.calendar || isCurrentLegacyRow(entry,date)) return entry;
  return null;
}
export function occurrenceActions(state,id,connected,pending,date) {
  const row=connected && !pending ? actionableOccurrence(state,id,date) : null;
  return {complete:Boolean(row && !row.completed),undo:Boolean(row?.completed)};
}

export function deadlinePace(now,dates,hourly) {
  const unit=hourly ? 3_600_000 : dayMs;
  const end=date=>{
    const [year,month,day]=date.split('-').map(Number);
    const midnight=new Date(now); midnight.setFullYear(year,month-1,day+1); midnight.setHours(0,0,0,0);
    return Math.max(1,midnight-now);
  };
  const midnight=new Date(now.getTime()); midnight.setHours(24,0,0,0);
  let wait=Math.max(1,midnight-now), rate=0;
  const targets=[...dates].sort().map((date,i)=>[(i+1)*unit,end(date)]);
  for (const [work,time] of targets) rate=Math.max(rate,Math.ceil(work/time));
  for (const [work,time] of targets) wait=Math.min(wait,time-Math.floor((work-1)/rate));
  return {rate,wait};
}

const fold=char=>{
  const uppercase=char.toUpperCase();
  return [...uppercase].length===1 ? uppercase.toLowerCase() : char.toLowerCase();
};
function words(text) {
  return Array.from(text.matchAll(/[\p{L}\p{Nd}\p{M}]+/gu),match=>{
    const offsets=[match.index], letters=[];
    for (const char of match[0]) { letters.push(fold(char)); offsets.push(offsets.at(-1)+char.length); }
    return {letters,offsets};
  });
}
function prefixDistances(token,word,width) {
  let older, previous=Array.from({length:width+1},(_,i)=>i);
  for (let i=1;i<=token.length;i++) {
    const current=[i];
    for (let j=1;j<=width;j++) {
      current[j]=Math.min(previous[j]+1,current[j-1]+1,previous[j-1]+Number(token[i-1]!==word[j-1]));
      if (i>1 && j>1 && token[i-1]===word[j-2] && token[i-2]===word[j-1]) current[j]=Math.min(current[j],older[j-2]+1);
    }
    older=previous; previous=current;
  }
  return previous;
}
function matchToken(token,titleWords) {
  const size=token.length;
  for (const {letters,offsets} of titleWords) {
    for (let start=0;start<=letters.length-size;start++) if (token.every((c,i)=>c===letters[start+i])) return [offsets[start],offsets[start+size]];
  }
  if (size<3) return null;
  const limit=size<6 ? 1 : 2;
  let span=null,best=limit+1,bestGap=Infinity;
  for (const {letters,offsets} of titleWords) {
    const width=Math.min(letters.length,size+limit);
    if (width<size-limit) continue;
    const distances=prefixDistances(token,letters,width);
    for (let n=size-limit;n<=width;n++) {
      const distance=distances[n],gap=Math.abs(n-size);
      if (distance<best || (distance===best && distance<=limit && gap<bestGap)) {
        best=distance; bestGap=gap; span=[offsets[0],offsets[n]];
      }
    }
  }
  return span;
}
export function matchRanges(title,query) {
  const text=query.trim();
  if (!text) return [];
  const tokens=words(text).map(w=>w.letters);
  if (!tokens.length) { const at=title.indexOf(text); return at<0 ? null : [[at,at+text.length]]; }
  const titleWords=words(title), ranges=[];
  for (const token of tokens) {
    const span=matchToken(token,titleWords);
    if (!span) return null;
    ranges.push(span);
  }
  const merged=[];
  for (const range of ranges.sort((a,b)=>a[0]-b[0])) {
    const previous=merged.at(-1);
    if (previous && range[0]<=previous[1]) previous[1]=Math.max(previous[1],range[1]);
    else merged.push(range);
  }
  return merged;
}
