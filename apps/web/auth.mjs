export function purgeLegacy(storage) {
  try {
    const keys = Array.from({length:storage.length}, (_,i)=>storage.key(i));
    for (const key of keys) if (key === 'daymark-state-v1' || key?.startsWith('daymark-order-')) storage.removeItem(key);
  } catch { /* Unavailable storage cannot be read or used as a task cache. */ }
}

// Serialize authenticated task operations with cookie changes in other Tasks tabs.
export async function withCookieWrite(operation) {
  const locks=globalThis.navigator?.locks;
  // An in-tab queue cannot protect a cookie shared by other tabs.
  if (!locks) throw new Error('Use HTTPS or localhost in a browser that supports Web Locks to connect safely.');
  return locks.request('tasks-cookie-write',operation);
}

export function createConnection({storage, fetcher=globalThis.fetch, onClear=()=>{}} = {}) {
  purgeLegacy(storage);
  let generation=0;
  const signedOutKey='daymark-signed-out-v1';
  let signedOut=false;
  try { signedOut=storage?.getItem(signedOutKey)==='1'; } catch { /* Storage is optional. */ }
  const acceptSession = (body, proposed=false) => {
    if (!body || typeof body.username !== 'string' || !/^[A-Za-z0-9._-]{1,64}$/.test(body.username) || (body.expiresAt !== undefined && typeof body.expiresAt !== 'string')) {
      if (!proposed) connection.clear(true);
      throw new Error('Connection required. The server returned an invalid session.');
    }
    return {username:body.username,expiresAt:body.expiresAt};
  };
  const saveSession = body => {
    const session = acceptSession(body,true);
    connection.clear(true);
    connection.session = session;
    connection.connected = true;
    signedOut=false;
    try { storage?.removeItem(signedOutKey); } catch { /* A retained marker fails closed on reload. */ }
    return session;
  };
  const connection = {
    session:null,
    connected:false,
    clear(forgetSession=false) {
      generation += 1;
      connection.connected=false;
      if (forgetSession) connection.session=null;
      purgeLegacy(storage); onClear();
    },
    async request(path, options={}) {
      if (!/^\/api\/[a-zA-Z0-9/?=&%_.-]+$/.test(path)) throw new Error('Only this server can be contacted.');
      if (!path.startsWith('/api/auth/') && (!connection.session || !connection.connected)) throw new Error('Sign in and reconnect before accessing tasks.');
      const started=generation;
      let response;
      try {
        response = await fetcher(path, {...options, credentials:'same-origin', redirect:'error', cache:'no-store', headers:{Accept:'application/json', ...(options.body ? {'Content-Type':'application/json'} : {})}, signal:AbortSignal.timeout(12_000)});
      } catch {
        if (started === generation) connection.clear();
        throw new Error('Connection required. Reconnect to verify any change before retrying.');
      }
      if (started !== generation) throw new Error('Connection changed. Retry using the current session.');
      if (!response.ok) {
        if (path === '/api/auth/setup') {
          const retryAfter=response.headers?.get('Retry-After');
          const wait=/^\d{1,6}$/.test(retryAfter || '') ? ` Wait ${retryAfter} seconds before trying again.` : ' Wait before trying again.';
          const messages={401:'That setup key is invalid or expired. Ask the server operator for a new key.',400:'Check your username and password. Use 1–64 letters, numbers, dots, underscores or hyphens for your username and 8–1024 characters for your password.',409:'This server is already set up. Sign in with its existing account.',429:`Too many setup attempts.${wait}`};
          if (messages[response.status]) throw Object.assign(new Error(messages[response.status]),{status:response.status});
        }
        if (response.status >= 500) { connection.clear(); throw new Error('Connection required. The server is unavailable; reconnect to verify your tasks.'); }
        if (response.status === 401) {
          if (path === '/api/auth/login') throw new Error('Invalid username or password. Check your credentials.');
          connection.clear(true); throw new Error('Sign in again. Your session has expired or is unavailable.');
        }
        throw new Error(response.status === 429 ? 'Too many attempts. Wait before trying again.' : `Request failed (${response.status}). Please try again.`);
      }
      let body;
      try { body = response.status === 204 ? null : await response.json(); }
      catch {
        if (started === generation) connection.clear();
        throw new Error('Connection required. The server response could not be read.');
      }
      if (started !== generation) throw new Error('Connection changed. Retry using the current session.');
      return body;
    },
    async setupStatus() {
      const body = await connection.request('/api/auth/setup');
      if (!body || typeof body.setupRequired !== 'boolean') throw new Error('The server returned an invalid setup status. Retry to check this server.');
      return body.setupRequired;
    },
    async login(username, password) {
      return withCookieWrite(async()=>saveSession(await connection.request('/api/auth/login', {method:'POST',body:JSON.stringify({username,password})})));
    },
    async setup(setupKey, username, password) {
      return withCookieWrite(async()=>saveSession(await connection.request('/api/auth/setup', {method:'POST',body:JSON.stringify({setupKey,username,password})})));
    },
    async logout() {
      signedOut=true;
      try { storage?.setItem(signedOutKey,'1'); } catch { /* In-memory sign-out still applies. */ }
      connection.clear(true);
      try { await withCookieWrite(()=>connection.request('/api/auth/logout', {method:'POST'})); return 'Signed out.'; }
      catch { return 'Signed out locally. Server session revocation could not be confirmed. Reconnect and sign out again to revoke it on this browser.'; }
      finally { connection.clear(true); }
    },
    async check() {
      if (signedOut) throw new Error('You signed out. Sign in to reconnect.');
      const body = await connection.request('/api/auth/session');
      const session=acceptSession(body);
      if (connection.session && connection.session.username.toLowerCase()!==session.username.toLowerCase()) connection.clear(true);
      connection.session = session;
      connection.connected = true;
      return connection.session;
    }
  };
  return connection;
}
