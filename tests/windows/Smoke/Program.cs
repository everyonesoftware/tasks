using System.Diagnostics;
using System.Net;
using System.Net.Http.Headers;
using System.Text.Json;
using Tasks.Core;

var executable = Environment.GetEnvironmentVariable("TASKS_API_FIXTURE") ?? throw new InvalidOperationException("Set TASKS_API_FIXTURE to the disposable Go fixture executable.");
using var process = Process.Start(new ProcessStartInfo(executable) { RedirectStandardInput = true, RedirectStandardOutput = true, RedirectStandardError = true, UseShellExecute = false }) ?? throw new InvalidOperationException("Fixture failed to start.");
try
{
    var endpoint = await process.StandardOutput.ReadLineAsync().WaitAsync(TimeSpan.FromSeconds(30));
    Check(Uri.TryCreate(endpoint, UriKind.Absolute, out var uri) && uri.Host == "127.0.0.1", "isolated endpoint");
    var vault = new MemoryVault(); var date = new DateOnly(2026, 11, 15);
    using var client = new TasksClient(vault);
    await client.SignInAsync(endpoint!, "windows-fixture", "fixture-password-only", date);
    Check(client.IsConnected && client.State!.Tasks.Count == 0, "login empty account");
    var token = client.Session!.Token;
    var returnedId = await client.AddTaskAsync(new("Native API fixture", "isolated only", "Personal", "once", 1, "2026-11-15", 1), date);
    Check(client.State!.Tasks.Count == 1 && client.Waiting.Single().Title == "Native API fixture" && client.Current is null, "create without implicit focus");
    Check(client.State.Tasks.Single().Id == returnedId, "exact POST identity returned by client");
    await client.RefreshAsync(date); Check(client.State!.Today.Count == 1, "refresh");
    var occurrence = client.Waiting.Single();
    await client.CompleteAsync(occurrence, date); Check(client.State!.Progress.Completed == 1 && client.Current is null, "complete");
    await client.UndoAsync(client.State!.Today.Single(), date); Check(client.State!.Progress.Completed == 0 && client.Waiting.Count == 1 && client.Current is null, "undo without implicit focus");
    using (var restored = new TasksClient(vault))
    { Check(await restored.RestoreAsync(date) && restored.State!.Tasks.Count == 1, "restore real bearer session"); }
    using (var other = new TasksClient(new MemoryVault()))
    { await other.SignInAsync(endpoint!, "other-fixture", "fixture-password-only", date); Check(other.State!.Tasks.Count == 0, "second user isolation"); await other.SignOutAsync(); }
    var taskId = client.State!.Tasks[0].Id;
    var edit = new TaskDraft("Edited native task", "changed notes", "Work", "weekly", 2, "2026-11-15", 2);
    await client.EditTaskAsync(taskId, edit, date);
    using (var readback = new TasksClient(vault))
    {
        Check(await readback.RestoreAsync(date), "edit independent restore");
        var task = readback.State!.Tasks.Single();
        Check(task.Title == edit.Title && task.Notes == edit.Notes && task.Category == edit.Category && task.Repeat == edit.Repeat && task.Interval == edit.Interval && task.StartDate == edit.StartDate && task.Priority == edit.Priority, "edit all fields server readback");
    }
    var workspace = new TaskWorkspace();
    workspace.Update(client.Session, date, client.State);
    var currentBeforeDetails = client.Current;
    workspace.OpenTask(taskId, "routines", client.Waiting.Single().OccurrenceId);
    Check(client.Current == currentBeforeDetails && workspace.Origin == "routines", "details never select a task");
    Check(workspace.BeginEdit(client.State), "dedicated edit from real task");
    workspace.Draft!.Title = "Cancelled draft";
    workspace.CancelEdit();
    Check(workspace.ResolveTask(client.State)!.Title == edit.Title && workspace.Mode == "details", "cancel leaves authoritative details unchanged");
    Check(workspace.BeginEdit(client.State), "reopen dedicated edit");
    const string canonicalTitle = "Simplified workspace edit";
    workspace.Draft!.Title = canonicalTitle + "\u001C";
    workspace.Draft.Repeat = "yearly";
    workspace.Draft.Interval = 2;
    var simplified = workspace.Draft.ToPayload();
    Check(simplified.Title == canonicalTitle + "\u001C", "Windows sends the trailing separator for server title normalization");
    Check(simplified.Notes == edit.Notes && simplified.Category == edit.Category && simplified.Priority == edit.Priority, "hidden fields preserved by simplified editor");
    var concurrentEdit = edit with { Notes = "Other-client updated notes", Category = "Health", Priority = 0 };
    using (var concurrent = new TasksClient(vault))
    {
        Check(await concurrent.RestoreAsync(date), "hidden-field other-client restore");
        await concurrent.EditTaskAsync(taskId, concurrentEdit, date);
    }
    await client.RefreshAsync(date);
    workspace.Update(client.Session, date, client.State);
    var saved = await workspace.SaveAsync(client, simplified, date, () => date);
    Check(workspace.ResolveTask(client.State)!.Title == canonicalTitle, "real server canonicalizes the submitted title in state");
    Check(saved && workspace.Mode == "details", "canonical title readback confirms save and returns to dedicated details");
    using (var readback = new TasksClient(vault))
    {
        Check(await readback.RestoreAsync(date), "simplified edit independent restore");
        var task = readback.State!.Tasks.Single();
        Check(task.Title == canonicalTitle && task.Notes == concurrentEdit.Notes && task.Category == concurrentEdit.Category && task.Priority == concurrentEdit.Priority && task.Repeat == "yearly" && task.Interval == 2 && task.StartDate == edit.StartDate, "simplified edit preserves other-client hidden updates and schedule server readback");
    }
    Check(workspace.Back() == "routines", "back retains real originating list");
    await client.CompleteAsync(client.Waiting.Single(), date);
    await client.ArchiveTaskAsync(taskId, date);
    using (var readback = new TasksClient(vault))
    {
        Check(await readback.RestoreAsync(date) && readback.State!.Tasks.Count == 0 && readback.State.Today.Count == 0, "archive independent server readback");
    }
    using (var exportHttp = new HttpClient(new HttpClientHandler { AllowAutoRedirect = false, UseCookies = false }))
    {
        using var exportRequest = new HttpRequestMessage(HttpMethod.Get, endpoint + "/api/export");
        exportRequest.Headers.Authorization = new AuthenticationHeaderValue("Bearer", token);
        using var exportResponse = await exportHttp.SendAsync(exportRequest);
        exportResponse.EnsureSuccessStatusCode();
        using var export = System.Text.Json.JsonDocument.Parse(await exportResponse.Content.ReadAsStringAsync());
        Check(export.RootElement.GetProperty("tasks")[0].GetProperty("archived").GetInt32() == 1 && export.RootElement.GetProperty("completions").GetArrayLength() == 1, "archive retains history on server");
    }
    using (var concurrent = new TasksClient(vault))
    {
        Check(await concurrent.RestoreAsync(date), "concurrent client restore");
        using var wire = new CreationReadbackWire(async () => await concurrent.AddTaskAsync(new("Unrelated concurrent task", "", "Personal", "once", 1, "2026-11-15", 0), date));
        using var creating = new TasksClient(vault, wire);
        Check(await creating.RestoreAsync(date), "creating client restore");
        var creation = new TaskWorkspace();
        creation.Update(creating.Session, date, creating.State);
        creation.BeginAdd("routines", date);
        creation.Draft!.Title = "Exact workspace creation";
        var payload = creation.Draft.ToPayload();
        var confirmed = false;
        try { confirmed = await creation.SaveAsync(creating, payload, date, () => date); }
        catch (TasksClientException) { }
        Check(!confirmed, "failed readback never confirms creation");
        Check(wire.Posts == 1 && wire.CreatedId is not null, "fault fixture observed actual POST response");
        Check(!creating.IsConnected && creation.Mode == "edit", "failed readback disconnects and retains editor");
        Check(creation.Draft?.AcknowledgedCreationId == wire.CreatedId, "real POST acknowledgment retained before failed readback");
        await creating.RefreshAsync(date);
        creation.Update(creating.Session, date, creating.State);
        Check(await creation.SaveAsync(creating, payload, date, () => date) && creation.TaskId == wire.CreatedId && creation.ResolveTask(creating.State)?.Title == payload.Title,
            "reconnect reconciles exact POST identity despite concurrent creation");
        Check(wire.Posts == 1 && creating.State!.Tasks.Count == 2, "retry does not duplicate real server task");
        foreach (var task in creating.State!.Tasks.ToArray()) await creating.ArchiveTaskAsync(task.Id, date);
    }
    var firstWeekly = new DateOnly(2026, 11, 20);
    await client.RefreshAsync(firstWeekly);
    Check(client.State!.SupportsWeekdays, "real server advertises weekday editing");
    var weekly = new TaskWorkspace();
    weekly.Update(client.Session, firstWeekly, client.State);
    weekly.BeginAdd("routines", new DateOnly(2026, 11, 18));
    var weeklyDraft = weekly.Draft!;
    weeklyDraft.Title = "Explicit weekly fixture";
    weeklyDraft.Repeat = "weekly";
    weeklyDraft.Interval = 2;
    weeklyDraft.SetWeekday(3, false);
    weeklyDraft.SetWeekday(5, true);
    weeklyDraft.SetWeekday(1, true);
    Check(await weekly.SaveAsync(client, weeklyDraft.ToPayload(), firstWeekly, () => firstWeekly), "real weekday create confirms dedicated details");
    var weeklyId = weekly.TaskId!;
    using (var reader = new TasksClient(vault))
    {
        Check(await reader.RestoreAsync(firstWeekly), "independent weekly restore");
        Check(reader.State!.Tasks.Single().Weekdays?.SequenceEqual(new[] { 1, 5 }) == true, "ordered weekly create readback");
        Check(reader.State.Today.Single().TaskId == weeklyId, "Friday in the anchor week is due");
        await reader.RefreshAsync(firstWeekly.AddDays(3));
        Check(reader.State!.Today.Single() is { DueDate: "2026-11-20", Overdue: true } &&
            reader.State.Upcoming.Single().DueDate == "2026-11-30", "inactive week keeps the unfinished Friday overdue and skips upcoming to the next active Monday");
    }
    Check(weekly.BeginEdit(client.State), "real weekly reopen");
    weekly.Draft!.SetWeekday(5, false);
    weekly.Draft.SetWeekday(7, true);
    Check(await weekly.SaveAsync(client, weekly.Draft.ToPayload(), firstWeekly, () => firstWeekly), "real weekday edit confirms dedicated details");
    Check(client.State!.Tasks.Single().Weekdays?.SequenceEqual(new[] { 1, 7 }) == true && client.State.Today.Count == 0 &&
        client.State.Upcoming.Single().DueDate == "2026-11-22", "weekly edit replaces due weekdays");
    await client.ArchiveTaskAsync(weeklyId, firstWeekly);
    Check(client.State!.SupportsCompletionWindows, "real server advertises completion windows");
    var windowId = await client.AddTaskAsync(new("Weekly window", "", "Personal", "weekly", 1, "2026-11-15", 0, CompletionWindow: true), firstWeekly);
    var monthlyId = await client.AddTaskAsync(new("Monthly window", "", "Personal", "monthly", 1, "2026-11-01", 2, CompletionWindow: true), firstWeekly);
    using (var reader = new TasksClient(vault))
    {
        Check(await reader.RestoreAsync(firstWeekly), "independent window restore");
        Check(reader.State!.Tasks.Single(t => t.Id == windowId).CompletionWindow, "window mode persisted");
        Check(reader.Waiting[0] is { DueDate: "2026-11-15", Deadline: "2026-11-22", Overdue: false } && reader.Waiting[0].TaskId == windowId &&
            reader.Waiting[1].TaskId == monthlyId && reader.Current is null, "reset deadline ranks before older opening and higher priority");
        reader.Select(reader.Waiting[0].OccurrenceId);
        Check(reader.Current?.TaskId == windowId && reader.Waiting[0].TaskId == windowId, "explicit focus does not remove or reorder the row");
        await reader.CompleteAsync(reader.Waiting[0], firstWeekly);
        await reader.RefreshAsync(firstWeekly.AddDays(1));
        Check(reader.Waiting.Single().TaskId == monthlyId && reader.Current is null, "done window stays off the list until reset and clears focus");
        await reader.RefreshAsync(firstWeekly.AddDays(2));
        Check(reader.Waiting[0] is { DueDate: "2026-11-22", Deadline: "2026-11-29", Completed: false } && reader.Waiting[0].TaskId == windowId, "reset opens the next window");
    }
    await client.SignOutAsync(); Check(client.State is null && client.Session is null && vault.Saved is null, "logout local clearing");
    using var http = new HttpClient(new HttpClientHandler { AllowAutoRedirect = false, UseCookies = false });
    using var request = new HttpRequestMessage(HttpMethod.Get, endpoint + "/api/state?date=2026-11-15");
    request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", token);
    using var response = await http.SendAsync(request); Check(response.StatusCode == HttpStatusCode.Unauthorized, "logout real remote revocation readback");
    Console.WriteLine("PASS: real API login/create/exact-POST-identity/refresh/complete/undo/restore/isolation/edit-all-fields/dedicated-workspace-cancel-save/hidden-field-preservation/archive/history/acknowledged-create-failed-readback/concurrent-create/reconnect-no-duplicate/weekly-create-edit-readback/completion-window-deadline-reset/logout/revocation; disposable DB only. Native WinUI rendering is not exercised.");
}
finally
{
    process.StandardInput.Close();
    try { await process.WaitForExitAsync().WaitAsync(TimeSpan.FromSeconds(10)); }
    catch (TimeoutException) { process.Kill(entireProcessTree: true); await process.WaitForExitAsync(); }
}
static void Check(bool result, string name) { if (!result) throw new InvalidOperationException("Smoke failed: " + name); }
sealed class CreationReadbackWire(Func<Task> concurrentCreate) : DelegatingHandler(new HttpClientHandler { AllowAutoRedirect = false, UseCookies = false })
{
    public int Posts;
    public string? CreatedId;
    private bool failRead;
    protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken ct)
    {
        if (request.Method == HttpMethod.Get && request.RequestUri!.AbsolutePath == "/api/state" && failRead)
        {
            failRead = false;
            throw new IOException("disposable fixture readback interruption");
        }
        var response = await base.SendAsync(request, ct);
        if (request.Method == HttpMethod.Post && request.RequestUri!.AbsolutePath == "/api/tasks" && response.IsSuccessStatusCode)
        {
            Posts++;
            // Buffer without consuming/disposal of the stream the real client must read.
            CreatedId = JsonSerializer.Deserialize<TaskItem>(await response.Content.ReadAsStringAsync(ct), new JsonSerializerOptions(JsonSerializerDefaults.Web))!.Id;
            await concurrentCreate();
            failRead = true;
        }
        return response;
    }
}
sealed class MemoryVault : ISessionVault
{
    public SessionProfile? Saved;
    public Task<SessionProfile?> LoadAsync(CancellationToken cancellationToken = default) => Task.FromResult(Saved);
    public Task SaveAsync(SessionProfile profile, CancellationToken cancellationToken = default) { Saved = profile; return Task.CompletedTask; }
    public Task ClearAsync(CancellationToken cancellationToken = default) { Saved = null; return Task.CompletedTask; }
}
