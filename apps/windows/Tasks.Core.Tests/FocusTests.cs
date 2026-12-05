using System.Text.Json;
using Tasks.Core;
using Xunit;
namespace Tasks.Core.Tests;
public class FocusTests
{
    internal static Occurrence Item(string id, bool completed = false) => new(id + "@2026-11-15", id, id, "", "Personal", "once", 1, 0, "2026-11-15", completed, false, null);
    internal static string Payload(params Occurrence[] items) => JsonSerializer.Serialize(new DayState("2026-11-15", [], items, [], new(items.Count(i => i.Completed), items.Length)), new JsonSerializerOptions(JsonSerializerDefaults.Web));
    [Fact] public void EditingRoundTripsWindowModeWithoutChangingTheOpeningDate()
    {
        var json = new JsonSerializerOptions(JsonSerializerDefaults.Web);
        var original = JsonSerializer.Deserialize<TaskDraft>("""{"title":"Monthly","notes":"","category":"Personal","repeat":"monthly","interval":1,"startDate":"2026-01-31","priority":0,"completionWindow":true}""", json)!;
        var payload = new TaskEditDraft(original).ToPayload();
        using var wire = JsonDocument.Parse(JsonSerializer.Serialize(payload, json));
        Assert.True(wire.RootElement.TryGetProperty("completionWindow", out var mode) && mode.GetBoolean());
        Assert.Equal("2026-01-31", wire.RootElement.GetProperty("startDate").GetString());
    }
    [Fact] public async Task RefreshFollowsServerDeadlineOrderUntilFocusIsOverridden()
    {
        var items = new[] { Item("a"), Item("b"), Item("c") };
        var h = new ClientTests.Wire { Respond = (r, _) => Task.FromResult(ClientTests.Reply(r.RequestUri!.AbsolutePath == "/api/auth/login" ? ClientTests.LoginJson : Payload(items))) };
        using var c = new TasksClient(new ClientTests.Vault(), h);
        await c.SignInAsync("https://example.test", "u", "password", ClientTests.Date);
        items = [items[1], items[2], items[0]];
        await c.RefreshAsync(ClientTests.Date);
        Assert.Equal("b", c.Current!.TaskId);
        Assert.Equal(new[] { "c", "a" }, c.Waiting.Select(o => o.TaskId));
    }
    [Fact] public async Task Focus_select_rotation_and_refresh_preserve_only_in_memory_order()
    {
        var h = new ClientTests.Wire { Respond = (r, _) => Task.FromResult(ClientTests.Reply(r.RequestUri!.AbsolutePath == "/api/auth/login" ? ClientTests.LoginJson : Payload(Item("a"), Item("b"), Item("c"), Item("done", true)))) };
        using var c = new TasksClient(new ClientTests.Vault(), h); await c.SignInAsync("https://example.test", "u", "password", ClientTests.Date);
        Assert.Equal("a", c.Current!.TaskId); Assert.Equal(new[] { "b", "c" }, c.Waiting.Select(o => o.TaskId));
        c.NotNow(); Assert.Equal("b", c.Current!.TaskId); c.Select("c@2026-11-15"); Assert.Equal("c", c.Current!.TaskId);
        c.Select("unknown"); Assert.Equal("c", c.Current!.TaskId);
        await c.RefreshAsync(ClientTests.Date); Assert.Equal("c", c.Current!.TaskId);
        c.NotNow(); Assert.Equal("b", c.Current!.TaskId);
    }
}
