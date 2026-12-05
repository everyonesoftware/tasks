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
    private readonly CheckBox completionWindow = new() { Content = "Complete any time before reset", Tag = "window", MinHeight = 44 };
    private readonly TextBlock windowHelp = new() { Text = "The first scheduled date opens the window. Finish before the next scheduled date starts a new one.", TextWrapping = TextWrapping.Wrap };
    private readonly TextBlock weekLabel = new() { Text = "Repeat on" };
    private readonly TaskEditDraft draft;
    private readonly bool isNew;
    private readonly DateOnly today;
    private readonly StackPanel week = new() { Spacing = 8, Visibility = Visibility.Collapsed };
    private readonly StackPanel weekPreview = new() { Spacing = 4, Visibility = Visibility.Collapsed };
    private readonly Grid weekGrid = new();
    private readonly ToggleButton[] dayToggles = new ToggleButton[7];
    private readonly TextBlock[] dayChecks = new TextBlock[7];
    private readonly TextBlock rule = new() { TextWrapping = TextWrapping.Wrap, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold };
    private readonly TextBlock dueDates = new() { TextWrapping = TextWrapping.Wrap };
    private readonly Button submit = new() { Content = "Save changes", HorizontalAlignment = HorizontalAlignment.Right };
    private readonly Button cancel = new() { Content = "Cancel" };
    private readonly TextBlock error = new() { TextWrapping = TextWrapping.Wrap, Foreground = new SolidColorBrush(Color.FromArgb(255, 242, 181, 173)) };
    private bool saving;
    private bool supportsWeekdays;
    private bool supportsCompletionWindows;
    private bool updatingWeek;

    public TaskEditor(TaskEditDraft draft, EditorOperationGate operations, Func<TaskDraft, Task> save, Action cancelEdit, DateOnly today, bool isNew)
    {
        this.draft = draft;
        this.isNew = isNew;
        this.today = today;
        submit.Content = isNew ? "Add task" : "Save changes";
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
        date = new CalendarDatePicker { Header = "First due date", HorizontalAlignment = HorizontalAlignment.Stretch };
        if (DateOnly.TryParseExact(draft.StartDate, "yyyy-MM-dd", CultureInfo.InvariantCulture, DateTimeStyles.None, out var firstDue))
            date.Date = new DateTimeOffset(firstDue.ToDateTime(TimeOnly.MinValue));
        BuildWeek(operations);
        completionWindow.IsChecked = draft.CompletionWindow == true;
        void WindowChanged(object sender, RoutedEventArgs args)
        {
            draft.CompletionWindow = completionWindow.IsChecked == true ? true : draft.CompletionWindow is not null ? false : null;
            error.Text = string.Empty;
            RefreshWeek();
        }
        completionWindow.Checked += WindowChanged;
        completionWindow.Unchecked += WindowChanged;
        title.TextChanged += (_, _) => draft.Title = title.Text;
        repeat.SelectionChanged += (_, _) =>
        {
            if (repeat.SelectedIndex < 0) return;
            draft.Repeat = repeats[repeat.SelectedIndex];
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
        cancel.Click += (_, _) => { if (!saving && !operations.IsBusy) cancelEdit(); };
        Panel.KeyDown += (_, args) =>
        {
            if (args.Key == VirtualKey.Escape && !saving && !operations.IsBusy) { args.Handled = true; cancelEdit(); }
        };
        submit.Click += async (_, _) =>
        {
            if (saving || !operations.CanSubmit) return;
            TaskDraft payload;
            // Verification uses only the acknowledged ID, even if support changed since the write.
            try { payload = draft.ToPayload(supportsWeekdays || draft.AcknowledgedCreationId is not null, supportsCompletionWindows || draft.AcknowledgedCreationId is not null); }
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
        foreach (var element in new UIElement[] { title, repeat, interval, completionWindow, windowHelp, week, date, weekPreview, error, cancel, submit }) Panel.Children.Add(element);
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
        weekPreview.Children.Add(rule);
        weekPreview.Children.Add(dueDates);
    }

    public void UpdateScheduleSupport(bool weekdays, bool windows)
    {
        if (supportsWeekdays == weekdays && supportsCompletionWindows == windows) return;
        supportsWeekdays = weekdays;
        supportsCompletionWindows = windows;
        RefreshWeek();
    }

    private void RefreshWeek()
    {
        var visible = supportsWeekdays && draft.Repeat == "weekly";
        var windowVisible = draft.CanUseCompletionWindow && (supportsCompletionWindows || draft.CompletionWindow is not null);
        var window = windowVisible && draft.CompletionWindow == true;
        completionWindow.Visibility = windowHelp.Visibility = windowVisible ? Visibility.Visible : Visibility.Collapsed;
        weekLabel.Text = window ? "Reset on" : "Repeat on";
        week.Visibility = weekPreview.Visibility = visible ? Visibility.Visible : Visibility.Collapsed;
        date.Header = visible || window ? "Start date" : "First due date";
        interval.Header = visible ? "Interval (weeks)" : "Every (number of intervals)";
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
        var preview = draft.PreviewWeek(isNew ? DateOnly.MinValue : today);
        rule.Text = preview.Summary;
        dueDates.Text = $"{(isNew ? "First" : "Next")} {preview.Dates.Count}{(window ? " window starts" : "")}: {string.Join(" · ", preview.Dates.Select(d => d.ToString("ddd, MMM d", CultureInfo.InvariantCulture)))}";
        dueDates.Visibility = preview.Dates.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
    }

    private IEnumerable<Control> EditorControls() => Panel.Children.OfType<Control>().Concat(dayToggles);

    public void UpdateSubmission(EditorOperationGate operations)
    {
        var pending = draft.AcknowledgedCreationId is not null;
        submit.Content = pending ? "Verify saved task" : isNew ? "Add task" : "Save changes";
        foreach (var control in EditorControls()) control.IsEnabled = !saving && !operations.IsBusy && !pending;
        submit.IsEnabled = !saving && operations.CanSubmit;
        cancel.IsEnabled = !saving && !operations.IsBusy;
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
