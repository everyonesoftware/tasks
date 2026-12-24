const width=600, height=180;
const reasons=new Map([
  ['baseline','Start of recorded history'], ['opened','Tasks opened'], ['completed','Tasks completed'],
  ['reopened','Tasks reopened'], ['archived','Tasks archived'], ['schedule','Schedule changed'],
  ['mixed','Multiple changes'], ['now','Current availability'],
]);

function valid(data) {
  const stamp=value=>Number.isSafeInteger(value) && Math.abs(value)<=8.64e15;
  return data && [data.from,data.to,data.recordedFrom].every(stamp) &&
    data.from<=data.recordedFrom && data.recordedFrom<=data.to && Array.isArray(data.points) &&
    data.points[0]?.at===data.recordedFrom && data.points[0]?.reason==='baseline' && data.points.at(-1)?.at===data.to &&
    data.points.every((p,i)=>p && stamp(p.at) && (!i || p.at>data.points[i-1].at) &&
      Number.isSafeInteger(p.available) && p.available>=0 && typeof p.reason==='string');
}

function geometry(data) {
  const {from,to,points}=data;
  const peak=points.reduce((max,point)=>Math.max(max,point.available),0);
  const step=Math.max(1,Math.ceil(peak/4)), top=4*step;
  const x=at=>to===from?width:+(width*(at-from)/(to-from)).toFixed(2);
  const y=available=>+(height*(1-available/top)).toFixed(2);
  const line=points.map((p,i)=>i ? `H${x(p.at)}${p.available===points[i-1].available?'':`V${y(p.available)}`}` : `M${x(p.at)} ${y(p.available)}`).join('');
  return {x,y,step,line};
}

export function createBurndown(page, read, available) {
  const $=selector=>page.querySelector(selector);
  const ranges=[...page.querySelectorAll('[data-burndown-range]')];
  const earlier=$('#burndown-earlier'), later=$('#burndown-later'), retry=$('#burndown-retry');
  const plot=$('.burndown-plot'), line=$('.burndown-line'), fill=$('.burndown-fill');
  const timeline=plot.querySelector('svg');
  const baseline=$('.burndown-baseline'), probe=$('.burndown-probe'), dot=$('.burndown-dot');
  const status=$('#burndown-status'), point=$('#burndown-point'), reason=$('#burndown-reason'), now=$('#burndown-now');
  const results=$('#burndown-results'), axis=$('.burndown-axis'), ticks=$('.burndown-ticks');
  let range='week', data, coords, zone, index, active;

  const attrs=(node,values)=>{ for (const [name,value] of Object.entries(values)) node.setAttribute(name,value); };
  const labels=(node,values)=>node.replaceChildren(...values.map(text=>Object.assign(document.createElement('span'),{textContent:text})));
  function feedback(message='',canRetry=false) {
    status.textContent=message;
    status.hidden=!message;
    retry.hidden=!canRetry;
  }
  function clear() {
    data=coords=undefined; index=-1;
    results.hidden=now.parentElement.hidden=true;
    now.textContent=point.textContent=reason.textContent='';
    axis.replaceChildren(); ticks.replaceChildren();
    line.removeAttribute('d'); fill.removeAttribute('d');
    for (const [element, properties] of [[baseline,['cx','cy']],[dot,['cx','cy']],[probe,['x1','x2']]]) {
      for (const name of properties) element.removeAttribute(name);
      element.setAttribute('visibility','hidden');
    }
  }
  function select(next) {
    index=next;
    const p=data.points[index];
    earlier.disabled=index<=0;
    later.disabled=index>=data.points.length-1;
    for (const node of [dot,probe]) node.setAttribute('visibility',p?'visible':'hidden');
    if (!p) {
      point.textContent='No recorded history at this time'; reason.textContent=''; return;
    }
    const stamp=new Intl.DateTimeFormat(undefined,{timeZone:zone,month:'short',day:'numeric',hour:'numeric',minute:'2-digit'}).format(p.at);
    point.textContent=`${stamp}${p.at===data.to?' · Now':''} · ${p.available} available`;
    reason.textContent=reasons.get(p.reason) ?? 'Availability changed';
    const x=coords.x(p.at);
    attrs(probe,{x1:x,x2:x}); attrs(dot,{cx:x,cy:coords.y(p.available)});
  }
  function draw(selectedTime) {
    coords=geometry(data);
    const {from,to,recordedFrom,points}=data;
    const first=points[0];
    const formatter=new Intl.DateTimeFormat(undefined,range==='day' ? {timeZone:zone,hour:'numeric',minute:'2-digit'} : {timeZone:zone,month:'short',day:'numeric'});
    const tickValues=[from,from+(to-from)/3,from+(to-from)*2/3,to];
    const formatted=tickValues.map((at,i)=>i===3?'Now':formatter.format(at));
    labels(ticks,formatted.map((label,i)=>i===3 || !formatted.slice(0,i).includes(label)?label:''));
    labels(axis,[4,3,2,1,0].map(i=>i*coords.step));
    line.setAttribute('d',coords.line);
    fill.setAttribute('d',`${coords.line}V${height}H${coords.x(recordedFrom)}Z`);
    attrs(baseline,{cx:coords.x(recordedFrom),cy:coords.y(first.available),visibility:points.length===1?'visible':'hidden'});
    now.textContent=points.at(-1).available;
    results.hidden=now.parentElement.hidden=false;
    select(selectedTime===undefined ? points.length-1 : points.findLastIndex(p=>p.at<=selectedTime));
  }
  function setRange(value) {
    range=value;
    for (const button of ranges) button.setAttribute('aria-pressed',String(button.dataset.burndownRange===range));
  }
  function reset(message='') {
    active?.abort(); active=undefined; clear(); feedback(message);
  }
  async function load(preserve=false) {
    if (!available()) return;
    active?.abort();
    const started=active=new AbortController();
    const {signal}=started;
    const focused=document.activeElement;
    if (!preserve) {
      if (focused===retry || results.contains(focused)) ranges.find(button=>button.dataset.burndownRange===range).focus();
      clear(); feedback('Loading burndown…');
    }
    try {
      const requestedZone=Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC';
      const result=await read(range,requestedZone,signal);
      if (signal.aborted || !available()) return;
      if (!valid(result)) { clear(); feedback('The server returned invalid burndown data.',true); return; }
      const selectedTime=preserve && index<data.points.length-1 ? data.points[index]?.at ?? -Infinity : undefined;
      zone=requestedZone;
      data=result; draw(selectedTime); feedback();
      if (focused===document.activeElement && focused?.disabled) (focused===earlier && !later.disabled ? later : focused===later && !earlier.disabled ? earlier : ranges.find(button=>button.dataset.burndownRange===range)).focus();
    } catch (error) {
      if (signal.aborted || !available()) return;
      clear();
      if ([404,405,501].includes(error.status)) feedback('Burndown is not available on this server.');
      else feedback("Couldn't load burndown. Try again.",true);
    } finally {
      if (active===started) active=undefined;
    }
  }
  for (const button of ranges) button.addEventListener('click',()=>{
    if (button.dataset.burndownRange===range) return;
    setRange(button.dataset.burndownRange); load();
  });
  function step(offset,button,other) {
    if (!data) return;
    select(index+offset);
    if (button.disabled && !other.disabled) other.focus();
  }
  earlier.addEventListener('click',()=>step(-1,earlier,later));
  later.addEventListener('click',()=>step(1,later,earlier));
  retry.addEventListener('click',()=>load());
  plot.addEventListener('click',event=>{
    if (!data) return;
    const {left,width}=timeline.getBoundingClientRect();
    const fraction=Math.min(1,Math.max(0,(event.clientX-left)/width));
    const at=data.from+(data.to-data.from)*fraction;
    select(data.points.findLastIndex(p=>p.at<=at));
  });
  return {reset,open(){setRange('week'); return load();},refresh(afterReconnect){if (!active && (afterReconnect || data)) return load(!!data);}};
}
