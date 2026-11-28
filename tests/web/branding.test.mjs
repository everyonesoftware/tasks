import test from 'node:test';
import assert from 'node:assert/strict';
import {access, readFile} from 'node:fs/promises';

const root = new URL('../../apps/web/', import.meta.url);
const read = name => readFile(new URL(name, root), 'utf8');

test('web shell, sign-in, Settings Current Version and favicon consistently identify Tasks', async () => {
  const [html, app, icon, readme] = await Promise.all(
    ['index.html', 'app.mjs', 'icon.svg', 'README.md'].map(read)
  );
  assert.match(html, /<title>Tasks<\/title>/);
  assert.match(html, /aria-label="Tasks home"/);
  assert.match(html, /class="brand"[^>]*>[\s\S]*?<\/span>Tasks<\/a>/);
  assert.match(html, /Welcome to Tasks\./);
  assert.match(html, /Checking this server…/);
  assert.match(html, /Tasks needs JavaScript enabled/);
  assert.match(app, /Welcome to Tasks\./);
  assert.match(app, /Connecting to your Tasks server\./);
  assert.match(app, /Tasks never saves your password\./);
  assert.ok(app.includes('<h2 id="current-version-heading">Current Version: ${esc(buildVersion)}</h2>'));
  assert.ok(app.includes('<h3>Web app</h3><p>This version is served by your Tasks server.</p>'));
  assert.doesNotMatch(app, /about-heading|Tasks web · Version|Android releases|github\.com\/everyonesoftware\/tasks\/releases/);
  assert.match(icon, /role="img"/);
  assert.match(icon, /aria-label="Tasks"/);
  assert.match(readme, /^# Tasks web/m);
  for (const [name, source] of Object.entries({html, app, icon})) {
    assert.doesNotMatch(source, /daymark/i, `${name} still exposes the previous brand`);
  }
});

test('web shell ships a browser favicon without PWA installation metadata', async () => {
  const html = await read('index.html');
  assert.match(html, /<link rel="icon" href="\/icon\.svg"/);
  assert.doesNotMatch(html, /\b(?:rel|name)=["'](?:manifest|apple-touch-icon(?:-precomposed)?|apple-mobile-web-app-[\w-]+|mobile-web-app-capable|theme-color)["']/i);
});

test('web assets do not ship the retired install manifest', async () => {
  await assert.rejects(access(new URL('manifest.webmanifest', root)), {code: 'ENOENT'});
});

test('rebranding preserves historical browser storage and sign-out compatibility', async () => {
  const auth = await read('auth.mjs');
  for (const key of ['daymark-state-v1', 'daymark-order-', 'daymark-signed-out-v1']) {
    assert.ok(auth.includes(`'${key}'`), `preserve ${key}`);
  }
  const smoke = await readFile(new URL('./api-smoke.mjs', import.meta.url), 'utf8');
  assert.ok(smoke.includes("includes('daymark_session')"));
  assert.ok(smoke.includes("localStorage.getItem('daymark-signed-out-v1')==='1'"));
});