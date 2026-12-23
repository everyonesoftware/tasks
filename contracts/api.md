# Tasks task API contract (Daymark v0.1 origin)

The task models and recurrence rules below remain the base contract for Tasks. The original v0.1 deployment, authentication, default-connection and persistent-cache assumptions are historical and superseded by `auth-and-updates.md`. The mockup filename is a historical design reference, not current product branding. See `docs/rebranding.md` for preserved compatibility identifiers.

Private application intended for a trusted Tailscale network. For current authentication, transport, and account-isolation requirements, see [Authentication and updates](auth-and-updates.md).

## Transport

Same-origin JSON REST under `/api`. Server serves `apps/web/` at `/`. Native Android client default base URL: `http://hermesdan.tail1a7c8f.ts.net:8787`, editable in connection settings. Web uses the current origin. No permissive CORS. Client sends its local ISO date (`YYYY-MM-DD`) in state requests and mutations. The server validates dates. Requests/response JSON use camelCase. API errors: `{ "error": "Human readable message" }` with 400/404/409/500 as appropriate. JSON request bodies capped at 64 KiB; errors must never expose stack traces or filesystem paths.

## Models

Task fields:
- `id`: opaque UUID string, assigned by server
- `title`: trimmed nonempty string, max 200
- `notes`: string, max 2000, default empty
- `category`: string, max 60, default `Personal`
- `repeat`: `once` | `daily` | `weekly` | `monthly` | `yearly`
- `interval`: integer 1..365, default 1
- `startDate`: ISO local date; anchors recurrence. No scheduled date (fixed due date or window opening) is earlier than `startDate`.
- `weekdays`: optional for `weekly` tasks only. Nonempty array of distinct ISO weekday integers (`1` Monday through `7` Sunday). Input may be unsorted; task responses and exports return selected days in ascending order. Reject `null`, empty arrays, duplicates, out-of-range values, non-integers, and any presence on a nonweekly task. Legacy weekly tasks omit the field and use the weekday of `startDate`.
- `completionWindow`: optional boolean, off by default. `true` is allowed for `daily`, `weekly`, `monthly`, and `yearly` tasks. The task is available from the first scheduled date until the next scheduled date opens a new window. Off is omitted in task responses and exports. Existing tasks remain fixed-date unless explicitly changed.
- `priority`: integer 0..2 (2=high), default 0
- `createdAt`: UTC ISO timestamp, assigned by server

Occurrence fields are flattened for rendering:
`occurrenceId` (`taskId@dueDate`), `taskId`, `title`, `notes`, `category`, `repeat`, `interval`, `priority`, `dueDate`, `completed` (boolean), `completedAt` (UTC timestamp or null), `overdue` (boolean).

Window occurrences also include `deadline` (the exclusive local reset date), when it is within the supported calendar range. For these occurrences, `dueDate` is the opening date and remains the identity used by complete/undo and stored completion records. Clients display the reset date, not the opening date, as the deadline.

State:
```
{
  "date": "2026-11-14",
  "supportsWeekdays": true,
  "supportsCompletionWindows": true,
  "supportsYearlyCompletionWindows": true,
  "tasks": [Task],
  "today": [Occurrence],
  "upcoming": [Occurrence],
  "calendar": [Occurrence],
  "progress": {"completed": 0, "total": 0}
}
```

`supportsWeekdays` is a top-level State capability, not a task or occurrence field. Clients must see `true` from the connected server before sending explicit weekdays; absence means the server does not advertise support. Occurrences never include `weekdays`; read it from the corresponding task.

Clients must see top-level `supportsCompletionWindows: true` before writing an explicit `completionWindow` value. Enabling a yearly window also requires `supportsYearlyCompletionWindows: true`; its absence means yearly support is not advertised.

`calendar`, when present, supplies the latest scheduled occurrence on or before `date` for each active task that has started. It includes completed current occurrences even when completed on an earlier date; it never includes older superseded cycles or future openings. Clients keep the same wire occurrence and mutation ID, but group completion windows by their last eligible day (`deadline` minus one local calendar day). Today is due today, Soon is days 1–7, and Later is day 8 onward with no cutoff. This optional list is also returned after complete/undo and does not alter `today`, `upcoming`, `progress`, or any existing mutation rule.

## Scheduling rules

- Start with NO sample tasks in real user data.
- Fixed-date tasks: at most one latest scheduled incomplete occurrence per task on or before the requested date. An incomplete prior occurrence carries forward as overdue, not many duplicates for missed daily cycles. Older superseded missed cycles are not resurfaced. Today also includes completed occurrences due today, plus overdue occurrences completed on the requested date. A completed previous-date occurrence is not counted tomorrow.
- Daily = every N calendar days, monthly = every N months, yearly = every N years, anchored at `startDate`. Clamp month-end/leap day but retain the original anchor (Jan 31 -> Feb 28 -> Mar 31; Feb 29 annual -> Feb 28 in non-leap years).
- Weekly without `weekdays` repeats every N weeks on the weekday of `startDate`. Weekly with `weekdays` repeats on the selected days in every Nth week, counting the Monday-to-Sunday week containing `startDate` as the first active week. No occurrences fall before `startDate`, even in that first week. For example, interval 2, `startDate` `2026-01-08` (Thursday), and `[1,3,5]` are first due on January 9, then January 19, 21, and 23, 2026.
- One-time tasks do not recur.
- Window tasks open at local midnight on each scheduled date and reset at local midnight on the next scheduled date. For a weekly task resetting Mondays, Monday opens the window and the following Monday starts a new one; finish by the end of Sunday. If multiple weekdays are selected, each is a reset boundary. Missed windows expire without becoming overdue. Completing a window removes it from the waiting list until it resets; completion is still shown on the day it was recorded.
- Sort today's incomplete occurrences by effective deadline ascending (`deadline` for windows, `dueDate` otherwise), then priority descending, then createdAt/id; completed occurrences last. UI suggests the first incomplete occurrence, but manual focus actions can temporarily override the default order.
- `upcoming` contains the next scheduled occurrence strictly after requested date, one per task, sorted dueDate/priority. Future one-time tasks appear; completed one-time tasks do not.
- Completing an occurrence is idempotent and does not delete the task. Store `completedOn` (client date) and `completedAt` (UTC). Undo removes only that completion.
- Mutation validation: task exists and active, dueDate is an actual scheduled occurrence, dueDate <= supplied client date; reject invalid/future completions. For window tasks the client date must also be before the reset; expired windows cannot be completed or undone. Archived tasks are excluded everywhere.
- All writes use transactions and parameterized SQLite. Task edits keep id and creation timestamp. Updating a schedule does not manufacture completions. Archive deletes task from active lists, retaining history in database.

## Routes

- `GET /api/state?date=YYYY-MM-DD` -> State. Missing date uses server local current date.
- `POST /api/tasks` -> 201 Task. Input fields title, notes, category, repeat, interval, startDate, priority, weekdays, completionWindow as above. title and startDate required; repeat defaults once.
- `PUT /api/tasks/{id}` -> 200 Task. Full editable-field replacement using the same validation/defaults as create, except that omitting `weekdays` on a weekly-to-weekly edit preserves any explicit selection. A supplied valid array replaces that selection. Changing away from weekly clears the selection; changing back without `weekdays` uses the implicit weekday.
  Omitting `completionWindow` preserves the mode on a supported repeat; `false` explicitly disables it. Switching to once or yearly clears the mode. Edits never rewrite completion history.
- `DELETE /api/tasks/{id}` -> 204. Archive, not destructive erase.
- `POST /api/occurrences/complete` -> 200 State. Body `{ "taskId": "...", "dueDate": "...", "date": "..." }`.
- `POST /api/occurrences/undo` -> 200 State. Same body. Idempotent.
- `GET /api/export` -> JSON download `{ "schemaVersion":1, "tasks":[active and archived tasks], "completions":[raw completion records] }`. Explicit `weekdays` are retained on exported weekly tasks, including archived ones; schedule edits and archival do not rewrite completion history. For personal backups, no imports in v0.1.
- `GET /health` -> 200 `{ "status":"ok", "version":"0.1.0" }`.

## Client requirements

- Dark slate/mint checklist with Today, Upcoming, and Routines navigation. Group started occurrences by effective deadline; never turn unopened or forecast occurrences into actionable rows. Show Overdue separately. Later starts eight days out with no cutoff; open windows with no finish date appear last in Later without a pace deadline. No Focus or Current task actions, calendar strip, or mockup controls.
- Activating a task opens details. Edit switches that page to an editor; confirmed Save returns to refreshed details, a changed draft requires confirmation before discarding, and Back returns to the originating list. New tasks use the same editor. Native apps use real platform controls.
- Task lists, details and editors show the name and schedule without Category, Priority or Description/Notes. Preserve existing hidden values when editing; new tasks retain protocol defaults. The editable `startDate` is the schedule anchor, not an independent next occurrence date. The first actual due date may be later with explicit weekdays. Details display only real available occurrence information.
- Use the checkboxes to complete or restore eligible occurrences. Revalidate the selected occurrence before writing; a stale details page must not allow writes against future, missing, or no-longer-eligible occurrences. Today rows have no actions menu on Windows and Web; the details menu offers only confirmed Delete task, implemented as an archive that retains completion history. Recurring-task edits apply to the task schedule, not just the selected occurrence.
- Completed today is a collapsible section with a completion count. Its expanded/collapsed choice survives ordinary refresh and navigation within the same day; it resets for a different date or account and must not persist task data or focus order.
- Loading/error/empty/all-done states. Never show a failed write as completed. Disable duplicate mutations while requests are pending. Undo completion. Refresh on focus/resume and periodically (30 seconds) so web and phone reflect each other.
- Clear task state and disable access and writes on connection failure. Do not persist task state, or queue or simulate offline writes.
- Native Android: actual Kotlin/Compose app, not a WebView wrapper; same API. User can edit server base URL. Do not hardcode credentials. Unit and UI tests should use fixtures only, never user tasks on a personal device.
- Web: native responsive CSS/JS, no framework/build dependency required. Phone body text ~16px, task rows 18px, metadata >=14px, buttons 16px and 44px hit targets. Desktop typography follows approved mockup. Native Android equivalent readable sp values.
