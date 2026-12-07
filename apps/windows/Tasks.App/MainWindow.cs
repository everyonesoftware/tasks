using Microsoft.UI;
using DispatcherQueueTimer = Microsoft.UI.Dispatching.DispatcherQueueTimer;
using Microsoft.UI.Xaml;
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

internal sealed class MainWindow : Window
{
    private readonly Grid root;
    private readonly TasksClient client;
    private readonly WindowsUpdateController updates;
    private readonly WindowsUpdatesPanel updatesPanel;
    private readonly CancellationTokenSource lifetime = new();
    private readonly DispatcherQueueTimer refreshTimer;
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
    private Occurrence? latestCompletion;
    private (string Id, bool Focus)? checklistKeyboardFocus;
    private sealed record ChecklistAction(Occurrence Item, bool Focus, bool Eligible);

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
        operations.Changed += () => { if (!closed) SetBusy(busy); };
        WireControls();
        refreshTimer = DispatcherQueue.CreateTimer();
        refreshTimer.Interval = TimeSpan.FromSeconds(30);
        refreshTimer.Tick += async (_, _) =>
        {
            if (client.Session is not null) await RunAsync(ct => client.RefreshAsync(Today, ct), allowDuringEditor: true);
        };
        root.Loaded += async (_, _) =>
        {
            if (initialized) return;
            initialized = true;
            await RunAsync(RestoreSessionAsync);
            if (!closed) refreshTimer.Start();
        };
        Activated += async (_, args) =>
        {
            if (initialized && args.WindowActivationState != WindowActivationState.Deactivated && client.Session is not null)
                await RunAsync(ct => client.RefreshAsync(Today, ct), allowDuringEditor: true);
        };
        Closed += (_, _) =>
        {
            closed = true;
            refreshTimer.Stop();
            lifetime.Cancel();
            updatesPanel.Dispose();
            updates.Dispose();
        };
        root.SizeChanged += (_, args) =>
        {
            var sidebar = args.NewSize.Width < 900 ? 170 : 204;
            Find<ColumnDefinition>("SidebarWidth").Width = new GridLength(sidebar);
            var width = Math.Max(0, Math.Min(1000, args.NewSize.Width - sidebar));
            var inset = args.NewSize.Width < 900 ? 24 : 40;
            Find<StackPanel>("MainContent").Width = width;
            Find<StackPanel>("MainContent").Padding = new Thickness(inset, 24, inset, 32);
            Find<StackPanel>("TodayControls").Width = width;
            Find<StackPanel>("TodayControls").Padding = new Thickness(inset, 20, inset, 0);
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
        Find<TextBox>("TodaySearch").TextChanged += (_, _) =>
        {
            if (!resettingSearch && page == "today" && workspace.Mode == "list" && client.IsConnected) Render();
        };
        Find<Button>("CompletedToggle").Click += (_, _) =>
        {
            if (CanAct) { completedDisclosure.Toggle(); Render(); }
        };
        Find<Button>("QuickUndo").Click += async (_, _) =>
        {
            var date = Today;
            if (CanAct && latestCompletion is { } occurrence && TaskActions.CanUndo(client.State, occurrence, date))
                await RunAsync(ct => client.UndoAsync(occurrence, date, ct));
        };
        Find<Button>("ClearCurrent").Click += (_, _) =>
        {
            if (!CanAct) return;
            client.ClearCurrent();
            Render();
            Find<TextBox>("TodaySearch").Focus(FocusState.Programmatic);
        };
        Find<Button>("SignIn").Click += async (_, _) => await SignInAsync();
        Find<PasswordBox>("Password").KeyDown += async (_, args) =>
        {
            if (args.Key == VirtualKey.Enter) { args.Handled = true; await SignInAsync(); }
        };
        Find<TextBox>("ServerUrl").TextChanged += (_, _) =>
            Find<TextBlock>("DevelopmentWarning").Visibility = Visible(Find<TextBox>("ServerUrl").Text.Trim().StartsWith("http:", StringComparison.OrdinalIgnoreCase));
        foreach (var (name, route) in new[] { ("TodayNav", "today"), ("UpcomingNav", "upcoming"), ("RoutinesNav", "routines"), ("SettingsNav", "settings") })
            Find<Button>(name).Click += (_, _) => { if (!CanAct) return; workspace.Back(); page = route; Render(); };
        Find<Button>("CurrentTitleActions").Click += (_, _) =>
        {
            if (client.Current is { } current) OpenDetails(current.TaskId, current.OccurrenceId);
        };
        Find<Button>("MarkDone").Click += async (_, _) =>
        {
            var occurrence = client.Current;
            var date = Today;
            if (CanAct && occurrence is not null && TaskActions.CanComplete(client.State, occurrence, date))
                await RunAsync(ct => client.CompleteAsync(occurrence, date, ct));
        };
        Find<Button>("NotNow").Click += (_, _) =>
        {
            if (CanAct && client.Current is { } current && TaskActions.CanFocus(client.State, current, Today))
            {
                client.NotNow();
                Render();
            }
        };
        Find<Button>("AddTask").Click += async (_, _) => await AddAsync();
        Find<Button>("Refresh").Click += async (_, _) => await RunAsync(ct => client.RefreshAsync(Today, ct), "Connection verified.");
        Find<Button>("RetryConnection").Click += async (_, _) => await RunAsync(
            ct => startup.NeedsRetry ? RestoreSessionAsync(ct) : client.RefreshAsync(Today, ct), allowDuringEditor: true);
        Find<Button>("SignOut").Click += async (_, _) => await SignOutAsync();
        Find<Button>("OfflineSignOut").Click += async (_, _) => await SignOutAsync();
    }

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
    }, "Signed out on this device.", allowDuringEditor: true);

    private Task AddAsync()
    {
        if (closed || !client.IsConnected || !operations.TryOpenEditor()) return Task.CompletedTask;
        workspaceEditorOpen = true;
        workspace.BeginAdd(page, Today);
        Render();
        taskEditor?.FocusName();
        return Task.CompletedTask;
    }

    private void AttachTaskMenu(Button button, Button options, string taskId, Occurrence? occurrence)
    {
        var menu = new MenuFlyout();
        var state = client.State;
        var origin = page;
        var date = Today;
        // A flyout can outlive the rendering that created its target.
        bool IsMenuTargetLive() => CanAct && workspace.Mode == "list" && page == origin && Today == date
            && ReferenceEquals(state, client.State) && button.IsLoaded && button.ContextFlyout == menu;
        bool CanSetCurrent() => occurrence is not null && client.Current?.OccurrenceId != occurrence.OccurrenceId
            && TaskActions.CanFocus(client.State, occurrence, Today);
        bool CanMarkDone() => occurrence is not null
            && TaskActions.CanComplete(client.State, occurrence, date);

        var setCurrent = new MenuFlyoutItem { Text = "Set Current", IsEnabled = CanSetCurrent() };
        setCurrent.Click += (_, _) =>
        {
            if (!IsMenuTargetLive() || !CanSetCurrent()) return;
            client.Select(occurrence!.OccurrenceId);
            page = "today";
            Render();
        };
        var markDone = new MenuFlyoutItem { Text = "Mark Done", IsEnabled = CanMarkDone() };
        markDone.Click += async (_, _) =>
        {
            if (!IsMenuTargetLive() || !CanMarkDone()) return;
            await RunAsync(ct => client.CompleteAsync(occurrence!, date, ct), "Task completed.");
        };
        var delete = new MenuFlyoutItem { Text = "Delete" };
        delete.Click += async (_, _) => { if (IsMenuTargetLive()) await ArchiveAsync(taskId); };
        var view = new MenuFlyoutItem { Text = "View" };
        view.Click += (_, _) => { if (IsMenuTargetLive()) OpenDetails(taskId, occurrence?.OccurrenceId); };
        var edit = new MenuFlyoutItem { Text = "Edit" };
        edit.Click += async (_, _) => { if (IsMenuTargetLive()) await EditAsync(taskId, occurrence?.OccurrenceId); };
        menu.Items.Add(markDone);
        menu.Items.Add(setCurrent);
        menu.Items.Add(view);
        menu.Items.Add(edit);
        menu.Items.Add(delete);
        button.ContextFlyout = menu;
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

    private void CancelWorkspaceEdit()
    {
        if (busy || !workspaceEditorOpen) return;
        workspace.CancelEdit();
        workspaceEditorOpen = false;
        operations.CloseEditor();
        Render();
        if (workspace.Mode == "details") FocusFirst(Find<StackPanel>("TaskDetailsPanel"));
        else Find<Button>("AddTask").Focus(FocusState.Programmatic);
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
                    await RunAsync(ct => client.ArchiveTaskAsync(taskId, date, ct), "Task deleted.", editorSubmission: true);
            }
            finally { operations.Changed -= Update; }
        }
        catch (Exception) { if (!closed) Find<TextBlock>("Notice").Text = "Could not delete the task."; }
        finally { operations.CloseEditor(); if (!closed) Render(); }
    }

    private async Task<bool> RunAsync(Func<CancellationToken, Task> action, string? success = null,
        bool allowDuringEditor = false, bool editorSubmission = false)
    {
        if (busy || closed) return false;
        CaptureWorkspaceFocus(); // Capture before the operation gate disables native controls.
        try
        {
            var completed = await operations.ExecuteAsync(async () =>
            {
                Find<TextBlock>("Notice").Text = string.Empty;
                try { await action(lifetime.Token); }
                finally { if (!closed) Render(); }
            }, allowDuringEditor, editorSubmission);
            if (completed && !closed && success is not null) Find<TextBlock>("Notice").Text = success;
            return completed;
        }
        catch (OperationCanceledException)
        {
            if (!closed) Find<TextBlock>("Notice").Text = "Operation cancelled. Refresh to confirm the server state.";
        }
        catch (TasksClientException error)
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
        Find<Button>("CurrentTitleActions").IsEnabled = enabled && client.Current is not null;
        Find<Button>("NotNow").IsEnabled = enabled && client.Current is not null && client.Waiting.Count > 1;
        SetControlsEnabled(Find<Grid>("ConnectionPanel"), !value && !operations.IsRestarting);
        SetControlsEnabled(Find<StackPanel>("TaskEditorPanel"), !value && !operations.IsRestarting);
        taskEditor?.UpdateSubmission(operations);
        Find<ProgressBar>("BusyProgress").Visibility = Visible(value);
        RenderUpdates();
    }

    private static void SetControlsEnabled(DependencyObject parent, bool enabled)
    {
        for (var i = 0; i < VisualTreeHelper.GetChildrenCount(parent); i++)
        {
            var child = VisualTreeHelper.GetChild(parent, i);
            if (child is Control control && control is not ScrollViewer)
            {
                // The search caret stays live during background refresh.
                if (control.Name != "TodaySearch") control.IsEnabled = enabled && (control.Tag is not ChecklistAction action || action.Eligible);
            }
            else SetControlsEnabled(child, enabled);
        }
    }

    private void Render()
    {
        CaptureWorkspaceFocus();
        RenderUpdates();
        var connected = client.IsConnected && client.State is not null && !operations.IsSigningOut
            && client.State.Date == Today.ToString("yyyy-MM-dd");
        operations.SetConnected(connected);
        completedDisclosure.Update(operations.IsSigningOut ? null : client.Session, Today);
        workspace.Update(operations.IsSigningOut ? null : client.Session, Today, client.State);
        var todayListing = connected && workspace.Mode == "list" && page == "today";
        var context = (connected ? client.Session : null, Today);
        if (context != checklistContext)
        {
            checklistContext = context;
            resettingSearch = true;
            Find<TextBox>("TodaySearch").Text = string.Empty;
            resettingSearch = false;
            renderedTodayView = null;
            checklistOffset = 0;
            checklistKeyboardFocus = null;
        }
        Find<StackPanel>("TodayControls").Visibility = Visible(todayListing);
        var completed = todayListing ? client.State!.Today.Where(item => item.Completed).OrderByDescending(CompletionTime).ToArray() : [];
        var showCompleted = completedDisclosure.IsExpanded && completed.Length > 0;
        if (todayListing && completedDisclosure.IsExpanded && !showCompleted) completedDisclosure.Toggle();
        var search = Find<TextBox>("TodaySearch").Text.Trim();
        UpdateChecklistScroll(todayListing ? (showCompleted ? "history" : search.Length == 0 ? "" : "search:" + search) : null);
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
        // Always clear detached native views too; hidden controls are not a task cache.
        var currentButton = Find<Button>("CurrentTitleActions");
        var currentOptions = Find<Button>("CurrentTaskOptions");
        currentButton.ContextFlyout?.Hide();
        currentButton.ContextFlyout = null;
        currentOptions.Flyout = null;
        currentOptions.Visibility = Visibility.Collapsed;
        Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(currentOptions, string.Empty);
        Find<StackPanel>("QueueList").Children.Clear();
        Find<StackPanel>("CompletedList").Children.Clear();
        Find<StackPanel>("ListPanel").Children.Clear();
        Find<StackPanel>("TaskDetailsPanel").Children.Clear();
        Find<TextBlock>("CurrentTitle").Text = string.Empty;
        Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(currentButton, string.Empty);
        Find<TextBlock>("ProgressText").Text = string.Empty;
        Find<TextBlock>("ConnectionDetails").Text = string.Empty;
        Find<ProgressBar>("DailyProgress").Value = 0;
        Find<Button>("CompletedToggle").Content = string.Empty;
        Find<TextBlock>("LatestCompletion").Text = string.Empty;
        latestCompletion = null;
        if (!connected) { Find<TextBlock>("PageTitle").Text = string.Empty; Find<TextBlock>("PageSubtitle").Text = string.Empty; SetBusy(busy); return; }
        var state = client.State!;
        Find<TextBlock>("PageTitle").Text = page switch { "upcoming" => "Upcoming", "routines" => "Routines", "settings" => "Settings", _ => showCompleted ? "Completed today" : "Today" };
        Find<TextBlock>("PageSubtitle").Text = page switch
        {
            "upcoming" => "The next scheduled occurrence of each task",
            "routines" => "All active tasks and their schedules",
            "settings" => "Your connection, account and app updates",
            _ => Today.ToDateTime(TimeOnly.MinValue).ToString("dddd, MMMM d")
        };
        var listing = workspace.Mode == "list";
        Find<StackPanel>("TodayPanel").Visibility = Visible(todayListing);
        Find<StackPanel>("ListPanel").Visibility = Visible(listing && page is "upcoming" or "routines");
        Find<StackPanel>("SettingsPanel").Visibility = Visible(listing && page == "settings");
        Find<StackPanel>("TaskDetailsPanel").Visibility = Visible(workspace.Mode == "details");
        Find<StackPanel>("TaskEditorPanel").Visibility = Visible(workspace.Mode == "edit");
        Find<Button>("AddTask").Visibility = Visible(listing && page != "settings");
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
            taskEditor.UpdateScheduleSupport(state.SupportsWeekdays, state.SupportsCompletionWindows);
        }
        foreach (var (name, route, label) in new[] { ("TodayNav", "today", "Today"), ("UpcomingNav", "upcoming", "Upcoming"), ("RoutinesNav", "routines", "Routines"), ("SettingsNav", "settings", "Settings") })
        {
            var nav = Find<Button>(name);
            nav.Background = route == page ? Brush(52, 75, 65) : new SolidColorBrush(Colors.Transparent);
            nav.Foreground = route == page ? Brush(190, 223, 199) : Brush(178, 192, 192);
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(nav, label + (route == page ? ", selected" : string.Empty));
        }
        Find<TextBlock>("ProgressText").Text = $"{state.Progress.Completed} of {state.Progress.Total} completed";
        Find<ProgressBar>("DailyProgress").Maximum = Math.Max(1, state.Progress.Total);
        Find<ProgressBar>("DailyProgress").Value = state.Progress.Completed;
        var current = todayListing && !showCompleted ? client.Current : null;
        Find<Border>("CurrentCard").Visibility = Visible(current is not null);
        if (current is not null)
        {
            Find<TextBlock>("CurrentTitle").Text = "Current: " + current.Title;
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(currentButton, "Current: " + current.Title);
            AttachTaskMenu(currentButton, currentOptions, current.TaskId, current);
            NameTaskOptions(currentOptions, current.Title);
            currentOptions.Visibility = Visibility.Visible;
        }
        Find<TextBox>("TodaySearch").Visibility = Visible(!showCompleted);
        latestCompletion = completed.FirstOrDefault();
        Find<Grid>("CompletedPanel").Visibility = Visible(latestCompletion is not null);
        Find<Button>("QuickUndo").Visibility = Visible(latestCompletion is { } latest && TaskActions.CanUndo(state, latest, Today));
        Find<TextBlock>("LatestCompletion").Text = latestCompletion is null ? string.Empty : "Just completed: " + latestCompletion.Title;
        Find<Button>("CompletedToggle").Content = showCompleted ? "Back to checklist" : $"Completed today ({completed.Length})";
        Find<StackPanel>("QueueList").Visibility = Visible(!showCompleted);
        Find<StackPanel>("CompletedList").Visibility = Visible(showCompleted);
        if (showCompleted)
        {
            foreach (var occurrence in completed)
                Find<StackPanel>("CompletedList").Children.Add(OccurrenceRow(occurrence, "Completed today"));
        }
        else if (todayListing)
        {
            var checklist = Find<StackPanel>("QueueList");
            var titleSearch = new TaskTitleSearch(search);
            foreach (var occurrence in client.Waiting)
                if (titleSearch.Match(occurrence.Title) is { } highlights)
                    checklist.Children.Add(OccurrenceRow(occurrence, Metadata(occurrence), checklist: true, highlights: highlights));
            if (checklist.Children.Count == 0)
                checklist.Children.Add(Secondary(search.Length != 0 ? "No tasks match your search." : "Nothing waiting."));
        }
        if (page == "upcoming")
        {
            foreach (var occurrence in state.Upcoming)
                Find<StackPanel>("ListPanel").Children.Add(OccurrenceRow(occurrence, occurrence.Deadline is null
                    ? $"{occurrence.DueDate}  ·  {Schedule(occurrence.Repeat, occurrence.Interval)}"
                    : $"Opens {occurrence.DueDate}  ·  Resets {occurrence.Deadline}"));
            if (state.Upcoming.Count == 0) Find<StackPanel>("ListPanel").Children.Add(Secondary("No upcoming tasks."));
        }
        if (page == "routines")
        {
            foreach (var task in state.Tasks)
            {
                var occurrence = state.Today.FirstOrDefault(o => o.TaskId == task.Id) ?? state.Upcoming.FirstOrDefault(o => o.TaskId == task.Id);
                var metadata = $"{Schedule(task.Repeat, task.Interval)}  ·  {(task.CompletionWindow ? "Starts" : "First due")} {task.StartDate}";
                var row = Row(task.Title, metadata);
                row.Tag = FocusKey(task.Id, occurrence?.OccurrenceId);
                row.Click += (_, _) => OpenDetails(task.Id, occurrence?.OccurrenceId);
                Find<StackPanel>("ListPanel").Children.Add(TaskRow(row, task.Title, task.Id, occurrence));
            }
            if (state.Tasks.Count == 0) Find<StackPanel>("ListPanel").Children.Add(Secondary("No tasks yet. Add your first task to get started."));
        }
        Find<TextBlock>("ConnectionDetails").Text = client.Session!.Endpoint + "\n" + client.Session.Username;
        SetBusy(busy);
        RestoreChecklistFocus(todayListing && !showCompleted);
        if (!busy && restoreWorkspaceFocus)
        {
            restoreWorkspaceFocus = false;
            if (workspace.Mode == "edit") taskEditor?.FocusField(editorFocusField);
            else if (workspace.Mode == "details" && detailFocusAction is not null)
            {
                var taskId = workspace.TaskId;
                DispatcherQueue.TryEnqueue(() =>
                {
                    if (closed || busy || !client.IsConnected || workspace.Mode != "details" || workspace.TaskId != taskId) return;
                    (FindButton(Find<StackPanel>("TaskDetailsPanel"), detailFocusAction)
                        ?? Find<StackPanel>("TaskDetailsPanel").Children.OfType<Button>().FirstOrDefault())?.Focus(FocusState.Programmatic);
                });
            }
        }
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

    private static string Metadata(Occurrence occurrence) => $"{Schedule(occurrence.Repeat, occurrence.Interval)}  ·  {(occurrence.Deadline is { } reset ? "Resets " + reset : occurrence.Overdue ? "Overdue · " + occurrence.DueDate : "Due today")}";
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
        IReadOnlyList<TaskTitleSearch.Span>? highlights = null)
    {
        var button = Row(occurrence.Title, metadata, highlights);
        button.Tag = FocusKey(occurrence.TaskId, occurrence.OccurrenceId);
        button.Click += (_, _) => OpenDetails(occurrence.TaskId, occurrence.OccurrenceId);
        return TaskRow(button, occurrence.Title, occurrence.TaskId, occurrence, checklist);
    }

    private Border TaskRow(Button button, string title, string taskId, Occurrence? occurrence, bool checklist = false)
    {
        var options = new Button { Style = (Style)root.Resources["TaskOptionsButton"] };
        NameTaskOptions(options, title);
        AttachTaskMenu(button, options, taskId, occurrence);
        var layout = new Grid { ColumnSpacing = 8 };
        layout.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        layout.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        Grid.SetColumn(options, 1);
        layout.Children.Add(button);
        layout.Children.Add(options);
        if (checklist && occurrence is not null) AddChecklistActions(layout, button, options, occurrence);
        return new Border { Child = layout, BorderBrush = Brush(59, 75, 80), BorderThickness = new Thickness(0, 0, 0, 1) };
    }

    private void AddChecklistActions(Grid layout, Button title, Button options, Occurrence occurrence)
    {
        var date = Today;
        var state = client.State;
        var eligible = TaskActions.CanComplete(state, occurrence, date);
        bool CanInvoke() => CanAct && page == "today" && workspace.Mode == "list" && Today == date && title.IsLoaded
            && ReferenceEquals(state, client.State) && TaskActions.CanComplete(client.State, occurrence, date);
        var check = new CheckBox { MinWidth = 0, Width = 34, VerticalAlignment = VerticalAlignment.Center,
            Tag = new ChecklistAction(occurrence, false, eligible), IsEnabled = eligible && !busy };
        Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(check, $"Mark {occurrence.Title} done");
        check.Checked += async (_, _) =>
        {
            check.IsChecked = false; // Confirm through the server snapshot, not the pending checkbox state.
            if (CanInvoke()) await RunAsync(ct => client.CompleteAsync(occurrence, date, ct));
        };
        var isCurrent = client.Current?.OccurrenceId == occurrence.OccurrenceId;
        var focus = new Button { Content = "Focus", MinWidth = 78, VerticalAlignment = VerticalAlignment.Center,
            Tag = new ChecklistAction(occurrence, true, eligible), IsEnabled = eligible && !busy };
        if (isCurrent) focus.Content = "Current";
        Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(focus, isCurrent ? $"Clear focus for {occurrence.Title}" : $"Set {occurrence.Title} as current");
        focus.Click += (_, _) =>
        {
            if (!CanInvoke()) return;
            if (isCurrent) client.ClearCurrent(); else client.Select(occurrence.OccurrenceId);
            Render();
        };
        layout.ColumnDefinitions.Insert(0, new ColumnDefinition { Width = GridLength.Auto });
        layout.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        Grid.SetColumn(title, 1);
        Grid.SetColumn(focus, 2);
        Grid.SetColumn(options, 3);
        layout.Children.Insert(0, check);
        layout.Children.Insert(2, focus);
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
            var target = FindButton(Find<StackPanel>("MainContent"), returnFocus);
            (target ?? Find<Button>(page switch { "upcoming" => "UpcomingNav", "routines" => "RoutinesNav", _ => "TodayNav" })).Focus(FocusState.Programmatic);
        });
    }

    private void CaptureWorkspaceFocus()
    {
        if (root.XamlRoot is null) return;
        if (page == "today" && workspace.Mode == "list" && FocusManager.GetFocusedElement(root.XamlRoot) is Control { Tag: ChecklistAction action })
            checklistKeyboardFocus = (action.Item.OccurrenceId, action.Focus);
        if (workspace.Mode == "details" && FocusManager.GetFocusedElement(root.XamlRoot) is Button { Tag: string key }
            && key.StartsWith("details:", StringComparison.Ordinal))
        {
            detailFocusTaskId = workspace.TaskId;
            detailFocusAction = key;
            restoreWorkspaceFocus = true;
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
        if (!visible) return;
        var context = checklistContext;
        DispatcherQueue.TryEnqueue(() =>
        {
            if (!CanAct || page != "today" || workspace.Mode != "list" || context != checklistContext || completedDisclosure.IsExpanded) return;
            var search = Find<TextBox>("TodaySearch");
            if (search.FocusState != FocusState.Unfocused) return;
            var control = Find<StackPanel>("QueueList").Children.OfType<Border>().Select(row => row.Child).OfType<Grid>()
                .SelectMany(grid => grid.Children).OfType<Control>().FirstOrDefault(child => child.Tag is ChecklistAction action
                    && action.Item.OccurrenceId == target.Id && action.Focus == target.Focus);
            (control ?? search).Focus(FocusState.Programmatic);
        });
    }

    private static string FocusKey(string taskId, string? occurrenceId) => "task:" + taskId + ":" + occurrenceId;
    private static Button? FindButton(DependencyObject parent, string? key)
    {
        for (var i = 0; i < VisualTreeHelper.GetChildrenCount(parent); i++)
        {
            var child = VisualTreeHelper.GetChild(parent, i);
            if (child is Button button && key is not null && button.Tag as string == key && button.Visibility == Visibility.Visible) return button;
            if (child is UIElement element && element.Visibility == Visibility.Collapsed) continue;
            if (FindButton(child, key) is { } found) return found;
        }
        return null;
    }

    private void FocusFirst(StackPanel panel) => DispatcherQueue.TryEnqueue(() => panel.Children.OfType<Control>().FirstOrDefault()?.Focus(FocusState.Programmatic));

    private void RenderDetails()
    {
        Find<TextBlock>("PageTitle").Text = "Task details";
        Find<TextBlock>("PageSubtitle").Text = "A name, a schedule and your available history";
        var panel = Find<StackPanel>("TaskDetailsPanel");
        var back = new Button { Content = "← Back to " + workspace.Origin, Tag = "details:back" };
        back.Click += (_, _) => BackToList();
        panel.Children.Add(back);
        var task = workspace.ResolveTask(client.State);
        if (task is null) { panel.Children.Add(Secondary("This task is no longer available. Return to the list.")); return; }
        panel.Children.Add(new TextBlock { Text = task.Title, FontFamily = new FontFamily("Georgia"), FontSize = 32, TextWrapping = TextWrapping.Wrap });
        var edit = new Button { Content = "✎ Edit task", Tag = "details:edit" };
        edit.Click += async (_, _) => await EditAsync(task.Id);
        panel.Children.Add(edit);
        panel.Children.Add(Secondary(Schedule(task.Repeat, task.Interval)));
        panel.Children.Add(Secondary((task.CompletionWindow ? "Start date: " : "First due date: ") + task.StartDate));
        var occurrence = workspace.ResolveOccurrence(client.State);
        if (occurrence is not null)
        {
            panel.Children.Add(Secondary(occurrence.Deadline is { } reset ? "Resets " + reset : (occurrence.Completed ? "Completed occurrence due: " : "Occurrence due: ") + occurrence.DueDate));
            AddDetailActions(panel, occurrence);
        }
        panel.Children.Add(new TextBlock { Text = "Available history", FontSize = 20, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold });
        if (!string.IsNullOrWhiteSpace(task.CreatedAt)) panel.Children.Add(Secondary("Created: " + task.CreatedAt));
        if (occurrence is { Completed: true } && !string.IsNullOrWhiteSpace(occurrence.CompletedAt))
            panel.Children.Add(Secondary("Completed: " + occurrence.CompletedAt));
        panel.Children.Add(Secondary("Full completion history is not available in this app. Previous completions remain on your server."));
        var archive = new Button { Content = "Delete task", Tag = "details:archive" };
        archive.Click += async (_, _) => await ArchiveAsync(task.Id);
        panel.Children.Add(archive);
    }

    private void AddDetailActions(StackPanel panel, Occurrence occurrence)
    {
        if (TaskActions.CanFocus(client.State, occurrence, Today))
        {
            var focus = new Button { Content = "Make current", Tag = "details:focus" };
            focus.Click += (_, _) =>
            {
                if (!CanAct || !TaskActions.CanFocus(client.State, occurrence, Today)) return;
                client.Select(occurrence.OccurrenceId); workspace.Back(); page = "today"; Render();
            };
            panel.Children.Add(focus);
            var complete = new Button { Content = "Mark done", HorizontalAlignment = HorizontalAlignment.Right, Tag = "details:complete" };
            complete.Click += async (_, _) =>
            {
                var date = Today;
                if (CanAct && TaskActions.CanComplete(client.State, occurrence, date))
                    await RunAsync(ct => client.CompleteAsync(occurrence, date, ct), "Task completed.");
            };
            panel.Children.Add(complete);
        }
        else if (TaskActions.CanUndo(client.State, occurrence, Today))
        {
            var undo = new Button { Content = "Undo", Tag = "details:undo" };
            undo.Click += async (_, _) =>
            {
                var date = Today;
                if (CanAct && TaskActions.CanUndo(client.State, occurrence, date))
                    await RunAsync(ct => client.UndoAsync(occurrence, date, ct), "Completion undone.");
            };
            panel.Children.Add(undo);
        }
    }

    private static Button Row(string title, string metadata, IReadOnlyList<TaskTitleSearch.Span>? highlights = null)
    {
        var stack = new StackPanel { Spacing = 4 };
        var titleText = new TextBlock { Text = title, FontSize = 15, TextWrapping = TextWrapping.Wrap };
        if (highlights is { Count: > 0 })
        {
            var highlighter = new TextHighlighter();
            foreach (var span in highlights)
                highlighter.Ranges.Add(new TextRange { StartIndex = span.Start, Length = span.Length });
            titleText.TextHighlighters.Add(highlighter);
        }
        stack.Children.Add(titleText);
        stack.Children.Add(Secondary(metadata));

        return new Button
        {
            Content = stack, HorizontalAlignment = HorizontalAlignment.Stretch,
            HorizontalContentAlignment = HorizontalAlignment.Stretch, Padding = new Thickness(4, 13, 4, 13),
            Background = new SolidColorBrush(Colors.Transparent), BorderThickness = new Thickness(0), CornerRadius = new CornerRadius(0)
        };
    }
}
