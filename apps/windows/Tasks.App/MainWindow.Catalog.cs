using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Automation.Peers;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using System.Globalization;
using Tasks.Core;

namespace Tasks.App;

internal sealed partial class MainWindow
{
    private const string Catalog = "catalog";
    private const string CatalogSearchFocus = "catalog:search";
    private bool catalogSearchOpen;
    private string catalogQuery = "";
    private string? renderedCatalogQuery;
    private double catalogOffset, catalogUnfilteredOffset;
    private string? catalogFocus;
    private string settingsOrigin = "today";
    private string searchRoute = "today";
    private string todayQuery = "";

    private void SwitchCatalog()
    {
        if (!CanAct || workspace.Mode != "list" || page is not ("today" or Catalog)) return;
        page = page == Catalog ? "today" : Catalog;
        Render();
        if (page == "today") Find<Button>("AllTasksToggle").Focus(FocusState.Programmatic);
    }

    private void SwitchSettings()
    {
        if (!CanAct) return;
        if (page == "settings") page = settingsOrigin;
        else
        {
            settingsOrigin = page == Catalog ? Catalog : "today";
            workspace.Back();
            page = "settings";
        }
        Render();
        if (page != Catalog) Find<Button>("SettingsNav").Focus(FocusState.Programmatic);
    }

    private void ResetCatalog()
    {
        Find<StackPanel>("CatalogRows").Children.Clear();
        Find<TextBlock>("CatalogCount").Text = string.Empty;
        catalogQuery = todayQuery = string.Empty;
        renderedCatalogQuery = null;
        catalogOffset = catalogUnfilteredOffset = 0;
        catalogSearchOpen = false;
        catalogFocus = null;
        settingsOrigin = "today";
    }

    private void UpdateSearchRoute()
    {
        var route = page == Catalog ? Catalog : "today";
        if (route == searchRoute) return;
        var search = Find<TextBox>("TodaySearch");
        if (searchRoute == Catalog) catalogQuery = search.Text; else todayQuery = search.Text;
        searchRoute = route;
        resettingSearch = true;
        search.Text = route == Catalog ? catalogQuery : todayQuery;
        resettingSearch = false;
        var label = route == Catalog ? "Search all tasks" : "Find a task";
        search.PlaceholderText = label;
        AutomationProperties.SetName(search, label);
    }

    private void UpdateCatalogScroll(string? query, bool resetOnExit)
    {
        var previous = renderedCatalogQuery;
        if (previous == query) return;
        var scroll = Find<ScrollViewer>("PageScroll");
        if (previous == "") catalogUnfilteredOffset = scroll.VerticalOffset;
        if (previous is not null && query is null) catalogOffset = scroll.VerticalOffset;
        renderedCatalogQuery = query;
        if (query is null && !resetOnExit) return;
        var offset = query is null ? 0 : previous is null ? catalogOffset : query == "" ? catalogUnfilteredOffset : 0;
        var context = checklistContext;
        DispatcherQueue.TryEnqueue(() =>
        {
            if (closed || context != checklistContext || query != renderedCatalogQuery) return;
            scroll.UpdateLayout();
            if (previous is null && query is not null) RestoreCatalogFocus();
            scroll.ChangeView(null, offset, null, disableAnimation: true);
        });
    }

    private void RestoreCatalogFocus()
    {
        if (!CanAct || page != Catalog || workspace.Mode != "list") return;
        Control? control = catalogFocus == CatalogSearchFocus && catalogSearchOpen ? Find<TextBox>("TodaySearch")
            : FindControl(Find<StackPanel>("CatalogRows"), catalogFocus);
        (control ?? Find<Button>("AllTasksToggle")).Focus(FocusState.Programmatic);
    }

    private void RenderCatalog(DayState state, string query)
    {
        var rows = Find<StackPanel>("CatalogRows");
        var focused = root.XamlRoot is { } xamlRoot ? FocusManager.GetFocusedElement(xamlRoot) as Button : null;
        var restoreRow = focused?.Tag is string key && key.StartsWith("catalog:task:", StringComparison.Ordinal);
        var match = new TaskTitleSearch(query);
        var tasks = state.Tasks.OrderBy(task => task.Title, StringComparer.CurrentCultureIgnoreCase)
            .ThenBy(task => task.Id, StringComparer.Ordinal)
            .Select(task => (Task: task, Highlights: match.Match(task.Title)))
            .Where(row => row.Highlights is not null).ToArray();
        var label = query.Length == 0 ? tasks.Length == 1 ? "task" : "tasks" : tasks.Length == 1 ? "match" : "matches";
        Find<TextBlock>("CatalogCount").Text = $"{tasks.Length} {label}";
        var date = DateOnly.ParseExact(state.Date, "yyyy-MM-dd", CultureInfo.InvariantCulture);
        var current = (state.Calendar ?? state.Today).Concat(state.Today).Concat(state.Upcoming)
            .ToLookup(occurrence => occurrence.TaskId);
        var views = tasks.Select(row =>
        {
            var task = row.Task;
            var metadata = CatalogSchedule(task, current[task.Id].FirstOrDefault(), date);
            FrameworkElement Create()
            {
                var id = "catalog:task:" + task.Id;
                var button = Row(task.Title, metadata, row.Highlights, compact: true);
                var layout = RowLayout();
                var copy = (UIElement)button.Content;
                button.Content = null;
                layout.Children.Add(copy);
                var chevron = new FontIcon { Glyph = "\uE76C", FontSize = 14, Foreground = (SolidColorBrush)root.Resources["Muted"], VerticalAlignment = VerticalAlignment.Center };
                AutomationProperties.SetAccessibilityView(chevron, AccessibilityView.Raw);
                Grid.SetColumn(chevron, 1);
                layout.Children.Add(chevron);
                button.Content = layout;
                button.Tag = id;
                AutomationProperties.SetName(button, task.Title);
                AutomationProperties.SetHelpText(button, metadata);
                button.GotFocus += (_, _) => catalogFocus = id;
                button.Click += (_, _) =>
                {
                    if (!button.IsLoaded || !CanAct || page != Catalog || workspace.Mode != "list" ||
                        client.State is not { } latest || latest.Date != Today.ToString("yyyy-MM-dd")) return;
                    catalogFocus = id;
                    var occurrence = (latest.Calendar ?? latest.Today).Concat(latest.Today).Concat(latest.Upcoming)
                        .FirstOrDefault(item => item.TaskId == task.Id);
                    OpenDetails(task.Id, occurrence?.OccurrenceId);
                };
                return new Border { Child = button, BorderBrush = Brush(59, 75, 80), BorderThickness = new Thickness(0, 0, 0, 1) };
            }
            return ((object)(task.Id, task.Title, metadata, query), (Func<FrameworkElement>)Create);
        });
        var empty = query.Length == 0 ? "No tasks yet." : "No tasks match your search.";
        SyncChildren(rows.Children, views.DefaultIfEmpty((empty, () => Secondary(empty))));
        if (restoreRow && focused?.FocusState == FocusState.Unfocused) RestoreCatalogFocus();
    }

    private static string CatalogSchedule(TaskItem task, Occurrence? occurrence, DateOnly today)
    {
        var date = DateOnly.TryParseExact(task.StartDate, "yyyy-MM-dd", out var start) ? CalendarChecklist.FormatDate(start) : task.StartDate;
        if (task.Repeat == "once")
        {
            if (occurrence?.Completed != true) return "One time · Due " + date;
            var completed = CompletionTime(occurrence);
            return completed == DateTimeOffset.MinValue ? "One time · Completed"
                : "One time · Completed " + CalendarChecklist.FormatDate(DateOnly.FromDateTime(completed.LocalDateTime));
        }
        var rule = Schedule(task.Repeat, task.Interval);
        if (task.Repeat == "weekly" && task.Weekdays is { Count: > 0 } days)
            rule += " on " + string.Join(", ", days.Order().Select(day => ((DayOfWeek)(day % 7)).ToString()[..3]));
        return $"{rule} · {(start > today ? "Starts" : "Started")} {date}";
    }
}
