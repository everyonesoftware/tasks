using System.Text.Json;
using Tasks.Core;
using Xunit;

namespace Tasks.Core.Tests;

public sealed class WeeklyScheduleTests
{
    [Theory]
    [InlineData("2026-11-01", "2026-11-20", "2026-11-30", "2026-12-04")]
    [InlineData("2026-11-21", "2026-11-30", "2026-12-04", "2026-12-14")]
    public void Preview_respects_the_Monday_anchor_start_date_and_edit_floor(string floor, string first, string second, string third)
    {
        var draft = new TaskEditDraft(new("A", "", "Personal", "weekly", 2, "2026-11-18", 0, [5, 1]));
        var preview = draft.PreviewWeek(DateOnly.Parse(floor));
        Assert.Equal("Every 2 weeks on Mon, Fri", preview.Summary);
        Assert.Equal(new[] { first, second, third }, preview.Dates.Select(d => d.ToString("yyyy-MM-dd")));
    }

    [Fact]
    public void Invalid_or_empty_weekly_schedule_has_no_dates()
    {
        var draft = new TaskEditDraft(new("A", "", "Personal", "weekly", 1, "2026-11-15", 0));
        Assert.Single(draft.Weekdays, 7);
        draft.StartDate = "2026-11-16";
        Assert.Single(draft.Weekdays, 1);
        draft.SetWeekday(1, false);
        Assert.Equal("Select at least one weekday.", draft.PreviewWeek(ClientTests.Date).Summary);
        Assert.Empty(draft.PreviewWeek(ClientTests.Date).Dates);
        draft.SetWeekday(3, true);
        draft.Interval = double.NaN;
        Assert.Empty(draft.PreviewWeek(ClientTests.Date).Dates);
    }

    [Theory]
    [InlineData(null, false)]
    [InlineData(null, true)]
    [InlineData(false, false)]
    [InlineData(true, true)]
    [InlineData(true, false)]
    public async Task Weekly_create_and_edit_only_send_weekdays_after_capability_is_advertised(bool? capability, bool create)
    {
        var json = new JsonSerializerOptions(JsonSerializerDefaults.Web);
        var task = TaskCreationTests.Record("a") with { Repeat = "weekly", StartDate = "2026-11-15" };
        string State() => capability.HasValue
            ? JsonSerializer.Serialize(new DayState("2026-11-15", [task], [], [], new(0, 0), capability.Value), json)
            : JsonSerializer.Serialize(new { date = "2026-11-15", tasks = new[] { task }, today = Array.Empty<Occurrence>(), upcoming = Array.Empty<Occurrence>(), progress = new DailyProgress(0, 0) }, json);
        string? sent = null;
        var wire = new ClientTests.Wire { Respond = async (r, ct) =>
        {
            if (r.RequestUri!.AbsolutePath == "/api/auth/login") return ClientTests.Reply(ClientTests.LoginJson);
            if (r.Method == HttpMethod.Get) return ClientTests.Reply(State());
            Assert.Equal(create ? HttpMethod.Post : HttpMethod.Put, r.Method);
            sent = await r.Content!.ReadAsStringAsync(ct);
            var saved = JsonSerializer.Deserialize<TaskDraft>(sent, json)!;
            task = task with { Title = saved.Title, Weekdays = saved.Weekdays };
            return ClientTests.Reply(JsonSerializer.Serialize(task, json));
        } };
        using var client = new TasksClient(new ClientTests.Vault(), wire);
        await client.SignInAsync("https://example.test", "tester", "password", ClientTests.Date);
        var workspace = new TaskWorkspace();
        workspace.Update(client.Session, ClientTests.Date, client.State);
        if (create) workspace.BeginAdd("routines", ClientTests.Date);
        else
        {
            workspace.OpenTask("a", "routines", null);
            Assert.True(workspace.BeginEdit(client.State));
        }
        var draft = workspace.Draft!;
        draft.Repeat = "weekly";
        draft.Title = "Schedule";
        if (capability == true)
        {
            draft.SetWeekday(6, true);
            draft.SetWeekday(1, true);
        }
        Assert.True(await workspace.SaveAsync(client, draft.ToPayload(), ClientTests.Date, () => ClientTests.Date));
        Assert.NotNull(sent);
        using var doc = JsonDocument.Parse(sent);
        Assert.False(doc.RootElement.TryGetProperty("completionWindow", out _));
        Assert.Equal(capability == true, doc.RootElement.TryGetProperty("weekdays", out var days));
        if (capability == true) Assert.Equal(new[] { 1, 6, 7 }, days.EnumerateArray().Select(item => item.GetInt32()));
    }

    [Fact]
    public void An_old_server_can_save_an_implicit_week_but_cannot_discard_a_custom_week()
    {
        var draft = new TaskEditDraft(new("A", "", "Personal", "weekly", 1, "2026-11-15", 0));
        Assert.Null(draft.ToPayload(supportsWeekdays: false).Weekdays);
        draft.SetWeekday(3, true);
        Assert.Throws<ArgumentException>(() => draft.ToPayload(supportsWeekdays: false));
        Assert.Equal(new[] { 3, 7 }, draft.ToPayload().Weekdays);
    }

    [Fact]
    public async Task A_queued_weekday_write_does_not_send_when_a_refresh_retires_server_support()
    {
        var entered = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var release = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var refreshStarted = false;
        var writes = 0;
        var task = TaskCreationTests.Record("a") with { Repeat = "weekly" };
        var wire = new ClientTests.Wire { Respond = async (r, _) =>
        {
            if (r.RequestUri!.AbsolutePath == "/api/auth/login") return ClientTests.Reply(ClientTests.LoginJson);
            if (r.Method == HttpMethod.Put)
            {
                writes++;
                return ClientTests.Reply(JsonSerializer.Serialize(task));
            }
            if (refreshStarted) { entered.TrySetResult(); await release.Task; }
            return ClientTests.Reply(JsonSerializer.Serialize(new DayState("2026-11-15", [task], [], [], new(0, 0), !refreshStarted)));
        } };
        using var client = new TasksClient(new ClientTests.Vault(), wire);
        await client.SignInAsync("https://example.test", "tester", "password", ClientTests.Date);
        var workspace = new TaskWorkspace();
        workspace.Update(client.Session, ClientTests.Date, client.State);
        workspace.OpenTask("a", "routines", null);
        Assert.True(workspace.BeginEdit(client.State));
        var draft = workspace.Draft!;
        draft.SetWeekday(3, true);
        refreshStarted = true;
        var refresh = client.RefreshAsync(ClientTests.Date);
        await entered.Task;
        var save = workspace.SaveAsync(client, draft.ToPayload(), ClientTests.Date, () => ClientTests.Date);
        release.SetResult();
        await refresh;
        await Assert.ThrowsAsync<TasksClientException>(() => save);
        Assert.Equal(0, writes);
        Assert.Same(draft, workspace.Draft);
        Assert.Equal(new[] { 3, 7 }, draft.Weekdays);
    }

    [Fact]
    public void Non_weekly_payload_omits_the_field_and_empty_weekly_selection_cannot_be_saved()
    {
        var draft = new TaskEditDraft(new("A", "", "Personal", "weekly", 1, "2026-11-15", 0));
        draft.SetWeekday(7, false);
        Assert.Equal("Select at least one weekday.", Assert.Throws<ArgumentException>(() => draft.ToPayload()).Message);
        draft.Repeat = "daily";
        var json = JsonSerializer.Serialize(draft.ToPayload(), new JsonSerializerOptions(JsonSerializerDefaults.Web));
        Assert.DoesNotContain("weekdays", json);
    }
}