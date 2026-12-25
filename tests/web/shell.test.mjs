import test from 'node:test';
import assert from 'node:assert/strict';
import {readFile} from 'node:fs/promises';
const root = new URL('../../apps/web/', import.meta.url);
test('client uses same-origin API, no offline queue, and periodic focus refresh', async () => {
  const source = await readFile(new URL('app.mjs', root), 'utf8').catch(()=> '');
  assert.match(source, /\/api\/state\?date=/);
  assert.match(source, /\/api\/occurrences\//);
  assert.match(source, /30_000/);
  assert.match(source, /addEventListener\('focus'/);
  assert.match(source, /if \(!connected \|\| pending\) return/);
  assert.doesNotMatch(source, /serviceWorker|fetch\(['"]https?:|localStorage\.setItem|sessionStorage\.setItem/);
});
test('inline task editor exposes deadline mode and places the timeline before Save', async () => {
  const html = await readFile(new URL('index.html', root), 'utf8').catch(()=> '');
  assert.match(html, /<section id="task-editor"[^>]*hidden/);
  assert.match(html, /<dialog id="archive-dialog" aria-labelledby="archive-dialog-title"/);
  assert.match(html, /<dialog id="discard-dialog"/);
  for (const name of ['title','repeat','interval','startDate','completionWindow']) assert.ok(html.includes(`name="${name}"`), name);
  for (const name of ['notes','category','priority']) assert.ok(!html.includes(`name="${name}"`), name);
  assert.match(html, /<select id="completionWindow"/);
  assert.match(html, /What’ll happen[\s\S]*id="save-task"/);
  assert.doesNotMatch(html, /<dialog id="(?:task|occurrence)-dialog"|Make current|Not now/);
  assert.match(html, /type="module" src="\/app.mjs"/);
  assert.doesNotMatch(html, /https?:\/\//);
});
test('first paint hides the inactive task shell and uses a responsive slate welcome surface',async()=>{
  const html=await readFile(new URL('index.html',root),'utf8');
  const css=await readFile(new URL('styles.css',root),'utf8');
  assert.match(html,/<body class="welcome-screen">/);
  assert.match(html,/Checking this server/);
  assert.match(html,/<header class="app-top" hidden>/);
  assert.doesNotMatch(html,/class="sidebar"|id="navigation"/);
  assert.match(html,/<button id="toggle-all-tasks"[^>]*hidden/);
  assert.match(css,/\.welcome-screen \.app-top\s*\{[^}]*display:none/);
  assert.match(css,/\.welcome-layout\s*\{[^}]*grid-template-columns/);
  assert.match(css,/@media\s*\(max-width:760px\)[\s\S]*\.welcome-layout\s*\{[^}]*grid-template-columns:1fr/);
});
