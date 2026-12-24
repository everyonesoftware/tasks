using System.Net;
using Tasks.Core;
using Xunit;
using static Tasks.Core.Tests.ClientTests;

namespace Tasks.Core.Tests;

public class BurndownTests
{
    private const string History = """{"from":1000,"to":5000,"recordedFrom":2000,"points":[{"at":2000,"available":3,"reason":"baseline"},{"at":3000,"available":2,"reason":"completed"},{"at":4000,"available":4,"reason":"future-reason"},{"at":5000,"available":4,"reason":"now"}]}""";

    private static async Task Load(Func<TasksClient, Wire, Vault, Task> test)
    {
        var wire = new Wire();
        var vault = new Vault();
        using var client = new TasksClient(vault, wire);
        await client.SignInAsync("https://example.test", "tester", "password", Date);
        await test(client, wire, vault);
    }

    [Fact]
    public Task Requests_authenticated_history_with_device_iana_zone_and_inspects_previous_step() => Load(async (client, wire, vault) =>
    {
        wire.Respond = (request, _) =>
        {
            Assert.Equal(HttpMethod.Get, request.Method);
            return Task.FromResult(Reply(History));
        };
        var zone = TimeZoneInfo.FindSystemTimeZoneById("Pacific Standard Time");
        var data = await client.ReadBurndownAsync(BurndownRange.Week, zone);
        Assert.Equal("/api/burndown?range=week&zone=America%2FLos_Angeles", wire.Paths.Last());
        Assert.Equal(client.Session!.Token, wire.Tokens.Last());
        Assert.Equal(client.Session, vault.Saved);
        Assert.Equal(4, data!.Points[^1].Available);
        Assert.Equal(-1, data.PointIndexAt(1999));
        Assert.Equal(0, data.PointIndexAt(2999));
        Assert.Equal(1, data.PointIndexAt(3000));
        Assert.Equal(2, data.PointIndexAt(4999));
        Assert.Equal(3, data.PointIndexAt(5000));
        Assert.Equal("future-reason", data.Points[2].Reason);
    });

    [Theory]
    [InlineData(HttpStatusCode.NotFound)]
    [InlineData(HttpStatusCode.MethodNotAllowed)]
    [InlineData(HttpStatusCode.NotImplemented)]
    [InlineData(HttpStatusCode.ServiceUnavailable)]
    public Task Missing_endpoint_is_distinct_from_retryable_error(HttpStatusCode status) => Load(async (client, wire, _) =>
    {
        wire.Respond = (_, _) => Task.FromResult(Reply("{}", status));
        if (status == HttpStatusCode.ServiceUnavailable)
            await Assert.ThrowsAsync<TasksClientException>(() => client.ReadBurndownAsync(BurndownRange.Day, TimeZoneInfo.Utc));
        else Assert.Null(await client.ReadBurndownAsync(BurndownRange.Day, TimeZoneInfo.Utc));
        Assert.Equal("/api/burndown?range=day&zone=UTC", wire.Paths.Last());
        Assert.True(client.IsConnected);
        wire.Respond = (_, _) => Task.FromResult(Reply("""{"from":1000,"to":2000,"recordedFrom":2000,"points":[{"at":2000,"available":0,"reason":"baseline"}]}"""));
        var data = await client.ReadBurndownAsync(BurndownRange.Day, TimeZoneInfo.Utc);
        Assert.Equal(0, Assert.Single(data!.Points).Available);
    });

    [Theory]
    [InlineData("3000", "2000")]
    [InlineData("\"available\":2", "\"available\":-2")]
    [InlineData("\"available\":2,", "")]
    [InlineData("\"at\":5000", "\"at\":4999")]
    [InlineData("\"from\":1000", "\"from\":2100")]
    [InlineData("\"baseline\"", "\"now\"")]
    public Task Invalid_history_is_not_presented_as_zero(string before, string after) => Load(async (client, wire, _) =>
    {
        wire.Respond = (_, _) => Task.FromResult(Reply(History.Replace(before, after)));
        await Assert.ThrowsAsync<TasksClientException>(() => client.ReadBurndownAsync(BurndownRange.Day, TimeZoneInfo.Utc));
        Assert.True(client.IsConnected);
    });

    [Fact]
    public Task Held_history_does_not_block_refresh_and_can_be_cancelled() => Load(async (client, wire, vault) =>
    {
        var entered = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var release = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var session = client.Session;
        var originalState = client.State;
        wire.Respond = async (request, ct) =>
        {
            if (request.RequestUri!.AbsolutePath == "/api/state") return Reply(StateJson);
            entered.SetResult();
            await release.Task.WaitAsync(ct);
            return Reply(History);
        };
        using var cancellation = new CancellationTokenSource();
        using var refreshCancellation = new CancellationTokenSource();
        var history = client.ReadBurndownAsync(BurndownRange.Week, TimeZoneInfo.Utc, cancellation.Token);
        Task? refresh = null;
        try
        {
            await entered.Task.WaitAsync(TimeSpan.FromSeconds(5));
            refresh = client.RefreshAsync(Date, refreshCancellation.Token);
            await refresh.WaitAsync(TimeSpan.FromSeconds(5));
            Assert.False(history.IsCompleted);
            var refreshedState = client.State;
            Assert.NotSame(originalState, refreshedState);
            cancellation.Cancel();
            await Assert.ThrowsAnyAsync<OperationCanceledException>(() => history.WaitAsync(TimeSpan.FromSeconds(5)));
            Assert.Same(refreshedState, client.State);
            Assert.Same(session, client.Session);
            Assert.Same(session, vault.Saved);
        }
        finally
        {
            refreshCancellation.Cancel();
            release.TrySetResult();
            try { await history; } catch (OperationCanceledException) { }
            if (refresh is not null) { try { await refresh; } catch (OperationCanceledException) { } }
        }
    });

    [Theory]
    [InlineData(HttpStatusCode.OK)]
    [InlineData(HttpStatusCode.Unauthorized)]
    public Task Late_history_reply_cannot_return_data_or_clear_a_replacement_session(HttpStatusCode status) => Load(async (client, wire, vault) =>
    {
        var entered = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var release = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        wire.Respond = async (request, _) =>
        {
            switch (request.RequestUri!.AbsolutePath)
            {
                case "/api/auth/login": return Reply(LoginJson.Replace("tester", "replacement"));
                case "/api/state": return Reply(StateJson);
                default:
                    entered.SetResult();
                    await release.Task;
                    return Reply(History, status);
            }
        };
        using var replaceCancellation = new CancellationTokenSource();
        var history = client.ReadBurndownAsync(BurndownRange.Week, TimeZoneInfo.Utc);
        Task? replace = null;
        try
        {
            await entered.Task.WaitAsync(TimeSpan.FromSeconds(5));
            replace = client.SignInAsync("https://example.test", "replacement", "password", Date, replaceCancellation.Token);
            await replace.WaitAsync(TimeSpan.FromSeconds(5));
            var session = client.Session;
            Assert.Equal("replacement", session!.Username);
            Assert.False(history.IsCompleted);
            release.SetResult();
            var failure = await Assert.ThrowsAsync<TasksClientException>(() => history.WaitAsync(TimeSpan.FromSeconds(5)));
            Assert.False(failure.SessionExpired);
            Assert.True(client.IsConnected);
            Assert.Same(session, client.Session);
            Assert.Same(session, vault.Saved);
            Assert.Equal(0, vault.Clears);
        }
        finally
        {
            replaceCancellation.Cancel();
            release.TrySetResult();
            try { await history; } catch (TasksClientException) { }
            if (replace is not null) { try { await replace; } catch (OperationCanceledException) { } }
        }
    });

    [Fact]
    public Task Unauthorized_history_uses_existing_sign_out_boundary() => Load(async (client, wire, vault) =>
    {
        wire.Respond = (_, _) => Task.FromResult(Reply("{}", HttpStatusCode.Unauthorized));
        var failure = await Assert.ThrowsAsync<TasksClientException>(() => client.ReadBurndownAsync(BurndownRange.Week, TimeZoneInfo.Utc));
        Assert.True(failure.SessionExpired);
        Assert.Null(client.State);
        Assert.Null(client.Session);
        Assert.Null(vault.Saved);
    });
}
