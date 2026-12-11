# Tasks working rules

One cohesive product: web, native Android, native Windows, and a private single-user server. No commits or pushes without Dan's authorization.

## Ownership
- `apps/web`: responsive HTML/CSS/JS client; relative same-origin `/api` calls.
- `apps/android`: Kotlin/Compose client; configurable server base URL.
- `apps/windows`: C#/WinUI Familiar client; authenticated API core and Windows-protected session envelope. See its scoped instructions and README for native versus compile-only gates.
- `cmd/tasks`: Go CLI; `services/server`: Go HTTP API, recurrence engine, and pure-Go SQLite (`modernc.org/sqlite`).
- `contracts/auth-and-updates.md`: authoritative authentication, server-only-data, connection and Android updater requirements. It supersedes old no-auth/cache assumptions in `contracts/api.md`; task JSON shapes stay compatible.
- `mockups`: historical design artifacts, not production source.

## Checks
- Write a failing behavior test before each production behavior slice, verify RED, implement, verify GREEN.
- Backend/deployment: `go test ./...` and `go vet ./...` (Go 1.26.11+). Build: `CGO_ENABLED=0 go build -o bin/tasks ./cmd/tasks`. Deployment tests: `go test ./tests/deployment -v`; validate Docker build/Compose when installed, without deploying live data.
- Keep the independent Python release packaging helper/tests: `python3 -m unittest discover -s tests/release -v`.
- Web helpers: Node built-in tests in `tests/web` plus browser tests against a real isolated API/database.
- Windows: C# tests in `apps/windows/Tasks.Core.Tests` and `Tasks.Storage.Tests`, plus `node --test tests/windows/*.test.mjs`. Native publish/launch is a separate Windows gate; Linux compile checks are not distributable builds.
- Android: source `/opt/data/tools/android-env.sh`, then from `apps/android` run `bash gradlew :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug --console=plain --max-workers=2`.
- Do not run concurrent Gradle builds in this checkout. Do not install or clear data on a personal device or another project's emulator. The Tasks validation AVD (legacy identifier `daymark-validation-api29`) uses emulator-5584; emulator-5582 belongs to another task.
- Verify exact external URLs through `hermesdan.tail1a7c8f.ts.net:<port>` rather than assuming a container localhost is the user's desktop.

## Design
Use dark slate/mint and a checklist-first Today without a Focus action, Current bar, calendar strip, slogan, or mockup controls. Keep the completion checkbox separate from title/details, search reachable while scrolling, and clearing a query restores the original list and scroll state. Show the Tasks mark and title at top left and one Settings gear at top right. Larger phone type: descriptions/buttons 16 px/sp, task titles 18 px/sp, metadata 14 px/sp.
Today groups started calendar occurrences by effective due date into Today, Soon (days 1–7), and Later (days 8–30). Keep Overdue and Open windows separate, including the older-server fallback. Use a fixed completed/total denominator for each dated group's mint rail, separate from required pace. Completed today starts collapsed, lists newest completions first, and unchecking an eligible completion returns it to its original group. Preserve Android's existing order and gestures; on Windows and Web put Overdue first. These two clients share desktop sidebar navigation, with bottom tabs on narrow Web screens.
When Repeat is Weekly in Create or Edit, show the approved inline Monday–Sunday Week strip from `mockups/weekly-recurrence-v1.html` (style B). Each day is independently selectable, with an explicit check for selected days. Show the schedule and first/next dates in the editor.
Task activation opens details and Back returns to the originating list. Use **Same page, edit mode**: the pencil replaces the read-only name and schedule with controls in place; confirmed Save returns to read-only details, and Cancel or Back asks before discarding an existing task’s changed draft. Put the live **What’ll happen** timeline after all schedule controls and before Save. Omit Category, Priority and Description/Notes while preserving their stored values on edits.
On Windows and Web, Today rows have no three-dot menus. Windows has no right-click task actions. In details, place a larger, vertically centered completion checkbox to the left of the task title for eligible occurrences, and put a three-dot button to the right of Edit with just **Delete task**. Deletion requires explicit confirmation and preserves completion history through the existing archive operation.
Settings on all three clients use the approved `mockups/current-version-v1/index.html` treatment: **Current Version: <actual version>**, with the native check action at right above a compact status card. Confirmed-current native cards say **Up to date** and **No newer Windows version is available.** / **No newer Android version is available.** Initial, checking and failed checks must remain distinct. Web shows **Web app** / **This version is served by your Tasks server.**, without native update checks. Keep connection settings unchanged, omit redundant version/build/helper rows and the Android automatic-check toggle, and preserve existing update policy, verification and explicit download/install actions.

## Windows updates
Use the same Velopack system as Windows Music, with user-initiated Settings actions: Check for updates → Download with progress → Restart and install. Inspect Music's actual implementation and pinned tooling rather than substituting a browser-only installer handoff. Disable automatic startup application of staged updates, reject downgrades, keep release transport independent of Tasks credentials, and publish the Windows feed/full package in the normal combined application release. Preserve the protected session and server-only task-data rules. Existing Inno installations need an explicit migration path; local tests and Linux compilation do not establish a native installed-app upgrade.

## Safety
Tasks is a branding change, not an installation identity change. Preserve Android package/signing identity, database paths, legacy `DAYMARK_*` configuration/secrets (except the explicitly renamed `TASKS_HOST` hostname setting) and session/storage keys. The primary Android updater manifest is `tasks-release.json`; publish a byte-identical `daymark-release.json` alias for installed legacy clients and support legacy-only historical releases; see `docs/rebranding.md`.

Never seed sample tasks or default credentials into the live database. Use temporary DBs and fixtures for tests, never the user's tasks. Do not expose `.data`, environment files, private signing material or repository source through static serving. Parameterize SQL, scope every task/history route and export to the authenticated user, preserve history on archive, and reject cross-origin browser mutations. Require HTTPS for production credential transport. Client task payloads/order stay in memory only, not persistent caches; credentials are exchanged for securely stored sessions. Never log raw passwords/tokens or claim a failed/offline write succeeded. Android updates must use actual GitHub releases, matching package/version/digest/signing identity, and explicit Android user confirmation; never publish automatically.
