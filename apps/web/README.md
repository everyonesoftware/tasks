# Tasks web

Dependency-free HTML/CSS/native ES modules. Serve `apps/web` at `/` alongside the authenticated same-origin `/api`. Open the backend origin, not `file:` or a separate production static host. A fresh server shows the approved **All in one** setup form; an existing server restores a session or shows sign-in. No demo accounts/tasks are created.

## Run with the Go server

From the repository root (Go 1.27.5+):

```sh
CGO_ENABLED=0 go build -o bin/tasks ./cmd/tasks
./bin/tasks setup-key --db .data/tasks.sqlite3
./bin/tasks serve --host 127.0.0.1 --port 8787 --db .data/tasks.sqlite3 --web-root apps/web
```

The key command prints a private, one-time key valid for 30 minutes; it refuses if an account already exists. Start `serve` in another terminal and open `http://127.0.0.1:8787/` for loopback development; production requires HTTPS. Enter the key and choose your username/password in the welcome form, then select **Create account & start**. Additional accounts still use `tasks create-user` and its hidden password prompt. `go run ./cmd/tasks` accepts the same commands. Docker bundles the compiled server and these assets; see `docs/docker-deployment.md`. When upgrading an existing installation, keep passing its existing database path; rebranding does not rename or migrate your database.

## Connection and data safety

- Startup checks `/api/auth/setup` before choosing setup versus session restoration/sign-in. Status failure is a retryable connection error, never permission to create an account. Fresh setup collects key, username and new password in one form; successful creation opens the actual empty workspace without a forced task editor. Existing-server login asks for username/password and shows the current origin read-only. Connection Settings reviews account/origin, tests the session, reauthenticates before saving changes, confirms different-user switches, and signs out.
- Web authentication uses only the browser-managed HttpOnly cookie. Requests use `credentials: same-origin`, `redirect: error`, and `cache: no-store`. Passwords are not trimmed, logged or persisted; login response tokens are ignored. Browser password-manager behavior is separate from application storage.
- No setup keys, task payloads, history, passwords or session tokens are written to browser storage. Startup/sign-out remove legacy `daymark-state-v1` and `daymark-order-*` entries. Server state and checklist disclosures live in memory; disclosure choices survive ordinary refreshes, not date/account changes or reloads.
- Tasks runs in the browser without an install manifest or service worker. Connection loss clears task lists and locks writes; an open editor keeps its unsaved draft while the same session is reconnecting. Sign-out, expiry and account changes clear the draft. There is no offline task view, offline queue, or pretend successful write.
- Failed credentials do not replace a working cookie session. A successful reauthentication clears old task state before loading the account. A failed network request clears task data even when editing a connection.
- Sign-out immediately clears local state and stores only a non-sensitive signed-out marker (`daymark-signed-out-v1`). Automatic session restoration stays blocked across reloads until explicit successful sign-in. If the server cannot revoke the HttpOnly cookie, a warning says remote revocation is unconfirmed. Local sign-out is not a server revocation guarantee; only the server can revoke/expire that cookie.
- Today is a checklist of already-started occurrences: Overdue first, then date-bearing Today, Soon (1–7 days), and Later (8 days onward). Completion windows use the last local date before reset; windows with no known finish date appear at the end of Later and do not affect pace. Older servers without `calendar` use the same window grouping with the eligible rows from `today`. Search highlights title matches without changing progress totals or normal disclosure choices.
- The **All tasks** toolbar button opens an alphabetical catalog of active saved tasks, including future, recurring, and completed one-time tasks. Catalog rows open details rather than completing anything. Search applies to the visible list; Today and All tasks remember their own search and position in memory. Use **Back to checklist** or toggle **All tasks** again to return.
- Checkboxes mutate only the selected occurrence and update after confirmation; eligible completions can be unchecked under **Completed today**. Task names open details, with a same-page name/schedule editor and an explicit, history-preserving Delete action. The editor keeps hidden metadata unchanged and checks server capabilities before saving new schedule options. Task strings, account and origin are escaped or set through DOM text/value APIs.
- Settings shows **Current Version: <version>** from same-origin `/health`, with a compact slate **Web app** card and “This version is served by your Tasks server.” Metadata remains `Checking…` while loading, `dev` for an unversioned local binary, or `Unavailable` if it cannot be read. There are no native release links, check/install actions, or claims about installed native versions. Browser code does not query GitHub or carry GitHub credentials. See `docs/ci-publishing.md` for shared release versioning.

Production credential transport requires HTTPS and server Origin/Host protections. Loopback HTTP is for development; any explicit encrypted-tailnet HTTP exception belongs to backend deployment configuration, not permissive frontend CORS.
The web client needs Web Locks (available in secure contexts such as HTTPS and loopback) to keep task requests and cookie changes from overlapping across tabs. If locking is unavailable, it blocks sign-in, account creation, and task access.

## Checks

Run from the repository root:

```sh
node --test tests/web/*.test.mjs
node --check apps/web/app.mjs
node --check apps/web/auth.mjs
node --check apps/web/state.mjs
node --check apps/web/checklist.mjs
```

See `tests/web/README.md` for isolated browser fixtures and the actual Chromium/API acceptance runner; see `docs/verification.md` for executed scope and remaining deployment limits.
