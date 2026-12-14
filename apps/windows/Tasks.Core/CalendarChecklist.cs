using System.Globalization;

namespace Tasks.Core;

public enum DueGroup { Overdue, Today, Soon, Later }

public sealed record ChecklistGroup(DueGroup Kind, IReadOnlyList<Occurrence> Items)
{
    public int Total => Items.Count;
    public int Completed => Items.Count(item => item.Completed);
    public bool IsPaced => Kind is DueGroup.Today or DueGroup.Soon or DueGroup.Later;
}

public static class CalendarChecklist
{
    private const int SoonDays = 7;

    public static DateOnly? EffectiveDue(Occurrence item) => EffectiveDue(item, false);

    public static DateOnly? EffectiveDue(Occurrence item, bool completionWindow) => item.Deadline is { } reset
        ? TaskEditDraft.ParseDate(reset) is { } end && end > DateOnly.MinValue ? end.AddDays(-1) : null
        : completionWindow ? null : TaskEditDraft.ParseDate(item.DueDate);

    private static bool IsOpen(Occurrence item, DateOnly date) =>
        TaskEditDraft.ParseDate(item.DueDate) is { } start && start <= date &&
        (item.Deadline is null || TaskEditDraft.ParseDate(item.Deadline) is { } reset && date < reset);

    public static DueGroup? Classify(DateOnly date, DateOnly? due, bool window, bool completed) =>
        (due?.DayNumber - date.DayNumber) switch
        {
            0 => DueGroup.Today,
            >= 1 and <= SoonDays => DueGroup.Soon,
            > SoonDays => DueGroup.Later,
            < 0 when !window && !completed => DueGroup.Overdue,
            null when window => DueGroup.Later, // An open-ended window stays actionable, but has no pace deadline.
            _ => null
        };

    public static IReadOnlyList<ChecklistGroup> Groups(DayState state, DateOnly date)
    {
        var windowIds = state.Tasks.Where(task => task.CompletionWindow).Select(task => task.Id).ToHashSet();
        return (state.Calendar ?? state.Today).Where(item => IsOpen(item, date))
            .Select(item =>
            {
                var window = item.Deadline is not null || windowIds.Contains(item.TaskId);
                var due = EffectiveDue(item, window);
                var group = state.Calendar is null && !window
                    ? item.Overdue ? DueGroup.Overdue : DueGroup.Today
                    : Classify(date, due, window, item.Completed);
                return (Item: item, Group: group, Due: due);
            })
            // A known reset and IsOpen prove that a legacy window belongs to the current cohort.
            .Where(entry => entry.Group is not null && (state.Calendar is not null || !entry.Item.Completed ||
                entry.Group == DueGroup.Today || entry.Item.Deadline is not null))
            .GroupBy(entry => entry.Group!.Value).OrderBy(group => group.Key)
            .Select(group => new ChecklistGroup(group.Key, group.OrderBy(entry => entry.Due is null)
                .ThenBy(entry => entry.Due).Select(entry => entry.Item).ToArray())).ToArray();
    }

    public static string FormatDate(DateOnly date) => date.ToString("MMM d", CultureInfo.InvariantCulture);

    public static string FormatDue(string snapshotDate, DateOnly due)
    {
        var date = FormatDate(due);
        if (TaskEditDraft.ParseDate(snapshotDate) is not { } today) return "Due " + date;
        var offset = due.DayNumber - today.DayNumber;
        if (offset == 0) return "Due today - " + date;
        var days = Math.Abs(offset);
        var distance = days.ToString(CultureInfo.InvariantCulture) + (days == 1 ? " day" : " days");
        return (offset > 0 ? $"Due in {distance}" : $"Due {distance} ago") + " - " + date;
    }

    public static string Heading(DueGroup group, DateOnly date)
    {
        static string Range(DateOnly first, DateOnly last) => FormatDate(first) + "–" +
            (first.Month == last.Month ? last.Day.ToString(CultureInfo.InvariantCulture) : FormatDate(last));
        DateOnly Later(int days) => DateOnly.FromDayNumber(Math.Min(DateOnly.MaxValue.DayNumber, date.DayNumber + days));
        return group switch
        {
            DueGroup.Today => "Today: " + FormatDate(date),
            DueGroup.Soon => "Soon: " + Range(Later(1), Later(SoonDays)),
            DueGroup.Later => "Later: " + FormatDate(Later(SoonDays + 1)) + " onward",
            _ => "Overdue"
        };
    }
}

public readonly record struct DeadlinePace(long Rate, TimeSpan Wait)
{
    public static DeadlinePace At(DateTimeOffset now, TimeZoneInfo zone, IEnumerable<DateOnly> deadlines, bool hourly)
    {
        var date = DateOnly.FromDateTime(TimeZoneInfo.ConvertTime(now, zone).DateTime);
        long Remaining(DateOnly due)
        {
            if (due == DateOnly.MaxValue) return Math.Max(1, (long)(DateTimeOffset.MaxValue - now).TotalMilliseconds);
            var midnight = due.AddDays(1).ToDateTime(TimeOnly.MinValue);
            // An offset change can skip local midnight; use the first valid local time.
            while (zone.IsInvalidTime(midnight)) midnight = midnight.AddMinutes(1);
            var offset = zone.IsAmbiguousTime(midnight) ? zone.GetAmbiguousTimeOffsets(midnight).Max() : zone.GetUtcOffset(midnight);
            return Math.Max(1, (long)(new DateTimeOffset(midnight, offset) - now).TotalMilliseconds);
        }
        var unit = hourly ? 3_600_000L : 86_400_000L;
        var targets = deadlines.Order().Select((due, index) => (Work: (index + 1L) * unit, Time: Remaining(due))).ToArray();
        var rate = targets.Length == 0 ? 0 : targets.Max(target => (target.Work - 1) / target.Time + 1);
        var wait = Remaining(date);
        foreach (var target in targets) wait = Math.Min(wait, target.Time - (target.Work - 1) / rate);
        return new(rate, TimeSpan.FromMilliseconds(wait));
    }
}
