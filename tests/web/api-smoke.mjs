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
assert.ifError(build.error);
assert.equal(build.status, 0, build.stderr);
for (const username of ['acceptance', 'second']) {
  const result = spawnSync(binary, ['create-user', '--db', db, '--username', username, '--password-stdin'], {input:password+'\n', encoding:'utf8'});
  assert.equal(result.status, 0, result.stderr);
}
acceptance: try {
  apiProcess = spawn(binary, ['serve', '--port', '0', '--db', db, '--web-root', resolve('apps/web')], {stdio:['ignore','pipe','pipe']});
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
  let pausedHealth, pausedUndo, heldAccountRead, holdAccountRead=false, omitWeekdayCapability=false, omitWindowCapability=false, omitYearlyCapability=false, omitCalendar=false, alteredScheduleTask, weeklyWrites;
  socket.addEventListener('message',event=>{
    const reply=JSON.parse(event.data);
    if(reply.method==='Fetch.requestPaused') {
      const {requestId,request}=reply.params;
      if (request.url.endsWith('/health')) pausedHealth=requestId;
      else if (request.url.endsWith('/api/occurrences/undo')) pausedUndo=requestId;
      else if (holdAccountRead && request.url.includes('/api/state?')) {
        holdAccountRead=false;
        heldAccountRead=requestId;
      }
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
  function cdp(method,params={},sessionId) {
    const id=++sequence;
    return new Promise((resolve,reject)=>{
      const timer=setTimeout(()=>{pending.delete(id);reject(new Error('CDP timeout: '+method+' after '+checks.at(-1)));},20000);
      pending.set(id,{resolve,reject,timer});socket.send(JSON.stringify({id,method,params,...(sessionId?{sessionId}:{})}));
    });
  }
  async function js(expression,sessionId) {
    const result=await cdp('Runtime.evaluate',{expression,returnByValue:true,awaitPromise:true},sessionId);
    assert.ok(!result.exceptionDetails,JSON.stringify(result.exceptionDetails));
    return result.result?.value;
  }
  async function handleScheduleCapabilities({requestId,responseStatusCode}) {
    if ((omitWeekdayCapability || omitWindowCapability || omitYearlyCapability || omitCalendar || alteredScheduleTask) && responseStatusCode===200) {
      const {body,base64Encoded}=await cdp('Fetch.getResponseBody',{requestId});
      const data=JSON.parse(base64Encoded ? Buffer.from(body,'base64').toString() : body);
      if (omitWeekdayCapability) delete data.supportsWeekdays;
      if (omitWindowCapability) delete data.supportsCompletionWindows;
      if (omitYearlyCapability) delete data.supportsYearlyCompletionWindows;
      if (omitCalendar) delete data.calendar;
      const altered=data.tasks.find(task=>task.id===alteredScheduleTask);
      if (altered) altered.interval++;
      await cdp('Fetch.fulfillRequest',{requestId,responseCode:200,responseHeaders:[{name:'Content-Type',value:'application/json'}],body:Buffer.from(JSON.stringify(data)).toString('base64')});
    } else await cdp('Fetch.continueRequest',{requestId});
  }
  const wait=(expression)=>waitFor(()=>js(expression),expression);
  async function navigate() {
    await cdp('Page.navigate',{url:origin});
    try { await wait("document.readyState==='complete' && !!document.querySelector('#auth-form,#checklist')"); }
    catch (error) {
      const diagnostics=await js("({ready:document.readyState,actions:!!document.querySelector('#add-task'),busy:document.querySelector('#view')?.getAttribute('aria-busy'),retry:!!document.querySelector('#retry'),checking:!!document.querySelector('.welcome-screen'),chartRound:window.chartTestRound})");
      throw new Error(`${error.message}; browser=${JSON.stringify(diagnostics)}; runtime=${JSON.stringify(runtimeErrors)}`,{cause:error});
    }
  }
  async function login(username,passphrase=password,sessionId) {
    await js(`document.querySelector('#username').value=${JSON.stringify(username)};document.querySelector('#password').value=${JSON.stringify(passphrase)};document.querySelector('#auth-form').requestSubmit()`,sessionId);
  }
  await cdp('Page.bringToFront');
  await cdp('Page.enable');await cdp('Network.enable');await cdp('Runtime.enable');
  await cdp('Fetch.enable',{patterns:[{urlPattern:'*/health',requestStage:'Request'}]});
  const {identifier:pollScript}=await cdp('Page.addScriptToEvaluateOnNewDocument',{source:`(() => {
    const originalSetInterval=window.setInterval.bind(window);
    window.setInterval=(callback,ms,...args)=>{
      if (ms===30000) window.advanceChecklistPoll=()=>window.setTimeout(callback,0,...args);
      return originalSetInterval(callback,ms,...args);
    };
  })()`});
  await navigate();
  assert.equal(await js('typeof window.advanceChecklistPoll'),'function','production poll was registered');
  await cdp('Page.removeScriptToEvaluateOnNewDocument',{identifier:pollScript});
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
  await login('acceptance');await wait("document.querySelector('#view').textContent.includes('API acceptance task')");
  assert.ok(await js("!!document.querySelector('#checklist [role=checkbox]') && !document.querySelector('.focus-card')"),'authenticated Today renders a checklist instead of Focus');
  assert.ok(await js("!!document.querySelector('button[aria-label=\"All tasks\"]:not([hidden])')"),'All tasks launcher is visible in the authenticated checklist toolbar');
  assert.equal(await js("!!document.querySelector('.sidebar,[data-view=today],[data-view=upcoming],[data-view=routines]')"),false,'legacy task navigation is absent');
  await waitFor(()=>!!pausedHealth,'paused health request');
  await js("document.querySelector('[data-view=settings]').click()");
  assert.equal(await js("document.querySelector('#current-version-heading').textContent"),'Current Version: Checking…','unresolved metadata never invents an installed version');
  await cdp('Fetch.continueRequest',{requestId:pausedHealth});
  await cdp('Fetch.disable');
  const actualVersion=(await api('/health')).version;
  await wait(`document.querySelector('#current-version-heading').textContent===${JSON.stringify('Current Version: '+actualVersion)}`);
  await js("document.querySelector('#settings').click()");
  checks.push('pending /health shows Checking… then the actual server version');
  assert.equal(await js("!!document.querySelector('#view img') || !!window.xss"),false);
  assert.equal(await js("fetch('/api/auth/session').then(r=>r.json()).then(x=>x.username)"),'acceptance');
  assert.ok(!(await js('document.cookie')).includes('daymark_session'));
  const revisionKey='tasks-session-revision-v1';
  const revision=()=>js(`localStorage.getItem(${JSON.stringify(revisionKey)})`);
  const storage=()=>js('Object.entries(localStorage).sort()');
  const assertSessionStorage=async(signedOut=false)=>{
    const nonce=await revision();
    assert.match(nonce,/^[0-9a-f]{32}$/);
    assert.deepEqual(await storage(),[...(signedOut?[['daymark-signed-out-v1','1']]:[]),[revisionKey,nonce]]);
    assert.equal(await js('sessionStorage.length'),0);
  };
  await assertSessionStorage();
  checks.push('HttpOnly cookie, XSS escaping and no browser task/credential storage');
  const todayState=()=>api(`/api/state?date=${today}`,undefined,token);
  const click=selector=>js(`document.querySelector(${JSON.stringify(selector)}).click()`);
  const exists=selector=>js(`!!document.querySelector(${JSON.stringify(selector)})`);
  const showChecklist=async()=>{
    if (await exists('#task-details')) await click('[data-task-back]');
    if (await exists('[data-back-checklist]')) await click('[data-back-checklist]');
    assert.ok(await exists('#checklist'));
  };
  const waitForSelector=selector=>wait(`!!document.querySelector(${JSON.stringify(selector)})`);
  const select=(attr,id)=>`[data-${attr}="${id}"]`;
  const pick=id=>select('pick',id), check=id=>select('complete',id), restore=id=>select('undo',id);
  const refreshBrowser=async()=>{
    await js("window.dispatchEvent(new Event('focus'))");
    await wait("document.querySelector('#view').getAttribute('aria-busy')==='false'");
  };
  const dateAt=offset=>new Date(Date.parse(`${today}T00:00:00Z`)+offset*86400000).toISOString().slice(0,10);
  const create=(title,data)=>api('/api/tasks',{title,startDate:today,...data},token);
  const complete=(task,dueDate=today,date=today)=>api('/api/occurrences/complete',{taskId:task.id,dueDate,date},token);
  const open=title=>js(`[...document.querySelectorAll('[data-pick],[data-task-open]')].find(el=>el.querySelector('strong').textContent===${JSON.stringify(title)}).click()`);
  const screenshotOf=async name=>{
    const path=join(root,name+'.png');
    await writeFile(path,Buffer.from((await cdp('Page.captureScreenshot',{format:'png'})).data,'base64'));
    return path;
  };
  async function pointer(selector) {
    const point=await js(`(async()=>{const el=document.querySelector(${JSON.stringify(selector)});el.scrollIntoView({block:'center'});await new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(resolve)));const r=el.getBoundingClientRect();return {x:r.x+r.width/2,y:r.y+r.height/2}})()`);
    await cdp('Input.dispatchMouseEvent',{type:'mousePressed',...point,button:'left',clickCount:1});
    await cdp('Input.dispatchMouseEvent',{type:'mouseReleased',...point,button:'left',clickCount:1});
  }
  async function key(key) {
    const [code,windowsVirtualKeyCode,text]=({Enter:['Enter',13,'\r'],' ':['Space',32,' '],Escape:['Escape',27,'']})[key];
    await cdp('Input.dispatchKeyEvent',{type:'keyDown',key,code,windowsVirtualKeyCode,...(text?{text}:{})});
    await cdp('Input.dispatchKeyEvent',{type:'keyUp',key,code,windowsVirtualKeyCode});
  }
  const enterOn=async(selector,character)=>{ await js(`document.querySelector(${JSON.stringify(selector)}).focus()`); await key(character); };
  assert.ok(await exists('#add-task + [aria-label="Burndown"]'), 'Burndown launcher immediately follows Add task');
  await enterOn('#open-burndown','Enter');
  await waitForSelector('#burndown-heading');
  assert.equal(await js('document.activeElement.id'),'burndown-heading');
  assert.equal(await js("document.querySelector('[data-burndown-range=week]').getAttribute('aria-pressed')"),'true');
  const deviceZone=await js('Intl.DateTimeFormat().resolvedOptions().timeZone');
  const realPath=`/api/burndown?${new URLSearchParams({range:'week',zone:deviceZone})}`;
  const actualBurndown=await api(realPath,undefined,token);
  assert.equal(actualBurndown.points.at(-1).available,3);
  await wait("document.querySelector('#burndown-now').textContent==='3'");
  assert.ok(await js("document.querySelector('.burndown-line').hasAttribute('d')"));
  await key('Escape');
  assert.equal(await js('document.activeElement.id'),'open-burndown');
  assert.ok(await exists('#checklist'));
  checks.push('Burndown toolbar placement, real authenticated week count and keyboard return to Today');
  const overdue=await create('🦊 Return spare key',{repeat:'once',startDate:dateAt(-35)});
  const early=await create('Prior day completion',{repeat:'daily',interval:7,startDate:dateAt(-1),completionWindow:true});
  await complete(early,dateAt(-1),dateAt(-1));
  const windows=[];
  for (const interval of [2,8,9,31,32]) windows.push(await create(`Window ${interval-1}`,{repeat:'daily',interval,completionWindow:true,priority:2}));
  const future=await create('Future only',{repeat:'once',startDate:dateAt(1)});
  const futureWindow=await create('Future window',{repeat:'daily',interval:2,startDate:dateAt(1),completionWindow:true});
  const superseded=await create('Historical occurrence',{repeat:'daily',startDate:dateAt(-1)});
  await complete(superseded,dateAt(-1));
  const [near,seven,eight,thirty,far]=windows;
  await refreshBrowser();
  assert.deepEqual(await js("[...document.querySelectorAll('[data-group]')].map(g=>g.dataset.group)"),['overdue','today','soon','later']);
  assert.match(await js("document.querySelector('#heading-later').textContent"),/^Later: .* onward$/);
  for (const [task,offset,group] of [[near,1,'soon'],[seven,7,'soon'],[eight,8,'later'],[thirty,30,'later'],[far,31,'later']]) {
    assert.ok(await exists(`[data-group=${group}] ${pick(`${task.id}@${today}`)} time[datetime="${dateAt(offset)}"]`));
  }
  assert.equal(await exists(pick(`${future.id}@${dateAt(1)}`)),false);
  assert.equal(await exists(pick(`${futureWindow.id}@${dateAt(1)}`)),false);
  assert.equal(await exists('[data-menu-trigger]'),false);
  assert.equal(await js("document.querySelector('#completed').open"),false);
  assert.equal(await exists(pick(`${early.id}@${dateAt(-1)}`)),false,'prior-day window counts but stays outside Completed today');
  const rails=()=>js("[...document.querySelectorAll('progress')].map(p=>[p.closest('[data-group]').dataset.group,p.value,p.max])");
  assert.deepEqual(await rails(),[['today',0,4],['soon',1,3],['later',0,3]]);
  checks.push('real calendar cohort, overdue first, day 7/8 boundary and no 30-day cutoff, prior-day completion denominator, no future expansion');

  const completedOneOff=await create('Catalog completed one-off',{repeat:'once',startDate:dateAt(-1)});
  await complete(completedOneOff,dateAt(-1),dateAt(-1));
  const archivedTask=await create('Catalog archived task',{repeat:'once',startDate:dateAt(1)});
  await api(`/api/tasks/${archivedTask.id}`,undefined,token,'DELETE');
  const catalogFixtures=[];
  for (let i=12;i>0;i--) catalogFixtures.push(await create(`Catalog future ${String(i).padStart(2,'0')}`,{repeat:'once',startDate:dateAt(4)}));
  await refreshBrowser();
  const catalogRow=id=>select('task-open',id);
  const catalogScreenshots=[];
  await enterOn('#toggle-all-tasks','Enter');
  await waitForSelector('#all-tasks-page');
  assert.equal(await js('document.activeElement.id'),'all-tasks-heading');
  const activeTasks=(await todayState()).tasks;
  assert.deepEqual(await js("[...document.querySelectorAll('#all-tasks-page [data-task-open]')].map(el=>el.dataset.taskOpen)"),activeTasks.sort((a,b)=>a.title.localeCompare(b.title)).map(task=>task.id),'catalog lists each active saved task exactly once, alphabetically');
  assert.equal(await exists('#all-tasks-page [role=checkbox],#all-tasks-page [data-menu-trigger]'),false);
  assert.ok(await exists(`${catalogRow(completedOneOff.id)} small`));
  assert.match(await js(`document.querySelector(${JSON.stringify(catalogRow(completedOneOff.id)+' small')}).textContent`),/Completed/);
  assert.ok(await exists(`${catalogRow(future.id)} small time[datetime="${dateAt(1)}"]`));
  for (const [width,height] of [[1440,900],[320,460]]) {
    await cdp('Emulation.setDeviceMetricsOverride',{width,height,deviceScaleFactor:1,mobile:width<760});
    const toolbar=await js(`['#add-task','#toggle-all-tasks'].map(selector=>{
      const b=document.querySelector(selector), style=getComputedStyle(b), r=b.getBoundingClientRect();
      return [b.textContent.trim(),b.title,style.backgroundColor,style.borderTopWidth,r.width,r.right<=innerWidth];
    })`);
    assert.deepEqual(toolbar,[['','Add task','rgba(0, 0, 0, 0)','0px',44,true],['','All tasks','rgba(0, 0, 0, 0)','0px',44,true]]);
    assert.equal(await js("document.querySelector('#toggle-all-tasks').nextElementSibling.id"),'toggle-search');
    for (const selector of ['#add-task','#toggle-all-tasks']) {
      const hoverPoint=await js(`(()=>{const r=document.querySelector('${selector}').getBoundingClientRect();return {x:r.x+r.width/2,y:r.y+r.height/2}})()`);
      await cdp('Input.dispatchMouseEvent',{type:'mouseMoved',...hoverPoint});
      assert.equal(await js(`getComputedStyle(document.querySelector('${selector}')).backgroundColor`),'rgba(0, 0, 0, 0)');
    }
    assert.equal(await js('document.documentElement.scrollWidth>innerWidth'),false);
    catalogScreenshots.push(await screenshotOf(`web-all-tasks-${width}`));
  }
  await pointer('#toggle-search');
  const unfilteredCatalogTop=await js("document.querySelector('#scroll').scrollTop=125;document.querySelector('#scroll').scrollTop");
  assert.ok(unfilteredCatalogTop>0);
  await cdp('Input.insertText',{text:'Cataolg future'});
  assert.deepEqual(await js("[...document.querySelectorAll('#all-tasks-page [data-task-open]')].map(el=>el.dataset.taskOpen)"),catalogFixtures.toReversed().map(task=>task.id));
  assert.ok(await js("document.querySelector('#all-tasks-page mark').textContent==='Catalog'"),'catalog uses the existing fuzzy matcher and highlights the original title');
  const catalogTarget=catalogRow(catalogFixtures[1].id);
  const catalogTop=await js(`(()=>{const row=document.querySelector(${JSON.stringify(catalogTarget)});row.scrollIntoView({block:'center'});return document.querySelector('#scroll').scrollTop})()`);
  assert.ok(catalogTop>0);
  await enterOn(catalogTarget,'Enter');
  assert.equal(await exists('#task-details [role=checkbox]'),false,'future details expose no completion action');
  await key('Escape');
  const verifyCatalogReturn=async()=>{
    assert.equal(await js("document.querySelector('#query').value"),'Cataolg future');
    assert.equal(await js("document.querySelector('#scroll').scrollTop"),catalogTop);
    assert.equal(await js('document.activeElement.dataset.taskOpen'),catalogFixtures[1].id);
  };
  await verifyCatalogReturn();
  await enterOn('#toggle-all-tasks','Enter');
  assert.ok(await exists('#checklist'));
  assert.equal(await js("document.querySelector('#query').value"),'');
  await enterOn('#toggle-all-tasks','Enter');
  await verifyCatalogReturn();
  await pointer('#clear-search');
  assert.equal(await js("document.querySelector('#scroll').scrollTop"),unfilteredCatalogTop);
  assert.equal(await js("document.querySelectorAll('#all-tasks-page [data-task-open]').length"),activeTasks.length);
  await pointer('#toggle-search');
  await click('[data-back-checklist]');
  assert.ok(await exists('#checklist'));
  for (const task of catalogFixtures) await api(`/api/tasks/${task.id}`,undefined,token,'DELETE');
  await refreshBrowser();
  checks.push('All tasks toolbar and browse-only catalog at 320/1440px, real alphabetical active-task membership and schedule subtitles, fuzzy search, future detail lockout, query/scroll/focus restored');

  await click('#toggle-all-tasks'); await click('#toggle-search');
  await cdp('Input.insertText',{text:'future'});
  await cdp('Network.setBlockedURLs',{urls:['*/api/state*']});
  try {
    await refreshBrowser();
    assert.equal(await exists('#all-tasks-page,[data-task-open]'),false,'failed refresh removes private catalog rows');
    assert.ok(await js("document.querySelector('#toggle-all-tasks').hidden && document.querySelector('#search-bar').hidden && document.querySelector('#query').value===''"));
  } finally { await cdp('Network.setBlockedURLs',{urls:[]}); }
  await click('#retry'); await waitForSelector('#all-tasks-page');
  assert.ok(await exists(catalogRow(future.id)));
  await showChecklist();
  checks.push('failed catalog refresh clears private rows and query; Retry reloads the authenticated catalog');

  await cdp('Emulation.setDeviceMetricsOverride',{width:390,height:420,deviceScaleFactor:1,mobile:true});
  await cdp('Fetch.enable',{patterns:[{urlPattern:'*/api/state?*',requestStage:'Response'}]});
  const stableCheck=check(`${overdue.id}@${dateAt(-35)}`), changedRow=pick(`${near.id}@${today}`);
  const refreshHeld=async (during,{poll=false}={})=>{
    heldAccountRead=null; holdAccountRead=true;
    try {
      await js(poll?"window.advanceChecklistPoll()":"window.dispatchEvent(new Event('focus'))");
      await waitFor(()=>heldAccountRead,`held real ${poll?'periodic':'focus'} state response`);
      await during();
    } finally {
      holdAccountRead=false;
      if (heldAccountRead) await cdp('Fetch.continueRequest',{requestId:heldAccountRead});
    }
    await wait("document.querySelector('#view').getAttribute('aria-busy')==='false'");
  };
  try {
    await click('#completed summary');
    await click('[data-group-toggle=later]');
    const captureRefreshNodes=`window.refreshNodes={
      checklist:document.querySelector('#checklist'),
      nav:document.querySelector('#toggle-all-tasks'),
      checkbox:document.querySelector(${JSON.stringify(stableCheck)}),
      changed:document.querySelector(${JSON.stringify(changedRow)}),
      rail:document.querySelector('[data-group=soon] progress'),
      archive:document.querySelector('#completed'),
      group:document.querySelector('#group-later')
    };`;
    await js(`${captureRefreshNodes}
      const scroller=document.querySelector('#scroll');
      refreshNodes.checkbox.focus({preventScroll:true});
      scroller.scrollTop=80; refreshNodes.top=scroller.scrollTop;
      window.refreshMutations=0;
      window.refreshObserver=new MutationObserver(records=>refreshMutations+=records.length);
      refreshObserver.observe(refreshNodes.checklist,{subtree:true,childList:true,attributes:true,characterData:true});`);
    assert.ok(await js('refreshNodes.top>0'));
    const assertStable=async label=>assert.deepEqual(await js(`({
      live:Object.values(refreshNodes).filter(value=>value instanceof Node).every(node=>node.isConnected),
      focus:document.activeElement===refreshNodes.checkbox,
      scroll:document.querySelector('#scroll').scrollTop===refreshNodes.top,
      active:!refreshNodes.checkbox.disabled && !document.querySelector('#add-task').disabled,
      disclosure:refreshNodes.archive.open && refreshNodes.group.hidden
    })`),{live:true,focus:true,scroll:true,active:true,disclosure:true},label);
    await refreshHeld(async()=>{
      assert.equal(await js("document.querySelector('#view').getAttribute('aria-busy')"),'true');
      await assertStable('while real state response is held');
    });
    await assertStable('after identical state response');
    assert.equal(await js('refreshMutations'),0,'identical refresh makes no checklist DOM writes');
    await js('refreshObserver.disconnect()');

    const changedTitle='Window 1 (changed remotely)';
    const {title:oldTitle,notes,category,repeat,interval,startDate,priority}=near;
    await api(`/api/tasks/${near.id}`,{title:changedTitle,notes,category,repeat,interval,startDate,priority,completionWindow:true},token,'PUT');
    await refreshHeld(async()=>{
      await assertStable('while changed state response is held');
      assert.equal(await js("refreshNodes.changed.querySelector('strong').textContent"),oldTitle);
    },{poll:true});
    await assertStable('after changed state response');
    assert.equal(await js("refreshNodes.changed.querySelector('strong').textContent"),changedTitle);
    assert.deepEqual(await rails(),[['today',0,4],['soon',1,3],['later',0,3]],'remote rename leaves pace rails unchanged');
    await api(`/api/tasks/${near.id}`,{title:oldTitle,notes,category,repeat,interval,startDate,priority,completionWindow:true},token,'PUT');
    await refreshBrowser();
    await click('#completed summary');
    await click('[data-group-toggle=later]');
    await js("document.querySelector('#scroll').scrollTop=0");
    checks.push('held focus and periodic refreshes preserve checklist nodes, focus, scroll, disclosure and controls; identical refresh makes no checklist writes and remote rename updates in place');

    const stablePage=async (selector,label)=>{
      await js(`window.refreshControl=document.querySelector(${JSON.stringify(selector)});refreshControl.focus()`);
      await refreshHeld(async()=>{
        assert.ok(await js('refreshControl.isConnected && document.activeElement===refreshControl && !refreshControl.disabled'),`${label} control while held`);
      });
      assert.ok(await js('refreshControl.isConnected && document.activeElement===refreshControl && !refreshControl.disabled'),`${label} control after identical refresh`);
    };
    await click('#toggle-all-tasks');
    const catalogOverdue=catalogRow(overdue.id);
    await stablePage(catalogOverdue,'All tasks');
    const remoteTitle='A future window (changed remotely)';
    const {title:originalTitle, notes:remoteNotes, category:remoteCategory, repeat:remoteRepeat, interval:remoteInterval, startDate:remoteStart, priority:remotePriority}=futureWindow;
    const futureFields={notes:remoteNotes,category:remoteCategory,repeat:remoteRepeat,interval:remoteInterval,startDate:remoteStart,priority:remotePriority,completionWindow:true};
    await api(`/api/tasks/${futureWindow.id}`,{...futureFields,title:remoteTitle},token,'PUT');
    const catalogIsStable=()=>js('refreshControl.isConnected && document.activeElement===refreshControl');
    await refreshHeld(async()=>assert.ok(await catalogIsStable(),'unaffected catalog row and focus stay while changed refresh is held'));
    assert.equal(await js(`document.querySelector(${JSON.stringify(catalogRow(futureWindow.id))}).querySelector('strong').textContent`),remoteTitle);
    assert.ok(await catalogIsStable(),'changed catalog refresh retains unaffected focused row across reorder');
    await api(`/api/tasks/${futureWindow.id}`,{...futureFields,title:originalTitle},token,'PUT');
    await refreshBrowser();
    await key('Enter');
    assert.equal(await js("document.querySelector('#task-details h1').textContent"),overdue.title);
    await click('#task-details [data-menu-trigger]');
    await stablePage('#task-details [data-archive]','details overflow');
    await key('Escape');
    await click('#settings');
    await stablePage('#test-session','Settings');
    await click('#settings');
    checks.push('held identical/changed catalog refresh preserves focused row through reorder; unchanged detail and Settings controls survive');

    // The old response is already on the wire when another client changes hidden fields.
    await click(catalogOverdue);
    await click('#task-details [data-edit]');
    const draftTitle='Return spare key (edited locally)';
    const remoteFields={notes:'Changed remotely',category:'Concurrent edit',priority:2};
    await js(`document.querySelector('#title').value=${JSON.stringify(draftTitle)}`);
    await refreshHeld(async()=>{
      await api(`/api/tasks/${overdue.id}`,{title:overdue.title,repeat:overdue.repeat,interval:overdue.interval,startDate:overdue.startDate,...remoteFields},token,'PUT');
      await enterOn('#save-task','Enter');
      await wait("navigator.locks.query().then(({pending})=>pending.some(lock=>lock.name==='tasks-cookie-write'))");
      assert.equal((await todayState()).tasks.find(task=>task.id===overdue.id).title,overdue.title,'Save waits behind the held refresh');
    });
    const edited=(await todayState()).tasks.find(task=>task.id===overdue.id);
    const savedFields=({title,notes,category,priority})=>({title,notes,category,priority});
    assert.deepEqual(savedFields(edited),{title:draftTitle,...remoteFields},'queued Save must preserve the latest hidden fields');
    assert.equal(await js("document.querySelector('#task-details h1')?.textContent"),draftTitle);
    await api(`/api/tasks/${overdue.id}`,{title:overdue.title,repeat:overdue.repeat,interval:overdue.interval,startDate:overdue.startDate,notes:overdue.notes,category:overdue.category,priority:overdue.priority},token,'PUT');
    await click('#task-details [data-task-back]');
    assert.equal(await js('document.activeElement.dataset.taskOpen'),overdue.id);
    await showChecklist();
    await refreshBrowser();
    checks.push('keyboard Save queued behind refresh preserves remotely changed hidden fields on exact API readback');
  } finally {
    await cdp('Fetch.disable');
    await cdp('Emulation.clearDeviceMetricsOverride');
  }

  if (process.argv.includes('--refresh-only')) {
    assert.deepEqual(runtimeErrors,[]);
    console.log(JSON.stringify({passed:true,scope:'Refresh checks against actual Go API and Chromium',checks,catalogScreenshots},null,2));
    break acceptance;
  }
  const captureDetails=[];
  for (const [width,height] of [[320,540],[1440,850]]) {
    await cdp('Emulation.setDeviceMetricsOverride',{width,height,deviceScaleFactor:1,mobile:width<620});
    const overdueId=`${overdue.id}@${dateAt(-35)}`;
    const listSize=await js("document.querySelector('.checklist-row .check-box').getBoundingClientRect().width");
    await enterOn(pick(overdueId),'Enter');
    const measured=await js(`(()=>{const box=document.querySelector('.detail-title .check-box').getBoundingClientRect(), title=document.querySelector('.detail-title h1').getBoundingClientRect();
      const edit=document.querySelector('.detail-actions [data-edit]').getBoundingClientRect(), more=document.querySelector('.detail-actions [data-menu-trigger]').getBoundingClientRect();
      return {size:box.width,offset:Math.abs((box.top+box.bottom-title.top-title.bottom)/2),ordered:box.right<title.left && edit.right<=more.left};})()`);
    assert.deepEqual(measured,{size:28,offset:0,ordered:true});
    assert.equal(listSize,19);
    assert.equal(await exists('#task-details footer'),false);
    const useKeyboard=width===320;
    await (useKeyboard?enterOn(check(overdueId),' '):pointer(check(overdueId)));
    await waitForSelector(`#task-details ${restore(overdueId)}`);
    assert.equal(await js("document.activeElement.getAttribute('aria-checked')"),'true');
    assert.ok((await todayState()).calendar.find(r=>r.occurrenceId===overdueId).completed);
    captureDetails.push(await screenshotOf(`web-details-${width}`));
    if (useKeyboard) {
      await cdp('Fetch.enable',{patterns:[{urlPattern:'*/api/occurrences/undo',requestStage:'Request'}]});
      try {
        await enterOn(restore(overdueId),' ');
        await waitFor(()=>pausedUndo,'held Undo request');
        assert.ok(await exists(`#task-details ${restore(overdueId)}[aria-checked=true]:disabled`),'keep the checkbox checked and locked while awaiting confirmation');
        await cdp('Fetch.fulfillRequest',{requestId:pausedUndo,responseCode:409,body:Buffer.from('{}').toString('base64')});
        pausedUndo=null;
        await waitForSelector(`#task-details ${restore(overdueId)}:not(:disabled)`);
        assert.match(await js("document.querySelector('#notice').textContent"),/409/);
        assert.ok((await todayState()).calendar.find(r=>r.occurrenceId===overdueId).completed);
      } finally {
        if (pausedUndo) await cdp('Fetch.failRequest',{requestId:pausedUndo,errorReason:'Aborted'});
        await cdp('Fetch.disable');
      }
    }
    await (useKeyboard?enterOn(restore(overdueId),' '):pointer(restore(overdueId)));
    await waitForSelector(`#task-details ${check(overdueId)}`);
    assert.equal(await js("document.activeElement.getAttribute('aria-checked')"),'false');
    assert.equal((await todayState()).calendar.find(r=>r.occurrenceId===overdueId).completed,false);
    await pointer('[data-task-back]');
    assert.equal(await js('document.activeElement.dataset.pick'),overdueId);
  }
  checks.push('19px row and centered 28px details checkbox at 320/1440px; pointer and Space toggle exact occurrences with focus and API readback');
  const firstRail=await rails();
  for (const task of [near,seven,eight,thirty,far]) {
    await pointer(check(`${task.id}@${today}`));
    await waitForSelector(restore(`${task.id}@${today}`));
  }
  assert.deepEqual(await rails(),[firstRail[0],['soon',3,3],['later',3,3]]);
  assert.deepEqual(await js("[...document.querySelectorAll('[data-pace=soon],[data-pace=later]')].map(e=>e.textContent)"),['All done','All done']);
  assert.equal(await exists('#completed [data-menu-trigger]'),false);
  await click('#completed summary');
  assert.equal(await js("document.querySelector('#completed [data-row]').dataset.row"),`${far.id}@${today}`);
  assert.equal(await exists(`#completed ${restore(`${superseded.id}@${dateAt(-1)}`)}`),false);
  assert.ok(await exists(`#completed .done-row:has(${pick(`${superseded.id}@${dateAt(-1)}`)}) .readonly`));
  for (const [task,group] of [[near,'soon'],[far,'later']]) {
    const id=`${task.id}@${today}`;
    await enterOn(restore(id),' ');
    await waitForSelector(`[data-group=${group}] ${check(id)}`);
    assert.equal(await js('document.activeElement.dataset.complete'),id);
    assert.equal((await todayState()).calendar.find(r=>r.occurrenceId===id).completed,false);
  }
  await click('#toggle-all-tasks'); await showChecklist(); await refreshBrowser();
  assert.ok(await js("document.querySelector('#completed').open"));
  checks.push('stable per-group mint rails, All done, newest-first history, read-only superseded completion, exact grouped Undo and disclosure retained');

  await cdp('Emulation.setDeviceMetricsOverride',{width:390,height:480,deviceScaleFactor:1,mobile:true});
  await click('#completed summary');
  await click('[data-group-toggle=overdue]');
  await pointer('#toggle-search');
  const beforeSearch=await rails();
  const top=await js("document.querySelector('#scroll').scrollTop=125;document.querySelector('#scroll').scrollTop");
  assert.ok(top>0);
  assert.ok(await js("document.querySelector('#query').getBoundingClientRect().top>=0"));
  await cdp('Input.insertText',{text:'sPaRe REturn'});
  await wait("document.querySelector('#checklist mark')?.textContent.toLowerCase()==='return'");
  assert.deepEqual(await rails(),beforeSearch);
  assert.equal(await js("document.querySelector('[data-group-toggle=overdue]').getAttribute('aria-expanded')"),'true');
  assert.deepEqual(await js("[...document.querySelectorAll('#group-overdue mark')].map(e=>e.textContent)"),['Return','spare']);
  await pointer('#clear-search');
  assert.equal(await js("document.querySelector('#scroll').scrollTop"),top);
  assert.equal(await js("document.querySelector('[data-group-toggle=overdue]').getAttribute('aria-expanded')"),'false');
  assert.equal(await js("document.querySelector('#completed').open"),false);
  await pointer('#toggle-search');
  assert.ok(await js("document.querySelector('#search-bar').hidden"));
  await click('[data-group-toggle=overdue]');
  const overdueTiming=await js(`document.querySelector(${JSON.stringify(`${pick(`${overdue.id}@${dateAt(-35)}`)} small`)}).textContent`);
  assert.match(overdueTiming,/^Due 35 days ago - [A-Z][a-z]{2} \d{1,2}$/);
  const phoneChecklist=await screenshotOf('web-checklist-390');
  checks.push('sticky toggleable search, mixed-case multi-term exact highlighting, stable rail denominators, group and archive disclosure and scroll restored');
  await click('#toggle-all-tasks');
  await open('Future window');
  assert.deepEqual(await js("[...document.querySelectorAll('#task-details .schedule-card dl div')].map(row=>[row.firstElementChild.textContent,row.querySelector('time')?.dateTime ?? null]).filter(([,date])=>date)"),[['Opens',dateAt(1)],['Finish by',dateAt(2)],['Next occurrence',dateAt(3)]],'future catalog details show the actual opening, inclusive deadline and next date');
  assert.equal(await exists('#task-details [role=checkbox]'),false);
  await click('[data-task-back]');
  await click(catalogRow(completedOneOff.id));
  assert.ok(await exists('#task-details .readonly'));
  assert.equal(await exists('#task-details [role=checkbox]'),false,'prior-day completion is browse-only in details');
  await click('[data-task-back]');
  await open('Future only');
  assert.equal(await exists('#task-details [role=checkbox]'),false);
  await click('[data-task-back]');
  assert.equal(await js('document.activeElement.dataset.taskOpen'),future.id);
  const edited=(await todayState()).tasks.find(t=>t.title==='API acceptance task');
  const id=`${edited.id}@${today}`;
  await click(catalogRow(edited.id)); await pointer('#task-details [data-edit]');
  assert.equal(await js('document.activeElement.id'),'title');
  await js("document.querySelector('#title').value='Unsaved refresh draft'");
  await cdp('Network.setBlockedURLs',{urls:['*/api/state*']});
  await refreshBrowser();
  assert.ok(await js("!document.querySelector('#task-editor').hidden && document.querySelector('#title').value==='Unsaved refresh draft' && document.querySelector('#save-task').disabled"));
  await cdp('Network.setBlockedURLs',{urls:[]});
  await click('#retry'); await wait("!document.querySelector('#save-task').disabled");
  await key('Escape'); await waitForSelector('#discard-dialog[open]');
  await click('[data-close=discard-dialog]');
  assert.equal(await js("document.querySelector('#title').value"),'Unsaved refresh draft');
  await click('#task-editor .task-back'); await click('#confirm-discard');
  assert.equal(await js("document.activeElement.getAttribute('aria-label')"),'Edit task');
  assert.equal((await todayState()).tasks.find(t=>t.id===edited.id).title,edited.title);
  await pointer('#task-details [data-edit]');
  assert.equal(await exists('#task-form :is([name=notes],[name=category],[name=priority])'),false);
  await js("document.querySelector('#title').value='Edited inline';document.querySelector('#task-form').requestSubmit()");
  await wait("document.querySelector('#task-details h1')?.textContent==='Edited inline'");
  const readEdited=(await todayState()).tasks.find(t=>t.id===edited.id);
  assert.deepEqual([readEdited.title,readEdited.notes,readEdited.category,readEdited.priority],['Edited inline',edited.notes,edited.category,edited.priority]);
  await pointer(`#task-details ${check(id)}`); await waitForSelector(`#task-details ${restore(id)}`);
  await pointer('#task-details [data-menu-trigger]');
  assert.deepEqual(await js("[...document.querySelectorAll('#task-details .menu-dropdown button')].map(x=>x.textContent)"),['Delete task']);
  const detailMenu=await screenshotOf('web-details-menu-390');
  await pointer('#task-details [data-archive]'); await click('[data-close=archive-dialog]');
  assert.ok((await todayState()).tasks.some(t=>t.id===edited.id));
  await pointer('#task-details [data-menu-trigger]'); await pointer('#task-details [data-archive]');
  await pointer('#confirm-archive'); await waitForSelector('#all-tasks-page');
  assert.equal(await exists(catalogRow(edited.id)),false,'confirmed delete returns to the catalog and removes the saved task');
  assert.equal((await todayState()).tasks.some(t=>t.id===edited.id),false);
  assert.ok((await api('/api/export',undefined,token)).completions.some(row=>row.taskId===edited.id && row.dueDate===today));
  await showChecklist();
  await cdp('Emulation.clearDeviceMetricsOverride');
  checks.push('future details read-only, inline edit/discard/reconnect, hidden fields preserved, delete-only menu with cancel and archive preserving API history');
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
    await js("document.querySelector('.version-card').scrollIntoView({block:'end'})");
    assert.ok(await js("(()=>{const card=document.querySelector('.version-card').getBoundingClientRect();return card.top>=0 && card.bottom<=innerHeight && !document.querySelector('#navigation')})()"),'version card scrolls completely into view without legacy navigation');
    const path=join(root,`web-settings-${width}.png`);
    await writeFile(path,Buffer.from((await cdp('Page.captureScreenshot',{format:'png'})).data,'base64'));
    settingsScreenshots.push(path);
    await js("document.querySelector('#scroll').scrollTop=0");
  }
  await cdp('Emulation.clearDeviceMetricsOverride');
  checks.push('filled compact slate version card below heading, intact connection controls, no overflow at 320/390/1440px');
  await js("document.querySelector('#edit-connection').click();window.confirm=()=>true");
  await login('second','intentionally-wrong');await wait("document.querySelector('#auth-error')?.textContent.includes('Invalid')");
  assert.equal(await js("fetch('/api/auth/session').then(r=>r.json()).then(x=>x.username)"),'acceptance');
  await js("document.querySelector('#cancel-connection').click();document.querySelector('#edit-connection').click();window.confirmedSwitches=0;window.confirm=()=>{window.confirmedSwitches++;return true}");
  await login('second');await wait("!!document.querySelector('#checklist')");
  assert.equal(await js('window.confirmedSwitches'),1);
  assert.equal(await js("fetch('/api/state').then(r=>r.json()).then(x=>x.tasks.length)"),0);
  checks.push('failed credentials preserve session and confirmed account switch isolates data');
  await click('[data-view=settings]');
  await click('#edit-connection');
  await login('acceptance'); await waitForSelector('#checklist');
  assert.equal(await js("document.querySelector('#completed').open"),false,'history disclosure resets on account switch');
  const secondToken=(await api('/api/auth/login',{username:'second',password})).token;
  const secondTask=await api('/api/tasks',{title:'Second account only',startDate:today},secondToken);
  // Keep chart and its private SVG mounted in the original tab throughout a real cookie replacement.
  const {targetId:chartPeer}=await cdp('Target.createTarget',{url:'about:blank'});
  const chartCleared="document.querySelector('#burndown').hidden && !document.querySelector('#burndown-now').textContent && !document.querySelector('#burndown-point').textContent && !document.querySelector('.burndown-line').hasAttribute('d') && !document.querySelector('.burndown-fill').hasAttribute('d')";
  try {
    const {sessionId}=await cdp('Target.attachToTarget',{targetId:chartPeer,flatten:true});
    await cdp('Page.enable');
    await cdp('Page.enable',{},sessionId);
    await cdp('Network.enable',{},sessionId);
    const sibling=(expression)=>js(expression,sessionId);
    const waitSibling=(expression,label)=>waitFor(()=>sibling(expression),label);
    // Neither focus nor the periodic refresh may hide a missing auth notification.
    const quietChart=`
      window.addEventListener('focus',e=>e.stopImmediatePropagation(),true);
      document.addEventListener('visibilitychange',e=>e.stopImmediatePropagation(),true);
      const schedule=window.setInterval.bind(window);
      window.setInterval=(callback,ms,...args)=>ms===30000 ? 0 : schedule(callback,ms,...args);
    `;
    const noChannel="Object.defineProperty(window,'BroadcastChannel',{value:undefined});";
    const countStateReads=`window.stateReads=0; const originalFetch=window.fetch; window.fetch=(path,...args)=>{
      if (String(path).startsWith('/api/state?')) window.stateReads++;
      return originalFetch(path,...args);
    };`;
    const shows=title=>`document.querySelector('#view')?.textContent.includes(${JSON.stringify(title)})`;
    const mounted="!document.querySelector('#burndown').hidden && document.querySelector('.burndown-line').hasAttribute('d')";
    for (const [withoutChannel,previous,next,username] of [
      ['writer','Weekly acceptance','Second account only','second'],
      ['receiver','Second account only','Weekly acceptance','acceptance'],
      ['neither','Weekly acceptance','Second account only','second'],
    ]) {
      const documentMarker=`window.chartTestRound=${JSON.stringify(withoutChannel)};`+countStateReads;
      const {identifier:receiverScript}=await cdp('Page.addScriptToEvaluateOnNewDocument',{source:documentMarker+quietChart+(withoutChannel==='receiver'?noChannel:'')});
      const {identifier:writerScript}=await cdp('Page.addScriptToEvaluateOnNewDocument',{source:documentMarker+(withoutChannel==='writer'?noChannel:'')},sessionId);
      await navigate();
      await cdp('Page.navigate',{url:origin},sessionId);
      const ready=`window.chartTestRound===${JSON.stringify(withoutChannel)} && ${shows(previous)}`;
      await waitSibling(ready,'chart peer loaded original account');
      await wait(ready);
      await cdp('Page.removeScriptToEvaluateOnNewDocument',{identifier:receiverScript});
      await cdp('Page.removeScriptToEvaluateOnNewDocument',{identifier:writerScript},sessionId);
      assert.equal(await js('typeof BroadcastChannel'),withoutChannel==='receiver'?'undefined':'function');
      assert.equal(await sibling('typeof BroadcastChannel'),withoutChannel==='writer'?'undefined':'function');
      await cdp('Page.bringToFront');
      assert.equal(await js('document.visibilityState'),'visible');
      const stale=await revision();
      await click('#open-burndown');
      await wait(mounted);
      await js('window.stateReads=0'); await sibling('window.stateReads=0');
      await sibling("document.querySelector('#settings').click(); window.confirm=()=>true");
      await waitSibling("!!document.querySelector('#edit-connection:not(:disabled)')",'chart peer can edit connection');
      await sibling("document.querySelector('#edit-connection').click()");
      await login(username,password,sessionId);
      await waitSibling(shows(next),'chart peer switched the real cookie');
      await waitFor(()=>js(chartCleared),`visible original chart cleared without focus or reload (BroadcastChannel missing in ${withoutChannel})`,4000);
      await wait(shows(next));
      assert.ok(!(await js(shows(previous))));
      const latest=await revision();
      assert.notEqual(latest,stale);
      await click('#open-burndown'); await wait(mounted);
      for (const newValue of [stale,latest]) {
        assert.ok(await js(`window.dispatchEvent(new StorageEvent('storage',{key:${JSON.stringify(revisionKey)},newValue:${JSON.stringify(newValue)},storageArea:localStorage})); ${mounted}`),
          'delayed and duplicate notifications leave the current chart mounted');
      }
      assert.equal(await revision(),latest,'restoring the shared cookie does not publish a new revision');
      assert.equal(await js('window.stateReads'),1,'receiver refreshes exactly once');
      assert.equal(await sibling('window.stateReads'),1,'writer refreshes exactly once');
      await click('#burndown-back');
      await assertSessionStorage();
    }

    const {identifier:delayedEvents}=await cdp('Page.addScriptToEvaluateOnNewDocument',{source:quietChart+noChannel+`
      window.addEventListener('storage',event=>{if(event.key===${JSON.stringify(revisionKey)}) event.stopImmediatePropagation();},true);
    `});
    await navigate();
    await wait(shows('Second account only'));
    await cdp('Page.removeScriptToEvaluateOnNewDocument',{identifier:delayedEvents});
    await click('#open-burndown'); await wait(mounted);
    const beforeSameAccount=await revision();
    await sibling("document.querySelector('#settings').click(); window.confirm=()=>true");
    await waitSibling("!!document.querySelector('#edit-connection:not(:disabled)')",'same-account peer can edit connection');
    await sibling("document.querySelector('#edit-connection').click()");
    await login('second',password,sessionId);
    await waitSibling(shows('Second account only'),'peer established a replacement session for the same username');
    assert.notEqual(await revision(),beforeSameAccount);
    assert.ok(await js(mounted),'replacement notifications have not reached the receiver');
    await js("window.dispatchEvent(new Event('online'))");
    await waitFor(()=>js(chartCleared),'refresh retires a chart from a same-account session before any notification',4000);
    await wait(shows('Second account only'));

    for (const fail of [true,false]) {
      await click('#open-burndown');
      await wait("!document.querySelector('#burndown').hidden && document.querySelector('#burndown-now').textContent==='1'");
      await sibling("document.querySelector('#settings').click()");
      await waitSibling("!!document.querySelector('#sign-out:not(:disabled)')",'chart peer can sign out');
      if (fail) await cdp('Network.setBlockedURLs',{urls:['*/api/auth/logout']},sessionId);
      await sibling("document.querySelector('#sign-out').click()");
      const notice=fail?'revocation could not be confirmed':'Signed out.';
      await waitSibling("!document.querySelector('#notice').hidden",'chart peer finished sign-out');
      assert.ok((await sibling("document.querySelector('#notice').textContent")).includes(notice),notice);
      await waitFor(()=>js(`${chartCleared} && !!document.querySelector('#auth-form')`),'original chart cleared before reload on '+notice,4000);
      assert.equal(await js("fetch('/api/auth/session').then(r=>r.status)"),fail?200:401);
      await assertSessionStorage(true);
      if (fail) {
        await cdp('Network.setBlockedURLs',{urls:[]},sessionId);
        await login('second',password,sessionId);
        await waitSibling("document.querySelector('#view')?.textContent.includes('Second account only')",'chart peer explicitly signed back in');
        await login('second');
        await wait("document.querySelector('#view').textContent.includes('Second account only')");
      }
    }
  } finally {
    await cdp('Target.closeTarget',{targetId:chartPeer});
    await navigate(); // Remove the focus/visibility test listeners before the remaining smoke tests.
  }
  await login('acceptance'); await wait("document.querySelector('#view').textContent.includes('Weekly acceptance')");
  checks.push('mounted Burndown clears across real tabs on cookie replacement without BroadcastChannel in either tab, deduplicates signals, and clears on successful or failed sign-out');
  const {targetId:switchTarget}=await cdp('Target.createTarget',{url:origin});
  try {
    const {sessionId}=await cdp('Target.attachToTarget',{targetId:switchTarget,flatten:true});
    const waitInTab=(expression,label)=>waitFor(()=>js(expression,sessionId),label);
    const prepareSwitch=async()=>{
      await js("document.querySelector('#settings').click();window.confirm=()=>true",sessionId);
      await waitInTab("!!document.querySelector('#edit-connection:not(:disabled)')",'connection settings ready in second tab');
      await js("document.querySelector('#edit-connection').click()",sessionId);
      await waitInTab("!!document.querySelector('#auth-form')",'second-tab sign-in form');
    };
    const holdRefresh=async (draft,openEditor=()=>click('#add-task'))=>{
      await openEditor();
      heldAccountRead=null; holdAccountRead=true;
      await js(`document.querySelector('#title').value=${JSON.stringify(draft)};window.dispatchEvent(new Event('focus'))`);
      await waitFor(()=>heldAccountRead,'held state response in original tab');
    };
    const queueSwitch=async(username,current)=>{
      await login(username,password,sessionId);
      await waitInTab("navigator.locks.query().then(({pending})=>pending.some(lock=>lock.name==='tasks-cookie-write'))",'second-tab sign-in queued behind refresh');
      assert.equal(await js("fetch('/api/auth/session').then(r=>r.json()).then(x=>x.username)",sessionId),current,'the cookie must not change while refresh is held');
    };
    const waitForSwitch=async title=>{
      await waitInTab(`document.querySelector('#view')?.textContent.includes(${JSON.stringify(title)})`,'second tab switched account');
    };
    await waitInTab("document.querySelector('#view')?.textContent.includes('Weekly acceptance')",'second tab loaded original account');
    await prepareSwitch();
    await cdp('Fetch.enable',{patterns:[{urlPattern:'*/api/state?*',requestStage:'Response'}]});
    const weeklyBeforeSwitch=(await todayState()).tasks.find(task=>task.title==='Weekly acceptance');
    await holdRefresh('Private unsaved edit',async()=>{
      await click('#toggle-all-tasks');
      await click(select('task-open',weeklyBeforeSwitch.id));
      await click('#task-details [data-edit]');
    });
    await queueSwitch('second','acceptance');
    weeklyWrites=[];
    await enterOn('#save-task','Enter');
    await waitFor(()=>js("navigator.locks.query().then(({pending})=>pending.filter(lock=>lock.name==='tasks-cookie-write').length===2)"),'stale edit queued behind the account switch');
    await cdp('Fetch.continueRequest',{requestId:heldAccountRead});
    await waitForSwitch('Second account only');
    await wait("document.querySelector('#view').textContent.includes('Second account only') && document.querySelector('#view').getAttribute('aria-busy')==='false'");
    assert.ok(await js("document.querySelector('#task-editor').hidden && document.querySelector('#title').value===''"),'the replaced account must not retain the private draft');
    assert.deepEqual(weeklyWrites,[],'a stale edit sends no PUT');
    assert.deepEqual((await todayState()).tasks.find(task=>task.id===weeklyBeforeSwitch.id),weeklyBeforeSwitch);

    await prepareSwitch();
    await holdRefresh('Wrong account draft');
    await queueSwitch('acceptance','second');
    weeklyWrites=[];
    await js("document.querySelector('#task-form').requestSubmit()");
    await waitFor(()=>js("navigator.locks.query().then(({pending})=>pending.filter(lock=>lock.name==='tasks-cookie-write').length===2)"),'stale create queued behind the account switch');
    await cdp('Fetch.continueRequest',{requestId:heldAccountRead});
    await waitForSwitch('Weekly acceptance');
    await wait("document.querySelector('#title').value==='' && document.querySelector('#task-editor').hidden");
    await wait("document.querySelector('#view').textContent.includes('Weekly acceptance') && document.querySelector('#view').getAttribute('aria-busy')==='false'");
    assert.deepEqual(weeklyWrites,[],'a stale draft is not sent to either account');
    weeklyWrites=null;
    assert.deepEqual((await api('/api/state',undefined,secondToken)).tasks.map(t=>t.id),[secondTask.id]);
    assert.ok(!(await todayState()).tasks.some(t=>t.title==='Wrong account draft'));
  } finally {
    await cdp('Fetch.disable');
    await cdp('Target.closeTarget',{targetId:switchTarget});
  }
  checks.push('held refresh serializes real second-tab cookie changes; account replacement clears drafts and rejects queued stale edits and creates');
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
  const todayUTC=new Date(`${today}T00:00:00Z`);
  const daysToThursday=(4-todayUTC.getUTCDay()+7)%7+7;
  function fixtureDate(days) {
    const date=new Date(todayUTC);
    date.setUTCDate(date.getUTCDate()+daysToThursday+days);
    return date.toISOString().slice(0,10);
  }
  const previewDates=()=>js("Array.from(document.querySelectorAll('#weekly-preview time'),date=>date.dateTime)");
  const weeklyTitle='Week strip browser acceptance — café 🗓';
  await cdp('Emulation.setDeviceMetricsOverride',{width:320,height:740,deviceScaleFactor:1,mobile:true});
  await js("document.querySelector('#add-task').click()");
  assert.equal(await js("!!document.querySelector('#weekdays:not([hidden])')"),false,'nonweekly create has no visible Week strip');
  await setField('title',`\u0085${weeklyTitle}\u001c`);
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
    const dialog=document.querySelector('#task-editor');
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
  await wait("document.querySelector('#view').getAttribute('aria-busy')==='false'");
  assert.deepEqual(weeklyWrites.map(body=>body.weekdays),[[1,3,5]],'weekly request uses sorted ISO weekdays');
  async function readTask(title) {
    return (await api('/api/state',undefined,token)).tasks.find(task=>task.title===title);
  }
  const savedWeekly=await readTask(weeklyTitle);
  assert.ok(savedWeekly,'Go must persist the canonical UTF-8 title');
  assert.equal(await js("document.querySelector('#task-details h1')?.textContent"),weeklyTitle,'canonical UTF-8 title must leave the editor after confirmed readback');
  assert.equal(await js("document.querySelector('#notice').textContent"),'Task added.');
  assert.deepEqual(savedWeekly.weekdays,[1,3,5]);
  assert.deepEqual([savedWeekly.repeat,savedWeekly.interval,savedWeekly.startDate],['weekly',2,fixtureDate(0)]);
  assert.deepEqual([savedWeekly.notes,savedWeekly.category,savedWeekly.priority],['','Personal',0]);
  const startState=await api(`/api/state?date=${fixtureDate(0)}`,undefined,token);
  assert.equal(startState.supportsWeekdays,true);
  assert.equal(startState.upcoming.find(row=>row.taskId===savedWeekly.id)?.dueDate,fixtureDate(1));

  async function openCatalogEditor(id) {
    if (await exists('#task-details')) await click('[data-task-back]');
    if (await exists('#checklist')) await click('#toggle-all-tasks');
    await click(catalogRow(id));
    await click('#task-details [data-edit]');
  }
  await openCatalogEditor(savedWeekly.id);
  assert.deepEqual(await selectedDays(),['Monday','Wednesday','Friday']);
  assert.match(await js("document.querySelector('#weekly-preview').textContent"),/Next 3:/);
  assert.deepEqual(await previewDates(),[1,11,13].map(fixtureDate));
  await pointer(`${dayBox('Wednesday')} + .weekday-abbr`);
  await pointer(`${dayBox('Sunday')} + .weekday-abbr`);
  await setField('title',`\u0085${weeklyTitle}`);
  alteredScheduleTask=savedWeekly.id;
  await cdp('Fetch.enable',{patterns:[{urlPattern:'*/api/state*',requestStage:'Response'}]});
  try {
    await js("document.querySelector('#task-form').requestSubmit()");
    await wait("document.querySelector('#form-error:not([hidden])')?.textContent.includes('did not confirm')");
    assert.ok(await js("!document.querySelector('#task-editor').hidden && document.querySelector('#save-task').disabled"),'matching canonical title must not mask a mismatched schedule');
    assert.deepEqual((await readTask(weeklyTitle)).weekdays,[1,5,7]);
  } finally {
    alteredScheduleTask=undefined;
    await cdp('Fetch.disable');
  }
  await refreshBrowser();
  await wait("document.querySelector('#task-editor').hidden && document.querySelector('#notice').textContent==='Task updated.'");
  await openCatalogEditor(savedWeekly.id);
  assert.deepEqual(await selectedDays(),['Monday','Friday','Sunday']);
  await setField('repeat','daily');
  omitWeekdayCapability=true;
  await cdp('Fetch.enable',{patterns:[{urlPattern:'*/api/state*',requestStage:'Response'}]});
  await js("document.querySelector('#task-form').requestSubmit()");
  await wait("document.querySelector('#task-editor').hidden && document.querySelector('#notice').textContent==='Task updated.'");
  assert.equal(Object.hasOwn(weeklyWrites.at(-1),'weekdays'),false,'nonweekly request omits weekdays, even on the old server path');
  assert.equal((await readTask(weeklyTitle)).weekdays,undefined);
  omitWeekdayCapability=false;
  await cdp('Fetch.disable');
  weeklyWrites=null;

  const legacy=await api('/api/tasks',{title:'Legacy weekly fixture',repeat:'weekly',interval:1,startDate:today},token);
  await api('/api/occurrences/complete',{taskId:legacy.id,dueDate:today,date:today},token);
  await refreshBrowser();
  await openCatalogEditor(legacy.id);
  const legacyDay=(todayUTC.getUTCDay()+6)%7;
  assert.deepEqual(await selectedDays(),[dayNames[legacyDay]],'legacy weekly task opens with its original start weekday');
  await pointer(`${dayBox(dayNames[(legacyDay+2)%7])} + .weekday-abbr`);
  await js("document.querySelector('#task-form').requestSubmit()");
  await wait("document.querySelector('#task-editor').hidden && document.querySelector('#notice').textContent==='Task updated.'");
  assert.ok((await api('/api/export',undefined,token)).completions.some(row=>row.taskId===legacy.id && row.dueDate===today),'editing a legacy schedule retains existing completion');
  checks.push('320px inline weekly editor, default and explicit days, capability guard, canonical UTF-8 create/edit, mismatched schedule rejected until real readback, legacy history and nonweekly payload');
  const windowTitle='Weekly completion window';
  await showChecklist();
  await js("document.querySelector('#add-task').click()");
  await setField('title',windowTitle);
  await setField('repeat','weekly');
  assert.ok(await js("!!document.querySelector('#completion-window:not([hidden]) #completionWindow')"),'weekly editor offers completion windows');
  await setField('completionWindow','window');
  assert.match(await js("document.querySelector('#timeline').textContent"),/Opens.*Finish by.*Next occurrence.*If missed.*On Today/);
  assert.match(await js("document.querySelector('#weekly-rule').textContent"),/^Resets /);
  weeklyWrites=[];
  omitWindowCapability=true;
  await cdp('Fetch.enable',{patterns:[{urlPattern:'*/api/state*',requestStage:'Response'}]});
  await js("document.querySelector('#task-form').requestSubmit()");
  await wait("document.querySelector('#form-error:not([hidden])')?.textContent.includes('before saving a completion window')");
  assert.deepEqual(weeklyWrites,[],'a server without window support receives no mutation');
  assert.equal(await js("document.querySelector('#completionWindow').value==='window'"),true,'rejected save preserves the draft');
  omitWindowCapability=false;
  await cdp('Fetch.disable');
  await js("document.querySelector('#task-form').requestSubmit()");
  await wait("document.querySelector('#task-editor').hidden");
  assert.deepEqual(weeklyWrites.map(body=>body.completionWindow),[true]);
  weeklyWrites=null;
  const storedWindow=await readTask(windowTitle);
  assert.equal(storedWindow?.completionWindow,true);
  await openCatalogEditor(storedWindow.id);
  assert.equal(await js("document.querySelector('#completionWindow').value==='window'"),true);
  await click('#task-editor .task-back');
  assert.ok(await exists('#task-details') && !await exists('#discard-dialog[open]'),'unchanged deadline mode returns without discard');
  const reset=dateAt(7);
  await complete(storedWindow);
  assert.ok((await api(`/api/state?date=${reset}`,undefined,token)).calendar.some(row=>row.taskId===storedWindow.id && !row.completed && row.dueDate===reset));
  checks.push('explicit completion-window mode, timeline, old-server guard, exact persisted reset, confirmation-free unchanged edit');
  await showChecklist(); await click('#add-task');
  await setField('title','Yearly completion window'); await setField('repeat','yearly');
  await setField('completionWindow','window');
  weeklyWrites=[]; omitYearlyCapability=true;
  await cdp('Fetch.enable',{patterns:[{urlPattern:'*/api/state*',requestStage:'Response'}]});
  await js("document.querySelector('#task-form').requestSubmit()");
  await wait("document.querySelector('#form-error:not([hidden])')?.textContent.includes('before saving a yearly completion window')");
  assert.deepEqual(weeklyWrites,[]);
  omitYearlyCapability=false; await cdp('Fetch.disable');
  await js("document.querySelector('#task-form').requestSubmit()");
  await wait("document.querySelector('#task-editor').hidden");
  assert.deepEqual(weeklyWrites.map(body=>[body.repeat,body.completionWindow]),[['yearly',true]]);
  assert.equal((await readTask('Yearly completion window')).completionWindow,true);
  weeklyWrites=null;
  checks.push('yearly completion windows require a separate capability and save only with positive server support');

  omitCalendar=true;
  await cdp('Fetch.enable',{patterns:[{urlPattern:'*/api/state*',requestStage:'Response'}]});
  await showChecklist(); await refreshBrowser();
  assert.deepEqual(await js("[...document.querySelectorAll('[data-group]')].map(g=>g.dataset.group)"),['overdue','today','soon','later']);
  assert.ok(await exists(`[data-group=soon] ${pick(`${near.id}@${today}`)}`));
  assert.ok(await exists(`[data-group=later] ${pick(`${far.id}@${today}`)}`));
  assert.equal(await exists(`#completed ${restore(`${superseded.id}@${dateAt(-1)}`)}`),false);
  await click('#toggle-all-tasks'); await click(catalogRow(superseded.id));
  assert.ok(await exists(`#task-details ${check(`${superseded.id}@${today}`)}`),'legacy catalog details prefer the actionable current cycle over superseded history');
  assert.equal(await exists(`#task-details ${restore(`${superseded.id}@${dateAt(-1)}`)}`),false);
  omitCalendar=false; await cdp('Fetch.disable'); await refreshBrowser();
  checks.push('legacy state response without calendar still shows started windows and keeps superseded history read-only');
  await showChecklist();
  for(const [width,height] of [[320,740],[390,844],[1440,1000]]) {
    await cdp('Emulation.setDeviceMetricsOverride',{width,height,deviceScaleFactor:1,mobile:width<760});
    assert.equal(await js('document.documentElement.scrollWidth>innerWidth'),false,`horizontal overflow at ${width}`);
  }
  checks.push('320/390/1440px layouts');
  const screenshot=join(root,'web-acceptance.png');
  await writeFile(screenshot,Buffer.from((await cdp('Page.captureScreenshot',{format:'png'})).data,'base64'));
  await cdp('Network.setBlockedURLs',{urls:['*/health']});
  await navigate();await wait("!!document.querySelector('#checklist')");
  await js("document.querySelector('[data-view=settings]').click()");
  await wait("document.querySelector('#current-version-heading').textContent==='Current Version: Unavailable'");
  assert.equal(await js("document.querySelector('.version-card p').textContent"),'This version is served by your Tasks server.');
  const unavailableScreenshot=join(root,'web-settings-unavailable.png');
  await writeFile(unavailableScreenshot,Buffer.from((await cdp('Page.captureScreenshot',{format:'png'})).data,'base64'));
  await cdp('Network.setBlockedURLs',{urls:[]});
  await navigate();await wait("!!document.querySelector('#checklist')");
  await js("document.querySelector('[data-view=settings]').click()");
  await wait(`document.querySelector('#current-version-heading').textContent===${JSON.stringify('Current Version: '+actualVersion)}`);
  checks.push('unavailable /health is honest without blocking tasks; reload recovers the live version');
  await cdp('Network.emulateNetworkConditions',{offline:true,latency:0,downloadThroughput:-1,uploadThroughput:-1});
  await js("document.querySelector('#sign-out').click()");await wait("document.querySelector('#notice').textContent.includes('revocation could not be confirmed')");
  assert.equal(await exists('#task-details,#checklist'),false,'offline sign-out clears task pages');
  await cdp('Network.emulateNetworkConditions',{offline:false,latency:0,downloadThroughput:-1,uploadThroughput:-1});
  await navigate();
  assert.ok(await js("!!document.querySelector('#auth-form') && !document.querySelector('#checklist') && localStorage.getItem('daymark-signed-out-v1')==='1'"));
  await login('acceptance');await wait("!!document.querySelector('[data-complete]')");
  await assertSessionStorage();
  await js("document.querySelector('[data-view=settings]').click();document.querySelector('#sign-out').click()");await wait("document.querySelector('#notice').textContent==='Signed out.'");
  assert.equal(await js("fetch('/api/auth/session').then(r=>r.status)"),401);
  assert.equal(await exists('#task-details,#checklist'),false,'sign-out clears task pages');
  checks.push('offline logout survives reload, explicit re-login and server logout revokes cookie');
  assert.deepEqual(runtimeErrors,[],'no uncaught browser exceptions');
  const result={passed:true,scope:'Actual Go HTTP API and real Chromium; isolated accounts/database only',checks,screenshot,catalogScreenshots,captureDetails,phoneChecklist,detailMenu,settingsScreenshots,unavailableScreenshot,weeklyScreenshot};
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
