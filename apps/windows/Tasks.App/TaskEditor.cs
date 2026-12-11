using System.Globalization;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Automation.Peers;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Media;
using Tasks.Core;
using Windows.System;
using Windows.UI;

namespace Tasks.App;

// The same native in-workspace form is used for creation and editing.
internal sealed class TaskEditor
{
    public StackPanel Panel { get; } = new() { Spacing = 18, MaxWidth = 580, HorizontalAlignment = HorizontalAlignment.Stretch };
    private readonly TextBox title;
    private readonly NumberBox interval;
    private readonly CalendarDatePicker date;
    private readonly ComboBox deadline = new() { Header = "Deadline", Tag = "window", HorizontalAlignment = HorizontalAlignment.Stretch };
    private readonly TextBlock timelineText = new() { TextWrapping = TextWrapping.Wrap, LineHeight = 24 };
    private readonly Button back = new() { Content = "← Back", Tag = "back" };
    private readonly TextBlock weekLabel = new() { Text = "Repeat on" };
    private readonly TaskEditDraft draft;
    private readonly bool isNew;
    private readonly DateOnly today;
    private readonly StackPanel week = new() { Spacing = 8, Visibility = Visibility.Collapsed };
    private readonly Grid weekGrid = new();
    private readonly ToggleButton[] dayToggles = new ToggleButton[7];
    private readonly TextBlock[] dayChecks = new TextBlock[7];
    private readonly TextBlock rule = new() { TextWrapping = TextWrapping.Wrap, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold };
    private readonly Button submit = new() { Content = "Save", HorizontalAlignment = HorizontalAlignment.Right };
    private readonly Button cancel = new() { Content = "Cancel" };
    private readonly TextBlock error = new() { TextWrapping = TextWrapping.Wrap, Foreground = new SolidColorBrush(Color.FromArgb(255, 242, 181, 173)) };
    private bool saving;
    private bool supportsWeekdays;
    private bool supportsCompletionWindows;
    private bool updatingWeek;
    private bool updatingDeadline;
    private bool supportsYearlyCompletionWindows;
    private bool calendarAvailable;

    public TaskEditor(TaskEditDraft draft, EditorOperationGate operations, Func<TaskDraft, Task> save, Func<Task> cancelEdit, DateOnly today, bool isNew)
    {
        this.draft = draft;
        this.isNew = isNew;
        this.today = today;
        submit.Content = isNew ? "Add task" : "Save";
        title = new TextBox { Header = "Task name", Text = draft.Title, MaxLength = 200, FontSize = 16 };
        var repeats = new[] { "once", "daily", "weekly", "monthly", "yearly" };
        var repeat = new ComboBox { Header = "Repeat", HorizontalAlignment = HorizontalAlignment.Stretch, FontSize = 16 };
        foreach (var label in new[] { "Does not repeat", "Daily", "Weekly", "Monthly", "Yearly" }) repeat.Items.Add(label);
        repeat.SelectedIndex = Array.IndexOf(repeats, draft.Repeat);
        interval = new NumberBox
        {
            Header = "Every (number of intervals)", Minimum = 1, Maximum = 365, Value = draft.Interval,
            SpinButtonPlacementMode = NumberBoxSpinButtonPlacementMode.Compact,
            Visibility = draft.Repeat == "once" ? Visibility.Collapsed : Visibility.Visible
        };
        date = new CalendarDatePicker { Header = "First scheduled date", HorizontalAlignment = HorizontalAlignment.Stretch };
        if (DateOnly.TryParseExact(draft.StartDate, "yyyy-MM-dd", CultureInfo.InvariantCulture, DateTimeStyles.None, out var firstDue))
            date.Date = new DateTimeOffset(firstDue.ToDateTime(TimeOnly.MinValue));
        BuildWeek(operations);
        deadline.Items.Add("Fixed due day");
        deadline.Items.Add("Completion window");
        deadline.SelectionChanged += (_, _) =>
        {
            if (updatingDeadline || deadline.SelectedIndex < 0) return;
            draft.CompletionWindow = deadline.SelectedIndex == 1 ? true : draft.CompletionWindow is not null ? false : null;
            error.Text = string.Empty;
            RefreshWeek();
        };
        title.TextChanged += (_, _) => draft.Title = title.Text;
        repeat.SelectionChanged += (_, _) =>
        {
            if (repeat.SelectedIndex < 0) return;
            var previous = draft.Repeat;
            draft.Repeat = repeats[repeat.SelectedIndex];
            // Yearly never inherits another repeat's window. The fixed draft
            // default is separate from the exact deadline written by Save.
            if (previous != "yearly" && draft.Repeat == "yearly" && draft.CompletionWindow == true)
                draft.CompletionWindow = null;
            interval.Visibility = draft.Repeat == "once" ? Visibility.Collapsed : Visibility.Visible;
            RefreshWeek();
        };
        interval.ValueChanged += (_, _) =>
        {
            draft.Interval = interval.Value;
            RefreshWeek();
        };
        date.DateChanged += (_, _) =>
        {
            draft.StartDate = date.Date is { } value ? DateOnly.FromDateTime(value.DateTime).ToString("yyyy-MM-dd", CultureInfo.InvariantCulture) : null;
            RefreshWeek();
        };
        async Task DismissAsync()
        {
            if (saving || operations.IsBusy) return;
            draft.Title = title.Text;
            await cancelEdit();
        }
        back.Click += async (_, _) => await DismissAsync();
        cancel.Click += async (_, _) => await DismissAsync();
        Panel.KeyDown += async (_, args) =>
        {
            if (args.Key == VirtualKey.Escape && !saving && !operations.IsBusy) { args.Handled = true; await DismissAsync(); }
        };
        submit.Click += async (_, _) =>
        {
            if (saving || !operations.CanSubmit) return;
            // Native TextChanged can be queued behind the submit action.
            draft.Title = title.Text;
            TaskDraft payload;
            // Verification uses only the acknowledged ID, even if support changed since the write.
            try { payload = draft.ToPayload(supportsWeekdays || draft.AcknowledgedCreationId is not null, supportsCompletionWindows || draft.AcknowledgedCreationId is not null, supportsYearlyCompletionWindows || draft.AcknowledgedCreationId is not null); }
            catch (ArgumentException ex) { error.Text = ex.Message; return; }
            saving = true;
            error.Text = string.Empty;
            UpdateSubmission(operations);
            try { await save(payload); }
            catch (Exception) { error.Text = "The write was not confirmed. Reconnect to verify before trying again."; }
            finally { saving = false; UpdateSubmission(operations); }
        };
        title.Tag = "name"; repeat.Tag = "repeat"; interval.Tag = "interval"; date.Tag = "date";
        cancel.Tag = "cancel"; submit.Tag = "submit";
        var timelineBody = new StackPanel { Spacing = 6, Children =
        {
            new TextBlock { Text = "What’ll happen", FontSize = 18, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold }, timelineText
        } };
        AutomationProperties.SetLiveSetting(timelineText, AutomationLiveSetting.Polite);
        var timeline = new Border { Child = timelineBody, Background = new SolidColorBrush(Color.FromArgb(255, 36, 52, 59)),
            CornerRadius = new(12), Padding = new(16) };
        var actions = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 10, HorizontalAlignment = HorizontalAlignment.Right, Children = { cancel, submit } };
        submit.Background = new SolidColorBrush(Color.FromArgb(255, 190, 223, 199));
        submit.Foreground = new SolidColorBrush(Color.FromArgb(255, 31, 57, 43));
        foreach (var element in new UIElement[] { back, title, repeat, interval, date, week, deadline, timeline, error, actions }) Panel.Children.Add(element);
        RefreshWeek();
        UpdateSubmission(operations);
    }

    private void BuildWeek(EditorOperationGate operations)
    {
        string[] names = ["Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday"];
        string[] compact = ["M", "Tu", "W", "Th", "F", "Sa", "Su"];
        var labels = new TextBlock[7];
        var line = new SolidColorBrush(Color.FromArgb(255, 70, 86, 91));
        // Keep the native ToggleButton template, focus visuals and UIA Toggle
        // pattern; only replace the resting/pointer palette on the dark shell.
        var dark = new ResourceDictionary
        {
            ["ToggleButtonBackground"] = new SolidColorBrush(Color.FromArgb(255, 27, 38, 42)),
            ["ToggleButtonBackgroundChecked"] = new SolidColorBrush(Color.FromArgb(255, 35, 56, 47)),
            ["ToggleButtonBackgroundCheckedPointerOver"] = new SolidColorBrush(Color.FromArgb(255, 48, 69, 60)),
            ["ToggleButtonBackgroundCheckedPressed"] = new SolidColorBrush(Color.FromArgb(255, 52, 75, 65))
        };
        var mint = new SolidColorBrush(Color.FromArgb(255, 190, 223, 199));
        dark["ToggleButtonForegroundChecked"] = mint;
        dark["ToggleButtonForegroundCheckedPointerOver"] = mint;
        dark["ToggleButtonForegroundCheckedPressed"] = mint;
        weekGrid.Resources.ThemeDictionaries["Dark"] = dark;

        for (var day = 1; day <= names.Length; day++)
        {
            var index = day - 1;
            var dayName = names[index];
            var label = labels[index] = new TextBlock { Text = dayName[..3], HorizontalAlignment = HorizontalAlignment.Center };
            var check = dayChecks[index] = new TextBlock { Text = "✓", HorizontalAlignment = HorizontalAlignment.Center, Opacity = 0 };
            var content = new StackPanel { Spacing = 2, IsHitTestVisible = false, Children = { label, check } };
            AutomationProperties.SetAccessibilityView(content, AccessibilityView.Raw);
            AutomationProperties.SetAccessibilityView(label, AccessibilityView.Raw);
            AutomationProperties.SetAccessibilityView(check, AccessibilityView.Raw);
            var toggle = dayToggles[index] = new ToggleButton
            {
                Content = content, Tag = $"weekday:{day}", MinWidth = 0, MinHeight = 50, Padding = new(0, 4, 0, 4),
                BorderThickness = new(0), HorizontalAlignment = HorizontalAlignment.Stretch,
                HorizontalContentAlignment = HorizontalAlignment.Center, VerticalContentAlignment = VerticalAlignment.Center,
                CornerRadius = new(index == 0 ? 7 : 0, index == 6 ? 7 : 0, index == 6 ? 7 : 0, index == 0 ? 7 : 0)
            };
            AutomationProperties.SetName(toggle, dayName);
            var isoDay = day;
            void Changed(object sender, RoutedEventArgs args)
            {
                if (updatingWeek || !supportsWeekdays || draft.Repeat != "weekly" || saving || operations.IsBusy || draft.AcknowledgedCreationId is not null) return;
                draft.SetWeekday(isoDay, toggle.IsChecked == true);
                error.Text = string.Empty;
                RefreshWeek();
            }
            toggle.Checked += Changed;
            toggle.Unchecked += Changed;
            weekGrid.ColumnDefinitions.Add(new() { Width = new GridLength(1, GridUnitType.Star) });
            var segment = new Border { Child = toggle, BorderBrush = line, BorderThickness = new(index == 0 ? 0 : 1, 0, 0, 0) };
            Grid.SetColumn(segment, index);
            weekGrid.Children.Add(segment);
        }
        weekGrid.SizeChanged += (_, args) =>
        {
            for (var i = 0; i < labels.Length; i++) labels[i].Text = args.NewSize.Width < 250 ? compact[i] : names[i][..3];
        };
        AutomationProperties.SetLiveSetting(rule, AutomationLiveSetting.Polite);
        week.Children.Add(weekLabel);
        week.Children.Add(new Border { Child = weekGrid, BorderBrush = line, BorderThickness = new(1), CornerRadius = new(8) });
        week.Children.Add(rule);
    }

    public void UpdateScheduleSupport(bool weekdays, bool windows, bool yearlyWindows, bool hasCalendar)
    {
        if (supportsWeekdays == weekdays && supportsCompletionWindows == windows && supportsYearlyCompletionWindows == yearlyWindows && calendarAvailable == hasCalendar) return;
        supportsWeekdays = weekdays;
        supportsCompletionWindows = windows;
        supportsYearlyCompletionWindows = yearlyWindows;
        calendarAvailable = hasCalendar;
        RefreshWeek();
    }

    private void RefreshWeek()
    {
        var visible = supportsWeekdays && draft.Repeat == "weekly";
        var windowVisible = draft.CanUseCompletionWindow && (draft.CompletionWindow == true ||
            (supportsCompletionWindows && (draft.Repeat != "yearly" || supportsYearlyCompletionWindows)));
        var window = windowVisible && draft.CompletionWindow == true;
        deadline.Visibility = windowVisible ? Visibility.Visible : Visibility.Collapsed;
        updatingDeadline = true;
        try { deadline.SelectedIndex = window ? 1 : 0; }
        finally { updatingDeadline = false; }
        weekLabel.Text = window ? "Reset on" : "Repeat on";
        week.Visibility = visible ? Visibility.Visible : Visibility.Collapsed;
        interval.Header = visible ? "Interval (weeks)" : "Every (number of intervals)";
        RefreshTimeline();
        if (!visible) return;
        var selected = draft.Weekdays;
        updatingWeek = true;
        try
        {
            for (var i = 0; i < dayToggles.Length; i++)
            {
                dayToggles[i].IsChecked = selected.Contains(i + 1);
                dayChecks[i].Opacity = dayToggles[i].IsChecked == true ? 1 : 0;
            }
        }
        finally { updatingWeek = false; }
        rule.Text = draft.PreviewWeek(today).Summary;
    }

    private void RefreshTimeline()
    {
        if (draft.PreviewTimeline(today, calendarAvailable) is not { } preview)
        {
            timelineText.Text = "Enter a valid date and repeat schedule.";
            return;
        }
        static string Date(DateOnly? value, string fallback) => value is { } date ? date.ToString("ddd, MMM d, yyyy", CultureInfo.InvariantCulture) : fallback;
        var lines = new List<string>();
        if (preview.Window) lines.Add("Opens: " + Date(preview.Opens, "—"));
        lines.Add(preview.Window ? "Finish by: " + Date(preview.FinishBy, "No scheduled end") + (preview.FinishBy is not null ? " · End of day" : "")
            : "Due: " + Date(preview.FinishBy, "—"));
        lines.Add("Next occurrence: " + Date(preview.Next, draft.Repeat == "once" ? "Does not repeat" : "None scheduled"));
        lines.Add(preview.Window ? "If missed: This window expires." : "If missed: The task becomes overdue.");
        lines.Add(preview.Placement is { } group ? "On Today: " + CalendarChecklist.Heading(group, today) : "Not on Today yet");
        timelineText.Text = string.Join("\n", lines);
    }

    private IEnumerable<Control> EditorControls() => Panel.Children.OfType<Control>().Concat(dayToggles).Concat(new[] { cancel, submit });

    public void UpdateSubmission(EditorOperationGate operations)
    {
        var pending = draft.AcknowledgedCreationId is not null;
        submit.Content = pending ? "Verify saved task" : isNew ? "Add task" : "Save";
        foreach (var control in EditorControls()) control.IsEnabled = !saving && !operations.IsBusy && !pending;
        submit.IsEnabled = !saving && operations.CanSubmit;
        back.IsEnabled = cancel.IsEnabled = !saving && !operations.IsBusy;
    }

    public void FocusName() => Panel.DispatcherQueue.TryEnqueue(() => title.Focus(FocusState.Programmatic));

    public string? FocusedField
    {
        get
        {
            if (Panel.XamlRoot is null) return null;
            var focused = Microsoft.UI.Xaml.Input.FocusManager.GetFocusedElement(Panel.XamlRoot) as DependencyObject;
            while (focused is not null && !ReferenceEquals(focused, Panel))
            {
                if (focused is Control control && EditorControls().Contains(control)) return control.Tag as string;
                focused = VisualTreeHelper.GetParent(focused);
            }
            return null;
        }
    }

    public void FocusField(string? key) => Panel.DispatcherQueue.TryEnqueue(() =>
    {
        if (Panel.XamlRoot is null || Panel.Visibility != Visibility.Visible) return;
        (EditorControls().FirstOrDefault(c => c.Tag as string == key && c.IsEnabled && c.Visibility == Visibility.Visible
                && (c.Tag is not string tag || !tag.StartsWith("weekday:", StringComparison.Ordinal) || week.Visibility == Visibility.Visible))
            ?? (title.IsEnabled ? title : submit)).Focus(FocusState.Programmatic);
    });
}
