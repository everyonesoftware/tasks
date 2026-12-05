using System.Globalization;

namespace Tasks.Core;

// Navigation and drafts live only in memory; opening a task never changes focus order.
public sealed class TaskWorkspace
{
    public string Mode { get; private set; } = "list";
    public string Origin { get; private set; } = "today";
    public string? TaskId { get; private set; }
    public string? OccurrenceId { get; private set; }
    public TaskEditDraft? Draft { get; private set; }
    private SessionProfile? session;
    private DateOnly date;

    public void Update(SessionProfile? currentSession, DateOnly currentDate, DayState? state)
    {
        if (session != currentSession || date != currentDate)
            Back();
        session = currentSession;
        date = currentDate;
    }

    private bool IsCurrent(DayState? state) => session is not null && state?.Date == date.ToString("yyyy-MM-dd");
    public TaskItem? ResolveTask(DayState? state) => IsCurrent(state) ? state!.Tasks.FirstOrDefault(t => t.Id == TaskId) : null;
    public Occurrence? ResolveOccurrence(DayState? state) => ResolveTask(state) is not null
        ? state!.Today.Concat(state.Upcoming).FirstOrDefault(o => o.TaskId == TaskId && o.OccurrenceId == OccurrenceId) : null;

    public void OpenTask(string taskId, string origin, string? occurrenceId)
    {
        TaskId = taskId;
        Origin = origin;
        OccurrenceId = occurrenceId;
        Mode = "details";
    }

    public bool BeginEdit(DayState? state)
    {
        var task = ResolveTask(state);
        if (task is null) return false;
        var weekdays = task.Weekdays;
        if (state!.SupportsWeekdays && task.Repeat == "weekly" && weekdays is null && TaskEditDraft.ParseDate(task.StartDate) is { } start)
            weekdays = [TaskEditDraft.Weekday(start)];
        Draft = new(new(task.Title, task.Notes, task.Category, task.Repeat, task.Interval, task.StartDate, task.Priority, weekdays, task.CompletionWindow ? true : null));
        Mode = "edit";
        return true;
    }

    public void CancelEdit()
    {
        Draft = null;
        Mode = TaskId is null ? "list" : "details";
    }

    public void BeginAdd(string origin, DateOnly startDate)
    {
        Back();
        Origin = origin;
        Draft = new(new("", "", "Personal", "once", 1, startDate.ToString("yyyy-MM-dd"), 0));
        Mode = "edit";
    }

    public async Task<bool> SaveAsync(TasksClient client, TaskDraft payload, DateOnly invocationDate,
        Func<DateOnly> currentDate, CancellationToken cancellationToken = default)
    {
        if (Draft is not { } draft || session != client.Session || date != invocationDate || invocationDate != currentDate()
            || !client.IsConnected || !IsCurrent(client.State)) return false;
        var taskId = TaskId;
        var invocationSession = client.Session;
        var savedId = taskId;
        if (taskId is null)
        {
            if (draft.AcknowledgedCreationId is null)
                await client.AddTaskAsync(payload, invocationDate, id => draft.AcknowledgedCreationId = id,
                    () => invocationSession == client.Session && invocationDate == currentDate() &&
                        ReferenceEquals(Draft, draft) && IsCurrent(client.State), cancellationToken);
            else
                await client.RefreshAsync(invocationDate, cancellationToken);
            savedId = draft.AcknowledgedCreationId;
        }
        else await client.EditWorkspaceTaskAsync(taskId, payload, invocationDate,
            () => invocationSession == client.Session && invocationDate == currentDate() &&
                ReferenceEquals(Draft, draft) && TaskId == taskId && session == invocationSession && date == invocationDate,
            cancellationToken);
        if (invocationSession != client.Session || invocationDate != currentDate() || !ReferenceEquals(Draft, draft)) return false;
        return savedId is not null && ConfirmSaved(client.State, savedId, payload.CompletionWindow);
    }

    public bool ConfirmSaved(DayState? state, string taskId, bool? completionWindow = null)
    {
        if (!IsCurrent(state) || state!.Tasks.All(t => t.Id != taskId || (completionWindow is { } window && t.CompletionWindow != window))) return false;
        var occurrences = state!.Today.Concat(state.Upcoming).Where(o => o.TaskId == taskId).ToArray();
        if (occurrences.All(o => o.OccurrenceId != OccurrenceId))
            OccurrenceId = (Origin == "upcoming" ? state.Upcoming.FirstOrDefault(o => o.TaskId == taskId) : null)?.OccurrenceId
                ?? occurrences.FirstOrDefault()?.OccurrenceId;
        TaskId = taskId;
        Draft = null;
        Mode = "details";
        return true;
    }

    public string Back()
    {
        Mode = "list";
        TaskId = null;
        OccurrenceId = null;
        Draft = null;
        return Origin;
    }
}

public sealed record WeeklySchedulePreview(string Summary, IReadOnlyList<DateOnly> Dates);

public sealed class TaskEditDraft(TaskDraft original)
{
    private SortedSet<int>? selectedWeekdays = original.Weekdays is null ? null : new(original.Weekdays);
    public string? AcknowledgedCreationId { get; internal set; }
    public string Title { get; set; } = original.Title;
    public string Repeat { get; set; } = original.Repeat;
    public double Interval { get; set; } = original.Interval;
    public string? StartDate { get; set; } = original.StartDate;
    public bool? CompletionWindow { get; set; } = original.CompletionWindow;
    public bool CanUseCompletionWindow => Repeat is "daily" or "weekly" or "monthly";
    public IReadOnlyList<int> Weekdays => selectedWeekdays?.ToArray() ?? [ParseDate(StartDate) is { } start ? Weekday(start) : 1];

    internal static DateOnly? ParseDate(string? value) => DateOnly.TryParseExact(value, "yyyy-MM-dd", CultureInfo.InvariantCulture, DateTimeStyles.None, out var date) ? date : null;
    internal static int Weekday(DateOnly date) => date.DayOfWeek == DayOfWeek.Sunday ? 7 : (int)date.DayOfWeek;
    internal static bool MatchesStartWeekday(IReadOnlyList<int> days, string? date) =>
        days is [var day] && ParseDate(date) is { } start && day == Weekday(start);

    public void SetWeekday(int weekday, bool selected)
    {
        if (weekday is < 1 or > 7) throw new ArgumentOutOfRangeException(nameof(weekday));
        selectedWeekdays ??= new(Weekdays);
        if (selected) selectedWeekdays.Add(weekday);
        else selectedWeekdays.Remove(weekday);
    }

    private static bool ValidInterval(double interval) => interval is >= 1 and <= 365 && interval == Math.Truncate(interval);

    public WeeklySchedulePreview PreviewWeek(DateOnly floor)
    {
        if (Repeat != "weekly") return new("", []);
        var days = Weekdays;
        if (days.Count == 0 || days.Any(day => day is < 1 or > 7)) return new("Select at least one weekday.", []);
        if (!ValidInterval(Interval)) return new("Enter a whole interval from 1 to 365.", []);
        var frequency = Interval == 1 ? "Every week" : $"Every {(int)Interval} weeks";
        var names = days.Select(day => ((DayOfWeek)(day % 7)).ToString()[..3]);
        var summary = $"{frequency} on {string.Join(", ", names)}";
        if (ParseDate(StartDate) is not { } start) return new(summary, []);

        var anchor = start.DayNumber - (Weekday(start) - 1);
        var lower = Math.Max(start.DayNumber, floor.DayNumber);
        var step = 7 * (int)Interval;
        var week = anchor + (lower - anchor) / step * step;
        var dates = new List<DateOnly>(3);
        while (dates.Count < 3 && week <= DateOnly.MaxValue.DayNumber)
        {
            foreach (var day in days)
            {
                var due = week + day - 1;
                if (due < lower || due > DateOnly.MaxValue.DayNumber) continue;
                dates.Add(DateOnly.FromDayNumber(due));
                if (dates.Count == 3) break;
            }
            week += step;
        }
        return new(summary, dates);
    }

    public TaskDraft ToPayload(bool supportsWeekdays = true, bool supportsCompletionWindows = true)
    {
        var interval = Repeat == "once" ? 1 : Interval;
        if (string.IsNullOrWhiteSpace(Title) || !new[] { "once", "daily", "weekly", "monthly", "yearly" }.Contains(Repeat) ||
            !ValidInterval(interval) || ParseDate(StartDate) is null)
            throw new ArgumentException("Enter a task name, a first due date, and a whole interval from 1 to 365.");
        var weekdays = Repeat == "weekly" ? Weekdays : null;
        if (weekdays is not null && (weekdays.Count == 0 || weekdays.Any(day => day is < 1 or > 7)))
            throw new ArgumentException("Select at least one weekday.");
        if (!supportsWeekdays && weekdays is not null && !MatchesStartWeekday(weekdays, StartDate))
            throw new ArgumentException("This server cannot save the selected weekdays. Reconnect to a compatible server before saving this schedule.");
        if (!supportsWeekdays) weekdays = null;
        var window = CanUseCompletionWindow ? CompletionWindow : null;
        if (window is not null && !supportsCompletionWindows)
            throw new ArgumentException("Update your Tasks server before saving a completion window.");
        return original with { Title = Title.Trim(), Repeat = Repeat, Interval = (int)interval, StartDate = StartDate!, Weekdays = weekdays, CompletionWindow = window };
    }
}
