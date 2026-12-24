using Microsoft.UI;
using DispatcherQueueTimer = Microsoft.UI.Dispatching.DispatcherQueueTimer;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Automation.Peers;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Documents;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Markup;
using Microsoft.UI.Xaml.Media;
using System.Globalization;
using Tasks.Core;
using Windows.System;
using Windows.UI;

namespace Tasks.App;

internal sealed partial class MainWindow : Window
{
    private const double ChecklistMaxWidth = 1040;
    private readonly Grid root;
    private readonly TasksClient client;
    private readonly WindowsUpdateController updates;
    private readonly WindowsUpdatesPanel updatesPanel;
    private readonly CancellationTokenSource lifetime = new();
    private readonly DispatcherQueueTimer refreshTimer;
    private TaskCompletionSource<bool>? activeRefresh;
    private readonly DispatcherQueueTimer paceTimer;
    private readonly List<(TextBlock Label, DateOnly[] Deadlines, bool Hourly)> paceLabels = [];
    private sealed record RowView(string TaskId, string Title, string Metadata, Occurrence? Occurrence = null,
        string Search = "", bool CompletionEligible = false);
    private sealed record GroupView(Grid Rows, TextBlock Heading, TextBlock Count,
        ProgressBar? Rail, TextBlock? Pace, TextBlock Empty);
    private readonly Dictionary<DueGroup, GroupView> checklistGroups = [];
    private (TaskItem? Task, string? Weekdays, Occurrence? Occurrence, bool Eligible)? renderedDetails;
    private bool initialized;
    private readonly SessionStartup startup = new();
    private readonly EditorOperationGate operations = new();
    private readonly CompletedDisclosure completedDisclosure = new();
    private readonly TaskWorkspace workspace = new();
    private string? returnFocus;
    private TaskEditor? taskEditor;
    private string? detailFocusAction;
    private string? detailFocusTaskId;
    private TaskEditDraft? editorFocusDraft;
    private string? editorFocusField;
    private bool restoreWorkspaceFocus;
    private bool workspaceEditorOpen;
    private bool busy => operations.IsBusy;
    private bool closed;
    private string page = "today";
    private (SessionProfile? Session, DateOnly Date) checklistContext;
    private bool resettingSearch;
    private string? renderedTodayView;
    private double checklistOffset;
    private bool searchOpen;
    private bool searchArchiveOpen = true;
    private string? checklistKeyboardFocus;
    private DueGroup? checklistKeyboardGroup;
    private bool discardOpen;
    private sealed record CompletionAction(string Key, bool Eligible);
    private sealed class TaskChangedException(string message) : Exception(message);

    public MainWindow() : this(new TasksClient(new WindowsSessionVault())) { }

    internal MainWindow(TasksClient client)
    {
        this.client = client;
        Title = "Tasks";
        AppWindow.SetIcon(Path.Combine(AppContext.BaseDirectory, "Assets", "Tasks.ico"));
        AppWindow.Resize(new Windows.Graphics.SizeInt32(1200, 900));
        using var stream = typeof(MainWindow).Assembly.GetManifestResourceStream("Tasks.App.Shell.xaml")
            ?? throw new InvalidOperationException("Missing native shell resource.");
        using var reader = new StreamReader(stream);
        root = (Grid)XamlReader.Load(reader.ReadToEnd());
        Content = root;
        ExtendsContentIntoTitleBar = true;
        SetTitleBar(Find<Border>("TitleBar"));
        AppWindow.TitleBar.ButtonBackgroundColor = Colors.Transparent;
        AppWindow.TitleBar.ButtonInactiveBackgroundColor = Colors.Transparent;
        AppWindow.TitleBar.ButtonForegroundColor = Color.FromArgb(255, 237, 242, 237);
        AppWindow.TitleBar.ButtonInactiveForegroundColor = Color.FromArgb(255, 178, 192, 192);
        updates = new WindowsUpdateController(new WindowsUpdateBackend(), () => client.PrepareForUpdateRestartAsync(lifetime.Token));
        updatesPanel = new WindowsUpdatesPanel(root, DispatcherQueue, RestartUpdatesAsync);
        updatesPanel.Bind(updates, () => busy || operations.IsEditorOpen || operations.IsRestarting);
        Find<TextBlock>("CurrentVersion").Text = $"Current Version: {WindowsAppVersion.FromAssembly(typeof(MainWindow).Assembly).Display}";
        burndown = new BurndownPage(root, SelectBurndownRangeAsync, () => LoadBurndownAsync());
        operations.Changed += () => { if (!closed) SetBusy(busy); };
        WireControls();
        WireBurndown();
        paceTimer = DispatcherQueue.CreateTimer();
        paceTimer.IsRepeating = false;
        paceTimer.Tick += (_, _) => UpdatePace();
        refreshTimer = DispatcherQueue.CreateTimer();
        refreshTimer.Interval = TimeSpan.FromSeconds(30);
        refreshTimer.Tick += async (_, _) => await RefreshInBackgroundAsync();
        root.Loaded += async (_, _) =>
        {
            if (initialized) return;
            initialized = true;
            await RunAsync(RestoreSessionAsync);
            if (!closed) refreshTimer.Start();
        };
        Activated += async (_, args) =>
        {
            if (initialized && args.WindowActivationState != WindowActivationState.Deactivated)
                await RefreshInBackgroundAsync();
        };
        Closed += (_, _) =>
        {
            closed = true;
            ClearBurndown();
            refreshTimer.Stop();
            paceTimer.Stop();
            lifetime.Cancel();
            updatesPanel.Dispose();
            updates.Dispose();
        };
        root.SizeChanged += (_, args) =>
        {
            var compactRail = args.NewSize.Width <= 550;
            Find<ColumnDefinition>("SidebarWidth").Width = new GridLength(compactRail ? 43 : 145);
            foreach (var name in new[] { "Today", "Upcoming", "Routines" })
            {
                Find<TextBlock>(name + "NavLabel").Visibility = Visible(!compactRail);
                var nav = Find<Button>(name + "Nav");
                nav.HorizontalContentAlignment = compactRail ? HorizontalAlignment.Center : HorizontalAlignment.Left;
                nav.Padding = new Thickness(compactRail ? 4 : 8, 4, compactRail ? 4 : 8, 4);
            }
        };
        var addShortcut = new Microsoft.UI.Xaml.Input.KeyboardAccelerator { Key = VirtualKey.N, Modifiers = VirtualKeyModifiers.Control };
        addShortcut.Invoked += async (_, args) =>
        {
            args.Handled = true;
            if (client.IsConnected) await AddAsync();
        };
        root.KeyboardAcceleratorPlacementMode = Microsoft.UI.Xaml.Input.KeyboardAcceleratorPlacementMode.Hidden;
        root.KeyboardAccelerators.Add(addShortcut);
        Render();
    }

    private static DateOnly Today => DateOnly.FromDateTime(DateTime.Now);
    private T Find<T>(string name) where T : class => root.FindName(name) as T
        ?? throw new InvalidOperationException("Missing native control: " + name);
    private static SolidColorBrush Brush(byte r, byte g, byte b) => new(Color.FromArgb(255, r, g, b));
    private static new Visibility Visible(bool value) => value ? Visibility.Visible : Visibility.Collapsed;

    private void WireControls()
    {
        Find<Grid>("PagePane").SizeChanged += (_, args) => SizeChecklist(args.NewSize.Width);
        Find<StackPanel>("TodayControls").MaxWidth = ChecklistMaxWidth;
        Find<TextBox>("TodaySearch").TextChanged += (_, _) =>
        {
            if (!resettingSearch && page == "today" && workspace.Mode == "list" && client.IsConnected) Render();
        };
        Find<Button>("SearchToggle").Click += (_, _) => ToggleSearch();
        Find<TextBox>("TodaySearch").KeyDown += (_, args) =>
        {
            if (args.Key == VirtualKey.Escape && searchOpen) { args.Handled = true; ToggleSearch(); }
        };
        Find<Button>("CompletedToggle").Click += (_, _) =>
        {
            if (!CanAct) return;
            if (Find<TextBox>("TodaySearch").Text.Trim().Length != 0) searchArchiveOpen = !searchArchiveOpen;
            else completedDisclosure.Toggle();
            Render();
        };
        WatchChecklistRows(Find<Grid>("CompletedList"));
        Find<TextBlock>("Notice").RegisterPropertyChangedCallback(TextBlock.TextProperty, (_, _) => UpdateNoticeLayout());
        Find<Button>("SignIn").Click += async (_, _) => await SignInAsync();
        Find<PasswordBox>("Password").KeyDown += async (_, args) =>
        {
            if (args.Key == VirtualKey.Enter) { args.Handled = true; await SignInAsync(); }
        };
        Find<TextBox>("ServerUrl").TextChanged += (_, _) =>
            Find<TextBlock>("DevelopmentWarning").Visibility = Visible(Find<TextBox>("ServerUrl").Text.Trim().StartsWith("http:", StringComparison.OrdinalIgnoreCase));
        foreach (var (name, route) in new[] { ("TodayNav", "today"), ("UpcomingNav", "upcoming"), ("RoutinesNav", "routines"), ("SettingsNav", "settings") })
            Find<Button>(name).Click += (_, _) =>
            {
                if (!CanAct) return;
                if (page == "burndown" && route == "today") { BackFromBurndown(); return; }
                workspace.Back(); page = route; Render();
            };
        Find<Button>("AddTask").Click += async (_, _) => await AddAsync();
        Find<Button>("RefreshTasks").Click += async (_, _) => await RefreshTasksAsync();
        Find<Button>("Refresh").Click += async (_, _) => await RunAsync(ct => client.RefreshAsync(Today, ct), "Connection verified.");
        Find<Button>("RetryConnection").Click += async (_, _) => await RunAsync(
            ct => startup.NeedsRetry ? RestoreSessionAsync(ct) : client.RefreshAsync(Today, ct), allowDuringEditor: true);
        Find<Button>("SignOut").Click += async (_, _) => await SignOutAsync();
        Find<Button>("OfflineSignOut").Click += async (_, _) => await SignOutAsync();
    }

    private async Task RefreshTasksAsync()
    {
        if (!CanAct || workspace.Mode != "list" || page == "settings") return;
        var button = Find<Button>("RefreshTasks");
        var icon = Find<FontIcon>("RefreshTasksIcon");
        var progress = Find<ProgressRing>("RefreshTasksProgress");
        if (progress.IsActive) return;
        progress.Visibility = Visibility.Visible;
        progress.IsActive = true;
        icon.Visibility = Visibility.Collapsed;
        AutomationProperties.SetItemStatus(button, "Refreshing tasks");
        try
        {
            var refreshed = await RefreshStateAsync(joinExisting: true);
            if (refreshed && page == "burndown" && burndownRequest is null)
                await LoadBurndownAsync(background: burndown.HasHistory);
        }
        finally
        {
            progress.IsActive = false;
            progress.Visibility = Visibility.Collapsed;
            icon.Visibility = Visibility.Visible;
            button.ClearValue(AutomationProperties.ItemStatusProperty);
        }
    }

    private async Task RefreshInBackgroundAsync()
    {
        if (await RefreshStateAsync()) await RefreshBurndownAsync();
    }

    private async Task<bool> RefreshStateAsync(bool joinExisting = false)
    {
        if (closed || busy || operations.IsRestarting || client.Session is null) return false;
        if (activeRefresh is { } current) return joinExisting && await current.Task;
        var completion = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
        activeRefresh = completion;
        var date = Today;
        var previous = client.State;
        var retrying = !client.IsConnected;
        var succeeded = false;
        try
        {
            await client.RefreshAsync(date, lifetime.Token);
            if (closed) return false;
            // A foreground operation can already be queued. It renders after its
            // own authoritative readback; do not show an intermediate snapshot.
            if (!busy && (date != Today || !SameState(previous, client.State))) Render(refreshing: true);
            if (retrying && !busy) Find<TextBlock>("Notice").Text = string.Empty;
            return succeeded = date == Today;
        }
        catch (OperationCanceledException) when (closed) { return false; }
        catch (Exception error)
        {
            if (!closed)
            {
                Render(refreshing: true); // Clear private views on loss of verified state.
                Find<TextBlock>("Notice").Text = error is TasksClientException failure ? failure.Message
                    : "Could not refresh tasks. Reconnect to verify the server state.";
            }
            return false;
        }
        finally
        {
            activeRefresh = null;
            completion.TrySetResult(succeeded);
        }
    }

    private static bool SameState(DayState? previous, DayState? current) => previous is not null && current is not null &&
        (previous with { Tasks = current.Tasks, Today = current.Today, Upcoming = current.Upcoming, Calendar = current.Calendar }) == current &&
        previous.Tasks.Count == current.Tasks.Count && previous.Tasks.Zip(current.Tasks, SameTask).All(equal => equal) &&
        previous.Today.SequenceEqual(current.Today) && previous.Upcoming.SequenceEqual(current.Upcoming) &&
        (previous.Calendar is null ? current.Calendar is null : current.Calendar is not null && previous.Calendar.SequenceEqual(current.Calendar));

    private static bool SameTask(TaskItem left, TaskItem right) => (left with { Weekdays = right.Weekdays }) == right &&
        (left.Weekdays is null ? right.Weekdays is null : right.Weekdays is not null && left.Weekdays.SequenceEqual(right.Weekdays));

    private void RenderUpdates() => updatesPanel.Render(updates.Status, busy || operations.IsEditorOpen || operations.IsRestarting);

    private async Task RestartUpdatesAsync()
    {
        if (closed || !operations.TryBeginRestart()) return;
        try { await updates.RestartAsync(); }
        finally { operations.EndRestart(); }
    }

    private async Task SignInAsync()
    {
        if (busy || closed) return;
        if (operations.IsEditorOpen) return;
        var endpoint = Find<TextBox>("ServerUrl").Text.Trim();
        var username = Find<TextBox>("Username").Text.Trim();
        var password = Find<PasswordBox>("Password").Password;
        Find<PasswordBox>("Password").Password = string.Empty;
        page = "today";
        await RunAsync(ct => client.SignInAsync(endpoint, username, password, Today, ct));
    }

    private Task RestoreSessionAsync(CancellationToken ct)
    {
        var restoring = startup.RestoreAsync(() => client.RestoreAsync(Today, ct));
        Render();
        return restoring;
    }

    private Task SignOutAsync() => RunAsync(async ct =>
    {
        operations.BeginSignOut();
        try
        {
            Render();
            await client.SignOutAsync(ct);
            page = "today";
        }
        finally
        {
            if (!client.NeedsSignOutRetry) startup.SignedOut();
            operations.EndSignOut();
        }
    }, "Signed out on this device.", allowDuringEditor: true, proceedAfterRefreshFailure: true);

    private Task AddAsync()
    {
        if (!CanAct || workspace.Mode != "list" || page is "settings" or "burndown" || !operations.TryOpenEditor()) return Task.CompletedTask;
        workspaceEditorOpen = true;
        workspace.BeginAdd(page, Today);
        Render();
        taskEditor?.FocusName();
        return Task.CompletedTask;
    }

    private void ToggleSearch()
    {
        if (page != "today" || workspace.Mode != "list" || !client.IsConnected) return;
        searchOpen = !searchOpen;
        var search = Find<TextBox>("TodaySearch");
        if (!searchOpen)
        {
            resettingSearch = true;
            search.Text = string.Empty;
            resettingSearch = false;
        }
        Render();
        (searchOpen ? (Control)search : Find<Button>("SearchToggle")).Focus(FocusState.Programmatic);
    }

    private void AttachTaskMenu(Button button, Button options, string taskId, Occurrence? occurrence)
    {
        var menu = new MenuFlyout();
        var session = client.Session;
        var origin = page;
        var date = Today;
        bool IsMenuTargetLive() => CanAct && workspace.Mode == "list" && page == origin && Today == date
            && ReferenceEquals(session, client.Session) && client.State?.Tasks.Any(task => task.Id == taskId) == true
            && button.IsLoaded && options.IsLoaded && options.Flyout == menu;
        bool CanMarkDone() => occurrence is not null && TaskActions.CanComplete(client.State, occurrence, date);
        var markDone = new MenuFlyoutItem { Text = "Mark Done", IsEnabled = CanMarkDone() };
        markDone.Click += async (_, _) =>
        {
            if (!IsMenuTargetLive() || occurrence is null) return;
            await RunAsync(ct => ChangeCompletionAsync(session, occurrence, date, undo: false, ct), "Task completed.");
        };
        var view = new MenuFlyoutItem { Text = "View" };
        view.Click += (_, _) => { if (IsMenuTargetLive()) OpenDetails(taskId, occurrence?.OccurrenceId); };
        var edit = new MenuFlyoutItem { Text = "Edit" };
        edit.Click += async (_, _) => { if (IsMenuTargetLive()) await EditAsync(taskId, occurrence?.OccurrenceId); };
        var delete = new MenuFlyoutItem { Text = "Delete" };
        delete.Click += async (_, _) => { if (IsMenuTargetLive()) await ArchiveAsync(taskId); };
        menu.Items.Add(markDone);
        menu.Items.Add(view);
        menu.Items.Add(edit);
        menu.Items.Add(delete);
        options.Flyout = menu;
    }

    private static void NameTaskOptions(Button options, string title) =>
        Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(options, $"Task actions for {title}");

    private Task EditAsync(string taskId, string? occurrenceId = null)
    {
        var task = client.State?.Tasks.FirstOrDefault(t => t.Id == taskId);
        if (closed || task is null || !CanAct || !operations.TryOpenEditor()) return Task.CompletedTask;
        if (workspace.Mode != "details" || workspace.TaskId != taskId)
        {
            returnFocus = FocusKey(taskId, occurrenceId);
            workspace.OpenTask(taskId, page, occurrenceId);
        }
        if (!workspace.BeginEdit(client.State)) { operations.CloseEditor(); return Task.CompletedTask; }
        workspaceEditorOpen = true;
        Render();
        taskEditor?.FocusName();
        return Task.CompletedTask;
    }

    private async Task CancelWorkspaceEdit()
    {
        if (busy || !workspaceEditorOpen || discardOpen || workspace.Draft is not { } draft) return;
        if (workspace.TaskId is not null && draft.HasChanges)
        {
            discardOpen = true;
            try
            {
                var dialog = new ContentDialog
                {
                    XamlRoot = root.XamlRoot, RequestedTheme = ElementTheme.Dark, Title = "Discard changes?",
                    Content = "Your unsaved changes will be lost.", PrimaryButtonText = "Discard",
                    CloseButtonText = "Keep editing", DefaultButton = ContentDialogButton.Close
                };
                if (await dialog.ShowAsync() != ContentDialogResult.Primary) return;
            }
            finally { discardOpen = false; }
        }
        if (closed || busy || !ReferenceEquals(workspace.Draft, draft)) return;
        workspace.CancelEdit();
        workspaceEditorOpen = false;
        operations.CloseEditor();
        if (workspace.Mode == "details")
        {
            detailFocusTaskId = workspace.TaskId;
            detailFocusAction = "details:edit";
            restoreWorkspaceFocus = true;
        }
        Render();
        if (workspace.Mode == "list") Find<Button>("AddTask").Focus(FocusState.Programmatic);
    }

    private async Task SaveWorkspaceAsync(TaskDraft payload)
    {
        Render();
        if (!operations.CanSubmit || workspace.Draft is null) return;
        var taskId = workspace.TaskId;
        var date = Today;
        var confirmed = false;
        var saved = await RunAsync(async ct => confirmed = await workspace.SaveAsync(client, payload, date, () => Today, ct), editorSubmission: true);
        if (!saved)
        {
            if (!closed && workspace.Draft?.AcknowledgedCreationId is not null)
                Find<TextBlock>("Notice").Text = "The server accepted this task, but readback is not confirmed. Reconnect, then verify the saved task.";
            return;
        }
        if (!confirmed)
        {
            Find<TextBlock>("Notice").Text = "The write could not be matched to a refreshed task. Verify the list before trying again.";
            return;
        }
        workspaceEditorOpen = false;
        operations.CloseEditor();
        Render();
        FocusFirst(Find<StackPanel>("TaskDetailsPanel"));
        Find<TextBlock>("Notice").Text = taskId is null ? "Task added." : "Task updated.";
    }

    private async Task ArchiveAsync(string taskId)
    {
        var task = client.State?.Tasks.FirstOrDefault(t => t.Id == taskId);
        if (closed || task is null || !CanAct || !operations.TryOpenEditor()) return;
        var session = client.Session;
        var date = Today;
        try
        {
            var dialog = new ContentDialog
            {
                XamlRoot = root.XamlRoot, RequestedTheme = ElementTheme.Dark, Title = "Delete task?",
                PrimaryButtonText = "Delete", CloseButtonText = "Cancel", DefaultButton = ContentDialogButton.Close
            };
            void Update()
            {
                dialog.IsPrimaryButtonEnabled = operations.CanSubmit && session == client.Session && date == Today && client.State?.Tasks.Any(t => t.Id == taskId) == true;
                dialog.Content = operations.IsConnected && session == client.Session && date == Today
                    ? $"Delete “{task.Title}” from your task lists? Its completion history will be kept."
                    : "Connection lost or session changed. Reconnect and reopen the task to delete it.";
            }
            operations.Changed += Update;
            try
            {
                Update();
                if (await dialog.ShowAsync() == ContentDialogResult.Primary && !closed && dialog.IsPrimaryButtonEnabled)
                {
                    var fromDetails = workspace.Mode == "details" && workspace.TaskId == taskId;
                    if (await RunAsync(ct =>
                    {
                        if (Today != date || !ReferenceEquals(session, client.Session) ||
                            client.State?.Tasks.Any(item => item.Id == taskId && item.Title == task.Title) != true)
                            throw new TaskChangedException("The task changed while you were confirming. Review it before deleting.");
                        return client.ArchiveTaskAsync(taskId, date, ct);
                    }, "Task deleted.", editorSubmission: true) && fromDetails && !closed)
                        BackToList();
                }
            }
            finally { operations.Changed -= Update; }
        }
        catch (Exception) { if (!closed) Find<TextBlock>("Notice").Text = "Could not delete the task."; }
        finally { operations.CloseEditor(); if (!closed) Render(); }
    }

    private async Task<bool> RunAsync(Func<CancellationToken, Task> action, string? success = null,
        bool allowDuringEditor = false, bool editorSubmission = false, bool proceedAfterRefreshFailure = false)
    {
        if (busy || closed) return false;
        CaptureWorkspaceFocus(); // Capture before the operation gate disables native controls.
        try
        {
            var ran = false;
            var completed = await operations.ExecuteAsync(async () =>
            {
                if (!proceedAfterRefreshFailure && activeRefresh is { } pending && !await pending.Task) return;
                if (closed) return;
                ran = true;
                Find<TextBlock>("Notice").Text = string.Empty;
                try { await action(lifetime.Token); }
                finally { if (!closed) Render(); }
            }, allowDuringEditor, editorSubmission);
            if (completed && ran && !closed && success is not null) Find<TextBlock>("Notice").Text = success;
            return completed && ran;
        }
        catch (OperationCanceledException)
        {
            if (!closed) Find<TextBlock>("Notice").Text = "Operation cancelled. Refresh to confirm the server state.";
        }
        catch (Exception error) when (error is TasksClientException or TaskChangedException)
        {
            if (!closed) Find<TextBlock>("Notice").Text = error.Message;
        }
        catch (Exception)
        {
            if (!closed) Find<TextBlock>("Notice").Text = "Could not complete the operation. Reconnect to verify the server state.";
        }
        finally
        {
            if (!closed) { SetBusy(false); Render(); }
        }
        return false;
    }

    private void SetBusy(bool value)
    {
        var enabled = !value && !operations.IsEditorOpen && !operations.IsRestarting;
        Find<ScrollViewer>("SignInPanel").IsEnabled = enabled;
        SetControlsEnabled(Find<Grid>("Workspace"), enabled);
        burndown.SetEnabled(enabled);
        if (page == "burndown")
        {
            Find<Button>("SearchToggle").IsEnabled = false;
            Find<Button>("AddTask").IsEnabled = false;
        }
        SetControlsEnabled(Find<Grid>("ConnectionPanel"), !value && !operations.IsRestarting);
        SetControlsEnabled(Find<StackPanel>("TaskEditorPanel"), !value && !operations.IsRestarting);
        taskEditor?.UpdateSubmission(operations);
        Find<ProgressBar>("BusyProgress").Visibility = Visible(value);
        UpdateNoticeLayout();
        RenderUpdates();
    }

    private void UpdateNoticeLayout()
    {
        var notice = Find<TextBlock>("Notice");
        var hasNotice = !string.IsNullOrEmpty(notice.Text);
        notice.Visibility = Visible(hasNotice);
        Find<StackPanel>("StatusFooter").Visibility = Visible(Find<ProgressBar>("BusyProgress").Visibility == Visibility.Visible || hasNotice);
    }

    private static void SetControlsEnabled(DependencyObject parent, bool enabled)
    {
        for (var i = 0; i < VisualTreeHelper.GetChildrenCount(parent); i++)
        {
            var child = VisualTreeHelper.GetChild(parent, i);
            if (child is Control control && control is not ScrollViewer)
            {
                // The search caret stays live during background refresh.
                if (control.Name != "TodaySearch") control.IsEnabled = enabled && (control.Tag is not CompletionAction action || action.Eligible);
            }
            else SetControlsEnabled(child, enabled);
        }
    }

    private void Render(bool refreshing = false)
    {
        CaptureWorkspaceFocus();
        var focusedListAction = refreshing && workspace.Mode == "list" && page is "upcoming" or "routines" && root.XamlRoot is { } xamlRoot
            ? FocusManager.GetFocusedElement(xamlRoot) as Control : null;
        RenderUpdates();
        var connected = client.IsConnected && client.State is not null && !operations.IsSigningOut
            && client.State.Date == Today.ToString("yyyy-MM-dd");
        var burndownVisible = RenderBurndownRoute(connected);
        operations.SetConnected(connected);
        completedDisclosure.Update(operations.IsSigningOut ? null : client.Session, Today);
        workspace.Update(operations.IsSigningOut ? null : client.Session, Today, client.State);
        var todayListing = connected && workspace.Mode == "list" && page == "today";
        var content = Find<StackPanel>("MainContent");
        content.MaxWidth = todayListing ? ChecklistMaxWidth : 872;
        content.HorizontalAlignment = todayListing ? HorizontalAlignment.Left : HorizontalAlignment.Stretch;
        if (todayListing) SizeChecklist(Find<Grid>("PagePane").ActualWidth);
        else
        {
            content.ClearValue(FrameworkElement.WidthProperty);
            content.Padding = new Thickness(20, 14, 24, 28);
        }
        var context = (connected ? client.Session : null, Today);
        if (context != checklistContext)
        {
            checklistContext = context;
            checklistGroups.Clear();
            Find<StackPanel>("QueueList").Children.Clear();
            Find<Grid>("CompletedList").Children.Clear();
            Find<StackPanel>("ListPanel").Children.Clear();
            renderedDetails = null;
            resettingSearch = true;
            Find<TextBox>("TodaySearch").Text = string.Empty;
            resettingSearch = false;
            renderedTodayView = null;
            checklistOffset = 0;
            checklistKeyboardFocus = null;
            checklistKeyboardGroup = null;
            searchArchiveOpen = true;
            searchOpen = false;
        }
        Find<StackPanel>("TodayControls").Visibility = Visible(todayListing && searchOpen);
        Find<Button>("SearchToggle").Visibility = Visible(todayListing || burndownVisible);
        Find<Button>("BurndownLaunch").Visibility = Visible(todayListing || burndownVisible);
        var searchLabel = searchOpen ? "Close search" : "Find a task";
        AutomationProperties.SetName(Find<Button>("SearchToggle"), searchLabel);
        ToolTipService.SetToolTip(Find<Button>("SearchToggle"), searchLabel);
        var search = Find<TextBox>("TodaySearch").Text.Trim();
        if (search.Length == 0) searchArchiveOpen = true;
        UpdateChecklistScroll(todayListing ? (search.Length == 0 ? "" : "search:" + search) : null);
        if (workspace.Mode != "details" || detailFocusTaskId != workspace.TaskId)
        {
            detailFocusTaskId = null;
            detailFocusAction = null;
        }
        if (!ReferenceEquals(editorFocusDraft, workspace.Draft))
        {
            editorFocusDraft = workspace.Draft;
            editorFocusField = null;
        }
        if (workspaceEditorOpen && workspace.Draft is null)
        {
            workspaceEditorOpen = false;
            operations.CloseEditor();
        }
        if (!connected || workspace.Draft is null)
        {
            Find<StackPanel>("TaskEditorPanel").Children.Clear();
            taskEditor = null;
        }
        Find<Grid>("StartupPanel").Visibility = Visible(startup.IsRestoring);
        Find<ScrollViewer>("SignInPanel").Visibility = Visible(!startup.IsRestoring && !startup.NeedsRetry && client.Session is null && !client.NeedsSignOutRetry);
        Find<Grid>("ConnectionPanel").Visibility = Visible(!startup.IsRestoring && (startup.NeedsRetry || client.NeedsSignOutRetry || client.Session is not null && !connected));
        Find<Button>("RetryConnection").Visibility = Visible(!client.NeedsSignOutRetry);
        Find<Grid>("Workspace").Visibility = Visible(!startup.IsRestoring && connected);
        Find<TextBlock>("OfflineEndpoint").Text = client.Session is { } profile ? profile.Endpoint + "\n" + profile.Username : string.Empty;
        var listing = workspace.Mode == "list";
        if (!todayListing)
        {
            paceTimer.Stop();
            paceLabels.Clear();
            checklistGroups.Clear();
            Find<Grid>("CompletedList").Children.Clear();
            Find<StackPanel>("QueueList").Children.Clear();
            Find<Button>("CompletedToggle").Content = string.Empty;
        }
        if (!connected || !listing || page is not ("upcoming" or "routines")) Find<StackPanel>("ListPanel").Children.Clear();
        if (!connected || workspace.Mode != "details")
        {
            Find<StackPanel>("TaskDetailsPanel").Children.Clear();
            renderedDetails = null;
        }
        if (!connected) Find<TextBlock>("ConnectionDetails").Text = string.Empty;
        if (!connected) { Find<TextBlock>("PageTitle").Text = string.Empty; Find<TextBlock>("PageSubtitle").Text = string.Empty; SetBusy(busy); return; }
        var state = client.State!;
        Find<TextBlock>("PageTitle").Text = page switch { "upcoming" => "Upcoming", "routines" => "Routines", "settings" => "Settings", _ => "Today" };
        Find<TextBlock>("PageSubtitle").Text = page switch
        {
            "upcoming" => "The next scheduled occurrence of each task",
            "routines" => "All active tasks and their schedules",
            "settings" => "Your connection, account and app updates",
            _ => Today.ToDateTime(TimeOnly.MinValue).ToString("dddd, MMMM d")
        };
        Find<StackPanel>("PageHeading").Visibility = Visible(!todayListing && !burndownVisible && workspace.Mode != "details");
        Find<StackPanel>("TodayPanel").Visibility = Visible(todayListing);
        Find<StackPanel>("ListPanel").Visibility = Visible(listing && page is "upcoming" or "routines");
        Find<StackPanel>("SettingsPanel").Visibility = Visible(listing && page == "settings");
        Find<StackPanel>("TaskDetailsPanel").Visibility = Visible(workspace.Mode == "details");
        Find<StackPanel>("TaskEditorPanel").Visibility = Visible(workspace.Mode == "edit");
        Find<Button>("AddTask").Visibility = Visible(listing && page != "settings");
        Find<Button>("RefreshTasks").Visibility = Find<Button>("AddTask").Visibility;
        if (workspace.Mode == "details") RenderDetails();
        if (workspace.Mode == "edit" && workspace.Draft is { } draft)
        {
            Find<TextBlock>("PageTitle").Text = workspace.TaskId is null ? "Add task" : "Edit task";
            Find<TextBlock>("PageSubtitle").Text = "A task name and a schedule. Previous completions stay on your server.";
            if (taskEditor is null)
            {
                taskEditor = new TaskEditor(draft, operations, SaveWorkspaceAsync, CancelWorkspaceEdit, Today, isNew: workspace.TaskId is null);
                Find<StackPanel>("TaskEditorPanel").Children.Add(taskEditor.Panel);
            }
            taskEditor.UpdateScheduleSupport(state.SupportsWeekdays, state.SupportsCompletionWindows, state.SupportsYearlyCompletionWindows);
        }
        foreach (var (name, route, label) in new[] { ("TodayNav", "today", "Today"), ("UpcomingNav", "upcoming", "Upcoming"), ("RoutinesNav", "routines", "Routines"), ("SettingsNav", "settings", "Settings") })
        {
            var nav = Find<Button>(name);
            nav.Background = route == page ? Brush(52, 75, 65) : new SolidColorBrush(Colors.Transparent);
            nav.Foreground = route == page ? Brush(190, 223, 199) : Brush(178, 192, 192);
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(nav, label + (route == page ? ", selected" : string.Empty));
        }
        if (todayListing) RenderChecklist(state, search);
        if (listing && page == "upcoming")
        {
            var rows = state.Upcoming.Select(occurrence => new RowView(occurrence.TaskId, occurrence.Title, ChecklistMetadata(state, occurrence) +
                (occurrence.Deadline is null ? $"  ·  {Schedule(occurrence.Repeat, occurrence.Interval)}"
                    : $"  ·  Opens {occurrence.DueDate}  ·  Resets {occurrence.Deadline}"), occurrence))
                .Select(view => ((object)("upcoming", view), (Func<FrameworkElement>)(() => OccurrenceRow(view.Occurrence!, view.Metadata))));
            SyncChildren(Find<StackPanel>("ListPanel").Children, rows.DefaultIfEmpty(("No upcoming tasks.", () => Secondary("No upcoming tasks."))));
        }
        if (listing && page == "routines")
        {
            var rows = state.Tasks.Select(task =>
            {
                var occurrence = (state.Calendar ?? state.Today).FirstOrDefault(o => o.TaskId == task.Id) ?? state.Upcoming.FirstOrDefault(o => o.TaskId == task.Id);
                var metadata = $"{Schedule(task.Repeat, task.Interval)}  ·  {(task.CompletionWindow ? "Starts" : "First due")} {task.StartDate}";
                var key = new RowView(task.Id, task.Title, metadata, occurrence, CompletionEligible:
                    occurrence is not null && TaskActions.CanComplete(state, occurrence, Today));
                FrameworkElement Create()
                {
                    var row = Row(task.Title, metadata);
                    row.Tag = FocusKey(task.Id, occurrence?.OccurrenceId);
                    row.Click += (_, _) => OpenDetails(task.Id, occurrence?.OccurrenceId);
                    return TaskRow(row, task.Title, task.Id, occurrence);
                }
                return ((object)("routines", key), (Func<FrameworkElement>)Create);
            });
            const string empty = "No tasks yet. Add your first task to get started.";
            SyncChildren(Find<StackPanel>("ListPanel").Children, rows.DefaultIfEmpty((empty, () => Secondary(empty))));
        }
        Find<TextBlock>("ConnectionDetails").Text = client.Session!.Endpoint + "\n" + client.Session.Username;
        SetBusy(busy);
        if (focusedListAction is { Tag: string listKey, FocusState: FocusState.Unfocused } &&
            FindControl(Find<StackPanel>("ListPanel"), listKey) is { } listReplacement)
            listReplacement.Focus(FocusState.Programmatic);
        RestoreChecklistFocus(todayListing);
        if (!busy && restoreWorkspaceFocus)
        {
            restoreWorkspaceFocus = false;
            if (workspace.Mode == "edit" && !refreshing) taskEditor?.FocusField(editorFocusField);
            else if (workspace.Mode == "details" && detailFocusAction is not null)
            {
                if (FindControl(Find<StackPanel>("TaskDetailsPanel"), detailFocusAction) is { FocusState: not FocusState.Unfocused }) return;
                var taskId = workspace.TaskId;
                DispatcherQueue.TryEnqueue(() =>
                {
                    if (closed || busy || !client.IsConnected || workspace.Mode != "details" || workspace.TaskId != taskId) return;
                    var target = FindControl(Find<StackPanel>("TaskDetailsPanel"), detailFocusAction);
                    if (target is { FocusState: FocusState.Unfocused }) target.Focus(FocusState.Programmatic);
                });
            }
        }
    }

    private void SizeChecklist(double paneWidth)
    {
        var width = paneWidth > 0 ? Math.Min(paneWidth, ChecklistMaxWidth) : double.NaN;
        var inset = Math.Clamp(paneWidth * 0.025, 12, 24);
        var controls = Find<StackPanel>("TodayControls");
        controls.Width = width;
        controls.Padding = new Thickness(inset, 8, inset, 0);
        var content = Find<StackPanel>("MainContent");
        if (content.HorizontalAlignment != HorizontalAlignment.Left) return;
        content.Width = width;
        content.Padding = new Thickness(inset, 16, inset, 24);
    }

    private static DateTimeOffset CompletionTime(Occurrence occurrence) => DateTimeOffset.TryParse(occurrence.CompletedAt,
        CultureInfo.InvariantCulture, DateTimeStyles.AssumeUniversal, out var timestamp) ? timestamp : DateTimeOffset.MinValue;

    private void UpdateChecklistScroll(string? view)
    {
        if (view == renderedTodayView) return;
        var scroll = Find<ScrollViewer>("PageScroll");
        if (renderedTodayView == "") checklistOffset = scroll.VerticalOffset;
        renderedTodayView = view;
        var target = view == "" ? checklistOffset : 0;
        DispatcherQueue.TryEnqueue(() =>
        {
            if (closed || view != renderedTodayView) return;
            scroll.UpdateLayout();
            scroll.ChangeView(null, target, null, disableAnimation: true);
        });
    }

    // Retain mounted controls with equal presentation keys; remove obsolete children
    // before inserting replacements so a single changed row doesn't move its neighbors.
    private static bool SyncChildren(UIElementCollection children, IEnumerable<(object Key, Func<FrameworkElement> Create)> views)
    {
        var desired = views.ToArray();
        var keys = desired.Select(view => view.Key).ToHashSet();
        var changed = false;
        for (var i = children.Count - 1; i >= 0; i--)
        {
            if (children[i] is FrameworkElement element && element.Tag is { } key && keys.Contains(key)) continue;
            children.RemoveAt(i);
            changed = true;
        }
        for (var i = 0; i < desired.Length; i++)
        {
            var (key, create) = desired[i];
            if (i < children.Count && Equals(((FrameworkElement)children[i]).Tag, key)) continue;
            var existing = children.Skip(i).OfType<FrameworkElement>().FirstOrDefault(element => Equals(element.Tag, key));
            if (existing is not null) children.Remove(existing);
            var child = existing ?? create();
            child.Tag = key;
            children.Insert(i, child);
            changed = true;
        }
        while (children.Count > desired.Length) { children.RemoveAt(children.Count - 1); changed = true; }
        return changed;
    }

    private void RenderChecklist(DayState state, string search)
    {
        var date = Today;
        var checklist = Find<StackPanel>("QueueList");
        var titleSearch = new TaskTitleSearch(search);
        var completed = state.Today.Where(item => item.Completed).OrderByDescending(CompletionTime).ToArray();
        var shownCompleted = completed.Where(item => titleSearch.Match(item.Title) is not null).ToArray();
        var showCompleted = search.Length == 0 ? completedDisclosure.IsExpanded : searchArchiveOpen;
        var history = Find<Grid>("CompletedList");
        Find<Border>("CompletedPanel").Visibility = Visible(shownCompleted.Length > 0);
        var disclosure = Find<Button>("CompletedToggle");
        var disclosureText = $"{(showCompleted ? "⌄" : "›")}  Completed today  ·  {completed.Length}";
        if (!Equals(disclosure.Content, disclosureText)) disclosure.Content = disclosureText;
        AutomationProperties.SetName(disclosure, $"Completed today, {completed.Length}, {(showCompleted ? "expanded" : "collapsed")}");
        history.Visibility = Visible(showCompleted);

        IEnumerable<(object Key, Func<FrameworkElement> Create)> Rows(IEnumerable<Occurrence> items, DueGroup? group = null)
        {
            foreach (var occurrence in items)
            {
                if (titleSearch.Match(occurrence.Title) is not { } highlights) continue;
                var metadata = ChecklistMetadata(state, occurrence);
                var eligible = occurrence.Completed ? TaskActions.CanUndo(state, occurrence, date) : TaskActions.CanComplete(state, occurrence, date);
                yield return (new RowView(occurrence.TaskId, occurrence.Title, metadata, occurrence, search, eligible),
                    () => OccurrenceRow(occurrence, metadata, checklist: true, highlights: highlights, group: group));
            }
        }
        if (SyncChildren(history.Children, Rows(showCompleted ? shownCompleted : [])))
            ArrangeChecklistRows(history, ChecklistColumns(history.ActualWidth, history.Children.Count));

        paceLabels.Clear();
        var groups = new List<(object Key, Func<FrameworkElement> Create)>();
        var visibleGroups = CalendarChecklist.Groups(state, date)
            .Where(group => search.Length == 0 || group.Items.Any(item => !item.Completed && titleSearch.Match(item.Title) is not null)).ToArray();
        foreach (var group in visibleGroups)
            groups.Add((group.Kind, () => CreateChecklistGroup(group.Kind, group.IsPaced)));
        if (groups.Count == 0 && shownCompleted.Length == 0)
        {
            var empty = search.Length != 0 ? "No tasks match your search." : "No tasks due.";
            groups.Add((empty, () => Secondary(empty)));
        }
        SyncChildren(checklist.Children, groups);
        var visible = groups.Select(group => group.Key).OfType<DueGroup>().ToHashSet();
        foreach (var kind in checklistGroups.Keys.Where(kind => !visible.Contains(kind)).ToArray()) checklistGroups.Remove(kind);
        foreach (var group in visibleGroups)
        {
            var pending = group.Items.Where(item => !item.Completed).ToArray();
            var view = checklistGroups[group.Kind];
            var heading = CalendarChecklist.Heading(group.Kind, date);
            view.Heading.Text = heading;
            view.Count.Text = group.IsPaced ? $"{group.Completed} / {group.Total}" : pending.Length.ToString(CultureInfo.InvariantCulture);
            if (SyncChildren(view.Rows.Children, Rows(pending, group.Kind)))
                ArrangeChecklistRows(view.Rows, ChecklistColumns(view.Rows.ActualWidth, view.Rows.Children.Count));
            var hasRows = view.Rows.Children.Count != 0;
            view.Rows.Visibility = Visible(hasRows);
            view.Empty.Visibility = Visible(!hasRows);
            if (view.Rail is { } rail && view.Pace is { } label)
            {
                rail.Maximum = group.Total;
                rail.Value = group.Completed;
                AutomationProperties.SetName(rail, $"{heading}: {group.Completed} of {group.Total} completed");
                var deadlines = pending.Select(item => ChecklistDue(state, item)).OfType<DateOnly>().ToArray();
                label.Visibility = Visible(deadlines.Length != 0 || pending.Length == 0);
                if (label.Visibility == Visibility.Visible) paceLabels.Add((label, deadlines, group.Kind == DueGroup.Today));
            }
        }
        UpdatePace();
    }

    private Border CreateChecklistGroup(DueGroup kind, bool paced)
    {
        var rows = new Grid { ColumnSpacing = 18 };
        WatchChecklistRows(rows);
        var caption = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 7 };
        var heading = new TextBlock { FontSize = 16, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, VerticalAlignment = VerticalAlignment.Center };
        AutomationProperties.SetHeadingLevel(heading, AutomationHeadingLevel.Level2);
        caption.Children.Add(heading);
        var warm = kind == DueGroup.Overdue;
        if (warm) heading.Foreground = Brush(230, 196, 162);
        var count = new TextBlock { FontSize = 12, Foreground = warm ? Brush(230, 196, 162) : Brush(190, 223, 199) };
        caption.Children.Add(new Border { Background = warm ? Brush(68, 59, 51) : Brush(51, 73, 74), CornerRadius = new(8),
            Padding = new(6, 1, 6, 1), VerticalAlignment = VerticalAlignment.Center, Child = count });
        var header = new Grid { ColumnSpacing = 6, MinHeight = 30 };
        header.ColumnDefinitions.Add(new() { Width = new GridLength(1, GridUnitType.Star) });
        header.ColumnDefinitions.Add(new() { Width = GridLength.Auto });
        header.Children.Add(caption);
        var contents = new StackPanel { Spacing = 3, Children = { header } };
        ProgressBar? rail = null;
        TextBlock? pace = null;
        if (paced)
        {
            rail = new ProgressBar { Minimum = 0, Height = 4, Foreground = Brush(190, 223, 199), Background = Brush(59, 75, 80) };
            contents.Children.Add(rail);
            pace = new TextBlock { FontSize = 13, VerticalAlignment = VerticalAlignment.Center };
            header.Children.Add(pace);
            Grid.SetColumn(pace, 1);
        }
        var empty = Secondary("All tasks complete.");
        contents.Children.Add(rows);
        contents.Children.Add(empty);
        checklistGroups[kind] = new(rows, heading, count, rail, pace, empty);
        return new Border { Child = contents, CornerRadius = new(9), Background = Brush(32, 45, 50), BorderBrush = Brush(51, 70, 75), BorderThickness = new(1), Padding = new(14, 8, 14, 0) };
    }

    private static int ChecklistColumns(double width, int count) => width >= 600 && count >= 3 ? 2 : 1;

    private static void WatchChecklistRows(Grid grid) => grid.SizeChanged += (_, args) =>
    {
        var columns = ChecklistColumns(args.NewSize.Width, grid.Children.Count);
        if (columns != grid.ColumnDefinitions.Count) ArrangeChecklistRows(grid, columns);
    };

    private static void ArrangeChecklistRows(Grid grid, int columns)
    {
        // Move existing elements in row-major order without replacing focused controls.
        grid.ColumnDefinitions.Clear();
        grid.RowDefinitions.Clear();
        for (var i = 0; i < columns; i++) grid.ColumnDefinitions.Add(new() { Width = new GridLength(1, GridUnitType.Star) });
        for (var i = 0; i < grid.Children.Count; i++)
        {
            if (i % columns == 0) grid.RowDefinitions.Add(new() { Height = GridLength.Auto });
            var row = (FrameworkElement)grid.Children[i];
            Grid.SetColumn(row, i % columns);
            Grid.SetRow(row, i / columns);
        }
    }

    private void UpdatePace()
    {
        paceTimer.Stop();
        if (paceLabels.Count == 0 || closed) return;
        var now = DateTimeOffset.Now;
        if (checklistContext.Date != DateOnly.FromDateTime(now.DateTime))
        {
            foreach (var (label, _, _) in paceLabels) label.Text = string.Empty;
            return; // The normal refresh fetches the new date's authoritative cohort.
        }
        var wait = TimeSpan.MaxValue;
        foreach (var (label, deadlines, hourly) in paceLabels)
        {
            var pace = DeadlinePace.At(now, TimeZoneInfo.Local, deadlines, hourly);
            label.Text = pace.Rate == 0 ? "All done" : $"{pace.Rate} {(pace.Rate == 1 ? "task" : "tasks")}/{(hourly ? "hr" : "day")}";
            label.Foreground = pace.Rate >= (hourly ? 3 : 5) ? Brush(245, 173, 164)
                : pace.Rate >= (hourly ? 2 : 3) ? Brush(241, 205, 150) : Brush(190, 223, 199);
            if (pace.Wait < wait) wait = pace.Wait;
        }
        paceTimer.Interval = wait < TimeSpan.FromMilliseconds(20) ? TimeSpan.FromMilliseconds(20) : wait;
        paceTimer.Start();
    }

    private static DateOnly? ChecklistDue(DayState state, Occurrence item) => CalendarChecklist.EffectiveDue(item,
        item.Deadline is null && state.Tasks.Any(task => task.Id == item.TaskId && task.CompletionWindow));

    private static string ChecklistMetadata(DayState state, Occurrence item) => ChecklistDue(state, item) is { } due
        ? CalendarChecklist.FormatDue(state.Date, due)
        : "No scheduled finish date";

    private static string Schedule(string repeat, int interval) => repeat switch
    {
        "daily" => interval == 1 ? "Daily" : $"Every {interval} days",
        "weekly" => interval == 1 ? "Weekly" : $"Every {interval} weeks",
        "monthly" => interval == 1 ? "Monthly" : $"Every {interval} months",
        "yearly" => interval == 1 ? "Yearly" : $"Every {interval} years",
        _ => "Does not repeat"
    };

    private static TextBlock Secondary(string text) => new()
    {
        Text = text, Foreground = Brush(178, 192, 192), FontSize = 12,
        TextWrapping = TextWrapping.Wrap, Margin = new Thickness(0, 4, 0, 4)
    };

    private bool CanAct => !closed && !busy && !operations.IsEditorOpen && !operations.IsRestarting && client.IsConnected;

    private Border OccurrenceRow(Occurrence occurrence, string metadata, bool checklist = false,
        IReadOnlyList<TaskTitleSearch.Span>? highlights = null, DueGroup? group = null)
    {
        var button = Row(occurrence.Title, metadata, highlights, compact: checklist);
        button.Tag = FocusKey(occurrence.TaskId, occurrence.OccurrenceId);
        button.Click += (_, _) => OpenDetails(occurrence.TaskId, occurrence.OccurrenceId);
        if (!checklist) return TaskRow(button, occurrence.Title, occurrence.TaskId, occurrence);
        AutomationProperties.SetName(button, occurrence.Title);
        if (metadata.Length != 0) AutomationProperties.SetHelpText(button, metadata);
        var layout = RowLayout();
        layout.ColumnSpacing = 2;
        layout.ColumnDefinitions[0].Width = GridLength.Auto;
        layout.ColumnDefinitions[1].Width = new GridLength(1, GridUnitType.Star);
        Grid.SetColumn(button, 1);
        layout.Children.Add(CompletionCheckbox(occurrence, details: false, group: group));
        layout.Children.Add(button);
        return RowBorder(layout);
    }

    private static Grid RowLayout()
    {
        var layout = new Grid { ColumnSpacing = 8 };
        layout.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        layout.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        return layout;
    }

    private static Border RowBorder(Grid layout) => new() { Child = layout, BorderBrush = Brush(59, 75, 80), BorderThickness = new Thickness(0, 0, 0, 1) };

    private Border TaskRow(Button button, string title, string taskId, Occurrence? occurrence)
    {
        var options = new Button { Style = (Style)root.Resources["TaskOptionsButton"], Tag = "menu:" + button.Tag };
        NameTaskOptions(options, title);
        AttachTaskMenu(button, options, taskId, occurrence);
        var layout = RowLayout();
        Grid.SetColumn(options, 1);
        layout.Children.Add(button);
        layout.Children.Add(options);
        return RowBorder(layout);
    }

    private CheckBox CompletionCheckbox(Occurrence occurrence, bool details, DueGroup? group = null)
    {
        var date = Today;
        var state = client.State;
        var session = client.Session;
        var completed = occurrence.Completed;
        var eligible = completed ? TaskActions.CanUndo(state, occurrence, date) : TaskActions.CanComplete(state, occurrence, date);
        var key = details ? "details:checkbox" : "check:" + occurrence.OccurrenceId;
        var check = new CheckBox { MinWidth = 0, Width = details ? 38 : 32, VerticalAlignment = VerticalAlignment.Center,
            IsChecked = completed, IsTabStop = eligible, Tag = new CompletionAction(key, eligible), IsEnabled = eligible && !busy };
        if (details)
        {
            // The WinUI native box is 20 DIP. Scale its visual without changing Today rows.
            check.RenderTransform = new ScaleTransform { ScaleX = 1.4, ScaleY = 1.4, CenterX = 0, CenterY = 16 };
        }
        var name = !eligible && completed ? $"{occurrence.Title}, completed; cannot be undone"
            : completed ? $"Restore {occurrence.Title}" : $"Complete {occurrence.Title}";
        AutomationProperties.SetName(check, name);
        if (!eligible) return check;
        async Task ToggleAsync()
        {
            if (check.IsChecked == completed) return;
            check.IsChecked = completed; // Snapshot confirmation, not pending UI state.
            if (!CanAct || Today != date || !ReferenceEquals(session, client.Session) || !check.IsLoaded) return;
            if (details ? workspace.Mode != "details" || workspace.OccurrenceId != occurrence.OccurrenceId
                : workspace.Mode != "list" || page != "today") return;
            if (!details) { checklistKeyboardFocus = key; checklistKeyboardGroup = group; }
            await RunAsync(ct => ChangeCompletionAsync(session, occurrence, date, undo: completed, ct));
        }
        check.Checked += async (_, _) => await ToggleAsync();
        check.Unchecked += async (_, _) => await ToggleAsync();
        return check;
    }

    // Resolve after waiting for the read: do not send a write for a retired
    // occurrence, or discard a click merely because refresh replaced the snapshot.
    private Task ChangeCompletionAsync(SessionProfile? session, Occurrence invoked, DateOnly date, bool undo, CancellationToken ct)
    {
        var state = client.State;
        var occurrence = state?.Today.FirstOrDefault(item => item.OccurrenceId == invoked.OccurrenceId &&
            item.TaskId == invoked.TaskId && item.DueDate == invoked.DueDate && item.Deadline == invoked.Deadline);
        if (!ReferenceEquals(session, client.Session) || Today != date || occurrence is null ||
            !(undo ? TaskActions.CanUndo(state, occurrence, date) : TaskActions.CanComplete(state, occurrence, date)))
            throw new TaskChangedException("The occurrence changed while refreshing. Review the latest checklist before trying again.");
        return undo ? client.UndoAsync(occurrence, date, ct) : client.CompleteAsync(occurrence, date, ct);
    }

    private void OpenDetails(string taskId, string? occurrenceId)
    {
        if (!CanAct || client.State?.Tasks.All(t => t.Id != taskId) != false) return;
        returnFocus = FocusKey(taskId, occurrenceId);
        workspace.OpenTask(taskId, page, occurrenceId);
        Render();
        FocusFirst(Find<StackPanel>("TaskDetailsPanel"));
    }

    private void BackToList()
    {
        if (busy) return;
        page = workspace.Back();
        Render();
        DispatcherQueue.TryEnqueue(() =>
        {
            var target = FindControl(Find<StackPanel>("MainContent"), returnFocus);
            (target ?? Find<Button>(page switch { "upcoming" => "UpcomingNav", "routines" => "RoutinesNav", _ => "TodayNav" })).Focus(FocusState.Programmatic);
        });
    }

    private void CaptureWorkspaceFocus()
    {
        if (root.XamlRoot is null) return;
        if (FocusManager.GetFocusedElement(root.XamlRoot) is Control focused)
        {
            var key = focused.Tag is CompletionAction action ? action.Key : focused.Tag as string;
            if (page == "today" && workspace.Mode == "list" && key is not null)
                checklistKeyboardFocus = key;
            if (workspace.Mode == "details" && key?.StartsWith("details:", StringComparison.Ordinal) == true)
            {
                detailFocusTaskId = workspace.TaskId;
                detailFocusAction = key;
                restoreWorkspaceFocus = true;
            }
        }
        if (workspace.Mode == "edit" && taskEditor?.FocusedField is { } field)
        {
            editorFocusDraft = workspace.Draft;
            editorFocusField = field;
            restoreWorkspaceFocus = true;
        }
    }

    private void RestoreChecklistFocus(bool visible)
    {
        if (busy || checklistKeyboardFocus is not { } target) return;
        checklistKeyboardFocus = null;
        var context = checklistContext;
        var group = checklistKeyboardGroup;
        checklistKeyboardGroup = null;
        if (!visible || FindControl(Find<StackPanel>("TodayPanel"), target) is { FocusState: not FocusState.Unfocused }) return;
        DispatcherQueue.TryEnqueue(() =>
        {
            if (!CanAct || page != "today" || workspace.Mode != "list" || context != checklistContext) return;
            var search = Find<TextBox>("TodaySearch");
            if (search.FocusState != FocusState.Unfocused) return;
            var control = FindControl(Find<StackPanel>("TodayPanel"), target);
            if (control is null && group is { } kind && client.State is { } state)
            {
                var next = CalendarChecklist.Groups(state, Today).FirstOrDefault(g => g.Kind == kind)?.Items.FirstOrDefault(i => !i.Completed);
                if (next is not null) control = FindControl(Find<StackPanel>("QueueList"), "check:" + next.OccurrenceId);
            }
            control ??= Find<Border>("CompletedPanel").Visibility == Visibility.Visible ? Find<Button>("CompletedToggle") : Find<Button>("SearchToggle");
            if (control.FocusState == FocusState.Unfocused) control.Focus(FocusState.Programmatic);
        });
    }

    private static string FocusKey(string taskId, string? occurrenceId) => "task:" + taskId + ":" + occurrenceId;
    private static Control? FindControl(DependencyObject parent, string? key)
    {
        for (var i = 0; i < VisualTreeHelper.GetChildrenCount(parent); i++)
        {
            var child = VisualTreeHelper.GetChild(parent, i);
            if (child is UIElement element && element.Visibility == Visibility.Collapsed) continue;
            if (child is Control { IsEnabled: true } control && key is not null &&
                (control.Tag is CompletionAction action ? action.Key : control.Tag as string) == key) return control;
            if (FindControl(child, key) is { } found) return found;
        }
        return null;
    }

    private void FocusFirst(StackPanel panel) => DispatcherQueue.TryEnqueue(() => FindControl(panel, "details:back")?.Focus(FocusState.Programmatic));

    private void RenderDetails()
    {
        var panel = Find<StackPanel>("TaskDetailsPanel");
        var task = workspace.ResolveTask(client.State);
        var occurrence = workspace.ResolveOccurrence(client.State);
        var eligible = occurrence is not null && (occurrence.Completed ? TaskActions.CanUndo(client.State, occurrence, Today)
            : TaskActions.CanComplete(client.State, occurrence, Today));
        var snapshot = (task is null ? null : task with { Weekdays = null },
            task?.Weekdays is { } daysOfWeek ? string.Join(",", daysOfWeek) : null, occurrence, eligible);
        if (renderedDetails == snapshot) return;
        renderedDetails = snapshot;
        panel.Children.Clear();
        var back = new Button { Content = "← Back", Tag = "details:back" };
        back.Click += (_, _) => BackToList();
        var toolbar = RowLayout();
        toolbar.Children.Add(back);
        panel.Children.Add(toolbar);
        if (task is null && occurrence is null) { panel.Children.Add(Secondary("This task is no longer available. Return to the list.")); return; }
        if (task is not null)
        {
            var edit = new Button { Content = new FontIcon { Glyph = "\uE70F", FontSize = 16 }, MinWidth = 36, Tag = "details:edit" };
            AutomationProperties.SetName(edit, "Edit task");
            ToolTipService.SetToolTip(edit, "Edit task");
            edit.Click += async (_, _) => await EditAsync(task.Id);
            var options = new Button { Style = (Style)root.Resources["TaskOptionsButton"], Tag = "details:options" };
            NameTaskOptions(options, task.Title);
            var menu = new MenuFlyout();
            var delete = new MenuFlyoutItem { Text = "Delete task" };
            delete.Click += async (_, _) =>
            {
                if (options.IsLoaded && workspace.Mode == "details" && workspace.TaskId == task.Id) await ArchiveAsync(task.Id);
            };
            menu.Items.Add(delete);
            options.Flyout = menu;
            var commands = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 6 };
            commands.Children.Add(edit);
            commands.Children.Add(options);
            Grid.SetColumn(commands, 1);
            toolbar.Children.Add(commands);
        }
        var title = new TextBlock { Text = task?.Title ?? occurrence!.Title, FontSize = 32, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold,
            TextWrapping = TextWrapping.Wrap, VerticalAlignment = VerticalAlignment.Center };
        AutomationProperties.SetHeadingLevel(title, AutomationHeadingLevel.Level1);
        var heading = RowLayout();
        if (occurrence is not null && (occurrence.Completed || TaskActions.CanComplete(client.State, occurrence, Today)))
        {
            heading.ColumnDefinitions[0].Width = GridLength.Auto;
            heading.ColumnDefinitions[1].Width = new GridLength(1, GridUnitType.Star);
            heading.Children.Add(CompletionCheckbox(occurrence, details: true));
            Grid.SetColumn(title, 1);
        }
        heading.Children.Add(title);
        panel.Children.Add(heading);
        var schedule = new StackPanel { Spacing = 6 };
        schedule.Children.Add(new TextBlock { Text = "Schedule", FontSize = 18, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold });
        var recurrence = Schedule(task?.Repeat ?? occurrence!.Repeat, task?.Interval ?? occurrence!.Interval);
        if (task?.Weekdays is { Count: > 0 } days) recurrence += " · " + string.Join(", ", days.Select(day => ((DayOfWeek)(day % 7)).ToString()[..3]));
        schedule.Children.Add(Secondary("Repeat: " + recurrence));
        if (occurrence?.Deadline is not null && CalendarChecklist.EffectiveDue(occurrence) is { } due)
        {
            schedule.Children.Add(Secondary("Opens: " + occurrence.DueDate));
            schedule.Children.Add(Secondary("Finish by: " + CalendarChecklist.FormatDate(due) + " · End of day"));
        }
        else if (task?.CompletionWindow == true)
        {
            schedule.Children.Add(Secondary("Opens: " + (occurrence?.DueDate ?? task.StartDate)));
            schedule.Children.Add(Secondary("No scheduled finish date"));
        }
        else schedule.Children.Add(Secondary("Due: " + (occurrence?.DueDate ?? task?.StartDate)));
        panel.Children.Add(new Border { Child = schedule, CornerRadius = new(12), Background = Brush(36, 52, 59), BorderBrush = Brush(59, 75, 80), BorderThickness = new(1), Padding = new(16) });
    }

    private static Button Row(string title, string metadata, IReadOnlyList<TaskTitleSearch.Span>? highlights = null, bool compact = false)
    {
        var titleText = new TextBlock { Text = title, FontSize = compact ? 17 : 16, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, TextWrapping = TextWrapping.Wrap, VerticalAlignment = VerticalAlignment.Center };
        if (highlights is { Count: > 0 })
        {
            var highlighter = new TextHighlighter { Background = Brush(190, 223, 199), Foreground = Brush(31, 57, 43) };
            foreach (var span in highlights)
                highlighter.Ranges.Add(new TextRange { StartIndex = span.Start, Length = span.Length });
            titleText.TextHighlighters.Add(highlighter);
        }
        var body = new StackPanel { Spacing = compact ? 1 : 4, VerticalAlignment = VerticalAlignment.Center, Children = { titleText } };
        if (metadata.Length != 0)
        {
            var label = Secondary(metadata);
            if (compact)
            {
                label.Margin = new Thickness(0);
                label.FontSize = 13;
            }
            body.Children.Add(label);
        }

        return new Button
        {
            Content = body, HorizontalAlignment = HorizontalAlignment.Stretch,
            HorizontalContentAlignment = HorizontalAlignment.Stretch, Padding = compact ? new Thickness(7, 7, 4, 7) : new Thickness(4, 13, 4, 13),
            MinHeight = compact ? 56 : 0,
            Background = new SolidColorBrush(Colors.Transparent), BorderThickness = new Thickness(0), CornerRadius = new CornerRadius(0)
        };
    }
}