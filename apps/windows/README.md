# Tasks for Windows — Familiar

Native C#/WinUI 3 client, not a WebView. The Familiar workspace uses the approved desktop checklist and dedicated task details.

## Included

- Dark slate/mint shell: Tasks brand and icon-only Find a task, All tasks, Add task, Burndown, Refresh tasks, and Settings. Today opens by default. The native title area remains draggable with native caption controls; Ctrl+N opens Add task without a whole-window shortcut tooltip.
- The compact Today checklist uses the workspace width and wraps longer groups left to right into at most two columns. Narrow windows stay single-column. Due labels sit beneath their task titles. It groups only already-started current occurrences: Overdue, Today (due today), Soon (tomorrow through seven days from today), and Later (day 8 onward, no cutoff). Completion windows use their inclusive finish-by date (the day before reset) and never carry into Overdue. An active window without a known finish date remains actionable at the end of Later and does not affect deadline pace. Dated groups report completed/total separately from pace. Older servers use their eligible Today data and any dates they provide.
- Find a task toggles a search field above the scroller, highlights matched title fragments (including common typos), and restores the unfiltered scroll position on clear. A row title opens details; the independent checkbox completes or restores the exact occurrence. All tasks is an alphabetical, browse-only catalog of active saved tasks, including future tasks, repeats, and completed one-offs. Its search query, scroll position, and focus are separate from Today and restored after details or Back to checklist. Only task details expose the task action menu; no task has a right-click action menu.
- Today’s Burndown button, immediately after Add task, opens a native step chart of available work. It starts at 7 days, offers Today in the device’s local time zone, and leaves times without recorded history blank. Tap the plot or use Earlier point and Later point. The chart requires a compatible Tasks server and keeps history only in memory while connected.
- Completed today is an inline, initially collapsed disclosure, newest first. Only eligible checked rows can be unchecked; expired or superseded history stays read-only. Expansion resets on account/date change, and temporary search disclosure does not replace the normal state.
- Dedicated details has a larger native checkbox beside the title, Edit, and a delete-only overflow. Delete requires explicit confirmation and retains server completion history. Back returns to the originating list. Edit is in-place: Back and Cancel confirm discarding a changed saved-task draft, and a confirmed save returns to details.
- Add and Edit show only name and schedule, with a live **What’ll happen** timeline below the controls. Compatible servers support the Monday–Sunday strip and fixed-day/window selection. Older servers use the start date's weekday without sending explicit weekdays. Edits preserve stored notes, category and priority.
- Configurable server origin and existing-account sign-in. First-user provisioning remains the server's web welcome flow.
- Connection settings, test/reconnect, and local sign-out. There is deliberately no in-place account-switch form; sign out before changing accounts.
- Settings shows the running application's file version/build and uses the same Velopack update system as Windows Music: **Check for updates → Download with progress → Restart and install**. Each action is user-initiated; starting the app does not apply a staged update.
- Refresh on activation and every 30 seconds. Task payloads and suggestion ordering exist only in memory; disconnected/signed-out views clear them.
- One endpoint/account/session envelope encrypted for the current Windows user using `DataProtectionProvider("LOCAL=user")`, then committed with same-directory atomic replacement. No password storage. No plaintext task cache or write queue.
- Startup shows a neutral session-restoration view until the protected session, remote validation and initial task fetch resolve. Missing/expired sessions show sign-in; restoration failures show a connection screen whose Reconnect action retries the entire restore. Sign out remains available to clear a saved session after failure.

## Not included yet

Full-history browsing, unattended updating, and tray/background behavior. Do not mistake the existing Android release manifest for a Windows update feed. The Windows updater requires its own Velopack feed and full package in the combined GitHub release.

## Version and Windows Music-style updates

The current version comes from the **running app assembly**, not the server, Git history on the user's machine, or latest-release metadata. Packaged releases use `0.1.N.0` plus source-stamped informational version metadata; unversioned/non-release builds are labeled Development build and never reported as up to date based on a guessed build number.

**Check for updates** uses an anonymous, Windows-specific GitHub release source for `everyonesoftware/tasks`, independent of the authenticated Tasks connection. It pages the release inventory and selects the highest numeric stable `vN` release containing a Windows feed, rather than assuming GitHub Latest is a Windows release. Truncated, malformed or ambiguous selected metadata fails closed. Rate limits and failed checks do not clear the Tasks session.

A valid candidate has canonical `vN` identity in `1..65534`, is non-draft/non-prerelease, and supplies `releases.win-x64.json` plus the matching `TasksWindows-0.1.N-win-x64-full.nupkg` from that same repository/release. Feed/package/channel/version identity is validated and downgrades are disabled. Android-only releases and installer-only releases are not in-app update packages. Loose development builds must first be installed through the updater-enabled installer.

**Download update** downloads through Velopack with progress and package verification; it does not restart or install. **Restart and install** is a separate explicit action and must not discard a pending task operation or an unsafe/unpreserved session. `SetAutoApplyOnStartup(false)` prevents a later normal launch from silently applying downloaded bytes. Task data and ordering remain memory-only; the existing protected session envelope is retained. Native Windows Settings, actual installed-app upgrades and protected-session survival still require Windows acceptance; Linux compilation and HTTP fixtures do not prove them.

## Structure

- `Tasks.App`: real WinUI controls, embedded runtime XAML, native credential protection, and window actions.
- `Tasks.Core`: platform-independent protocol/authentication/state/focus logic.
- `Tasks.Core.Tests`: executable core tests, including a disposable real-Go-server integration path.
- `Tasks.Storage.Tests`: real atomic-file persistence tests with cryptography injected at the OS boundary. These do **not** test Windows' actual data-protection implementation.
- `../../tests/windows/shell-contracts.test.mjs`: rendering-source contracts, **not** a native screenshot or XAML template test.

## Build on Windows

Prerequisites: Windows 10 2004+ x64, .NET SDK 10.0.405 (latest patch roll-forward), Node.js, full Git history, and the Windows SDK/WinUI build tools. From this directory:

```powershell
./build.ps1
```

This runs the C# tests, including the real Velopack-source tests, and performs a native, self-contained publish to `artifacts/portable`, embedding the commit-count Windows version and exact source SHA. Keep the **entire folder** together; `Tasks.exe` alone is not the application. This command builds a development folder, not an installer or a signed release. Before distributing it, verify it launches on a clean Windows machine and that the merged WinUI theme resources and native runtime files are present.

Alternatively:

```powershell
dotnet publish Tasks.App/Tasks.App.csproj -c Release -r win-x64 -o artifacts/portable
```

Do not apply the Linux compile-only overrides below to a real Windows publish.

## Installer and GitHub release

From the repository root on Windows:

```powershell
$build = (git rev-list --count HEAD).Trim()
./scripts/build-windows-installer.ps1 -BuildNumber $build -AllowUnsigned
```

The supplied build must match full Git history and lie in `1..65534`; release inputs
must be committed and clean. Packaging runs the native build/tests, verifies the
self-contained x64 payload and matching executable FileVersion, then uses the
pinned Velopack **1.2.161** tool. It validates the full package's identity, inventory
and payload bytes, and stages the Velopack setup unchanged under the versioned name.
Output:

- `dist/windows/TasksWindows-0.1.N-win-x64-Setup.exe`
- `dist/windows/TasksWindows-0.1.N-win-x64-Setup.exe.sha256`
- `dist/windows/TasksWindows-0.1.N-win-x64-full.nupkg`
- `dist/windows/releases.win-x64.json`

Only the versioned setup filename is published. Historical setup files and
checksums remain under their original names; the old `Tasks-Windows-N-Setup.exe`
alias is not restored. The setup, feed and full package are all original Velopack
output. Installed apps use the feed and full package for in-app updates.

Existing staged bytes are never overwritten. For a deliberate local rebuild, remove
only your previous generated `dist/windows` directory first. `-AllowUnsigned`
acknowledges that no trusted publisher certificate is
applied and that Windows may display a SmartScreen warning.

The default per-user install root is `%LOCALAPPDATA%\TasksWindows`; Velopack
owns its `current` application directory, `Update.exe`, Start menu shortcut and
`TasksWindows` uninstall registration. No launch-at-sign-in is registered. Uninstall
preserves the separately protected `%LOCALAPPDATA%\EveryoneSoftware\Tasks` session
directory; sign out in Tasks first if you also want the session revoked.

### Manual update of a Velopack installation

If the in-app check fails or is rate-limited, close Tasks and run a newer version's
downloaded Setup.exe. Setup uses the default folder unless you pass `--installto`;
it doesn't look up the existing installation. To update a non-default installation
(including `%LOCALAPPDATA%\Programs\Tasks`), pass its registered folder explicitly
instead of double-clicking the installer. For example, from PowerShell in the folder
containing the downloaded EXE:

```powershell
$root = (Get-ItemProperty 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Uninstall\TasksWindows').InstallLocation
if (-not $root -or -not (Test-Path -LiteralPath (Join-Path $root 'current\Tasks.exe') -PathType Leaf)) { throw 'Existing Tasks installation not found' }
& '.\TasksWindows-0.1.N-win-x64-Setup.exe' --installto $root
```

Replace `N` with the downloaded build number. Use a newer version and confirm
Velopack's overwrite prompt. Setup uses its bundled payload rather than querying
GitHub's release API. The protected sign-in session is stored separately.

The main publishing workflow builds selected Windows/Android platforms. Before uploading the
installer artifact it runs `scripts/test-windows-installer.ps1` on an isolated GitHub
Windows runner: install and repair at an isolated custom root, then launch and
capture the rendered native window, verify graceful close,
and independently verify uninstall. The script refuses preexisting
Tasks installations or profiles and is not a personal-machine test command.
Diagnostics are retained on failure; failure blocks publication. The final release
job gates publication on the selected application jobs and attaches the Windows
setup/checksum, feed and full package to the normal stable **`vN` release**.
Existing releases are not overwritten. The Windows feed is separate from the
Android manifest even when they share a user-facing release.

## Checks on this Linux build host

```sh
export PATH=/opt/data/tools/dotnet:$PATH
export LD_LIBRARY_PATH=/opt/data/tools/icu/usr/lib/x86_64-linux-gnu${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}
dotnet test Tasks.Storage.Tests/Tasks.Storage.Tests.csproj -c Release
dotnet test Tasks.Core.Tests/Tasks.Core.Tests.csproj -c Release
dotnet test Tasks.Update.Tests/Tasks.Update.Tests.csproj -c Release
node --test ../../tests/windows/*.test.mjs
dotnet build Tasks.App/Tasks.App.csproj -c Release \
  -p:OutputType=Library -p:WindowsAppSDKSelfContained=false \
  -p:PrepareForRunDependsOn=CopyFilesToOutputDirectory
```

The last command compiles the **integrated actual Windows/WinUI C# references** while skipping Windows-only manifest/resource deployment. Its output is **not distributable** and does not prove native launch, runtime-XAML property/template resolution, credential protection, rendering fidelity, or installation.

## Isolated native checklist smoke

Run from the repository root in an interactive Windows session with the native build prerequisites and Go version declared in `tests/windows/fixture/go.mod`:

```powershell
$scratch = Join-Path $env:LOCALAPPDATA ('hermes/cache/scratch/tasks-parity-' + [Guid]::NewGuid())
New-Item -ItemType Directory -Path $scratch -Force | Out-Null
$env:TMPDIR = $scratch
$env:TASKS_API_FIXTURE = Join-Path $scratch 'api-fixture.exe'
go -C tests/windows/fixture build -mod=readonly -o $env:TASKS_API_FIXTURE .
if ($LASTEXITCODE) { throw 'Could not build disposable API fixture' }
$targets = (Resolve-Path tests/windows/native-parity.targets).Path
$native = Join-Path $scratch 'native'
dotnet publish apps/windows/Tasks.App/Tasks.App.csproj -c Release -r win-x64 --self-contained true "-p:CustomAfterMicrosoftCommonTargets=$targets" -o $native
if ($LASTEXITCODE) { throw 'Could not build native fixture' }
& (Join-Path $native 'Tasks.exe')
if ($LASTEXITCODE) { throw 'Native parity smoke failed' }
```

The opt-in targets switch only the entry point; the fixture uses the real window, embedded XAML, HTTP client and an in-memory vault. The API owns a disposable, loopback-only database and stops when the test closes its stdin. Never distribute the fixture publish directory. UI Automation peers and independent API reads verify rendered controls and resulting state, not physical input, installation, or use of the protected Windows session vault.

## Additional native acceptance

Use a dedicated Windows user and a disposable API/database for installation and protected-session checks. Never use personal tasks or an existing profile.

1. Physically drag the window, use system caption controls, and compare the signed-in visual hierarchy at normal and narrow sizes. Exercise Tab, Enter, Space, Escape, Ctrl+N and pointer actions through Today, search, details, schedule controls, and dialogs; verify right-click/Shift+F10 never opens a task menu.
2. Sign in over trusted HTTPS, close and reopen with the real LOCAL=user envelope, and check offline/expired session, reconnect, sign-out and account isolation. Loopback HTTP is development-only. No task content, passwords or unencrypted tokens should remain on disk.
3. Exercise the weekly strip with each input method and verify both server capability versions. Confirm failed saves preserve the memory-only draft and reconnect restores the focused field. Test held completion/undo requests and local-date rollover.
4. In an isolated Windows account, verify the one-time legacy uninstall/new setup transition preserves the protected session, then perform a genuine newer-package Check → Download → Restart/install. Confirm no startup auto-apply, verify installed version/session, and confirm the updater respects pending writes and drafts.