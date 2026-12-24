using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Tasks.Core;
using Windows.System;

namespace Tasks.App;

internal sealed partial class MainWindow
{
    private readonly BurndownPage burndown;
    private SessionProfile? burndownSession;
    private DateOnly burndownDate;
    private BurndownRange burndownRange;
    private CancellationTokenSource? burndownRequest;
    private double burndownReturnOffset;

    private void WireBurndown()
    {
        Find<Button>("BurndownLaunch").Click += async (_, _) =>
        {
            if (page == "burndown") BackFromBurndown();
            else await OpenBurndownAsync();
        };
        Find<Button>("BurndownBack").Click += (_, _) => BackFromBurndown();
        var escape = new KeyboardAccelerator { Key = VirtualKey.Escape };
        escape.Invoked += (_, args) =>
        {
            if (page != "burndown") return;
            args.Handled = true;
            BackFromBurndown();
        };
        root.KeyboardAccelerators.Add(escape);
    }

    private async Task OpenBurndownAsync()
    {
        if (!CanAct || workspace.Mode != "list" || page != "today" ||
            client.State?.Date != Today.ToString("yyyy-MM-dd") || client.Session is not { } session) return;
        var scroll = Find<ScrollViewer>("PageScroll");
        burndownReturnOffset = scroll.VerticalOffset;
        burndownSession = session;
        burndownDate = Today;
        burndownRange = BurndownRange.Week;
        page = "burndown";
        Render();
        Find<Button>("BurndownBack").Focus(FocusState.Programmatic);
        await LoadBurndownAsync();
    }

    private void BackFromBurndown()
    {
        if (closed || page != "burndown") return;
        var session = burndownSession;
        var date = burndownDate;
        var offset = burndownReturnOffset;
        page = "today";
        Render();
        DispatcherQueue.TryEnqueue(() =>
        {
            if (closed || page != "today" || workspace.Mode != "list" || !client.IsConnected ||
                !ReferenceEquals(session, client.Session) || date != Today) return;
            Find<Button>("BurndownLaunch").Focus(FocusState.Programmatic);
            var scroll = Find<ScrollViewer>("PageScroll");
            scroll.UpdateLayout();
            scroll.ChangeView(null, offset, null, disableAnimation: true);
        });
    }

    private bool RenderBurndownRoute(bool connected)
    {
        var visible = connected && page == "burndown" && burndownDate == Today && ReferenceEquals(burndownSession, client.Session);
        if (!visible && burndownSession is not null) ClearBurndown();
        if (!visible && page == "burndown") page = "today";
        Find<StackPanel>("BurndownPanel").Visibility = Visible(visible);
        var launch = Find<Button>("BurndownLaunch");
        launch.Background = visible ? Brush(52, 75, 65) : new SolidColorBrush(Windows.UI.Color.FromArgb(0, 0, 0, 0));
        AutomationProperties.SetItemStatus(launch, visible ? "Selected" : string.Empty);
        return visible;
    }

    private void ClearBurndown()
    {
        burndownSession = null;
        burndownReturnOffset = 0;
        var request = burndownRequest;
        burndownRequest = null;
        request?.Cancel();
        burndown.Clear();
    }

    private Task SelectBurndownRangeAsync(BurndownRange range)
    {
        if (!CanAct || page != "burndown" || burndownRange == range) return Task.CompletedTask;
        burndownRange = range;
        return LoadBurndownAsync();
    }

    private Task RefreshBurndownAsync() => page == "burndown" && burndown.HasHistory && burndownRequest is null
        ? LoadBurndownAsync(background: true) : Task.CompletedTask;

    private async Task LoadBurndownAsync(bool background = false)
    {
        if (!CanAct || page != "burndown" || !ReferenceEquals(burndownSession, client.Session)) return;
        var range = burndownRange;
        var zone = TimeZoneInfo.Local;
        using var request = CancellationTokenSource.CreateLinkedTokenSource(lifetime.Token);
        var previous = burndownRequest;
        burndownRequest = request;
        previous?.Cancel();
        bool IsCurrent() => !closed && page == "burndown" && ReferenceEquals(burndownRequest, request) &&
            !request.IsCancellationRequested && burndownDate == Today && ReferenceEquals(burndownSession, client.Session) && client.IsConnected;
        if (!background || !burndown.UsesZone(zone))
        {
            if (Find<Button>("BurndownRetry").FocusState != FocusState.Unfocused)
                Find<Button>(range == BurndownRange.Day ? "BurndownDay" : "BurndownWeek").Focus(FocusState.Programmatic);
            burndown.Loading(range);
        }
        try
        {
            var data = await client.ReadBurndownAsync(range, zone, request.Token);
            if (!IsCurrent()) return;
            if (data is null) burndown.Unavailable();
            else burndown.Show(data, range, zone);
        }
        catch (OperationCanceledException) when (request.IsCancellationRequested) { }
        catch (TasksClientException)
        {
            if (IsCurrent()) burndown.Failed();
        }
        finally
        {
            if (ReferenceEquals(burndownRequest, request)) burndownRequest = null;
            if (!closed && (!client.IsConnected || page == "burndown" && burndownDate != Today)) Render();
        }
    }
}
