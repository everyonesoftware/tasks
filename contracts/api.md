# Tasks task API contract (Daymark v0.1 origin)

The task models and recurrence rules below remain the base contract for Tasks. The original v0.1 deployment, authentication, default-connection and persistent-cache assumptions are historical and superseded by `auth-and-updates.md`. The mockup filename is a historical design reference, not current product branding. See `docs/rebranding.md` for preserved compatibility identifiers.

Private, single-user application intended for a trusted Tailscale network. No multi-user accounts or public Internet deployment in v0.1. Never expose on an untrusted network without adding authentication and HTTPS. UI is the approved Focus + queue design, not the comparison board.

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

`calendar`, when present, supplies the latest scheduled occurrence on or before `date` for each active task that has started. It includes completed current occurrences even when completed on an earlier date; it never includes older superseded cycles or future openings. Android uses the same wire occurrence and mutation ID, but groups completion windows by their last eligible day (`deadline` minus one local calendar day). It assigns each item to the first matching period: the day, the Monday-through-Sunday week, then the calendar month. This optional list is also returned after complete/undo and does not alter `today`, `upcoming`, `progress`, or any existing mutation rule.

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

- Focus + queue dark slate/mint visual vocabulary from `mockups/daymark-focus-v8.html`. Current task, top-right three-dot menu containing Not now, Mark done bottom-right, progress bar. No calendar strip or removed helper/footer copy. Actual app has no mockup size controls or variant tabs.
- Today, Upcoming, Routines navigation. Native Windows and Android use the selected dedicated-page interaction from `mockups/tasks-detail-explorations-v1.html`: activating a task, including the Current task title, opens Task details in the workspace, not a task-action popup. Edit switches that page to Task Edit; a confirmed save returns to refreshed details, Cancel returns without changing saved values, and Back returns to the originating list. New tasks use the same simplified page editor. Web retains its existing dialog/action interaction until separately migrated.
- Native task lists, details and editors show task name and scheduling information without Category, Priority or Description/Notes. Repeat, custom interval and first due date remain editable. Existing hidden notes/category/priority are preserved on edits; new tasks retain protocol defaults. These are UI simplifications, not an API-schema change or deletion of stored values. The editable `startDate` is the schedule anchor, not an independently editable next occurrence; the first actual due date may be later when explicit weekdays are selected. Details display only real available occurrence information; they must not invent completion history.
- On clients that support focus, Not now changes the suggestion without completing or changing schedules. Inspecting a task never changes focus. An explicit Make current / Work on this action changes only in-memory focus ordering, not the schedule or completion state. Android does not offer focus actions: it groups the Today checklist by due status. Incomplete eligible Today occurrences offer Mark done; completed eligible Today occurrences offer Undo completion. Future, stale, missing and no-longer-eligible occurrences cannot be focused/completed/undone through a stale detail page.
- Accessible task options retain editing and confirmed archiving; the current task retains its top-right three-dot Not now menu. Editing replaces the existing task's editable fields, never creates a duplicate. Archiving retains completion history. Recurring-task edits apply to the task's schedule, not just the selected occurrence. Native task details/editor pages are real platform controls, not WebViews or shipped mockup HTML.
- Completed today is a collapsible section with a completion count. Its expanded/collapsed choice survives ordinary refresh and navigation within the same day; it resets for a different date or account and must not persist task data or focus order.
- Loading/error/empty/all-done states. Never show a failed write as completed. Disable duplicate mutations while requests are pending. Undo completion. Refresh on focus/resume and periodically (30 seconds) so web and phone reflect each other.
- Cache the last successful State for read-only display during a connection failure, clearly labeled; do not simulate successful offline writes. No offline write queue in v0.1.
- Native Android: actual Kotlin/Compose app, not a WebView wrapper; same API. User can edit server base URL. Do not hardcode credentials. Unit and UI tests should use fixtures only, never user tasks on a personal device.
- Web: native responsive CSS/JS, no framework/build dependency required. Phone body text ~16px, task rows 18px, metadata >=14px, buttons 16px and 44px hit targets. Desktop typography follows approved mockup. Native Android equivalent readable sp values.
