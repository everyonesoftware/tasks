using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text.Json;
namespace Tasks.Core;
public sealed class TasksClient : IDisposable
{
    private readonly ISessionVault vault;
    private readonly HttpClient http;
    private readonly SemaphoreSlim gate = new(1, 1);
    private bool disposed;
    private bool deletionPending;
    private SessionProfile? pendingRevocation;
    private void EnsureAvailable()
    {
        if (disposed || deletionPending) throw new TasksClientException();
    }
    private static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web) { RespectRequiredConstructorParameters = true, RespectNullableAnnotations = true };
    public TasksClient(ISessionVault vault, HttpMessageHandler? handler = null)
    {
        this.vault = vault;
        http = new HttpClient(handler ?? new HttpClientHandler { AllowAutoRedirect = false, UseCookies = false }, disposeHandler: handler is null);
    }
    private static string ValidateEndpoint(string endpoint)
    {
        if (string.IsNullOrWhiteSpace(endpoint) || endpoint.Any(c => char.IsControl(c) || char.IsWhiteSpace(c)) || endpoint.Contains('\\') ||
            !Uri.TryCreate(endpoint, UriKind.Absolute, out var uri) || !uri.IsWellFormedOriginalString() || !string.IsNullOrEmpty(uri.UserInfo) ||
            uri.Host.Length == 0 || uri.Port is < 1 or > 65535 || !string.IsNullOrEmpty(uri.Query) || !string.IsNullOrEmpty(uri.Fragment) ||
            !System.Text.RegularExpressions.Regex.IsMatch(endpoint, @"\Ahttps?://[^/?#]+/?\z", System.Text.RegularExpressions.RegexOptions.IgnoreCase) ||
            (uri.Scheme != "https" && !(uri.Scheme == "http" && System.Text.RegularExpressions.Regex.IsMatch(endpoint, @"\Ahttp://(?:localhost|127\.0\.0\.1|\[::1\])(?::[0-9]+)?/?\z", System.Text.RegularExpressions.RegexOptions.IgnoreCase))))
            throw new TasksClientException();
        return uri.GetLeftPart(UriPartial.Authority);
    }
    private static bool ValidToken(string token) => !string.IsNullOrEmpty(token) && token.Length <= 256 && token.All(c => char.IsAsciiLetterOrDigit(c) || c is '-' or '_' or '.' or '~' or '+' or '/' or '=');
    private sealed record LoginResponse(string Token, string Username, DateTimeOffset ExpiresAt);
    private async Task<T> Request<T>(SessionProfile profile, HttpMethod method, string path, object? body, CancellationToken ct, bool authenticated = true)
    {
        using var request = new HttpRequestMessage(method, profile.Endpoint.TrimEnd('/') + path);
        if (authenticated) request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", profile.Token);
        if (body != null) request.Content = new ByteArrayContent(JsonSerializer.SerializeToUtf8Bytes(body, Json)) { Headers = { ContentType = new MediaTypeHeaderValue("application/json") } };
        using var response = await http.SendAsync(request, ct).ConfigureAwait(false);
        if (response.StatusCode == System.Net.HttpStatusCode.Unauthorized) throw new TasksClientException(true);
        response.EnsureSuccessStatusCode();
        return (await response.Content.ReadFromJsonAsync<T>(Json, ct).ConfigureAwait(false))!;
    }
    private async Task<DayState> ReadState(SessionProfile profile, DateOnly date, CancellationToken ct)
    {
        var state = await Request<DayState>(profile, HttpMethod.Get, "/api/state?date=" + date.ToString("yyyy-MM-dd", System.Globalization.CultureInfo.InvariantCulture), null, ct).ConfigureAwait(false);
        return ValidateState(state, date);
    }
    private static DayState ValidateState(DayState state, DateOnly date)
    {
        if (state is null || state.Date != date.ToString("yyyy-MM-dd", System.Globalization.CultureInfo.InvariantCulture) || state.Tasks is null || state.Today is null || state.Upcoming is null || state.Progress is null || state.Tasks.Any(t => t is null) || state.Today.Concat(state.Upcoming).Concat(state.Calendar ?? []).Any(o => o is null)) throw new TasksClientException();
        return state;
    }
    private async Task Revoke(SessionProfile profile, CancellationToken ct)
    {
        using var r = new HttpRequestMessage(HttpMethod.Post, profile.Endpoint + "/api/auth/logout");
        r.Headers.Authorization = new AuthenticationHeaderValue("Bearer", profile.Token);
        using var response = await http.SendAsync(r, ct).ConfigureAwait(false);
        response.EnsureSuccessStatusCode();
    }
    public SessionProfile? Session { get; private set; }
    public bool NeedsSignOutRetry => deletionPending;
    private readonly object focusLock = new();
    private DayState? state;
    private List<string> order = [];
    private string? currentId;
    public DayState? State
    {
        get { lock (focusLock) return state; }
        private set
        {
            lock (focusLock)
            {
                if (value is null || state?.Date != value.Date) currentId = null;
                state = value;
                var ids = value?.Today.Where(o => DateOnly.TryParseExact(value.Date, "yyyy-MM-dd", out var date) && TaskActions.CanFocus(value, o, date))
                    .Select(o => o.OccurrenceId).ToList() ?? [];
                if (currentId is not null && !ids.Contains(currentId)) currentId = null;
                order = currentId is null ? ids : order.Where(ids.Contains).Concat(ids.Where(id => !order.Contains(id))).ToList();
            }
        }
    }
    public Occurrence? Current { get { lock (focusLock) return state?.Today.FirstOrDefault(o => o.OccurrenceId == currentId); } }
    public IReadOnlyList<Occurrence> Waiting { get { lock (focusLock) return state?.Today.Where(o => !o.Completed).ToArray() ?? []; } }
    public bool IsConnected => Session != null && State != null;
    public async Task SignInAsync(string endpoint, string username, string password, DateOnly date, CancellationToken cancellationToken = default)
    {
        await gate.WaitAsync(cancellationToken).ConfigureAwait(false);
        SessionProfile? candidate = null;
        try
        {
            EnsureAvailable();
            endpoint = ValidateEndpoint(endpoint);
            var login = await Request<LoginResponse>(new(endpoint, username, "", default), HttpMethod.Post, "/api/auth/login", new { username, password }, cancellationToken, false).ConfigureAwait(false);
            if (login is null || !ValidToken(login.Token) || string.IsNullOrWhiteSpace(login.Username) || login.ExpiresAt <= DateTimeOffset.UtcNow) throw new TasksClientException();
            candidate = new SessionProfile(endpoint, login.Username, login.Token, login.ExpiresAt);
            var state = await ReadState(candidate, date, cancellationToken).ConfigureAwait(false);
            await vault.SaveAsync(candidate, cancellationToken).ConfigureAwait(false);
            State = null; Session = candidate; State = state; pendingRevocation = null;
            candidate = null;
        }
        catch (OperationCanceledException) { throw new OperationCanceledException("The request was cancelled.", cancellationToken); }
        catch { throw new TasksClientException(); }
        finally
        {
            if (candidate != null) { try { await Revoke(candidate, CancellationToken.None).ConfigureAwait(false); } catch { } }
            gate.Release();
        }
    }
    private sealed record SessionResponse(string Username, DateTimeOffset ExpiresAt);
    public async Task<bool> RestoreAsync(DateOnly date, CancellationToken cancellationToken = default)
    {
        await gate.WaitAsync(cancellationToken).ConfigureAwait(false);
        try
        {
            EnsureAvailable();
            var saved = await vault.LoadAsync(cancellationToken).ConfigureAwait(false);
            if (saved is null) return false;
            ValidateEndpoint(saved.Endpoint);
            if (saved.ExpiresAt <= DateTimeOffset.UtcNow) throw new TasksClientException(true);
            // Retain a revocation-only handle, never task access, if restoration fails.
            pendingRevocation = saved;
            var valid = await Request<SessionResponse>(saved, HttpMethod.Get, "/api/auth/session", null, cancellationToken).ConfigureAwait(false);
            if (valid is null || valid.Username != saved.Username || valid.ExpiresAt <= DateTimeOffset.UtcNow) throw new TasksClientException(true);
            var state = await ReadState(saved, date, cancellationToken).ConfigureAwait(false);
            Session = saved; State = state; pendingRevocation = null;
            return true;
        }
        catch (TasksClientException e) when (e.SessionExpired)
        {
            Session = null; State = null; pendingRevocation = null;
            try { await vault.ClearAsync(CancellationToken.None).ConfigureAwait(false); } catch { throw new TasksClientException(); }
            throw;
        }
        catch (OperationCanceledException) { State = null; throw new OperationCanceledException("The request was cancelled."); }
        catch { State = null; throw new TasksClientException(); }
        finally { gate.Release(); }
    }
    // The caller must hold gate while invalidating the session and its saved envelope.
    private async Task ExpireSessionAsync()
    {
        Session = null; State = null;
        try { await vault.ClearAsync(CancellationToken.None).ConfigureAwait(false); } catch { throw new TasksClientException(); }
    }
    private async Task ConnectedOperation(Func<SessionProfile, Task> operation, CancellationToken ct, bool requireState = true)
    {
        await gate.WaitAsync(ct).ConfigureAwait(false);
        try
        {
            EnsureAvailable();
            if (Session is null || (requireState && !IsConnected)) throw new TasksClientException();
            if (Session.ExpiresAt <= DateTimeOffset.UtcNow) throw new TasksClientException(true);
            await operation(Session).ConfigureAwait(false);
        }
        catch (TasksClientException e) when (e.SessionExpired)
        {
            await ExpireSessionAsync().ConfigureAwait(false);
            throw;
        }
        catch (OperationCanceledException)
        {
            State = null;
            throw new OperationCanceledException("The request was cancelled.", ct);
        }
        catch { State = null; throw new TasksClientException(); }
        finally { gate.Release(); }
    }
    public Task RefreshAsync(DateOnly date, CancellationToken cancellationToken = default) => ConnectedOperation(async p => State = await ReadState(p, date, cancellationToken).ConfigureAwait(false), cancellationToken, false);
    public async Task<BurndownHistory?> ReadBurndownAsync(BurndownRange range, TimeZoneInfo zone, CancellationToken cancellationToken = default)
    {
        var session = Session ?? throw new TasksClientException();
        var rangeKey = range switch { BurndownRange.Day => "day", BurndownRange.Week => "week", _ => throw new TasksClientException() };
        var zoneId = zone.Id == "UTC" ? "UTC" : zone.HasIanaId ? zone.Id :
            TimeZoneInfo.TryConvertWindowsIdToIanaId(zone.Id, out var iana) ? iana : throw new TasksClientException();
        try
        {
            // Serialize session checks, not the HTTP read. State refresh and writes
            // must be able to finish while the chart is still waiting on the server.
            await CheckBurndownSessionAsync(session, cancellationToken).ConfigureAwait(false);
            BurndownHistory? result = null;
            bool unauthorized = false;
            try
            {
                var history = await Request<BurndownHistory>(session, HttpMethod.Get,
                    $"/api/burndown?range={rangeKey}&zone={Uri.EscapeDataString(zoneId)}", null, cancellationToken).ConfigureAwait(false);
                result = BurndownHistory.Validate(history);
            }
            catch (TasksClientException error) when (error.SessionExpired) { unauthorized = true; }
            catch (HttpRequestException error) when (error.StatusCode is System.Net.HttpStatusCode.NotFound
                or System.Net.HttpStatusCode.MethodNotAllowed or System.Net.HttpStatusCode.NotImplemented)
            {
                // The authenticated connection stays usable on servers without this endpoint.
            }
            await CheckBurndownSessionAsync(session, cancellationToken, unauthorized).ConfigureAwait(false);
            return result;
        }
        catch (TasksClientException) { throw; }
        catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
        {
            throw new OperationCanceledException("The request was cancelled.", cancellationToken);
        }
        catch { throw new TasksClientException(); }
    }
    private async Task CheckBurndownSessionAsync(SessionProfile session, CancellationToken ct, bool unauthorized = false)
    {
        await gate.WaitAsync(ct).ConfigureAwait(false);
        try
        {
            ct.ThrowIfCancellationRequested();
            EnsureAvailable();
            // A delayed reply (including a 401) belongs only to its original session.
            if (!ReferenceEquals(Session, session)) throw new TasksClientException();
            if (unauthorized || session.ExpiresAt <= DateTimeOffset.UtcNow)
            {
                await ExpireSessionAsync().ConfigureAwait(false);
                throw new TasksClientException(true);
            }
            if (State is null) throw new TasksClientException();
        }
        finally { gate.Release(); }
    }
    public Task CompleteAsync(Occurrence occurrence, DateOnly date, CancellationToken cancellationToken = default) => ChangeOccurrence("complete", occurrence, date, cancellationToken);
    public Task UndoAsync(Occurrence occurrence, DateOnly date, CancellationToken cancellationToken = default) => ChangeOccurrence("undo", occurrence, date, cancellationToken);
    private Task ChangeOccurrence(string action, Occurrence occurrence, DateOnly date, CancellationToken ct) => ConnectedOperation(async p =>
    {
        // Client eligibility is stricter than the server's idempotent mutation API.
        // Check inside the serialized operation against the latest loaded snapshot.
        if (action == "complete" ? !TaskActions.CanComplete(State, occurrence, date) : !TaskActions.CanUndo(State, occurrence, date))
            throw new TasksClientException();
        var result = await Request<DayState>(p, HttpMethod.Post, "/api/occurrences/" + action, new { taskId = occurrence.TaskId, dueDate = occurrence.DueDate, date = date.ToString("yyyy-MM-dd", System.Globalization.CultureInfo.InvariantCulture) }, ct).ConfigureAwait(false);
        State = ValidateState(result, date);
    }, ct);
    public Task<string> AddTaskAsync(TaskDraft draft, DateOnly date, CancellationToken cancellationToken = default)
        => AddTaskAsync(draft, date, _ => { }, () => true, cancellationToken);

    // Capture an acknowledged identity before readback can fail. The workspace owns
    // the callback's memory-only draft; it must never infer identity from a snapshot.
    internal async Task<string> AddTaskAsync(TaskDraft draft, DateOnly date, Action<string> acknowledged,
        Func<bool> canCreate, CancellationToken cancellationToken)
    {
        string? createdId = null;
        await ConnectedOperation(async p =>
        {
            if (!canCreate()) throw new TasksClientException();
            var created = await Request<TaskItem>(p, HttpMethod.Post, "/api/tasks", ScheduleForServer(draft), cancellationToken).ConfigureAwait(false);
            if (created is null || string.IsNullOrWhiteSpace(created.Id)) throw new TasksClientException();
            createdId = created.Id;
            acknowledged(created.Id);
            State = await ReadState(p, date, cancellationToken).ConfigureAwait(false);
        }, cancellationToken).ConfigureAwait(false);
        return createdId!;
    }
    public Task EditTaskAsync(string taskId, TaskDraft draft, DateOnly date, CancellationToken cancellationToken = default) => ConnectedOperation(async p =>
    {
        var updated = await Request<TaskItem>(p, HttpMethod.Put, "/api/tasks/" + Uri.EscapeDataString(taskId), ScheduleForServer(draft), cancellationToken).ConfigureAwait(false);
        if (updated is null) throw new TasksClientException();
        State = await ReadState(p, date, cancellationToken).ConfigureAwait(false);
    }, cancellationToken);
    // The native editor owns only name/schedule. Resolve hidden values after acquiring
    // the same gate as refresh; a draft's original record may already be obsolete.
    internal async Task<string?> EditWorkspaceTaskAsync(string taskId, TaskDraft draft, DateOnly date,
        Func<bool> canEdit, CancellationToken cancellationToken)
    {
        string? canonicalTitle = null;
        await ConnectedOperation(async p =>
        {
            if (!canEdit() || State?.Date != date.ToString("yyyy-MM-dd", System.Globalization.CultureInfo.InvariantCulture))
                throw new TasksClientException();
            var current = State.Tasks.FirstOrDefault(t => t.Id == taskId) ?? throw new TasksClientException();
            // A fixed editor (including an unset transient selection) is not a
            // request to preserve the stored window: omission on PUT can do that.
            if (draft.Repeat != "once" && (State.SupportsCompletionWindows || current.CompletionWindow))
                draft = draft with { CompletionWindow = draft.CompletionWindow == true };
            var payload = ScheduleForServer(draft) with { Notes = current.Notes, Category = current.Category, Priority = current.Priority };
            var updated = await Request<TaskItem>(p, HttpMethod.Put, "/api/tasks/" + Uri.EscapeDataString(taskId), payload, cancellationToken).ConfigureAwait(false);
            if (updated is null) throw new TasksClientException();
            // The server can normalize the title differently from the editor.
            if (updated.Id == taskId) canonicalTitle = updated.Title;
            State = await ReadState(p, date, cancellationToken).ConfigureAwait(false);
        }, cancellationToken).ConfigureAwait(false);
        return canonicalTitle;
    }
    private TaskDraft ScheduleForServer(TaskDraft draft)
    {
        if (draft.CompletionWindow is not null && State?.SupportsCompletionWindows != true)
            throw new TasksClientException("Update your Tasks server before saving a completion window.");
        if (draft.Repeat == "yearly" && draft.CompletionWindow == true && State?.SupportsYearlyCompletionWindows != true)
            throw new TasksClientException("Update your Tasks server before saving a yearly completion window.");
        if (draft.Repeat != "weekly") return draft with { Weekdays = null };
        if (draft.Weekdays is null || State?.SupportsWeekdays == true) return draft;
        // A refresh may retire support while a write is waiting for the gate. An
        // old server can only represent the weekday of the start date.
        if (TaskEditDraft.MatchesStartWeekday(draft.Weekdays, draft.StartDate))
            return draft with { Weekdays = null };
        throw new TasksClientException();
    }
    public Task ArchiveTaskAsync(string taskId, DateOnly date, CancellationToken cancellationToken = default) => ConnectedOperation(async p =>
    {
        using var request = new HttpRequestMessage(HttpMethod.Delete, p.Endpoint + "/api/tasks/" + Uri.EscapeDataString(taskId));
        request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", p.Token);
        using var response = await http.SendAsync(request, cancellationToken).ConfigureAwait(false);
        if (response.StatusCode == System.Net.HttpStatusCode.Unauthorized) throw new TasksClientException(true);
        response.EnsureSuccessStatusCode();
        State = await ReadState(p, date, cancellationToken).ConfigureAwait(false);
    }, cancellationToken);
    public async Task SignOutAsync(CancellationToken cancellationToken = default)
    {
        // Local logout is deliberately non-cancellable, including waiting for prior operations.
        await gate.WaitAsync(CancellationToken.None).ConfigureAwait(false);
        try
        {
            if (disposed) throw new TasksClientException();
            var old = Session ?? pendingRevocation;
            Session = null; State = null;
            deletionPending = true; pendingRevocation = old;
            try { await vault.ClearAsync(CancellationToken.None).ConfigureAwait(false); }
            catch { throw new TasksClientException("Unable to clear saved sign-in. Access is locked. Retry signing out."); }
            deletionPending = false; pendingRevocation = null;
            if (old != null) await Revoke(old, cancellationToken).ConfigureAwait(false);
        }
        catch (TasksClientException) { throw; }
        catch { throw new TasksClientException("Signed out locally. Server session revocation could not be confirmed."); }
        finally { gate.Release(); }
    }
    /// <summary>Serialize with authentication/writes and verify the existing protected envelope.
    /// No task payload or focus order is persisted for an update restart.</summary>
    public async Task PrepareForUpdateRestartAsync(CancellationToken cancellationToken = default)
    {
        await gate.WaitAsync(cancellationToken).ConfigureAwait(false);
        try
        {
            EnsureAvailable();
            var saved = await vault.LoadAsync(cancellationToken).ConfigureAwait(false);
            if (Session is not null && saved != Session) throw new TasksClientException();
        }
        catch (OperationCanceledException) { throw new OperationCanceledException("The request was cancelled.", cancellationToken); }
        catch { throw new TasksClientException("Could not verify the protected session. Restart was blocked."); }
        finally { gate.Release(); }
    }
    public void Select(string occurrenceId)
    {
        lock (focusLock) { if (!order.Remove(occurrenceId)) return; currentId = occurrenceId; order.Insert(0, occurrenceId); }
    }
    public void ClearCurrent() { lock (focusLock) { currentId = null; order = state?.Today.Select(o => o.OccurrenceId).Where(order.Contains).ToList() ?? []; } }
    public void NotNow()
    {
        lock (focusLock) { if (currentId is null || order.Count < 2) return; order.Remove(currentId); order.Add(currentId); currentId = order[0]; }
    }
    public void Dispose()
    {
        gate.Wait();
        try
        {
            if (disposed) return;
            disposed = true; Session = null; State = null; pendingRevocation = null;
            http.Dispose();
        }
        finally { gate.Release(); }
    }
}
