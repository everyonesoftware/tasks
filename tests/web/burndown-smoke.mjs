// Production UI in a real browser, with an isolated same-origin API fixture.
import assert from 'node:assert/strict';
import {spawn} from 'node:child_process';
import {mkdtemp, readFile, writeFile} from 'node:fs/promises';
import {createServer} from 'node:http';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {setTimeout as delay} from 'node:timers/promises';

const root = await mkdtemp(join(tmpdir(), 'tasks-burndown-'));
const from = Date.UTC(2026, 11, 16, 19), to = from + 7*86400000;
const week = {from,to,recordedFrom:from+2*86400000,points:[
  {at:from+2*86400000,available:8,reason:'baseline'},
  {at:from+4*86400000,available:7,reason:'completed'},
  {at:from+5*86400000,available:9,reason:'future-reason'},
  {at:to,available:9,reason:'now'},
]};
const day = {from:to-3600000,to,recordedFrom:to,points:[{at:to,available:0,reason:'baseline'}]};
let username='first', mode='hold', release, requests=[];
let held = new Promise(resolve=>{ release=resolve; });
let holdWeek;
const types={html:'text/html',mjs:'text/javascript',css:'text/css',svg:'image/svg+xml'};
const server=createServer(async(req,res)=>{
  const url=new URL(req.url,'http://127.0.0.1');
  const reply=(body,status=200)=>res.writeHead(status,{'Content-Type':'application/json','Cache-Control':'no-store'}).end(JSON.stringify(body));
  if (url.pathname==='/api/auth/setup') return reply({setupRequired:false});
  if (url.pathname==='/api/auth/session') return username ? reply({username,expiresAt:'2027-01-01T00:00:00Z'}) : reply({},401);
  if (url.pathname==='/api/state') return reply({date:url.searchParams.get('date'),tasks:[],today:[],upcoming:[],completedToday:[],progress:{completed:0,total:0}});
  if (url.pathname==='/api/burndown') {
    requests.push([req.method,[...url.searchParams]]);
    if (holdWeek && url.searchParams.get('range')==='week') {
      const gate=holdWeek; holdWeek=undefined;
      res.on('close',()=>{ gate.closed=true; });
      gate.started=true;
      await gate.response;
      return res.destroy();
    }
    if (mode==='hold') await held;
    if (mode==='network') return res.destroy();
    if (mode==='unauthorized') return reply({},401);
    if (mode==='unavailable') return reply({},404);
    if (mode==='error') return reply({},503);
    if (mode==='invalid') return reply({...week,points:[week.points[1]]});
    return reply(url.searchParams.get('range')==='day' ? day : week);
  }
  if (url.pathname==='/health') return reply({version:'dev'});
  const path=url.pathname==='/'?'index.html':url.pathname.slice(1);
  if (!/^[\w.-]+$/.test(path) || !types[path.split('.').at(-1)]) return reply({},404);
  try {
    res.writeHead(200,{'Content-Type':types[path.split('.').at(-1)],'Content-Security-Policy':"default-src 'self'; script-src 'self'; style-src 'self'"}).end(await readFile(join('apps','web',path)));
  } catch { res.end(); }
});
await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));
const origin=`http://127.0.0.1:${server.address().port}`;
let browser, socket;
try {
  const wait=async(fn,label)=>{
    const end=Date.now()+10000;
    while(Date.now()<end) { const result=await fn(); if(result) return result; await delay(50); }
    throw Error(`Timed out: ${label}`);
  };
  const profile=join(root,'browser');
  browser=spawn(process.env.CHROMIUM || 'chromium',['--headless','--no-sandbox','--no-first-run','--no-default-browser-check','--remote-allow-origins=*','--remote-debugging-port=0',`--user-data-dir=${profile}`,'about:blank'],{stdio:'ignore'});
  const port=await wait(async()=>{try{return (await readFile(join(profile,'DevToolsActivePort'),'utf8')).split('\n')[0];}catch{return null;}},'browser startup');
  const pages=await (await fetch(`http://127.0.0.1:${port}/json/list`)).json();
  socket=new WebSocket(pages.find(p=>p.type==='page').webSocketDebuggerUrl);
  await new Promise((resolve,reject)=>{socket.addEventListener('open',resolve,{once:true});socket.addEventListener('error',reject,{once:true});});
  const pending=new Map(), errors=[]; let sequence=0;
  socket.addEventListener('message',event=>{
    const message=JSON.parse(event.data);
    if(message.method==='Runtime.exceptionThrown' || message.method==='Log.entryAdded' && message.params.entry.source==='security') errors.push(message.params);
    pending.get(message.id)?.(message);
  });
  const cdp=(method,params={})=>new Promise((resolve,reject)=>{
    const id=++sequence, timer=setTimeout(()=>{pending.delete(id);reject(Error(`CDP timeout: ${method}`));},10000);
    pending.set(id, message=>{clearTimeout(timer);pending.delete(id);message.error?reject(Error(JSON.stringify(message.error))):resolve(message.result);});
    socket.send(JSON.stringify({id,method,params}));
  });
  const js=async expression=>{
    const result=await cdp('Runtime.evaluate',{expression,returnByValue:true,awaitPromise:true});
    assert.ok(!result.exceptionDetails,JSON.stringify(result.exceptionDetails));
    return result.result?.value;
  };
  const until=expression=>wait(()=>js(expression),expression);
  const click=selector=>js(`document.querySelector(${JSON.stringify(selector)}).click()`);
  const text=(selector,pattern)=>until(`document.querySelector(${JSON.stringify(selector)})?.textContent.includes(${JSON.stringify(pattern)})`);
  const key=async(selector)=>{
    await js(`document.querySelector(${JSON.stringify(selector)}).focus()`);
    await cdp('Input.dispatchKeyEvent',{type:'keyDown',key:'Enter',code:'Enter',windowsVirtualKeyCode:13,text:'\r'});
    await cdp('Input.dispatchKeyEvent',{type:'keyUp',key:'Enter',code:'Enter',windowsVirtualKeyCode:13});
  };
  const point=async(fraction,touch=false)=>{
    const xy=await js(`(async()=>{const plot=document.querySelector('.burndown-plot');plot.scrollIntoView({block:'center'});await new Promise(requestAnimationFrame);const {x,y,width,height}=plot.getBoundingClientRect();return {x:x+width*${fraction},y:y+height*.5}})()`);
    if (touch) {
      await cdp('Input.dispatchTouchEvent',{type:'touchStart',touchPoints:[xy]});
      await cdp('Input.dispatchTouchEvent',{type:'touchEnd',touchPoints:[]});
    } else {
      await cdp('Input.dispatchMouseEvent',{type:'mousePressed',...xy,button:'left',clickCount:1});
      await cdp('Input.dispatchMouseEvent',{type:'mouseReleased',...xy,button:'left',clickCount:1});
    }
  };
  await cdp('Runtime.enable'); await cdp('Log.enable');
  await cdp('Emulation.setDeviceMetricsOverride',{width:1440,height:850,deviceScaleFactor:1,mobile:false});
  await cdp('Page.navigate',{url:origin});
  await until("!!document.querySelector('#checklist') && !document.querySelector('#open-burndown').disabled && !document.querySelector('#open-burndown').hidden");
  await key('#open-burndown');
  await text('#burndown-status','Loading');
  await wait(()=>requests.length===1,'default burndown request');
  const zone=await js('Intl.DateTimeFormat().resolvedOptions().timeZone');
  assert.deepEqual(requests[0],['GET',[['range','week'],['zone',zone]]]);
  mode='ready'; release();
  await text('#burndown-now','9');
  const shape=await js("document.querySelector('.burndown-line').getAttribute('d')");
  assert.match(shape,/^M171\.4\d* [\d.]+H342\.8\d*V[\d.]+H428\.5\d*V[\d.]+H600$/);
  assert.equal(await js("document.querySelector('#burndown-later').disabled"),true);
  await point(.1); await text('#burndown-point','No recorded history');
  await point(.65); await text('#burndown-point','7 available'); await text('#burndown-reason','completed');
  await key('#burndown-earlier'); await text('#burndown-point','8 available');
  assert.equal(await js('document.activeElement.id'),'burndown-later');
  await key('#burndown-later'); await text('#burndown-point','7 available');
  await key('#burndown-later'); await text('#burndown-reason','Availability changed');
  await point(.997); await text('#burndown-point','· 9 available');
  assert.ok(!(await js("document.querySelector('#burndown-point').textContent.includes('· Now ·')")),'a tap inside the timeline selects history, not Now');
  await key('#burndown-later'); await text('#burndown-point','· Now · 9 available');
  await js("document.querySelector('#scroll').scrollTop=0");
  await writeFile(join(root,'desktop.png'),Buffer.from((await cdp('Page.captureScreenshot',{format:'png'})).data,'base64'));
  for (const width of [320,390]) {
    await cdp('Emulation.setDeviceMetricsOverride',{width,height:750,deviceScaleFactor:1,mobile:true});
    await cdp('Emulation.setTouchEmulationEnabled',{enabled:true});
    await point(.65,true); await text('#burndown-point','7 available');
    assert.ok(await js("document.querySelector('#scroll').scrollWidth<=innerWidth && document.querySelector('#burndown-later').getBoundingClientRect().right<=innerWidth"));
  }
  await writeFile(join(root,'phone.png'),Buffer.from((await cdp('Page.captureScreenshot',{format:'png'})).data,'base64'));
  await key('[data-burndown-range=day]'); await text('#burndown-now','0');
  assert.deepEqual(requests[1],['GET',[['range','day'],['zone',zone]]]);
  assert.equal(await js('document.activeElement.dataset.burndownRange'),'day');
  await key('#burndown-back'); await until("document.querySelector('#burndown').hidden && !!document.querySelector('#checklist')");
  assert.equal(await js('document.activeElement.id'),'open-burndown');
  mode='unavailable'; await click('#open-burndown'); await text('#burndown-status','not available');
  assert.equal(await js("document.querySelector('#burndown-now').textContent"),'');
  await click('#burndown-back'); mode='error'; await click('#open-burndown'); await text('#burndown-status',"Couldn't load");
  mode='invalid'; await click('#burndown-retry'); await text('#burndown-status','invalid');
  mode='ready'; await click('#burndown-retry'); await text('#burndown-now','9');
  await click('#burndown-back');
  for (const destination of ['[data-burndown-range=day]', '#burndown-back']) {
    let releaseWeek;
    const gate={response:new Promise(resolve=>{ releaseWeek=resolve; })};
    holdWeek=gate;
    try {
      await click('#open-burndown');
      await wait(()=>gate.started,'held Week request before '+destination);
      await click(destination);
      await wait(()=>gate.closed,'obsolete Week network request aborted on '+destination);
      if (destination==='#burndown-back') {
        await until("navigator.locks.query().then(({held})=>!held.some(lock=>lock.name==='tasks-cookie-write'))");
        assert.ok(await js("!!document.querySelector('#checklist') && document.querySelector('#connection').hidden"));
      } else {
        await text('#burndown-now','0');
        await click('#burndown-back');
      }
    } finally { releaseWeek(); }
    assert.ok(await js("!!document.querySelector('#checklist') && document.querySelector('#connection').hidden"));
  }
  mode='network'; await click('#open-burndown');
  await until("!document.querySelector('#connection').hidden && !document.querySelector('#burndown-now').textContent");
  mode='ready'; await click('#retry'); await text('#burndown-now','9');
  const beforeOffline=requests.length;
  mode='hold'; held=new Promise(resolve=>{ release=resolve; });
  await js("window.dispatchEvent(new Event('focus'))");
  await wait(()=>requests.length===beforeOffline+1,'queued chart refresh before offline');
  await js("window.dispatchEvent(new Event('offline'))");
  const cleared="!document.querySelector('#connection').hidden && !document.querySelector('#burndown-now').textContent && !document.querySelector('.burndown-line').hasAttribute('d')";
  await until(cleared);
  mode='ready'; release();
  await until("navigator.locks.query().then(({held})=>!held.some(lock=>lock.name==='tasks-cookie-write'))");
  assert.ok(await js(cleared),'the delayed response does not restore chart data after loss');
  await click('#retry'); await text('#burndown-now','9');
  username='second'; await js("window.dispatchEvent(new Event('focus'))");
  await until("document.querySelector('#burndown').hidden && !document.querySelector('#burndown-now').textContent");
  await until("!!document.querySelector('#checklist')");
  await click('#open-burndown'); await text('#burndown-now','9');
  await click('#burndown-back'); mode='unauthorized'; await click('#open-burndown');
  await until("!!document.querySelector('#auth-form') && document.querySelector('#burndown').hidden && !document.querySelector('#burndown-now').textContent");
  assert.ok(await js('localStorage.length===0 && sessionStorage.length===0'));
  assert.deepEqual(errors,[]);
  console.log(`Burndown Chromium fixture passed: default/ranges, loading, partial history, pointer/touch/keyboard, 320/390/1440 layout, zero, 404, 503, invalid reply, retry, obsolete request cancellation, current network failure, offline, account change, chart 401, storage. Screenshots: ${root}`);
} finally {
  release(); socket?.close(); browser?.kill(); server.closeAllConnections(); server.close();
}
