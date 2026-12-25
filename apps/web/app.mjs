import {readCachedState, canMutate, isCurrentRefresh, weekdayOf, nextWeeklyDates, scheduleAround, escapeHTML as esc} from './state.mjs';
import {actionableOccurrence, createCompletedDisclosure, deadlinePace, checklistGroups} from './interactions.mjs';
import {catalogMarkup, checklistMarkup, reconcileChecklist, reconcileChildren, pacePresentation, detailSchedule, taskCheck, scheduleTimeline, icon, time} from './checklist.mjs';
import {createConnection, signedOutKey, withCookieWrite} from './auth.mjs';
import {fetchBuildVersion} from './version.mjs';
import {welcomeMarkup} from './welcome.mjs';
import {createBurndown} from './burndown.mjs';

const $ = selector=>document.querySelector(selector);
const scroll = $('#scroll');
const weekdayBoxes = [...document.querySelectorAll('#weekdays input[type=checkbox]')];
const selectedWeekdays = () => weekdayBoxes.filter(box=>box.checked).map(box=>Number(box.value));
const localDate = (d=new Date()) => `${String(d.getFullYear()).padStart(4,'0')}-${String(d.getMonth()+1).padStart(2,'0')}-${String(d.getDate()).padStart(2,'0')}`;
const completedDisclosure=createCompletedDisclosure();
const groupClosed=new Set(), searchClosed=new Set();
const listMemory=()=>({query:'',search:false,unfilteredTop:0,top:0,focus:null});
const lists={today:listMemory(),all:listMemory()};
let searchArchive=true, disclosureDate='', paceTimer;
let automaticWeekday=true, previousRepeat='once';
let state=null, connected=false, pending=false, refreshing=false, mutationVersion=0;
let renderedPage=null;
let view='today', detail=null, editor=null, origin=null, archiveId=null, returnFocus=null, discardAction=null;
let settingsReturn='today', burndownReturn='today';
const isTaskList=()=>view==='today' || view==='all';
let checking=true, authBusy=false, editingConnection=false, signedOut=false, setupRequired=null;
let connectionMessage='', authError='', buildVersion='Checking…';
let browserStorage, sessionChannel, restoreChangedSession=false, peerReplacementPending=false;
const sessionRevisionKey='tasks-session-revision-v1';
try { browserStorage=localStorage; } catch { /* Storage is never required. */ }
try { sessionChannel=new window.BroadcastChannel('tasks-session-change'); } catch { /* Storage and server checks still apply. */ }
function readSessionRevision() {
  try { return browserStorage?.getItem(sessionRevisionKey); } catch { return undefined; }
}
let seenSessionRevision=readSessionRevision();
function publishSessionChange(change) {
  let message=change;
  if (change==='replaced') {
    // Only a change nonce is shared. The HttpOnly cookie remains authoritative.
    const revision=Array.from(crypto.getRandomValues(new Uint8Array(16)),byte=>byte.toString(16).padStart(2,'0')).join('');
    let stored=false;
    seenSessionRevision=revision;
    try { if (browserStorage) { browserStorage.setItem(sessionRevisionKey,revision); stored=true; } } catch { /* Use the channel if storage is blocked. */ }
    message={change,revision,stored};
  }
  try { sessionChannel?.postMessage(message); } catch { /* Storage and server checks still apply. */ }
}
const connection=createConnection({storage:browserStorage,onSessionChange:publishSessionChange,onClear:()=>{
  state=null; renderedPage=null; connected=false; mutationVersion++;
  burndown.reset(connection.session ? 'Reconnect to view burndown.' : '');
  resetList('today'); resetList('all'); $('#query').value='';
  if (!connection.session) {
    settingsReturn=burndownReturn='today';
    completedDisclosure.reset(); groupClosed.clear(); disclosureDate='';
    clearEditor(); detail=null; origin=null;
    view='today'; scroll.scrollTop=0; notify('');
  } else if (!editor) { detail=null; origin=null; }
  archiveId=null; returnFocus=null; discardAction=null;
  for (const dialog of document.querySelectorAll('dialog[open]')) dialog.close();
  $('#archive-copy').textContent='';
  $('#announcement').textContent='';
  if (!$('#setup-form') && !$('#auth-form')) $('#view').replaceChildren();
}});
const burndown=createBurndown($('#burndown'),async(range,zone,signal)=>{
  const owner=connection.session.username.toLowerCase(), version=mutationVersion;
  try {
    return await withCookieWrite(async()=>{
      signal.throwIfAborted();
      inspectSessionRevision();
      signal.throwIfAborted();
      if ((await connection.check(signal)).username.toLowerCase()!==owner) return;
      const params=new URLSearchParams({range,zone});
      const data=await connection.request(`/api/burndown?${params}`,{retainSessionOnServerError:true,signal});
      if ((await connection.check(signal)).username.toLowerCase()!==owner) return;
      return data;
    },signal);
  } catch (error) {
    if (version!==mutationVersion && !connected && error!==signal.reason) connectionMessage=error.message;
    throw error;
  } finally {
    if (version!==mutationVersion) render();
  }
},()=>view==='burndown' && connected && !authBusy);
fetchBuildVersion().then(version=>{
  buildVersion=version;
  if (view==='settings' && connection.session && !editingConnection && !checking) render();
});
function resetList(name) {
  lists[name]=listMemory();
  if (name==='today') { searchArchive=true; searchClosed.clear(); }
}
function readDisclosure() {
  const archive=$('#completed');
  if (!archive || !state) return;
  if (lists.today.query.trim()) searchArchive=archive.open;
  else completedDisclosure.read(state.date,archive.open);
}
function focusKey(key, scrollTo=false) {
  const node=[...document.querySelectorAll('[data-focus-key]')].find(el=>el.dataset.focusKey===key && !el.closest('[hidden]'));
  if (!node || node.disabled) return null;
  node.focus({preventScroll:true});
  if (scrollTo) node.scrollIntoView({block:'nearest'});
  return node;
}
const writable=()=>canMutate(state,connected,pending,localDate());
const disabled=()=>writable() ? '' : 'disabled';
function render({preservePage=false}={}) {
  const focused=document.activeElement;
  const key=focused?.closest('.task-menu')?.querySelector('.menu-trigger')?.dataset.focusKey ?? focused?.dataset?.focusKey;
  clearTimeout(paceTimer);
  const welcomeScreen=checking || setupRequired!==false || !connection.session;
  const list=!welcomeScreen && !detail && !editor && !editingConnection;
  document.body.classList.toggle('welcome-screen',welcomeScreen);
  $('.app-top').hidden=welcomeScreen;
  $('#settings').toggleAttribute('aria-current',view==='settings' && !welcomeScreen);
  if (view==='settings') $('#settings').setAttribute('aria-current','page');
  $('#add-task').hidden=!list || view==='settings';
  $('#add-task').disabled=!writable() || authBusy || view==='burndown';
  $('#open-burndown').hidden=!list || !(isTaskList() || view==='burndown');
  $('#open-burndown').disabled=!connected && view!=='burndown';
  $('#open-burndown').setAttribute('aria-pressed',String(view==='burndown'));
  const searchAvailable=list && isTaskList() && !!state;
  const {query='',search:searchOn=false}=lists[view] ?? {};
  $('#toggle-all-tasks').hidden=!searchAvailable;
  $('#toggle-all-tasks').setAttribute('aria-pressed',String(view==='all'));
  const queryField=$('#query');
  if (queryField.value!==query) queryField.value=query;
  queryField.placeholder=view==='all'?'Search all tasks':'Find in today’s checklist';
  $('#toggle-search').hidden=!searchAvailable;
  $('#toggle-search').setAttribute('aria-expanded',String(searchOn));
  $('#toggle-search').setAttribute('aria-label',searchOn?'Close search':'Find a task');
  $('#toggle-search').title=searchOn?'Close search':'Find a task';
  $('#search-bar').hidden=!searchAvailable || !searchOn;
  $('#clear-search').hidden=!query;
  $('#connection').hidden=welcomeScreen || connected || checking;
  $('#connection').innerHTML=welcomeScreen || connected ? '' : `${esc(connectionMessage || 'Connection required. Tasks are only available while connected.')} <button id="retry" ${refreshing || authBusy || pending?'disabled':''}>${refreshing?'Connecting…':'Retry connection'}</button>`;
  $('#task-editor').hidden=welcomeScreen || !editor;
  $('#burndown').hidden=!list || view!=='burndown';
  $('#view').hidden=!$('#task-editor').hidden || !$('#burndown').hidden;
  $('#view').setAttribute('aria-busy',String(pending || refreshing || authBusy));
  $('#save-task').disabled=!writable() || Boolean(editor?.acknowledged);
  for (const button of document.querySelectorAll('#task-form button:not(#save-task), #task-editor .task-back')) button.disabled=pending;
  if (checking) replaceView(welcomeMarkup('checking'));
  else if (setupRequired===null) replaceView(welcomeMarkup('error',connectionMessage));
  else if (setupRequired) renderSetup();
  else if (!connection.session || editingConnection) renderSignIn();
  else if (editor) { $('#view').replaceChildren(); updateScheduleDraft(); }
  else if (view==='burndown') $('#view').replaceChildren();
  else if (view==='settings') renderTaskPage(settingsMarkup(),preservePage);
  else if (!state) $('#view').innerHTML=`<p class="checklist-empty">${refreshing?'Loading your tasks…':'Your tasks are out of reach.'}</p>`;
  else if (detail) renderTaskPage(detailMarkup(),preservePage);
  else if (view==='today') renderToday();
  else renderTaskPage(catalogMarkup(state,query),preservePage);
  if (renderedPage?.root!==$('#view').firstElementChild) renderedPage=null;
  if (key && !document.querySelector('dialog[open]') && focused!==document.activeElement) focusKey(key);
  for (const dialog of document.querySelectorAll('dialog')) {
    for (const button of dialog.querySelectorAll('button')) button.disabled=pending || (button.id==='confirm-archive' && !writable());
  }
}
function clearAuthSecrets() {
  for (const id of ['#setup-key','#password']) if ($(id)) $(id).value='';
}
function replaceView(markup) {
  clearAuthSecrets();
  $('#view').innerHTML=markup;
}
function renderTaskPage(markup,preservePage) {
  const target=$('#view'), root=target.firstElementChild;
  // Compare against the last rendered markup, not the live menu's open state.
  if (preservePage && root && renderedPage?.root===root) {
    if (renderedPage.markup===markup) return;
    if (!detail && view==='all' && root.id==='all-tasks-page') {
      const template=document.createElement('template');
      template.innerHTML=markup;
      const focused=document.activeElement;
      reconcileChildren(target,template.content);
      // insertBefore on browsers without moveBefore can drop focus on reorder.
      if (focused!==document.activeElement && root.contains(focused) && !focused.disabled && !focused.closest('[hidden]')) focused.focus({preventScroll:true});
    } else target.innerHTML=markup;
  } else target.innerHTML=markup;
  renderedPage={root:target.firstElementChild,markup};
}
async function initialize() {
  if (refreshing || authBusy) return;
  checking=true; refreshing=true; connectionMessage=''; render();
  try { setupRequired=await connection.setupStatus(); }
  catch (error) { connectionMessage=error.message; }
  finally { refreshing=false; }
  if (setupRequired === false) await refresh();
  else { checking=false; render(); }
}
function notify(message) { $('#notice').textContent = message; $('#notice').hidden = !message; }
function setError(id, message) { const el = $(id); el.textContent = message; el.hidden = !message; }
function acceptState(next) {
  const now = new Date().toISOString();
  if (!readCachedState(JSON.stringify({state:next,savedAt:now}), localDate())) {
    connection.clear();
    throw new Error('Connection required. The server returned an invalid state.');
  }
  if (!connection.session || !connection.connected) return;
  readDisclosure();
  if (disclosureDate!==next.date) { disclosureDate=next.date; groupClosed.clear(); resetList('today'); }
  state = next; connected = true;
}
const request = (path, options) => connection.request(path, options);
async function refresh() {
  if (setupRequired !== false || (!restoreChangedSession && $('#auth-form') && !connection.session)) return;
  if (refreshing || pending || authBusy || editingConnection || signedOut) return;
  restoreChangedSession=false;
  const wasConnected=connected;
  refreshing = true;
  if (!state) render();
  else $('#view').setAttribute('aria-busy','true');
  try {
    // A → B → A between the two checks would otherwise accept B's snapshot as A's.
    await withCookieWrite(async()=>{
      if (pending || authBusy || signedOut) return;
      // The cookie may already have changed while its cross-tab event is queued,
      // including a new session for the same username. Retire the old UI first.
      inspectSessionRevision();
      // This refresh itself restores the replacement under the cookie lock.
      restoreChangedSession=false;
      await connection.check();
      for (let attempt=0; attempt<2; attempt++) {
        if (pending) return;
        const startVersion=mutationVersion, owner=connection.session.username.toLowerCase();
        const next=await request(`/api/state?date=${localDate()}`);
        if (!isCurrentRefresh(startVersion,mutationVersion,pending)) return;
        // Still verify the account in case the cookie changed outside this app's lock.
        const session=await connection.check();
        if (session.username.toLowerCase()!==owner) { render(); continue; }
        if (!isCurrentRefresh(startVersion,mutationVersion,pending)) return;
        acceptState(next);
        if (confirmEditorSave()) { render(); scroll.scrollTop=0; focusKey('heading'); }
        connectionMessage='';
        return;
      }
      connection.clear();
      connectionMessage='The account changed while loading your tasks. Retry connection.';
    });
  } catch (error) {
    if (!signedOut && !restoreChangedSession) {
      if (connection.connected) connection.clear();
      connectionMessage=error.message;
    }
  } finally {
    checking=false; refreshing=false; render({preservePage:true});
    if (restoreChangedSession) void refresh();
    else if (view==='burndown' && connected) burndown.refresh(!wasConnected);
  }
}
function renderSetup() {
  // Refresh, focus and offline events must not discard a partly completed form.
  if (!$('#setup-form')) replaceView(welcomeMarkup('setup'));
  setError('#setup-error',authError);
  for (const control of $('#setup-form').querySelectorAll('button,input')) control.disabled=authBusy;
  $('#setup-form').querySelector('button[type="submit"]').textContent=authBusy ? 'Creating account…' : 'Create account & start';
}
function renderSignIn() {
  // Leave an in-progress form intact during focus/periodic refresh.
  if ($('#auth-form')) {
    setError('#auth-error',authError || connectionMessage);
    for (const control of $('#auth-form').querySelectorAll('button,input:not([readonly])')) control.disabled = authBusy;
    return;
  }
  if (!editingConnection) {
    replaceView(welcomeMarkup('signin','',location.origin));
    setError('#auth-error',authError || connectionMessage);
    for (const control of $('#auth-form').querySelectorAll('button,input')) control.disabled=authBusy;
    return;
  }
  $('#view').innerHTML = `<h1>${editingConnection ? 'Edit connection.' : 'Welcome to Tasks.'}</h1><p class="page-sub">${editingConnection ? 'Re-enter your password to test and save this connection. Failed credentials leave your current session unchanged.' : 'Sign in to your server to see your tasks. Ask your server administrator for an account.'}</p><form id="auth-form" class="settings-panel"><h2>${editingConnection ? 'Connection details' : 'Sign in'}</h2><p id="auth-error" class="error" role="alert" hidden></p><label for="server-origin">Current server</label><input id="server-origin" readonly value="${esc(location.origin)}" aria-describedby="server-help"><p id="server-help" class="field-hint">This browser connects only to the server you opened. To use another server, open its address directly.</p><label for="username">Username</label><input id="username" name="username" autocomplete="username" autocapitalize="none" spellcheck="false" pattern="[A-Za-z0-9._\\-]+" maxlength="64" required value="${esc(connection.session?.username || '')}"><label for="password">Password</label><input id="password" name="password" type="password" autocomplete="current-password" required maxlength="1024"><p class="field-hint">Tasks never saves your password. Your browser may offer its own password manager.</p><footer>${editingConnection ? '<button type="button" id="cancel-connection">Cancel</button>' : ''}<button type="submit" class="primary">${editingConnection ? 'Test and save' : 'Sign in'}</button></footer></form>`;
  setError('#auth-error',authError);
  for (const control of $('#auth-form').querySelectorAll('button,input:not([readonly])')) control.disabled = authBusy;
}
function settingsMarkup() {
  return `<h1>Settings.</h1><p class="page-sub">Your connection and app.</p><section class="settings-panel" aria-labelledby="connection-heading"><h2 id="connection-heading">Connection</h2><dl><dt>Server</dt><dd>${esc(location.origin)}</dd><dt>Account</dt><dd>${esc(connection.session.username)}</dd><dt>Session</dt><dd>${connected ? 'Connected' : 'Connection required'}${connection.session.expiresAt ? ` · Expires ${esc(connection.session.expiresAt)}` : ''}</dd></dl><p class="muted">Tasks and history stay on your server. Nothing is available offline.</p><div class="settings-actions"><button id="edit-connection" ${authBusy || pending || refreshing ? 'disabled' : ''}>Edit connection</button><button id="test-session" ${authBusy || pending || refreshing ? 'disabled' : ''}>Test session</button><button id="sign-out" ${authBusy || pending ? 'disabled' : ''}>Sign out</button></div></section><section class="version-panel" aria-labelledby="current-version-heading" aria-live="polite"><h2 id="current-version-heading">Current Version: ${esc(buildVersion)}</h2><div class="version-card"><h3>Web app</h3><p>This version is served by your Tasks server.</p></div></section>`;
}
function taskMenu(taskId) {
  const key=esc(`options-${taskId}`);
  return `<div class="task-menu"><button type="button" class="menu-trigger" data-menu-trigger aria-label="Task actions" aria-expanded="false" aria-controls="${key}" data-focus-key="${key}" ${disabled()}>${icon('more')}</button><div id="${key}" class="menu-dropdown" hidden><button class="danger-item" data-archive="${esc(taskId)}">Delete task</button></div></div>`;
}
function renderToday() {
  const now=new Date(), query=lists.today.query, searching=Boolean(query.trim());
  const {html,paces}=checklistMarkup(state,{query,writable:writable(),now,
    archiveOpen:searching?searchArchive:completedDisclosure.read(state.date),
    groupOpen:key=>!(searching?searchClosed:groupClosed).has(key)});
  reconcileChecklist($('#view'),html);
  if (paces.length) tickPace(paces,state.date);
}
function tickPace(paces,day) {
  const now=new Date();
  if (localDate(now)!==day) { for (const el of document.querySelectorAll('[data-pace]')) el.hidden=true; return; }
  let wait=deadlinePace(now,[],true).wait;
  for (const {key,dates,hourly} of paces) {
    const node=$(`[data-pace="${key}"]`), info=pacePresentation(now,dates,hourly);
    if (node) {
      if (node.textContent!==info.text) node.textContent=info.text;
      const className=`pace ${info.tone}`;
      if (node.className!==className) node.className=className;
    }
    wait=Math.min(wait,info.wait);
  }
  paceTimer=setTimeout(()=>{
    if (localDate()!==day) { for (const el of document.querySelectorAll('[data-pace]')) el.hidden=true; refresh(); }
    else tickPace(paces,day);
  },Math.max(1,wait));
}
const taskFor=id=>state?.tasks.find(t=>t.id===id);
const currentRows=()=>state?.calendar ?? state?.today ?? [];
function selectedRow(selection) {
  if (!state || !selection) return null;
  if (selection.exact) return [...currentRows(),...state.today,...state.upcoming].find(row=>row.occurrenceId===selection.exact) ?? null;
  const task=taskFor(selection.id);
  if (!task) return null;
  // Legacy Today may contain a superseded completion and omit its newer cycle.
  const legacyCurrent=state.calendar ? null : scheduleAround(task,state.date).current;
  return currentRows().find(row=>row.taskId===task.id && row.dueDate<=state.date
    && (!row.deadline || row.deadline>state.date) && (state.calendar || row.dueDate===legacyCurrent))
    ?? state.upcoming.find(row=>row.taskId===task.id) ?? null;
}
function detailMarkup() {
  const row=selectedRow(detail), task=taskFor(detail.id), title=task?.title ?? row?.title;
  const actions=task ? `<div class="detail-actions"><button type="button" class="icon-button" aria-label="Edit task" title="Edit task" data-edit="${esc(task.id)}" data-focus-key="edit" ${disabled()}>${icon('edit')}</button>${taskMenu(task.id)}</div>` : '';
  return `<section id="task-details" class="task-page"><div class="page-top"><button type="button" class="task-back" data-task-back>${icon('back')} Back</button>${actions}</div>${title ? `<div class="detail-title${row?.completed?' done-row':''}">${row?taskCheck(row,state,writable()):''}<h1 tabindex="-1" data-focus-key="heading">${esc(title)}</h1></div><section class="schedule-card"><h2>Schedule</h2>${detailSchedule(task,row)}</section>` : '<h1 tabindex="-1" data-focus-key="heading">Task no longer available</h1>'}</section>`;
}
function captureOrigin(button,key=button?.dataset.focusKey) {
  readDisclosure();
  origin={top:scroll.scrollTop,key};
}
function openDetails(button,taskId,exact=null) {
  if (!writable()) return;
  const row=exact && [...currentRows(),...state.today,...state.upcoming].find(r=>r.occurrenceId===exact);
  if (!row && !taskFor(taskId)) return;
  captureOrigin(button);
  detail={id:taskId ?? row.taskId,exact};
  render(); scroll.scrollTop=0; focusKey('heading');
}
function backToList() {
  const target=origin;
  detail=null; origin=null;
  render(); scroll.scrollTop=target?.top ?? 0;
  if (!focusKey(target?.key)) focusList();
}
function focusList() {
  const key=lists[view]?.focus;
  if (key==='query' && !$('#search-bar').hidden) $('#query').focus({preventScroll:true});
  else if (!focusKey(key)) focusKey(view==='all'?'heading':'checklist');
}
function rememberList() {
  if (!isTaskList()) return;
  readDisclosure();
  lists[view].top=origin ? origin.top : scroll.scrollTop;
}
function showList(name) {
  detail=null; origin=null; view=name;
  render(); scroll.scrollTop=lists[name].top; focusList();
}
function toggleAllTasks() {
  if (!isTaskList() || !state || detail || editor) return;
  rememberList(); notify(''); showList(view==='today'?'all':'today');
}
function toggleSettings() {
  if (editingConnection) return;
  leaveEditor(()=>{
    notify('');
    if (view==='settings') { showList(settingsReturn); if (!state) focusKey('settings'); return; }
    rememberList(); settingsReturn=view==='burndown'?burndownReturn:view;
    if (view==='burndown') burndown.reset();
    detail=null; origin=null;
    view='settings'; render(); scroll.scrollTop=0; focusKey('settings');
  });
}
function toggleBurndown() {
  if (view==='burndown') {
    burndown.reset(); showList(burndownReturn); focusKey('burndown');
  } else if (isTaskList() && connected && !editor && !detail) {
    rememberList(); burndownReturn=view;
    $('#burndown-back').innerHTML=`${icon('back')} ${view==='all'?'All tasks':'Today'}`;
    view='burndown'; render(); scroll.scrollTop=0; $('#burndown-heading').focus({preventScroll:true});
    burndown.open();
  }
}
function searchInput() {
  if (!state || !isTaskList() || editor || detail) return;
  const memory=lists[view], wasFiltering=Boolean(memory.query.trim());
  memory.query=$('#query').value;
  const filtering=Boolean(memory.query.trim());
  if (!wasFiltering && filtering) {
    memory.unfilteredTop=scroll.scrollTop;
    if (view==='today') {
      searchArchive=true; searchClosed.clear();
      completedDisclosure.read(state.date,$('#completed')?.open);
    }
  }
  render({preservePage:true});
  if (!wasFiltering && filtering) scroll.scrollTop=0;
  if (wasFiltering && !filtering) scroll.scrollTop=memory.unfilteredTop;
}
function toggleSearch() {
  const memory=lists[view];
  if (!memory || !state || detail || editor) return;
  memory.search=!memory.search;
  if (!memory.search) {
    $('#query').value=''; searchInput();
    if (memory.focus==='query') memory.focus=null;
    $('#toggle-search').focus({preventScroll:true});
  } else { render({preservePage:true}); $('#query').focus({preventScroll:true}); }
}
function setWeekdayError(invalid) {
  setError('#weekday-error',invalid ? 'Select at least one weekday.' : '');
  for (const box of weekdayBoxes) {
    if (invalid) {
      box.setAttribute('aria-invalid','true');
      box.setAttribute('aria-describedby','weekday-error');
    } else {
      box.removeAttribute('aria-invalid');
      box.removeAttribute('aria-describedby');
    }
  }
}
function editorValues() {
  const fields=$('#task-form').elements, repeat=fields.repeat.value;
  const draft={title:fields.title.value,repeat,startDate:fields.startDate.value,interval:repeat==='once'?1:Number(fields.interval.value)};
  if (repeat==='weekly') draft.weekdays=selectedWeekdays();
  if (repeat!=='once') draft.completionWindow=fields.completionWindow.value==='window';
  return draft;
}
function clearEditor() {
  editor=null;
  $('#task-form').reset();
  $('#timeline').replaceChildren();
  $('#weekly-dates').replaceChildren();
  $('#weekly-rule').textContent='';
  setError('#form-error',''); setWeekdayError(false);
}
function canEnableWindow(repeat) {
  return state?.supportsCompletionWindows===true && (repeat!=='yearly' || state.supportsYearlyCompletionWindows===true);
}
function startEditor(task,button) {
  if (!writable() || editor) return;
  if (!detail) captureOrigin(button);
  editor={id:task?.id ?? null};
  const defaults=task ?? {title:'',repeat:'once',interval:1,startDate:localDate()};
  const fields=$('#task-form').elements;
  $('#task-form').reset();
  for (const name of ['title','repeat','interval','startDate']) fields[name].value=defaults[name];
  fields.completionWindow.value=defaults.completionWindow?'window':'fixed';
  previousRepeat=defaults.repeat; automaticWeekday=defaults.repeat!=='weekly';
  const savedDays=defaults.weekdays ?? [weekdayOf(defaults.startDate)];
  for (const box of weekdayBoxes) box.checked=!automaticWeekday && savedDays.includes(Number(box.value));
  $('#editor-heading').textContent=task?'Edit task':'Add task';
  $('#save-task').textContent=task?'Save':'Add task';
  setError('#form-error',''); setWeekdayError(false);
  updateScheduleDraft(); editor.baseline=JSON.stringify(editorValues());
  render(); scroll.scrollTop=0; $('#title').focus({preventScroll:true});
}
function leaveEditor(action) {
  if (pending || authBusy) return;
  if (!editor) { action(); return; }
  const leave=()=>{ clearEditor(); action(); };
  if (JSON.stringify(editorValues())===editor.baseline) { leave(); return; }
  discardAction=leave;
  openDialog('#discard-dialog',document.activeElement);
}
function cancelEditor() {
  leaveEditor(()=>{
    if (detail && state) { render(); scroll.scrollTop=0; focusKey('edit'); }
    else backToList();
  });
}
function updateScheduleDraft() {
  const repeat=$('#repeat').value, weekly=repeat==='weekly';
  const intervalField=$('#interval'), mode=$('#completionWindow');
  if (previousRepeat!==repeat && (repeat==='yearly' || repeat==='once')) mode.value='fixed';
  previousRepeat=repeat;
  const window=repeat!=='once' && mode.value==='window';
  mode.options[1].disabled=!canEnableWindow(repeat);
  $('#completion-window').hidden=repeat==='once' || (!canEnableWindow(repeat) && !window);
  $('#interval-field').hidden=intervalField.disabled=repeat==='once';
  $('#interval-label').textContent=({once:'Repeat interval',daily:'Interval (days)',weekly:'Interval (weeks)',monthly:'Interval (months)',yearly:'Interval (years)'})[repeat];
  $('#weekdays').hidden=$('#weekly-preview').hidden=!weekly;
  $('#weekdays legend').textContent=window?'Reset on':'Repeat on';
  $('#start-date-label').textContent=weekly || window?'Start date':'First due date';
  const start=$('#startDate').value;
  if (weekly && automaticWeekday) {
    const day=weekdayOf(start);
    for (const box of weekdayBoxes) box.checked=Number(box.value)===day;
  }
  const draft=editorValues();
  const timeline=scheduleTimeline(draft,localDate());
  if ($('#timeline').innerHTML!==timeline) $('#timeline').innerHTML=timeline;
  if (!weekly || draft.weekdays.length) setWeekdayError(false);
  if (!weekly) return;
  const names=weekdayBoxes.filter(box=>box.checked).map(box=>box.nextElementSibling.textContent);
  $('#weekly-rule').textContent=!draft.weekdays.length?'No weekdays selected':!intervalField.validity.valid?'Enter an interval from 1 to 365':`${window?'Resets ':''}${draft.interval===1?(window?'every week':'Every week'):`${window?'every':'Every'} ${draft.interval} weeks`} on ${names.join(', ')}`;
  const dates=nextWeeklyDates(start,editor?.id?localDate():start,draft.interval,draft.weekdays);
  $('#weekly-dates').innerHTML=dates.length?`${editor?.id?'Next':'First'} ${dates.length}${window?' window starts':''}: ${dates.map(time).join(' · ')}`:'';
}
function confirmEditorSave() {
  const ack=editor?.acknowledged;
  if (!ack || (editor.id && editor.id!==ack.id)) return false;
  const saved=taskFor(ack.id);
  if (!saved || !Object.entries(ack.body).every(([name,value])=>name==='completionWindow' ? (saved[name]===true)===value : JSON.stringify(saved[name])===JSON.stringify(value))) return false;
  const updated=Boolean(editor.id);
  if (!updated && origin && view==='all') origin.key=`task-${saved.id}`;
  clearEditor(); detail={id:saved.id,exact:null};
  notify(updated?'Task updated.':'Task added.');
  return true;
}
async function mutate(path,method,body,afterSuccess,errorTarget,acknowledge,prepareEdit) {
  if (!connected || pending) return;
  if (!writable()) { refresh(); return; }
  readDisclosure(); mutationVersion++; pending=true; notify(''); render();
  const owner=connection.session.username.toLowerCase(), started=mutationVersion;
  const verifyAccount=async()=>{
    const session=await connection.check();
    if (session.username.toLowerCase()!==owner || started!==mutationVersion) throw new Error('Connection changed. Verify your tasks before making more changes.');
  };
  let succeeded=false;
  try {
    await withCookieWrite(async()=>{
      inspectSessionRevision();
      if (started!==mutationVersion) throw new Error('Connection changed. Verify your tasks before making more changes.');
      await verifyAccount();
      if (prepareEdit || body?.weekdays || typeof body?.completionWindow==='boolean') {
        const next=await request(`/api/state?date=${localDate()}`);
        await verifyAccount();
        acceptState(next);
      }
      // The refresh ahead of this write can be stale or discarded. Build the
      // edit only after reading the current task under the same cookie lock.
      if (prepareEdit) prepareEdit(body);
      if (body?.weekdays && state?.supportsWeekdays!==true) throw new Error('This server does not support weekday schedules. Update your Tasks server before saving a weekly schedule.');
      if (typeof body?.completionWindow==='boolean' && state?.supportsCompletionWindows!==true) throw new Error('Update your Tasks server before saving a completion window.');
      if (body?.completionWindow===true && body.repeat==='yearly' && state?.supportsYearlyCompletionWindows!==true) throw new Error('Update your Tasks server before saving a yearly completion window.');
      const result=await request(path,{method,...(body?{body:JSON.stringify(body)}:{})});
      acknowledge?.(result);
      let next=result;
      if (!result?.today) {
        try { next=await request(`/api/state?date=${localDate()}`); }
        catch {
          if (connection.connected && connection.session.username.toLowerCase()===owner) connection.clear();
          throw new Error('Change saved, but refreshing failed. Reconnect to verify your tasks before making more changes.');
        }
      }
      await verifyAccount();
      acceptState(next);
      afterSuccess(); succeeded=true;
    });
  } catch (error) {
    if (connection.session?.username.toLowerCase()===owner) {
      if (errorTarget && $(errorTarget)) setError(errorTarget,error.message);
      else notify(error.message);
    }
  } finally { pending=false; render(); }
  if (restoreChangedSession || (connection.session && connection.session.username.toLowerCase()!==owner)) void refresh();
  return succeeded;
}
function openDialog(id,trigger) {
  returnFocus=trigger?.closest('.task-menu')?.querySelector('.menu-trigger') ?? trigger;
  $(id).showModal();
}
async function toggleCompletion(button,id,undo) {
  if (!writable()) return;
  const row=actionableOccurrence(state,id,localDate());
  if (!row || row.completed!==undo) return;
  const onDetail=Boolean(detail), group=button.closest('[data-group]')?.dataset.group;
  const date=state.date;
  const succeeded=await mutate(`/api/occurrences/${undo?'undo':'complete'}`,'POST',{taskId:row.taskId,dueDate:row.dueDate,date},()=>{
    const confirmed=(state.calendar ?? state.today).find(item=>item.occurrenceId===id);
    if (!confirmed || confirmed.completed===undo) throw new Error('The server did not confirm the completion change. Refresh before retrying.');
    $('#announcement').textContent=undo?'Task restored to its checklist group.':'Task completed.';
    if (undo && !onDetail) {
      const target=checklistGroups(state).find(g=>g.rows.some(item=>item.row.occurrenceId===id));
      if (target) ($('#query').value.trim()?searchClosed:groupClosed).delete(target.key);
    }
  });
  if (onDetail || undo || !succeeded) {
    if (!focusKey(`check-${id}`,!onDetail && Boolean(succeeded && undo)) && onDetail) focusKey('heading');
  } else {
    const next=$(`#group-${group} .task-check:not(:disabled)`);
    if (next && !next.closest('[hidden]')) next.focus({preventScroll:true});
    else (focusKey(`group-${group}`) || focusKey('completed') || focusKey('checklist'))?.scrollIntoView({block:'nearest'});
  }
}
function closeMenu(restore = false) {
  for (const menu of document.querySelectorAll('.menu-dropdown:not([hidden])')) {
    menu.hidden = true;
    const trigger = menu.parentElement.querySelector('.menu-trigger');
    trigger.setAttribute('aria-expanded','false');
    if (restore) trigger.focus();
  }
}
document.addEventListener('click',async event=>{
  const button=event.target.closest('button');
  if (!button || button.disabled) { if (!event.target.closest('.task-menu')) closeMenu(); return; }
  if (button.id === 'retry') { if (setupRequired === null) initialize(); else { signedOut = false; refresh(); } return; }
  if (button.id === 'edit-connection') { editingConnection = true; authError = ''; render(); $('#username').focus(); return; }
  if (button.id === 'cancel-connection') { editingConnection = false; authError = ''; $('#password').value = ''; render(); return; }
  if (button.id === 'test-session') { refresh().then(()=> { if (connected) notify('Session verified. Connected to your server.'); }); return; }
  if (button.id === 'sign-out') {
    signedOut = true; editingConnection = false; authBusy = true;
    const result = connection.logout(); render();
    result.then(message=> { connectionMessage = message; authBusy = false; view = 'today'; notify(message); render(); }); return;
  }
  if (button.dataset.close) { document.getElementById(button.dataset.close).close(); return; }
  if (pending) return;
  if (button.id==='open-burndown' || button.id==='burndown-back') { toggleBurndown(); return; }
  if (button.id==='settings') { toggleSettings(); return; }
  if (button.id==='toggle-all-tasks' || button.hasAttribute('data-back-checklist')) { toggleAllTasks(); return; }
  if (button.id==='add-task' || button.hasAttribute('data-add')) { startEditor(null,button); return; }
  if (button.id==='toggle-search') { toggleSearch(); return; }
  if (button.id==='clear-search') { $('#query').value=''; searchInput(); $('#query').focus({preventScroll:true}); return; }
  if (button.dataset.groupToggle) {
    const closed=$('#query').value.trim()?searchClosed:groupClosed;
    const key=button.dataset.groupToggle, open=closed.has(key);
    if (open) closed.delete(key); else closed.add(key);
    button.setAttribute('aria-expanded',String(open)); document.getElementById(`group-${key}`).hidden=!open; return;
  }
  if (button.hasAttribute('data-menu-trigger')) {
    const menu=button.nextElementSibling, open=menu.hidden;
    closeMenu(); menu.hidden=!open; button.setAttribute('aria-expanded',String(open));
    if (open) menu.querySelector('button').focus({preventScroll:true});
    return;
  }
  if (button.dataset.taskOpen) { openDetails(button,button.dataset.taskOpen); return; }
  if (button.dataset.pick) { openDetails(button,null,button.dataset.pick); return; }
  if (button.hasAttribute('data-task-back')) { backToList(); return; }
  if (button.hasAttribute('data-cancel-editor')) { cancelEditor(); return; }
  if (button.id==='confirm-discard') {
    const action=discardAction; discardAction=null; returnFocus=null; $('#discard-dialog').close(); action?.(); return;
  }
  if (button.dataset.edit) {
    closeMenu(); const task=taskFor(button.dataset.edit); if (task && detail?.id===task.id) startEditor(task,button); return;
  }
  if (button.dataset.archive) {
    const task=writable() && taskFor(button.dataset.archive);
    if (!task || detail?.id!==task.id) return;
    archiveId=task.id;
    $('#archive-copy').textContent=`“${task.title}”`;
    setError('#archive-error',''); closeMenu(); openDialog('#archive-dialog',button); return;
  }
  if (button.dataset.complete || button.dataset.undo) {
    await toggleCompletion(button,button.dataset.complete ?? button.dataset.undo,Boolean(button.dataset.undo)); return;
  }
  if (button.id==='confirm-archive') {
    const id=archiveId;
    const succeeded=await mutate(`/api/tasks/${encodeURIComponent(id)}`,'DELETE',null,()=>{
      if (taskFor(id)) throw new Error('The server did not confirm removal. Refresh before retrying.');
      archiveId=null; returnFocus=null;
      $('#archive-dialog').close(); $('#archive-copy').textContent='';
      notify('Task deleted. Completion history retained.');
    },'#archive-error');
    if (succeeded) backToList();
    return;
  }
  if (!event.target.closest('.task-menu')) closeMenu();
});
document.addEventListener('submit', async event => {
  if (event.target.id === 'setup-form') {
    event.preventDefault();
    if (authBusy || pending || refreshing || setupRequired !== true) return;
    const setupKey=$('#setup-key').value, username=$('#username').value, password=$('#password').value;
    $('#password').value='';
    authBusy=true; authError=''; render();
    try {
      await connection.setup(setupKey,username,password);
      clearAuthSecrets(); setupRequired=false; signedOut=false; editingConnection=false;
      view='today'; connectionMessage='';
    } catch (error) {
      authError=error.message;
      if (error.status === 409) { clearAuthSecrets(); setupRequired=false; }
    }
    finally { authBusy=false; render(); }
    if (connection.session && !authError) await refresh();
    return;
  }
  if (event.target.id !== 'auth-form') return;
  event.preventDefault();
  if (authBusy || pending || refreshing) return;
  const username = $('#username').value;
  if (connection.session && username.toLowerCase() !== connection.session.username.toLowerCase() && !window.confirm('Sign in as a different user? Your current tasks will be cleared after the new credentials are verified.')) { $('#password').value = ''; return; }
  const password = $('#password').value;
  $('#password').value = '';
  authBusy = true; authError = ''; notify(''); render();
  try {
    await connection.login(username,password);
    signedOut = false; editingConnection = false; view = 'today'; connectionMessage = '';
  } catch (error) { authError = error.message; }
  finally { authBusy = false; render(); }
  if (peerReplacementPending) {
    peerReplacementPending=false;
    if (authError) invalidatePeerSession('replaced');
  }
  if (!authError) await refresh();
});
$('#task-form').addEventListener('submit',async event=>{
  event.preventDefault();
  if (!editor || !writable() || editor.acknowledged) return;
  const active=editor, body=editorValues();
  body.title=body.title.trim();
  if (!body.title) { setError('#form-error','Enter a task name.'); $('#title').focus(); return; }
  if (body.repeat==='weekly' && !body.weekdays.length) { setWeekdayError(true); weekdayBoxes[0].focus(); return; }
  if (!active.id && body.completionWindow===false) delete body.completionWindow;
  setError('#form-error','');
  const ok=await mutate(active.id?`/api/tasks/${encodeURIComponent(active.id)}`:'/api/tasks',active.id?'PUT':'POST',body,()=>{
    if (!confirmEditorSave()) throw new Error('Change received, but the server did not confirm the saved task. Refresh to verify it.');
  },'#form-error',result=>{
    // Use the server's canonical title, but still require the requested schedule on readback.
    if (editor===active && result?.id) editor.acknowledged={id:result.id,body:{...body,title:result.title}};
  },active.id ? payload=>{
    if (editor!==active) throw new Error('The edit is no longer active.');
    const saved=taskFor(active.id);
    if (!saved) throw new Error('This task no longer exists.');
    if (payload.completionWindow===Boolean(saved.completionWindow) && !(payload.completionWindow && payload.repeat==='yearly' && saved.repeat!=='yearly')) delete payload.completionWindow;
    if (payload.repeat==='weekly' && saved.repeat==='weekly' && payload.weekdays.join()===(saved.weekdays ?? [weekdayOf(saved.startDate)]).join() && (saved.weekdays || weekdayOf(payload.startDate)===weekdayOf(saved.startDate))) delete payload.weekdays;
    for (const key of ['notes','category','priority']) payload[key]=saved[key];
  } : undefined);
  if (ok) { scroll.scrollTop=0; focusKey('heading'); }
  else if (!$('#form-error').hidden && editor) $('#form-error').scrollIntoView({block:'nearest'});
});
$('#query').addEventListener('input',searchInput);
document.addEventListener('focusin',({target})=>{
  if (!isTaskList() || !state || detail || editor) return;
  if (target===$('#query')) lists[view].focus='query';
  else if ($('#view').contains(target) && target.dataset.focusKey) lists[view].focus=target.dataset.focusKey;
});
$('#view').addEventListener('toggle',event=>{ if (event.target.id==='completed') readDisclosure(); },true);
$('#repeat').addEventListener('change',updateScheduleDraft);
$('#completionWindow').addEventListener('change',updateScheduleDraft);
for (const id of ['#startDate','#interval']) $(id).addEventListener('input',updateScheduleDraft);
$('#weekdays').addEventListener('change',()=>{ automaticWeekday=false; updateScheduleDraft(); });
for (const dialog of document.querySelectorAll('dialog')) {
  dialog.addEventListener('cancel',event=>{ if (pending) event.preventDefault(); });
  dialog.addEventListener('close',()=>{
    if (dialog.open) return;
    if (dialog.id==='discard-dialog') discardAction=null;
    else { archiveId=null; $('#archive-copy').textContent=''; }
    const target=returnFocus; returnFocus=null;
    if (target?.isConnected) target.focus({preventScroll:true});
    else if (target?.dataset.focusKey) focusKey(target.dataset.focusKey);
  });
}
$('#add-task').innerHTML=icon('plus');
$('#toggle-all-tasks').innerHTML=icon('list');
$('#open-burndown').innerHTML='<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M4 4v16h16M7 7h3l3 6h4l3 4"/></svg>';
$('#burndown-back').innerHTML=`${icon('back')} Today`;
$('#toggle-search').innerHTML=icon('search');
$('#clear-search').innerHTML=icon('close');
$('#settings').innerHTML=icon('settings');
$('#task-editor .task-back').innerHTML=`${icon('back')} Back`;
document.addEventListener('keydown',event=>{
  if (event.key==='Escape' && !document.querySelector('dialog[open]') && !event.target.closest('.task-menu')) {
    if (editor) { event.preventDefault(); cancelEditor(); return; }
    if (detail && !pending) { event.preventDefault(); backToList(); return; }
    if (view==='burndown') { event.preventDefault(); toggleBurndown(); return; }
    if (lists[view]?.search && event.target===$('#query')) { event.preventDefault(); toggleSearch(); return; }
  }
  const menu = event.target.closest('.task-menu')?.querySelector('.menu-dropdown');
  if (event.key === 'Escape' && menu && !menu.hidden) { event.preventDefault(); closeMenu(true); }
  if (event.target.matches('.menu-trigger') && ['ArrowDown','ArrowUp'].includes(event.key)) { event.preventDefault(); if (menu.hidden) event.target.click(); }
  if (event.target.closest('.menu-dropdown') && ['ArrowDown','ArrowUp','Home','End'].includes(event.key)) {
    event.preventDefault(); const items = [...menu.querySelectorAll('button:not(:disabled)')];
    let index = items.indexOf(document.activeElement);
    index = event.key === 'Home' ? 0 : event.key === 'End' ? items.length-1 : (index + (event.key === 'ArrowDown' ? 1 : -1) + items.length) % items.length;
    items[index]?.focus();
  }
  if (event.key === 'Tab' && event.target.closest('.menu-dropdown')) setTimeout(()=>closeMenu(),0);
});
function invalidatePeerSession(change) {
  if (change==='signed-out') {
    if (signedOut) return;
    signedOut=true; restoreChangedSession=false; peerReplacementPending=false;
    editingConnection=false; clearAuthSecrets();
    authError=''; connectionMessage='You signed out in another tab. Sign in to reconnect.';
    connection.signOutLocally(); render();
  } else if (change==='replaced' && !signedOut && connection.session) {
    // A local credential submission is already serialized with the peer's write.
    // If it fails, handle the peer's notification before retaining any old session.
    if (authBusy) { peerReplacementPending=true; return; }
    editingConnection=false; clearAuthSecrets(); authError=''; connectionMessage='';
    connection.clear(true); render();
    restoreChangedSession=true;
    void refresh();
  }
}
function inspectSessionRevision() {
  observeSessionReplacement(readSessionRevision(),false);
}
function observeSessionReplacement(revision,stored) {
  if (typeof revision!=='string' || !revision || revision===seenSessionRevision) return;
  const current=readSessionRevision();
  // Storage events and channel messages may arrive in either order, or after a newer login.
  if (stored && current!==undefined && current!==revision) return;
  seenSessionRevision=revision;
  invalidatePeerSession('replaced');
}
sessionChannel?.addEventListener('message',({data})=>{
  if (data?.change==='replaced') observeSessionReplacement(data.revision,data.stored);
  else if (data==='signed-out') invalidatePeerSession(data);
});
window.addEventListener('storage',event=>{
  if (event.storageArea!==browserStorage) return;
  if (event.key===sessionRevisionKey) { observeSessionReplacement(event.newValue,true); return; }
  if (event.key!==signedOutKey || event.newValue!=='1') return;
  // Ignore a queued storage event if a newer explicit login already removed the marker.
  try { if (browserStorage.getItem(signedOutKey)!=='1') return; } catch { /* Still honor the delivered sign-out. */ }
  invalidatePeerSession('signed-out');
});
window.addEventListener('focus', refresh);
window.addEventListener('pagehide', clearAuthSecrets);
window.addEventListener('online', refresh);
window.addEventListener('offline', ()=> { connection.clear(); connectionMessage = 'Connection required. Reconnect to access your tasks.'; render(); });
document.addEventListener('visibilitychange', ()=> { if (!document.hidden) refresh(); });

setInterval(()=> { if (!document.hidden) refresh(); }, 30_000);
render(); initialize();
