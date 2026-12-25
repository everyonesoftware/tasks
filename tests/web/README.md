# Frontend checks

## Node behavior checks

```sh
node --test tests/web/*.test.mjs
node --check apps/web/app.mjs
node --check apps/web/auth.mjs
node --check apps/web/state.mjs
node --check apps/web/interactions.mjs
node --check apps/web/burndown.mjs
```

These cover dated cohort boundaries, legacy fallback, exact occurrence eligibility, stable disclosure, Unicode title matching, local-midnight pace and recurrence calculations. They also cover state validation, escaping, cookie-only authentication, account replacement, offline sign-out and legacy cache removal. Node unit checks are not browser/API integration evidence.

## Real Chromium + Go API acceptance

From the repository root with Go, Node 22+ and Chromium on PATH:

```sh
node tests/web/api-smoke.mjs
node tests/web/setup-smoke.mjs
```

The script builds the actual Go server, creates a fresh database and two disposable accounts under the system scratch directory (`TMPDIR`), starts an ephemeral loopback server, and launches Chromium with a fresh profile. It never opens a live user database and stops its server/browser when finished. It needs no npm packages and no Python.

On Windows set `CHROMIUM` to an installed Chromium-based executable and set `TMP` and `TEMP` to native paths under the scratch directory. Both runners accept the same settings.

The authenticated runner verifies real checklist groups and completion rails, responsive details checkbox geometry, pointer and keyboard completion/undo with API read-back, read-only historical/future items, sticky search and scroll/disclosure restoration, inline edit/discard/reconnect, Week strip and capability guards, exact saved schedules and hidden metadata, and deletion with history retention. It also covers cookie-backed login, escaped task titles, connection replacement, account isolation, signed-out reload, and revocation. Uncaught browser exceptions fail the runner. The JSON report and PNGs are written in the reported scratch directory.

It also verifies the All tasks toolbar and catalog at desktop and phone widths: one alphabetical row per active saved task, no inline actions, fuzzy title search, catalog-specific query/scroll/focus restoration, and retained keyboard focus during a held refresh and remote reorder. The desktop/phone catalog PNGs are listed in `catalogScreenshots`.

The persisted browser sign-out marker contains no task or credential data. Offline logout is local clearing, not proof of remote session revocation.

The authenticated runner checks that Burndown shows a count sourced from the real authenticated API. To isolate client rendering and exercise chart edge cases and error states against a controlled same-origin fixture, run `node tests/web/burndown-smoke.mjs` with the same Chromium and scratch settings. It drives both ranges, partial history, mouse/touch/keyboard selection, connection/account invalidation, and desktop/phone layouts. The fixture does not verify server replay.

The separate first-run runner starts a genuinely empty database and uses the setup key emitted in startup logs. It verifies unauthenticated setup status, the single-form welcome, rejected keys, responsive desktop/mobile layout, cookie-backed first-account creation, no browser credential/task storage, first-task creation with independent read-back, reload/session restoration, setup lockout after provisioning, subsequent sign-in and fail-closed setup-status errors with Retry. It writes a JSON report plus desktop/phone screenshots under a new scratch directory.

## Backend contract checks

```sh
go test ./...
go test -race ./...
```

Backend tests use temporary SQLite databases and HTTP servers. They verify owner-scoped reads/writes/export, persistence, migration, authentication, recurrence and transport guards. Use actual client acceptance alongside those tests, not mocked fetch responses as a substitute.

Native Android is a separate client. Its builds and device tests remain described in `AGENTS.md` and `docs/verification.md`.
