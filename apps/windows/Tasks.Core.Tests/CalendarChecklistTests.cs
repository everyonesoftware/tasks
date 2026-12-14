using System.Text.Json;
using Tasks.Core;
using Xunit;

namespace Tasks.Core.Tests;

public class CalendarChecklistTests
{
    private static readonly DateOnly Day = new(2026, 11, 15);
    private static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web);
    private static DayState State(string? calendar, Occurrence old) => JsonSerializer.Deserialize<DayState>(
        "{\"date\":\"2026-11-15\",\"tasks\":[],\"upcoming\":[],\"progress\":{\"completed\":1,\"total\":1},\"today\":" +
        JsonSerializer.Serialize(new[] { old }, Json) + (calendar is null ? "" : ",\"calendar\":" + calendar) + "}", Json)!;

    [Theory]
    [InlineData("2026-12-13", 2026, 12, 13, "Due today - Dec 13")]
    [InlineData("2026-12-12", 2026, 12, 13, "Due in 1 day - Dec 13")]
    [InlineData("2026-12-10", 2026, 12, 13, "Due in 3 days - Dec 13")]
    [InlineData("2026-12-14", 2026, 12, 13, "Due 1 day ago - Dec 13")]
    [InlineData("2026-12-16", 2026, 12, 13, "Due 3 days ago - Dec 13")]
    [InlineData("2026-12-31", 2027, 1, 1, "Due in 1 day - Jan 1")]
    public void Due_subtitles_count_calendar_days_from_the_snapshot_date(string snapshotDate, int year, int month, int day, string expected)
    {
        Assert.Equal(expected, CalendarChecklist.FormatDue(snapshotDate, new(year, month, day)));
    }

    [Theory]
    [InlineData(null)]
    [InlineData("[]")]
    public void Prior_recurring_completion_without_a_return_destination_is_locked(string? calendar)
    {
        var old = FocusTests.Item("prior", true) with { Repeat = "daily", DueDate = "2026-11-14" };
        Assert.False(TaskActions.CanUndo(State(calendar, old), old, Day));
    }

    [Fact]
    public void Calendar_must_contain_the_exact_live_occurrence_for_undo()
    {
        var item = FocusTests.Item("today", true) with { Repeat = "daily" };
        Assert.False(TaskActions.CanUndo(State("[]", item), item, Day));
        Assert.True(TaskActions.CanUndo(State(JsonSerializer.Serialize(new[] { item }, Json), item), item, Day));
    }

    [Fact]
    public void Calendar_groups_only_started_cycles_by_inclusive_finish_date_and_keeps_progress_denominator()
    {
        string On(int offset) => Day.AddDays(offset).ToString("yyyy-MM-dd");
        Occurrence At(string title, int start, int? due, bool done = false) => FocusTests.Item(title, done) with
        {
            DueDate = On(start), Deadline = due is { } finish ? On(finish + 1) : null,
            Overdue = due is null && start < 0
        };
        var overdue = At("Overdue", -40, null);
        var today = At("Today", 0, null);
        var done = At("Done", -24, 0, true);
        var soon1 = At("Soon 1", -1, 1);
        var soon7 = At("Soon 7", -1, 7);
        var later8 = At("Later 8", -1, 8);
        var later30 = At("Later 30", -1, 30);
        var distant = At("Distant", -1, 365);
        var expired = At("Expired", -1, -1);
        var future = At("Not yet", 1, 3);
        var unknown = At("Final window", -1, null) with { Overdue = false };
        var task = new TaskItem(unknown.TaskId, unknown.Title, "", "Personal", "yearly", 1, On(-1), 0, "", CompletionWindow: true);
        var state = new DayState(On(0), [task], [overdue, today, soon1, soon7, later8, later30, distant, unknown], [future], new(0, 8),
            Calendar: [future, later30, soon7, done, distant, today, overdue, expired, later8, unknown, soon1]);
        var groups = CalendarChecklist.Groups(state, Day);
        Assert.Equal(new[] { DueGroup.Overdue, DueGroup.Today, DueGroup.Soon, DueGroup.Later }, groups.Select(group => group.Kind));
        Assert.Equal(new[] { overdue }, groups[0].Items);
        Assert.Equal(new[] { done, today }, groups[1].Items);
        Assert.Equal((1, 2), (groups[1].Completed, groups[1].Total));
        Assert.Equal(new[] { soon1, soon7 }, groups[2].Items);
        Assert.Equal(new[] { later8, later30, distant, unknown }, groups[3].Items);
        Assert.Equal("Soon: Nov 16–22", CalendarChecklist.Heading(DueGroup.Soon, Day));
        Assert.Equal("Later: Nov 23 onward", CalendarChecklist.Heading(DueGroup.Later, Day));
        Assert.Empty(CalendarChecklist.Groups(state with { Calendar = [] }, Day));
        var legacy = CalendarChecklist.Groups(state with { Calendar = null }, Day);
        Assert.Equal(groups.Select(group => group.Kind), legacy.Select(group => group.Kind));
        Assert.Equal(groups[2].Items, legacy[2].Items);
        Assert.Equal(groups[3].Items, legacy[3].Items);
    }

    [Fact]
    public void Legacy_today_keeps_a_completed_window_in_its_dated_group_until_reset()
    {
        var current = FocusTests.Item("started", true) with { DueDate = "2026-11-14", Deadline = "2026-11-19" };
        var state = State(null, current);
        var group = Assert.Single(CalendarChecklist.Groups(state, Day));
        Assert.Equal(DueGroup.Soon, group.Kind);
        Assert.Equal((1, 1), (group.Completed, group.Total));
        Assert.Empty(CalendarChecklist.Groups(state, Day.AddDays(4)));
    }

    [Fact]
    public void Pace_uses_peak_cumulative_deadline_and_reschedules_only_for_a_new_rounded_rate_or_midnight()
    {
        var now = new DateTimeOffset(2026, 11, 15, 22, 30, 0, TimeSpan.Zero);
        var hourly = DeadlinePace.At(now, TimeZoneInfo.Utc, [Day, Day], hourly: true);
        Assert.Equal(2, hourly.Rate);
        Assert.Equal(TimeSpan.FromMilliseconds(1_800_001), hourly.Wait);
        var daily = DeadlinePace.At(now, TimeZoneInfo.Utc, [Day.AddDays(7), Day.AddDays(1), Day.AddDays(1)], hourly: false);
        Assert.Equal(2, daily.Rate);
        Assert.Equal(TimeSpan.FromMinutes(90), daily.Wait);
    }

    [Theory]
    [InlineData(3, 8, -5, 23)]
    [InlineData(11, 1, -4, 25)]
    public void Pace_uses_real_time_to_the_next_zoned_midnight(int month, int day, int offset, int hours)
    {
        var start = new DateTimeOffset(2026, month, day, 0, 0, 0, TimeSpan.FromHours(offset));
        var zone = TimeZoneInfo.FindSystemTimeZoneById("America/New_York");
        Assert.Equal(TimeSpan.FromHours(hours), DeadlinePace.At(start, zone, [], hourly: true).Wait);
    }

    [Fact]
    public void Timeline_uses_anchored_monthly_and_weekly_occurrences_and_reports_placement()
    {
        var monthly = new TaskEditDraft(new("A", "hidden note", "Work", "monthly", 1, "2026-01-31", 2, CompletionWindow: true));
        var day = new DateOnly(2026, 3, 29);
        var april = new DateOnly(2026, 4, 28);
        Assert.Equal(new(new(2026, 2, 28), new(2026, 3, 30), new(2026, 3, 31), true, DueGroup.Soon), monthly.PreviewTimeline(day));
        Assert.Equal(DueGroup.Soon, monthly.PreviewTimeline(day.AddDays(-6))!.Placement);
        Assert.Equal(DueGroup.Later, monthly.PreviewTimeline(day.AddDays(-7))!.Placement);
        Assert.Equal(new DateOnly(2026, 4, 30), monthly.PreviewTimeline(april)!.Next);
        monthly.CompletionWindow = false;
        Assert.True(monthly.HasChanges);
        Assert.Equal(DueGroup.Overdue, monthly.PreviewTimeline(day)!.Placement);
        Assert.Equal("hidden note", monthly.ToPayload().Notes);
        var weekly = new TaskEditDraft(new("Weekly", "", "Work", "weekly", 2, "2026-11-18", 0, [1, 5]));
        Assert.Null(weekly.PreviewTimeline(Day)!.Placement);
        Assert.Equal(new DateOnly(2026, 11, 20), weekly.PreviewTimeline(Day)!.Opens);
        Assert.Equal(new DateOnly(2026, 11, 30), weekly.PreviewTimeline(Day)!.Next);
        weekly.CompletionWindow = false; // Equivalent to omitted in the visible editor.
        Assert.False(weekly.HasChanges);
    }

    [Fact]
    public async Task Client_rechecks_yearly_window_capability_inside_the_write_gate()
    {
        var state = new DayState("2026-11-15", [], [], [], new(0, 0), SupportsCompletionWindows: true);
        var wire = new ClientTests.Wire { Respond = (request, _) => Task.FromResult(ClientTests.Reply(
            request.RequestUri!.AbsolutePath == "/api/auth/login" ? ClientTests.LoginJson : JsonSerializer.Serialize(state, Json))) };
        using var client = new TasksClient(new ClientTests.Vault(), wire);
        await client.SignInAsync("https://example.test", "fixture", "fixture-password", Day);
        var draft = new TaskEditDraft(new("A", "", "Work", "yearly", 1, state.Date, 2, CompletionWindow: true));
        var payload = draft.ToPayload(supportsYearlyCompletionWindows: true);
        await Assert.ThrowsAsync<TasksClientException>(() => client.AddTaskAsync(payload, Day));
        Assert.DoesNotContain("/api/tasks", wire.Paths);
    }

    [Fact]
    public void Routines_details_keep_completed_current_window_when_only_calendar_contains_it()
    {
        var task = new TaskItem("a", "Window", "", "Personal", "monthly", 1, "2026-11-01", 0, "", CompletionWindow: true);
        var item = FocusTests.Item(task.Id, true) with { Repeat = task.Repeat, DueDate = task.StartDate, Deadline = "2026-12-01" };
        var next = item with { OccurrenceId = "next", DueDate = "2026-12-01", Completed = false };
        var state = new DayState("2026-11-15", [task], [], [next], new(0, 0), Calendar: [item]);
        var workspace = new TaskWorkspace();
        workspace.Update(new("https://example.test", "test", "fixture-token", DateTimeOffset.MaxValue), Day, state);
        workspace.OpenTask(task.Id, "routines", item.OccurrenceId);
        Assert.Equal(item, workspace.ResolveOccurrence(state));
        Assert.False(TaskActions.CanUndo(state, item, Day));
    }
}
