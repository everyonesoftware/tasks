export function isCurrentRefresh(startVersion, mutationVersion, pending) {
  return startVersion === mutationVersion && !pending;
}

export function canMutate(state, connected, pending, date) {
  return Boolean(state && state.date === date && connected && !pending);
}

export function escapeHTML(value) {
  return String(value ?? '').replace(/[&<>"']/g, char => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[char]));
}

const dayMillis = 86_400_000;
function midnight(value) {
  if (typeof value !== 'string' || !/^\d{4}-\d\d-\d\d$/.test(value) || value.startsWith('0000')) return NaN;
  const date = new Date(`${value}T00:00:00Z`);
  return Number.isFinite(+date) && date.toISOString().slice(0,10) === value ? +date : NaN;
}

export function weekdayOf(value) {
  const time = midnight(value);
  return Number.isFinite(time) ? new Date(time).getUTCDay() || 7 : null;
}

function validWeekdays(days) {
  return Array.isArray(days) && days.length > 0 && days.every((day, index) =>
    Number.isInteger(day) && day >= 1 && day <= 7 && (!index || day > days[index - 1]));
}

export function nextWeeklyDates(startDate, fromDate, interval, days) {
  const start = midnight(startDate), floor = Math.max(start, midnight(fromDate));
  if (!Number.isFinite(floor) || !Number.isInteger(interval) || interval < 1 || interval > 365 || !validWeekdays(days)) return [];
  const monday = start - (weekdayOf(startDate) - 1) * dayMillis;
  const period = interval * 7 * dayMillis;
  const lastDate = midnight('9999-12-31');
  const dates = [];
  for (let week = monday + Math.floor((floor - monday) / period) * period; week <= lastDate; week += period) {
    for (const day of days) {
      const time = week + (day - 1) * dayMillis;
      if (time < floor || time > lastDate) continue;
      dates.push(new Date(time).toISOString().slice(0,10));
      if (dates.length === 3) return dates;
    }
  }
  return dates;
}

export function scheduleAround({startDate, repeat, interval, weekdays}, on) {
  const start=midnight(startDate), day=midnight(on), max=midnight('9999-12-31');
  const iso=value=>Number.isFinite(value) && value<=max ? new Date(value).toISOString().slice(0,10) : null;
  const empty={current:null,next:null};
  if (!Number.isFinite(start) || !Number.isFinite(day) || !Number.isInteger(interval) || interval<1 || interval>365) return empty;
  if (repeat==='weekly') {
    const days=weekdays ?? [weekdayOf(startDate)];
    if (!validWeekdays(days)) return empty;
    const monday=start-(weekdayOf(startDate)-1)*dayMillis, step=interval*7*dayMillis;
    let current=-Infinity,next=Infinity;
    for (const weekday of days) {
      let first=monday+(weekday-1)*dayMillis;
      if (first<start) first+=step;
      if (day<first) { next=Math.min(next,first); continue; }
      const previous=first+Math.floor((day-first)/step)*step;
      current=Math.max(current,previous); next=Math.min(next,previous+step);
    }
    return {current:iso(current),next:iso(next)};
  }
  if (day<start) return {current:null,next:startDate};
  if (repeat==='once') return {current:startDate,next:null};
  if (repeat==='daily') {
    const step=interval*dayMillis, current=start+Math.floor((day-start)/step)*step;
    return {current:iso(current),next:iso(current+step)};
  }
  if (repeat!=='monthly' && repeat!=='yearly') return empty;
  const anchor=new Date(start), date=new Date(day), step=interval*(repeat==='yearly'?12:1);
  const base=anchor.getUTCFullYear()*12+anchor.getUTCMonth();
  const occurrence=index=>{
    const month=base+index*step, y=Math.floor(month/12), m=month%12;
    const result=new Date(0);
    result.setUTCFullYear(y,m+1,0);
    result.setUTCFullYear(y,m,Math.min(result.getUTCDate(),anchor.getUTCDate()));
    return +result;
  };
  let index=Math.floor((date.getUTCFullYear()*12+date.getUTCMonth()-base)/step);
  if (occurrence(index)>day) index--;
  return {current:iso(occurrence(index)),next:iso(occurrence(index+1))};
}

export function readCachedState(raw, date) {
  try {
    const cache = JSON.parse(raw);
    const s = cache?.state;
    const fieldsValid = row => row && ['title','notes','category','repeat'].every(key => typeof row[key] === 'string') && ['once','daily','weekly','monthly','yearly'].includes(row.repeat) && Number.isInteger(row.interval) && row.interval >= 1 && row.interval <= 365 && Number.isInteger(row.priority) && row.priority >= 0 && row.priority <= 2;
    const isoDate = value => Number.isFinite(midnight(value));
    const taskValid = row => fieldsValid(row) && typeof row.id === 'string' && isoDate(row.startDate) &&
      (row.completionWindow === undefined || (row.completionWindow === true && ['daily','weekly','monthly','yearly'].includes(row.repeat))) &&
      (row.weekdays === undefined || (row.repeat === 'weekly' && validWeekdays(row.weekdays)));
    const occurrenceValid = row => fieldsValid(row) && typeof row.occurrenceId === 'string' && typeof row.taskId === 'string' && isoDate(row.dueDate) && typeof row.completed === 'boolean' && typeof row.overdue === 'boolean' &&
      (row.deadline === undefined || (isoDate(row.deadline) && row.deadline > row.dueDate));
    const p = s?.progress;
    const valid = s?.date === date && isoDate(date) && ['tasks','today','upcoming'].every(key => Array.isArray(s[key])) && s.tasks.every(taskValid) && s.today.every(occurrenceValid) && s.upcoming.every(occurrenceValid) && (s.calendar === undefined || Array.isArray(s.calendar) && s.calendar.every(occurrenceValid)) && p && Number.isInteger(p.completed) && Number.isInteger(p.total) && p.completed >= 0 && p.total >= p.completed && typeof cache.savedAt === 'string';
    return valid ? cache : null;
  } catch { return null; }
}
