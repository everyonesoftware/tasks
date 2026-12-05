// Real Chromium + Go API acceptance. All accounts and data are disposable.
import assert from 'node:assert/strict';
import {spawn, spawnSync} from 'node:child_process';
import {mkdtemp, readFile, writeFile} from 'node:fs/promises';
import {tmpdir} from 'node:os';
import {join, resolve} from 'node:path';
import {setTimeout as delay} from 'node:timers/promises';

const root = await mkdtemp(join(tmpdir(), 'daymark-go-acceptance-'));
const binary = join(root, process.platform === 'win32' ? 'tasks.exe' : 'tasks');
const db = join(root, 'fixture.sqlite3');
const password = 'acceptance-only-password'; // Public test credential, never a user DB.
let apiProcess, chrome, socket;
const checks = [];
const build = spawnSync('go', ['build', '-o', binary, './cmd/tasks'], {cwd:resolve('.'), encoding:'utf8'});
assert.equal(build.status, 0, build.stderr);
for (const username of ['acceptance', 'second']) {
  const result = spawnSync(binary, ['create-user', '--db', db, '--username', username, '--password-stdin'], {input:password+'\n', encoding:'utf8'});
  assert.equal(result.status, 0, result.stderr);
}
try {
  apiProcess = spawn(binary, ['serve', '--port', '0', '--db', db], {stdio:['ignore','pipe','pipe']});
  let startup = '', apiErrors = '';
  apiProcess.stdout.on('data', chunk => startup += chunk);
  apiProcess.stderr.on('data', chunk => apiErrors += chunk);
  async function waitFor(fn, label, timeout=15000) {
    const until = Date.now()+timeout;
    while (Date.now()<until) { if (await fn()) return; await delay(100); }
    throw new Error('Timed out: '+label+'; API stderr='+apiErrors);
  }
  await waitFor(()=>/http:\/\/127\.0\.0\.1:\d+/.test(startup), 'Go server startup');
  const origin = startup.match(/http:\/\/127\.0\.0\.1:\d+/)[0];
  async function api(path, body, token, method) {
    const response=await fetch(origin+path, {method:method ?? (body===undefined?'GET':'POST'), headers:{...(body===undefined?{}:{'Content-Type':'application/json'}), ...(token?{Authorization:'Bearer '+token}:{})}, ...(body===undefined?{}:{body:JSON.stringify(body)}), redirect:'error'});
    assert.ok(response.ok, `API ${path}: ${response.status} ${await response.clone().text()}`);
    return response.status===204 ? null : response.json();
  }
  const token=(await api('/api/auth/login',{username:'acceptance',password})).token;
  assert.deepEqual((await api('/api/state',undefined,token)).tasks,[]);
  const now=new Date();
  const today=`${now.getFullYear()}-${String(now.getMonth()+1).padStart(2,'0')}-${String(now.getDate()).padStart(2,'0')}`;
  for (const title of ['API acceptance task','Weekly acceptance','<img src=x onerror=window.xss=1>']) {
    await api('/api/tasks',{title,notes:'Acceptance fixture only',category:'Testing',repeat:'daily',interval:1,startDate:today,priority:0},token);
  }
  const profile=join(root,'chromium');
  chrome=spawn(process.env.CHROMIUM || 'chromium',['--headless','--no-sandbox','--disable-dev-shm-usage','--no-first-run','--no-default-browser-check','--remote-allow-origins=*','--remote-debugging-port=0','--user-data-dir='+profile,'about:blank'],{stdio:'ignore'});
  let port;
  await waitFor(async()=>{try {port=(await readFile(join(profile,'DevToolsActivePort'),'utf8')).split('\n')[0]; return !!port;}catch{return false;}},'Chromium startup');
  const pages=await (await fetch(`http://127.0.0.1:${port}/json/list`)).json();
  socket=new WebSocket(pages.find(p=>p.type==='page').webSocketDebuggerUrl);
  await new Promise((resolve,reject)=>{socket.addEventListener('open',resolve,{once:true});socket.addEventListener('error',reject,{once:true});});
  let sequence=0;
  const pending=new Map(), runtimeErrors=[];
  let pausedHealth, omitWeekdayCapability=false, omitWindowCapability=false, weeklyWrites;
  socket.addEventListener('message',event=>{
    const reply=JSON.parse(event.data);
    if(reply.method==='Fetch.requestPaused') {
      const {requestId,request}=reply.params;
      if (request.url.endsWith('/health')) pausedHealth=requestId;
      else handleScheduleCapabilities(reply.params).catch(error=>runtimeErrors.push(error.message));
    }
    if(reply.method==='Network.requestWillBeSent' && weeklyWrites) {
      const {url,method,postData}=reply.params.request;
      if (/\/api\/tasks(?:\/[^/]+)?$/.test(url) && ['POST','PUT'].includes(method) && postData) weeklyWrites.push(JSON.parse(postData));
    }
    if(reply.method==='Runtime.exceptionThrown') runtimeErrors.push(reply.params.exceptionDetails.text);
    const entry=pending.get(reply.id);
    if(!entry)return;
    clearTimeout(entry.timer);pending.delete(reply.id);
    reply.error?entry.reject(new Error(JSON.stringify(reply.error))):entry.resolve(reply.result);
  });
  function cdp(method,params={}) {
    const id=++sequence;
    return new Promise((resolve,reject)=>{
      const timer=setTimeout(()=>{pending.delete(id);reject(new Error('CDP timeout: '+method+' after '+checks.at(-1)));},20000);
      pending.set(id,{resolve,reject,timer});socket.send(JSON.stringify({id,method,params}));
    });
  }
  async function js(expression) {
    const result=await cdp('Runtime.evaluate',{expression,returnByValue:true,awaitPromise:true});
    assert.ok(!result.exceptionDetails,JSON.stringify(result.exceptionDetails));
    return result.result?.value;
  }
  async function handleScheduleCapabilities({requestId,responseStatusCode}) {
    if ((omitWeekdayCapability || omitWindowCapability) && responseStatusCode===200) {
      const {body,base64Encoded}=await cdp('Fetch.getResponseBody',{requestId});
      const data=JSON.parse(base64Encoded ? Buffer.from(body,'base64').toString() : body);
      if (omitWeekdayCapability) delete data.supportsWeekdays;
      if (omitWindowCapability) delete data.supportsCompletionWindows;
      await cdp('Fetch.fulfillRequest',{requestId,responseCode:200,responseHeaders:[{name:'Content-Type',value:'application/json'}],body:Buffer.from(JSON.stringify(data)).toString('base64')});
    } else await cdp('Fetch.continueRequest',{requestId});
  }
  const wait=(expression)=>waitFor(()=>js(expression),expression);
  async function navigate() {
    await cdp('Page.navigate',{url:origin});
    await wait("document.readyState==='complete' && !!document.querySelector('#auth-form,.focus-card')");
  }
  async function login(username,passphrase=password) {
    await js(`document.querySelector('#username').value=${JSON.stringify(username)};document.querySelector('#password').value=${JSON.stringify(passphrase)};document.querySelector('#auth-form').requestSubmit()`);
  }
  async function currentTitlePopup(label) {
    assert.equal(await js("!!document.querySelector('.focus-card h2 button:not(:disabled)')"),true,`${label}: current title is an accessible button`);
    const title=await js("document.querySelector('.focus-card h2').textContent");
    for (const key of [null,'Enter',' ']) {
      await js("document.querySelector('.focus-card h2 button').focus()");
      if (key === null) {
        const point=await js("(()=>{const button=document.querySelector('.focus-card h2 button');button.scrollIntoView({block:'center'});const r=button.getBoundingClientRect();return {x:r.x+r.width/2,y:r.y+r.height/2}})()");
        await cdp('Input.dispatchMouseEvent',{type:'mousePressed',...point,button:'left',clickCount:1});
        await cdp('Input.dispatchMouseEvent',{type:'mouseReleased',...point,button:'left',clickCount:1});
      } else {
        const code=key==='Enter'?'Enter':'Space', windowsVirtualKeyCode=key==='Enter'?13:32;
        await cdp('Input.dispatchKeyEvent',{type:'keyDown',key,code,windowsVirtualKeyCode,text:key==='Enter'?'\r':' ',unmodifiedText:key==='Enter'?'\r':' '});
        await cdp('Input.dispatchKeyEvent',{type:'keyUp',key,code,windowsVirtualKeyCode});
      }
      assert.equal(await js("document.querySelector('#occurrence-dialog').open"),true,`${label}: ${key === null ? 'pointer' : key === ' ' ? 'Space' : key} opens popup`);
      assert.equal(await js("document.querySelector('#occurrence-title').textContent"),title);
      assert.equal(await js("document.querySelector('.focus-card h2').textContent"),title,'activation does not change current');
      assert.equal(await js("document.querySelector('[data-make-current]').hidden || document.querySelector('#occurrence-complete').hidden"),false,'current popup exposes Make current and Mark done');
      await js("document.querySelector('[data-close=occurrence-dialog]').click()");
      await wait("document.activeElement.matches('.focus-card h2 button')");
    }
    checks.push(`${label}: current title opens existing popup by pointer, Enter and Space; focus restored`);
  }
  await cdp('Page.bringToFront');
  await cdp('Network.enable');await cdp('Runtime.enable');
  await cdp('Fetch.enable',{patterns:[{urlPattern:'*/health',requestStage:'Request'}]});
  await navigate();
  assert.equal(await js('document.title'), 'Tasks');
  assert.deepEqual(await js(`(async () => ({
    installMetadata: !!document.querySelector('link[rel~=manifest], link[rel^=apple-touch-icon], meta[name^=apple-mobile-web-app-], meta[name=mobile-web-app-capable], meta[name=theme-color]'),
    favicon: document.querySelector('link[rel~=icon]')?.getAttribute('href'),
    registrations: (await navigator.serviceWorker.getRegistrations()).length,
    controlled: !!navigator.serviceWorker.controller,
    caches: await caches.keys(),
  }))()`), {installMetadata:false, favicon:'/icon.svg', registrations:0, controlled:false, caches:[]});
  for (const [path, status] of [['/manifest.webmanifest', 404], ['/icon.svg', 200]]) {
    const response = await fetch(origin + path, {method:'HEAD'});
    assert.equal(response.status, status, path);
  }
  checks.push('web shell has no installation metadata, manifest, worker or offline cache; favicon remains served');
  assert.equal(await js("document.querySelector('.brand').getAttribute('aria-label')"), 'Tasks home');
  assert.equal(await js("document.querySelector('#signin-heading').textContent"), 'Sign in to Tasks');
  checks.push('Tasks title, accessible brand and sign-in copy');
  assert.ok(await js("document.querySelector('#password').value==='' && document.querySelector('#server-origin').readOnly"));
  checks.push('first-login and current origin');
  await login('acceptance');await wait("!!document.querySelector('[data-complete]')");
  await waitFor(()=>!!pausedHealth,'paused health request');
  await js("document.querySelector('[data-view=settings]').click()");
  assert.equal(await js("document.querySelector('#current-version-heading').textContent"),'Current Version: Checking…','unresolved metadata never invents an installed version');
  await cdp('Fetch.continueRequest',{requestId:pausedHealth});
  await cdp('Fetch.disable');
  const actualVersion=(await api('/health')).version;
  await wait(`document.querySelector('#current-version-heading').textContent===${JSON.stringify('Current Version: '+actualVersion)}`);
  await js("document.querySelector('[data-view=today]').click()");
  checks.push('pending /health shows Checking… then the actual server version');
  assert.equal(await js("!!document.querySelector('#view img') || !!window.xss"),false);
  assert.equal(await js("fetch('/api/auth/session').then(r=>r.json()).then(x=>x.username)"),'acceptance');
  assert.ok(!(await js('document.cookie')).includes('daymark_session'));
  assert.ok(await js('localStorage.length===0 && sessionStorage.length===0'));
  checks.push('HttpOnly cookie, XSS escaping and no browser task/credential storage');
  await currentTitlePopup('Multiple tasks');
  const initialCurrent=await js("document.querySelector('.focus-card h2').textContent");
  const pickedTitle=await js("document.querySelector('[data-pick] strong').textContent");
  await js("document.querySelector('[data-pick]').click()");
  assert.equal(await js("!!document.querySelector('#occurrence-dialog[open]')"),true,'queue click opens task popup');
  assert.equal(await js("document.querySelector('.focus-card h2').textContent"),initialCurrent,'opening popup does not change current');
  await js("document.querySelector('[data-make-current]').click()");
  assert.equal(await js("document.querySelector('.focus-card h2').textContent"),pickedTitle);
  await js("document.querySelector('[data-pick]').click();document.querySelector('#occurrence-complete').click()");await wait("document.querySelector('progress').value===1");
  checks.push('queue popup opens without selecting; explicit Make current and Mark done');
  assert.equal((await api('/api/state',undefined,token)).progress.completed,1);
  await js("document.querySelector('#completed').open=true");
  await delay(100);
  await js("document.querySelector('[data-view=routines]').click();document.querySelector('[data-view=today]').click()");
  assert.equal(await js("document.querySelector('#completed').open"),true,'explicit completed expansion survives navigation');
  await js("window.dispatchEvent(new Event('focus'))");await wait("document.querySelector('#view').getAttribute('aria-busy')==='false'");
  assert.equal(await js("document.querySelector('#completed').open"),true,'expansion survives refresh');
  await js("document.querySelector('#completed [data-pick]').click()");
  assert.equal(await js("document.querySelector('[data-make-current]').hidden"),true);
  assert.equal(await js("document.querySelector('#occurrence-complete').textContent"),'Undo');
  await js("document.querySelector('#occurrence-complete').click()");await wait("document.querySelector('progress').value===0");
  checks.push('completed popup Undo without Make current; expansion survives refresh/navigation');
  assert.equal((await api('/api/state',undefined,token)).progress.completed,0);
  assert.equal(await js("(()=>{const item=document.querySelector('.queue-item');const row=item.querySelector('.queue-row').getBoundingClientRect(), menu=item.querySelector('.menu-trigger').getBoundingClientRect();return menu.top>=row.top && menu.bottom<=row.bottom})()"),true,'queue menu sits alongside row, not below');
  await js("document.querySelector('[data-pick]').closest('.queue-item').querySelector('[data-menu-trigger]').click()");
  assert.equal(await js("document.activeElement.textContent"),'Edit task');
  await js("document.activeElement.click();document.querySelector('#title').value='Edited from queue';document.querySelector('#notes').value='Persisted queue notes';document.querySelector('#task-form').requestSubmit()");
  await wait("document.querySelector('#notice').textContent==='Task updated.'");
  assert.ok((await api('/api/state',undefined,token)).tasks.some(t=>t.title==='Edited from queue' && t.notes==='Persisted queue notes'));
  assert.equal(await js("!!document.querySelector('button button')"),false);
  checks.push('accessible queue menu reuses editor and persists title/notes without nested buttons');
  // Revalidate an already-open popup after another client completes its occurrence.
  const stale=await js("document.querySelector('#view [data-pick]').dataset.pick");
  await js("document.querySelector('#view [data-pick]').click()");
  const staleRow=(await api('/api/state',undefined,token)).today.find(row=>row.occurrenceId===stale);
  await api('/api/occurrences/complete',{taskId:staleRow.taskId,dueDate:staleRow.dueDate,date:today},token);
  await js("window.dispatchEvent(new Event('focus'))");
  await wait("document.querySelector('#occurrence-complete').textContent==='Undo'");
  assert.equal(await js("document.querySelector('[data-make-current]').hidden"),true);
  await js("document.querySelector('#occurrence-complete').click()");await wait("document.querySelector('progress').value===0");
  const tomorrowDate=new Date(now);tomorrowDate.setDate(tomorrowDate.getDate()+1);
  const tomorrow=`${tomorrowDate.getFullYear()}-${String(tomorrowDate.getMonth()+1).padStart(2,'0')}-${String(tomorrowDate.getDate()).padStart(2,'0')}`;
  await api('/api/tasks',{title:'Future only',notes:'Not early',category:'Testing',repeat:'once',interval:1,startDate:tomorrow,priority:0},token);
  await delay(200);
  await js("window.dispatchEvent(new Event('focus'))");await wait("document.querySelector('#view').getAttribute('aria-busy')==='false'");
  await js("document.querySelector('[data-view=upcoming]').click()");
  assert.equal(await js("new Set([...document.querySelectorAll('.menu-dropdown')].map(el=>el.id)).size===document.querySelectorAll('.menu-dropdown').length"),true,'each occurrence menu has a unique controlled target');
  await wait("[...document.querySelectorAll('[data-pick]')].some(b=>b.textContent.includes('Future only'))");
  await js("[...document.querySelectorAll('[data-pick]')].find(b=>b.textContent.includes('Future only')).click()");
  assert.ok(await js("document.querySelector('[data-make-current]').hidden && document.querySelector('#occurrence-complete').hidden"));
  await js("document.querySelector('[data-close=occurrence-dialog]').click();document.querySelector('[data-view=today]').click();document.querySelector('#view [data-complete]').click()");
  await wait("document.querySelector('progress').value===1");
  await js("document.querySelector('#completed').open=false;document.querySelector('[data-view=routines]').click();document.querySelector('[data-view=today]').click()");
  assert.equal(await js("document.querySelector('#completed').open"),false);
  await js("document.querySelector('[data-undo]').click()");await wait("document.querySelector('progress').value===0");
  checks.push('stale popup revalidates completion; future popup has no early actions; explicit collapse retained');
  const archivedOccurrence=await js("document.querySelector('#view [data-pick]').dataset.pick");
  const archiveStaleRow=(await api('/api/state',undefined,token)).today.find(row=>row.occurrenceId===archivedOccurrence);
  await js("document.querySelector('#view [data-pick]').click()");
  await api('/api/tasks/'+encodeURIComponent(archiveStaleRow.taskId),undefined,token,'DELETE');
  await js("document.querySelector('#occurrence-complete').click()");
  await wait("document.querySelector('#view').getAttribute('aria-busy')==='false'");
  assert.equal(await js("!!document.querySelector('#occurrence-dialog[open] [role=alert]:not([hidden])')"),true,'failed popup write is explained inside modal');
  await js("window.dispatchEvent(new Event('focus'))");await wait("!document.querySelector('#occurrence-dialog').open");
  checks.push('archived stale popup write reports failure inside modal; refresh removes unavailable occurrence');
  await js("document.querySelector('[data-view=routines]').click()");
  assert.equal(await js("document.querySelectorAll('.task-row [data-task-open]').length===document.querySelectorAll('.task-row').length"),true,'every routine row opens task details');
  await js("document.querySelector('[data-task-open]').click()");
  assert.equal(await js("document.querySelector('#occurrence-dialog').open"),true);
  await js("document.querySelector('[data-close=occurrence-dialog]').click();document.querySelector('[data-menu-trigger]').click();document.activeElement.click();document.querySelector('#title').value='Unsaved refresh draft'");
  await cdp('Network.setBlockedURLs',{urls:['*/api/auth/session']});
  await js("window.dispatchEvent(new Event('focus'))");
  await wait("!!document.querySelector('#retry')");
  assert.ok(await js("document.querySelector('#task-dialog').open && document.querySelector('#title').value==='Unsaved refresh draft' && document.querySelector('#save-task').disabled"),'connection loss preserves editor draft while locking save');
  await cdp('Network.setBlockedURLs',{urls:[]});
  await js("document.querySelector('#retry').click()");await wait("!document.querySelector('#save-task').disabled");
  assert.equal(await js("document.querySelector('#title').value"),'Unsaved refresh draft');
  await js("document.querySelector('[data-close=task-dialog]').click()");await delay(100);
  assert.equal(await js("document.activeElement.matches('[data-menu-trigger]')"),true,'editor cancellation restores originating menu trigger after refresh');
  await js("document.activeElement.click();document.activeElement.dispatchEvent(new KeyboardEvent('keydown',{key:'Escape',bubbles:true}))");
  assert.equal(await js("document.activeElement.matches('[data-menu-trigger]') && document.activeElement.getAttribute('aria-expanded')==='false'"),true,'Escape closes row menu and restores trigger');
  await js("document.querySelector('[data-view=today]').click()");
  checks.push('routine row popup; disconnected editor draft retained, save locked, reconnect preserves draft');
  checks.push('completion and undo independently read back');
  await js("document.querySelector('[data-view=settings]').click()");
  const buildVersion=(await api('/health')).version;
  assert.equal(await js("document.querySelector('#current-version-heading')?.textContent"),'Current Version: '+buildVersion,'Settings heading uses the actual /health version');
  assert.equal(await js("document.querySelector('.version-card h3')?.textContent"),'Web app');
  assert.equal(await js("document.querySelector('.version-card p')?.textContent"),'This version is served by your Tasks server.');
  assert.equal(await js("document.querySelector('[aria-labelledby=current-version-heading]')?.querySelectorAll('a,button').length"),0,'web version panel has no native release link or check/install action');
  assert.equal(await js("/About|Tasks web · Version|Android|Up to date|No newer/.test(document.querySelector('[aria-labelledby=current-version-heading]').textContent)"),false);
  checks.push('Current Version matches /health; Web app card has exact support and no native update links/actions/claims');
  const settingsScreenshots=[];
  for (const [width,height] of [[320,900],[390,1000],[1440,1100]]) {
    await cdp('Emulation.setDeviceMetricsOverride',{width,height,deviceScaleFactor:1,mobile:width<760});
    const layout=await js(`(()=>{
      const panel=document.querySelector('.version-panel'), card=panel.querySelector('.version-card');
      const style=getComputedStyle(card), r=card.getBoundingClientRect(), heading=panel.querySelector('h2').getBoundingClientRect();
      return {background:style.backgroundColor,border:style.borderRadius,padding:style.paddingTop,height:r.height,
        below:r.top>=heading.bottom,inside:r.left>=0 && r.right<=innerWidth,overflow:document.documentElement.scrollWidth>innerWidth,
        connection:!!document.querySelector('#edit-connection') && !!document.querySelector('#test-session') && !!document.querySelector('#sign-out')};
    })()`);
    assert.equal(layout.background,'rgb(43, 57, 63)','version card has approved filled slate background');
    assert.equal(layout.border,'8px');
    assert.equal(layout.padding,'22px');
    assert.ok(layout.height<=150,'version card stays compact even on a narrow phone');
    assert.ok(layout.below && layout.inside && !layout.overflow && layout.connection,`Settings layout and connection controls at ${width}px`);
    await js('window.scrollTo(0,document.documentElement.scrollHeight)');
    assert.ok(await js("(()=>{const card=document.querySelector('.version-card').getBoundingClientRect();const nav=document.querySelector('#navigation').getBoundingClientRect();return card.top>=0 && card.bottom<=innerHeight && (innerWidth>=760 || card.bottom<=nav.top)})()"),'version card scrolls completely above fixed phone navigation');
    const path=join(root,`web-settings-${width}.png`);
    await writeFile(path,Buffer.from((await cdp('Page.captureScreenshot',{format:'png'})).data,'base64'));
    settingsScreenshots.push(path);
    await js('window.scrollTo(0,0)');
  }
  await cdp('Emulation.clearDeviceMetricsOverride');
  checks.push('filled compact slate version card below heading, intact connection controls, no overflow at 320/390/1440px');
  await js("document.querySelector('[data-view=today]').click();document.querySelector('#view [data-complete]').click()");await wait("document.querySelector('progress').value===1");
  await js("document.querySelector('#completed').open=true;document.querySelector('[data-undo]').click()");await wait("document.querySelector('progress').value===0");
  await js("document.querySelector('[data-view=settings]').click();document.querySelector('#edit-connection').click();window.confirm=()=>true");
  await login('second','intentionally-wrong');await wait("document.querySelector('#auth-error')?.textContent.includes('Invalid')");
  assert.equal(await js("fetch('/api/auth/session').then(r=>r.json()).then(x=>x.username)"),'acceptance');
  await js("document.querySelector('#cancel-connection').click();document.querySelector('#edit-connection').click();window.confirmedSwitches=0;window.confirm=()=>{window.confirmedSwitches++;return true}");
  await login('second');await wait("!!document.querySelector('.focus-card')");
  assert.equal(await js('window.confirmedSwitches'),1);
  assert.equal(await js("fetch('/api/state').then(r=>r.json()).then(x=>x.tasks.length)"),0);
  checks.push('failed credentials preserve session and confirmed account switch isolates data');
  const secondToken=(await api('/api/auth/login',{username:'second',password})).token;
  await api('/api/tasks',{title:'Single current task',notes:'Only task in this isolated account',category:'Testing',repeat:'once',interval:1,startDate:today,priority:0},secondToken);
  await js("window.dispatchEvent(new Event('focus'))");await wait("!!document.querySelector('.focus-card h2 button')");
  assert.equal((await api('/api/state',undefined,secondToken)).today.length,1);
  assert.equal(await js("document.querySelectorAll('.queue-row').length"),0);
  await currentTitlePopup('Single task');
  await js("document.querySelector('.focus-card h2 button').click()");
  const currentPopupScreenshot=join(root,'web-current-task-popup.png');
  await writeFile(currentPopupScreenshot,Buffer.from((await cdp('Page.captureScreenshot',{format:'png'})).data,'base64'));
  await js("document.querySelector('[data-make-current]').click()");
  assert.equal(await js("document.querySelector('.focus-card h2').textContent"),'Single current task');
  await js("document.querySelector('.focus-card h2 button').click();document.querySelector('#occurrence-complete').click()");
  await wait("document.querySelector('progress').value===1");
  assert.equal((await api('/api/state',undefined,secondToken)).progress.completed,1,'single current popup completion independently read back');
  checks.push('single current popup Make current and Mark done with independent API readback');
  await js("document.querySelector('[data-view=settings]').click();document.querySelector('#edit-connection').click()");
  await login('acceptance');await wait("!!document.querySelector('[data-complete]')");
  await js("document.querySelector('#view [data-complete]').click()");await wait("document.querySelector('progress').value===1");
  assert.equal(await js("document.querySelector('#completed').open"),false,'completed disclosure resets on account replacement');
  await js("document.querySelector('[data-undo]').click()");await wait("document.querySelector('progress').value===0");
  checks.push('completed disclosure resets after account switch');
  await js("document.querySelector('#add-task').click();document.querySelector('#title').value='Created in browser';document.querySelector('#task-form').requestSubmit()");
  await wait("document.querySelector('#notice').textContent.includes('Task added')");
  assert.ok((await api('/api/state',undefined,token)).tasks.some(t=>t.title==='Created in browser'));
  checks.push('browser task creation independently read back');
  await js("document.querySelector('[data-view=routines]').click();const row=[...document.querySelectorAll('.task-row')].find(row=>row.textContent.includes('Created in browser'));row.querySelector('[data-menu-trigger]').click();row.querySelector('[data-archive]').click()");
  assert.equal(await js("document.querySelector('#archive-dialog').open"),true);
  await js("document.querySelector('#confirm-archive').click()");await wait("document.querySelector('#notice').textContent.includes('Task archived')");
  assert.ok(!(await api('/api/state',undefined,token)).tasks.some(t=>t.title==='Created in browser'));
  checks.push('per-task archive menu uses existing confirmation and independent deletion readback');
  const dayNames=['Monday','Tuesday','Wednesday','Thursday','Friday','Saturday','Sunday'];
  const weekdaySelector='#weekdays input[type=checkbox]';
  const selectedDays=()=>js(`Array.from(document.querySelectorAll('${weekdaySelector}:checked'), box=>box.getAttribute('aria-label'))`);
  const setField=(id,value)=>js(`{
    const field=document.getElementById(${JSON.stringify(id)});
    field.value=${JSON.stringify(value)};
    field.dispatchEvent(new Event('input',{bubbles:true}));
    field.dispatchEvent(new Event('change',{bubbles:true}));
  }`);
  const dayBox=name=>`${weekdaySelector}[aria-label=${name}]`;
  async function pointer(selector) {
    const point=await js(`(()=>{const el=document.querySelector(${JSON.stringify(selector)});el.scrollIntoView({block:'center'});const r=el.getBoundingClientRect();return {x:r.x+r.width/2,y:r.y+r.height/2}})()`);
    await cdp('Input.dispatchMouseEvent',{type:'mousePressed',...point,button:'left',clickCount:1});
    await cdp('Input.dispatchMouseEvent',{type:'mouseReleased',...point,button:'left',clickCount:1});
  }
  const todayUTC=new Date(`${today}T00:00:00Z`);
  const daysToThursday=(4-todayUTC.getUTCDay()+7)%7+7;
  function fixtureDate(days) {
    const date=new Date(todayUTC);
    date.setUTCDate(date.getUTCDate()+daysToThursday+days);
    return date.toISOString().slice(0,10);
  }
  const previewDates=()=>js("Array.from(document.querySelectorAll('#weekly-preview time'),date=>date.dateTime)");
  const weeklyTitle='Week strip browser acceptance';
  await cdp('Emulation.setDeviceMetricsOverride',{width:320,height:740,deviceScaleFactor:1,mobile:true});
  await js("document.querySelector('#add-task').click()");
  assert.equal(await js("!!document.querySelector('#weekdays:not([hidden])')"),false,'nonweekly create has no visible Week strip');
  await setField('title',weeklyTitle);
  await setField('notes','Week strip notes');
  await setField('category','Week strip category');
  await setField('priority','2');
  await setField('startDate',fixtureDate(0));
  await setField('repeat','weekly');
  assert.equal(await js("document.querySelector('#weekdays:not([hidden]) legend')?.textContent"),'Repeat on','Weekly shows the inline Week strip');
  assert.equal(await js("document.querySelector('label[for=interval]').textContent"),'Interval (weeks)');
  assert.deepEqual(await js(`Array.from(document.querySelectorAll('${weekdaySelector}'), box=>box.getAttribute('aria-label'))`),dayNames);
  assert.deepEqual(await selectedDays(),['Thursday']);
  await setField('startDate',fixtureDate(1));
  assert.deepEqual(await selectedDays(),['Friday'],'automatic default follows the start date');
  await js(`document.querySelector('${dayBox('Friday')}').focus()`);
  await cdp('Input.dispatchKeyEvent',{type:'keyDown',key:' ',code:'Space',windowsVirtualKeyCode:32,text:' '});
  await cdp('Input.dispatchKeyEvent',{type:'keyUp',key:' ',code:'Space',windowsVirtualKeyCode:32});
  assert.deepEqual(await selectedDays(),[],'Space toggles the focused weekday independently');
  await js("document.querySelector('#task-form').requestSubmit()");
  assert.equal(await js("document.querySelector('#weekday-error:not([hidden])')?.textContent"),'Select at least one weekday.');
  assert.equal(await js("document.activeElement.getAttribute('aria-label')"),'Monday');
  assert.ok(!(await api('/api/state',undefined,token)).tasks.some(task=>task.title===weeklyTitle));
  for (const day of ['Friday','Wednesday','Monday']) await pointer(`${dayBox(day)} + .weekday-abbr`);
  await setField('startDate',fixtureDate(0));
  await setField('interval','2');
  assert.deepEqual(await selectedDays(),['Monday','Wednesday','Friday'],'explicit days survive date/interval changes');
  assert.equal(await js("document.querySelector('#weekly-rule').textContent"),'Every 2 weeks on Mon, Wed, Fri');
  assert.match(await js("document.querySelector('#weekly-preview').textContent"),/First 3:/);
  assert.deepEqual(await previewDates(),[1,11,13].map(fixtureDate));
  await setField('repeat','daily');
  assert.ok(await js("document.querySelector('#weekdays').hidden && document.querySelector('#weekly-preview').hidden"));
  await setField('repeat','weekly');
  assert.deepEqual(await selectedDays(),['Monday','Wednesday','Friday'],'mode switches do not discard the weekly draft');
  assert.ok(await js(`(()=>{
    const days=[...document.querySelectorAll('${weekdaySelector}')];
    const dialog=document.querySelector('#task-dialog');
    const bounds=dialog.getBoundingClientRect();
    const segments=days.map(box=>box.parentElement.getBoundingClientRect());
    return segments.every((rect,i)=>rect.top===segments[0].top && rect.left>=bounds.left && rect.right<=bounds.right &&
      rect.height>=44 && (!i || rect.left>=segments[i-1].right-1) &&
      days[i].parentElement.querySelector('.weekday-check').getBoundingClientRect().top >=
        days[i].parentElement.querySelector('.weekday-abbr').getBoundingClientRect().bottom) &&
      dialog.scrollWidth===dialog.clientWidth;
  })()`),'320px width fits one row of seven hit targets with checks below the abbreviations');
  await js("document.querySelector('#weekdays').scrollIntoView({block:'center'})");
  const weeklyScreenshot=join(root,'web-week-strip-320.png');
  await writeFile(weeklyScreenshot,Buffer.from((await cdp('Page.captureScreenshot',{format:'png'})).data,'base64'));

  // Simulate a server rollback after the editor opened, but preserve real reads/writes otherwise.
  weeklyWrites=[];
  omitWeekdayCapability=true;
  await cdp('Fetch.enable',{patterns:[{urlPattern:'*/api/state*',requestStage:'Response'}]});
  await js("document.querySelector('#task-form').requestSubmit()");
  await wait("document.querySelector('#form-error:not([hidden])')?.textContent.includes('does not support weekday schedules')");
  assert.deepEqual(weeklyWrites,[],'an unsupported server receives no silent lossy write');
  assert.deepEqual(await selectedDays(),['Monday','Wednesday','Friday']);
  omitWeekdayCapability=false;
  await cdp('Fetch.disable');
  await js("document.querySelector('#task-form').requestSubmit()");
  await wait("!document.querySelector('#task-dialog').open && document.querySelector('#notice').textContent==='Task added.'");
  assert.deepEqual(weeklyWrites.map(body=>body.weekdays),[[1,3,5]],'weekly request uses sorted ISO weekdays');
  async function readTask(title) {
    return (await api('/api/state',undefined,token)).tasks.find(task=>task.title===title);
  }
  const savedWeekly=await readTask(weeklyTitle);
  assert.deepEqual(savedWeekly.weekdays,[1,3,5]);
  assert.deepEqual([savedWeekly.notes,savedWeekly.category,savedWeekly.priority],['Week strip notes','Week strip category',2]);
  const startState=await api(`/api/state?date=${fixtureDate(0)}`,undefined,token);
  assert.equal(startState.supportsWeekdays,true);
  assert.equal(startState.upcoming.find(row=>row.taskId===savedWeekly.id)?.dueDate,fixtureDate(1));

  async function openRoutine(id) {
    await js(`document.querySelector('[data-view=routines]').click();
      { const edit=document.querySelector('[data-edit="${id}"]');edit.closest('.task-menu').querySelector('[data-menu-trigger]').click();edit.click(); }`);
  }
  await openRoutine(savedWeekly.id);
  assert.deepEqual(await selectedDays(),['Monday','Wednesday','Friday']);
  assert.match(await js("document.querySelector('#weekly-preview').textContent"),/Next 3:/);
  assert.deepEqual(await previewDates(),[1,11,13].map(fixtureDate));
  await pointer(`${dayBox('Wednesday')} + .weekday-abbr`);
  await pointer(`${dayBox('Sunday')} + .weekday-abbr`);
  await js("document.querySelector('#task-form').requestSubmit()");
  await wait("!document.querySelector('#task-dialog').open && document.querySelector('#notice').textContent==='Task updated.'");
  assert.deepEqual((await readTask(weeklyTitle)).weekdays,[1,5,7]);
  await openRoutine(savedWeekly.id);
  assert.deepEqual(await selectedDays(),['Monday','Friday','Sunday']);
  await setField('repeat','daily');
  omitWeekdayCapability=true;
  await cdp('Fetch.enable',{patterns:[{urlPattern:'*/api/state*',requestStage:'Response'}]});
  await js("document.querySelector('#task-form').requestSubmit()");
  await wait("!document.querySelector('#task-dialog').open && document.querySelector('#notice').textContent==='Task updated.'");
  assert.equal(Object.hasOwn(weeklyWrites.at(-1),'weekdays'),false,'nonweekly request omits weekdays, even on the old server path');
  assert.equal((await readTask(weeklyTitle)).weekdays,undefined);
  omitWeekdayCapability=false;
  await cdp('Fetch.disable');
  weeklyWrites=null;

  const legacy=await api('/api/tasks',{title:'Legacy weekly fixture',repeat:'weekly',interval:1,startDate:today},token);
  await api('/api/occurrences/complete',{taskId:legacy.id,dueDate:today,date:today},token);
  await js("window.dispatchEvent(new Event('focus'))");
  await wait(`!!document.querySelector('[data-edit="${legacy.id}"]')`);
  await openRoutine(legacy.id);
  const legacyDay=(todayUTC.getUTCDay()+6)%7;
  assert.deepEqual(await selectedDays(),[dayNames[legacyDay]],'legacy weekly task opens with its original start weekday');
  await pointer(`${dayBox(dayNames[(legacyDay+2)%7])} + .weekday-abbr`);
  await js("document.querySelector('#task-form').requestSubmit()");
  await wait("!document.querySelector('#task-dialog').open && document.querySelector('#notice').textContent==='Task updated.'");
  assert.ok((await api('/api/export',undefined,token)).completions.some(row=>row.taskId===legacy.id && row.dueDate===today),'editing a legacy schedule retains existing completion');
  checks.push('320px inline weekly editor, default and explicit days, empty validation, capability guard, create/edit/reopen, recurrence readback, legacy history and nonweekly payload');
  const windowTitle='Weekly completion window';
  await js("document.querySelector('#add-task').click()");
  await setField('title',windowTitle);
  await setField('repeat','weekly');
  assert.ok(await js("!!document.querySelector('#completion-window:not([hidden]) #completionWindow')"),'weekly editor offers completion windows');
  await pointer('label[for=completionWindow]');
  assert.match(await js("document.querySelector('#weekly-rule').textContent"),/^Resets /);
  weeklyWrites=[];
  omitWindowCapability=true;
  await cdp('Fetch.enable',{patterns:[{urlPattern:'*/api/state*',requestStage:'Response'}]});
  await js("document.querySelector('#task-form').requestSubmit()");
  await wait("document.querySelector('#form-error:not([hidden])')?.textContent.includes('before saving a completion window')");
  assert.deepEqual(weeklyWrites,[],'a server without window support receives no mutation');
  assert.equal(await js("document.querySelector('#completionWindow').checked"),true,'rejected save preserves the draft');
  omitWindowCapability=false;
  await cdp('Fetch.disable');
  await js("document.querySelector('#task-form').requestSubmit()");
  await wait("!document.querySelector('#task-dialog').open");
  assert.deepEqual(weeklyWrites.map(body=>body.completionWindow),[true]);
  weeklyWrites=null;
  const storedWindow=await readTask(windowTitle);
  assert.equal(storedWindow?.completionWindow,true);
  await openRoutine(storedWindow.id);
  assert.equal(await js("document.querySelector('#completionWindow').checked"),true);
  await js("document.querySelector('[data-close=task-dialog]').click()");
  const laterWindow=await api('/api/tasks',{title:'Later monthly window',repeat:'monthly',startDate:today,priority:2,completionWindow:true},token);
  await navigate();
  const cutoff=new Date(todayUTC);
  cutoff.setUTCDate(cutoff.getUTCDate()+7);
  const deadline=cutoff.toISOString().slice(0,10);
  const rowSelector=id=>`.queue-item:has([data-pick="${id}@${today}"])`;
  await wait(`!!document.querySelector(${JSON.stringify(rowSelector(laterWindow.id))})`);
  const windowSelector=rowSelector(storedWindow.id);
  assert.match(await js(`document.querySelector(${JSON.stringify(windowSelector)}).textContent`),new RegExp(`Resets ${deadline}`));
  assert.ok(await js(`!!(document.querySelector(${JSON.stringify(windowSelector)}).compareDocumentPosition(document.querySelector(${JSON.stringify(rowSelector(laterWindow.id))})) & Node.DOCUMENT_POSITION_FOLLOWING)`),'sooner reset precedes higher priority but later reset');
  await pointer(`${windowSelector} [data-pick]`);
  await pointer('#occurrence-complete');
  await wait("!document.querySelector('#occurrence-dialog').open");
  assert.ok((await api(`/api/state?date=${today}`,undefined,token)).today.some(row=>row.taskId===storedWindow.id && row.completed));
  assert.ok((await api(`/api/state?date=${deadline}`,undefined,token)).today.some(row=>row.taskId===storedWindow.id && !row.completed && row.dueDate===deadline));
  const yesterday=new Date(todayUTC);
  yesterday.setUTCDate(yesterday.getUTCDate()-1);
  const opening=yesterday.toISOString().slice(0,10);
  const historyDraft={title:'Earlier completion stays visible',repeat:'daily',startDate:opening};
  const historyTask=await api('/api/tasks',historyDraft,token);
  await api('/api/occurrences/complete',{taskId:historyTask.id,dueDate:opening,date:today},token);
  await api(`/api/tasks/${historyTask.id}`,{...historyDraft,completionWindow:true},token,'PUT');
  await navigate();
  const historySelector=`[data-pick="${historyTask.id}@${opening}"]`;
  await wait(`!!document.querySelector(${JSON.stringify(historySelector)})`);
  await js("document.querySelector('#completed').open=true");
  assert.equal(await js(`!!document.querySelector(${JSON.stringify(historySelector)}).closest('.done-row').querySelector('[data-undo]')`),false,'expired completed row has no inline Undo');
  assert.ok(await js(`!!document.querySelector('.done-row [data-undo="${storedWindow.id}@${today}"]')`),'open completed row retains inline Undo');
  checks.push('completion window editor, reopened choice, deadline labels and queue order, completion and reset readback');
  await js("document.querySelector('[data-view=today]').click()");
  for(const [width,height] of [[320,740],[390,844],[1440,1000]]) {
    await cdp('Emulation.setDeviceMetricsOverride',{width,height,deviceScaleFactor:1,mobile:width<760});
    assert.equal(await js('document.documentElement.scrollWidth>innerWidth'),false,`horizontal overflow at ${width}`);
  }
  checks.push('320/390/1440px layouts');
  const screenshot=join(root,'web-acceptance.png');
  await writeFile(screenshot,Buffer.from((await cdp('Page.captureScreenshot',{format:'png'})).data,'base64'));
  await cdp('Network.setBlockedURLs',{urls:['*/health']});
  await navigate();await wait("!!document.querySelector('.focus-card')");
  await js("document.querySelector('[data-view=settings]').click()");
  await wait("document.querySelector('#current-version-heading').textContent==='Current Version: Unavailable'");
  assert.equal(await js("document.querySelector('.version-card p').textContent"),'This version is served by your Tasks server.');
  const unavailableScreenshot=join(root,'web-settings-unavailable.png');
  await writeFile(unavailableScreenshot,Buffer.from((await cdp('Page.captureScreenshot',{format:'png'})).data,'base64'));
  await cdp('Network.setBlockedURLs',{urls:[]});
  await navigate();await wait("!!document.querySelector('.focus-card')");
  await js("document.querySelector('[data-view=settings]').click()");
  await wait(`document.querySelector('#current-version-heading').textContent===${JSON.stringify('Current Version: '+actualVersion)}`);
  checks.push('unavailable /health is honest without blocking tasks; reload recovers the live version');
  await cdp('Network.emulateNetworkConditions',{offline:true,latency:0,downloadThroughput:-1,uploadThroughput:-1});
  await js("document.querySelector('#sign-out').click()");await wait("document.querySelector('#notice').textContent.includes('revocation could not be confirmed')");
  assert.equal(await js("document.querySelector('#occurrence-title').textContent+document.querySelector('#occurrence-content').textContent"),'','offline sign-out clears hidden popup task data');
  await cdp('Network.emulateNetworkConditions',{offline:false,latency:0,downloadThroughput:-1,uploadThroughput:-1});
  await navigate();
  assert.ok(await js("!!document.querySelector('#auth-form') && !document.querySelector('.focus-card') && localStorage.getItem('daymark-signed-out-v1')==='1'"));
  await login('acceptance');await wait("!!document.querySelector('[data-complete]')");
  assert.ok(await js('localStorage.length===0'));
  await js("document.querySelector('[data-view=settings]').click();document.querySelector('#sign-out').click()");await wait("document.querySelector('#notice').textContent==='Signed out.'");
  assert.equal(await js("fetch('/api/auth/session').then(r=>r.status)"),401);
  assert.equal(await js("document.querySelector('#occurrence-title').textContent+document.querySelector('#occurrence-content').textContent"),'','sign-out clears hidden popup task data');
  checks.push('offline logout survives reload, explicit re-login and server logout revokes cookie');
  assert.deepEqual(runtimeErrors,[],'no uncaught browser exceptions');
  const result={passed:true,scope:'Actual Go HTTP API and real Chromium; isolated accounts/database only',checks,screenshot,currentPopupScreenshot,settingsScreenshots,unavailableScreenshot,weeklyScreenshot};
  await writeFile(join(root,'web-result.json'),JSON.stringify(result,null,2)+'\n');
  console.log(JSON.stringify(result,null,2));
} finally {
  socket?.close();
  for(const process of [chrome,apiProcess]) {
    if(!process || process.exitCode!==null)continue;
    const exited=new Promise(resolve=>process.once('exit',resolve));
    process.kill('SIGTERM');
    await Promise.race([exited,delay(5000)]);
    if(process.exitCode===null)process.kill('SIGKILL');
  }
}
