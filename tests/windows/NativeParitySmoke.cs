using System.Diagnostics;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using Microsoft.UI.Dispatching;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Automation.Peers;
using Microsoft.UI.Xaml.Automation.Provider;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Markup;
using Microsoft.UI.Xaml.Media;
using Tasks.Core;

namespace Tasks.App;

internal static class NativeParitySmoke
{
    [STAThread]
    public static int Main()
    {
        WinRT.ComWrappersSupport.InitializeComWrappers();
        Application.Start(callback =>
        {
            SynchronizationContext.SetSynchronizationContext(new DispatcherQueueSynchronizationContext(DispatcherQueue.GetForCurrentThread()));
            _ = new ParityApplication();
        });
        return Environment.ExitCode;
    }
}

internal sealed partial class ParityApplication : Application, IXamlMetadataProvider
{
    private readonly Microsoft.UI.Xaml.XamlTypeInfo.XamlControlsXamlMetaDataProvider metadata = new();
    public IXamlType GetXamlType(Type type) => metadata.GetXamlType(type);
    public IXamlType GetXamlType(string name) => metadata.GetXamlType(name);
    public XmlnsDefinition[] GetXmlnsDefinitions() => metadata.GetXmlnsDefinitions();
    private MainWindow? window;

    protected override async void OnLaunched(LaunchActivatedEventArgs args)
    {
        Environment.ExitCode = 1;
        Process? process = null;
        try
        {
            Resources.MergedDictionaries.Add(new XamlControlsResources());
            Resources["SystemAccentColor"] = Windows.UI.Color.FromArgb(255, 190, 223, 199);
            var executable = Environment.GetEnvironmentVariable("TASKS_API_FIXTURE") ?? throw new InvalidOperationException("Set TASKS_API_FIXTURE to the disposable Go fixture executable.");
            process = Process.Start(new ProcessStartInfo(executable) { RedirectStandardInput = true, RedirectStandardOutput = true, RedirectStandardError = true, UseShellExecute = false })
                ?? throw new InvalidOperationException("Could not start fixture process.");
            var endpoint = await process.StandardOutput.ReadLineAsync().WaitAsync(TimeSpan.FromSeconds(15));
            Check(Uri.TryCreate(endpoint, UriKind.Absolute, out var uri) && uri.Host == "127.0.0.1", "loopback fixture");
            var date = DateOnly.FromDateTime(DateTime.Now);
            var vault = new MemoryVault();
            using var seed = new TasksClient(vault);
            await seed.SignInAsync(endpoint!, "windows-fixture", "fixture-password-only", date);
            async Task<string> Add(string name, int offset, string repeat = "once", int interval = 1, bool? windowed = null) =>
                await seed.AddTaskAsync(new(name, "fixture note", "Work", repeat, interval, date.AddDays(offset).ToString("yyyy-MM-dd"), 1, CompletionWindow: windowed), date);
            var overdueId = await Add("Spare keys unique", -1);
            await Add("Due fixture", 0);
            await Add("Soon feeder", -1, "daily", 9, true);
            await Add("Later camera", -1, "daily", 10, true);
            await Add("Yearly filter", 0, "yearly", 1, true);
            var monthlyId = await Add("Monthly deadline fixture", 0, "monthly", 1, true);
            await Add("Future title", 2);
            await Add("Future window", 1, "daily", 3, true);
            var completedId = await Add("Already done", 0);
            await seed.CompleteAsync(seed.State!.Today.Single(row => row.TaskId == completedId), date);
            var lockedId = await Add("Expired history", -1, "daily");
            using var independent = new HttpClient(new HttpClientHandler { AllowAutoRedirect = false, UseCookies = false });
            independent.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", seed.Session!.Token);
            using var historyPayload = new StringContent(System.Text.Json.JsonSerializer.Serialize(new
            {
                taskId = lockedId, dueDate = date.AddDays(-1).ToString("yyyy-MM-dd"), date = date.ToString("yyyy-MM-dd")
            }), System.Text.Encoding.UTF8, "application/json");
            using (var recorded = await independent.PostAsync(endpoint + "/api/occurrences/complete", historyPayload)) recorded.EnsureSuccessStatusCode();
            await seed.EditTaskAsync(lockedId, new("Expired history", "fixture note", "Work", "daily", 1,
                date.AddDays(-1).ToString("yyyy-MM-dd"), 1, CompletionWindow: true), date);
            for (var i = 0; i < 20; ++i) await Add($"Due filler {i:D2}", 0);
            using var wire = new RefreshWire();
            using var client = new TasksClient(vault, wire);
            window = new MainWindow(client);
            window.Activate();
            var root = (FrameworkElement)window.Content;
            await Wait(() => root.XamlRoot is not null && client.IsConnected, "native session restore");
            var scale = root.XamlRoot.RasterizationScale;
            void Resize(int width) => window.AppWindow.ResizeClient(new((int)(width * scale), (int)(660 * scale)));
            Resize(940);
            T Find<T>(string name) where T : class => (T)root.FindName(name);
            var today = Find<StackPanel>("TodayPanel");
            var queue = Find<StackPanel>("QueueList");
            var archive = Find<Grid>("CompletedList");
            var scroll = Find<ScrollViewer>("PageScroll");
            var catalog = Find<StackPanel>("ListPanel");
            bool HasCatalogSubtitle(string title, string subtitle) => Tree(catalog).OfType<Button>().Any(button =>
                AutomationProperties.GetName(button) == title && AutomationProperties.GetHelpText(button) == subtitle &&
                Tree(button).OfType<TextBlock>().Any(text => text.Text == subtitle));
            if (Environment.GetEnvironmentVariable("TASKS_PARITY_CATALOG_ONLY") == "1")
            {
                Check(root.FindName("AllTasksToggle") is Button, "All tasks is available in the native toolbar");
                await CheckCatalog();
                Environment.ExitCode = 0;
                return;
            }
            if (Environment.GetEnvironmentVariable("TASKS_PARITY_BURNDOWN_ONLY") == "1")
            {
                await CheckBurndown();
                Environment.ExitCode = 0;
                return;
            }
            await Wait(() => queue.ActualWidth > 0 && queue.Children.Count == 4, "overdue and three dated groups, no Open windows");
            if (Environment.GetEnvironmentVariable("TASKS_PARITY_REFRESH_ONLY") == "1")
            {
                await CheckStableRefresh();
                Environment.ExitCode = 0;
                return;
            }
            if (Environment.GetEnvironmentVariable("TASKS_PARITY_TOOLBAR_ONLY") == "1")
            {
                await CheckToolbarRefresh();
                Environment.ExitCode = 0;
                return;
            }
            var groups = queue.Children.Cast<DependencyObject>().Select(group => Tree(group).OfType<TextBlock>().First().Text).ToArray();
            Check(groups.SequenceEqual(new[] { "Overdue", CalendarChecklist.Heading(DueGroup.Today, date), CalendarChecklist.Heading(DueGroup.Soon, date), CalendarChecklist.Heading(DueGroup.Later, date) }), "approved group order");
            Check(Tree(queue.Children[2]).OfType<TextBlock>().Any(text => text.Text == "Soon feeder"), "day seven is Soon");
            Check(Tree(queue.Children[3]).OfType<TextBlock>().Any(text => text.Text == "Later camera") && Tree(queue.Children[3]).OfType<TextBlock>().Any(text => text.Text == "Yearly filter"), "day eight and yearly window are Later");
            Check(Tree(queue).OfType<ProgressBar>().Count() == 3, "three pace rails");
            Check(archive.Visibility == Visibility.Collapsed && !Tree(today).OfType<TextBlock>().Any(text => text.Text == "Future title"), "collapsed history and no future cycles");

            var checks = Tree(queue.Children[1]).OfType<CheckBox>().Take(4).ToArray();
            Check(checks.Length == 4, "first four Today checkboxes rendered");
            var origin = (FrameworkElement)queue.Children[1];
            (double X, double Y) Position(CheckBox check)
            {
                var point = check.TransformToVisual(origin).TransformPoint(new(0, 0));
                return (point.X, point.Y);
            }
            bool InColumns(int count) => checks.All(check => check.ActualWidth > 0) &&
                checks.Take(count).Zip(checks.Skip(1)).Take(count - 1).All(pair =>
                    Position(pair.First).X + 100 < Position(pair.Second).X && Math.Abs(Position(pair.First).Y - Position(pair.Second).Y) < 3) &&
                Math.Abs(Position(checks[0]).X - Position(checks[count]).X) < 1 && Position(checks[count]).Y > Position(checks[0]).Y;
            await Wait(() => InColumns(2), "medium window reflows into two row-major columns");
            void CheckStack(DependencyObject container, string title, string dateLabel)
            {
                var button = Tree(container).OfType<Button>().Single(control => AutomationProperties.GetName(control) == title);
                var heading = Tree(button).OfType<TextBlock>().Single(text => text.Text == title);
                var metadata = Tree(button).OfType<TextBlock>().SingleOrDefault(text => text.Text == dateLabel);
                Check(metadata is not null, $"{title} shows {dateLabel}");
                var h = heading.TransformToVisual(button).TransformPoint(new(0, 0));
                var m = metadata!.TransformToVisual(button).TransformPoint(new(0, 0));
                Check(Math.Abs(h.X - m.X) < 1 && m.Y >= h.Y + heading.ActualHeight - 1, $"{title} aligns its date directly below the title");
            }
            CheckStack(queue, "Due fixture", "Due today - " + CalendarChecklist.FormatDate(date));
            CheckStack(queue, "Spare keys unique", "Due 1 day ago - " + CalendarChecklist.FormatDate(date.AddDays(-1)));
            CheckStack(queue, "Later camera", "Due in 8 days - " + CalendarChecklist.FormatDate(date.AddDays(8)));
            Check(checks[0].Focus(FocusState.Keyboard), "focus a Today checkbox before resizing");
            Resize(730);
            await Wait(() => InColumns(2) && Find<Grid>("PagePane").ActualWidth < 760, "medium checklist is below the width cap before widening");
            var mediumWidth = origin.ActualWidth;
            Resize(1440);
            await Wait(() => InColumns(2) && origin.ActualWidth > mediumWidth + 5, "widened window keeps two row-major columns");
            var chooseColumns = typeof(MainWindow).GetMethod("ChecklistColumns", System.Reflection.BindingFlags.NonPublic | System.Reflection.BindingFlags.Static)!;
            Check((int)chooseColumns.Invoke(null, new object[] { 980d, 20 })! == 2, "two-column cap applies above the former three-column breakpoint even on a small test monitor");
            Check(ReferenceEquals(FocusManager.GetFocusedElement(root.XamlRoot), checks[0]), "reflow preserves the focused native checkbox");
            var cardX = origin.TransformToVisual(scroll).TransformPoint(new(0, 0)).X;
            // Windows may clamp the requested client size to the monitor. Verify the cap and both insets against the realized pane.
            var paneWidth = Find<Grid>("PagePane").ActualWidth;
            var inset = Math.Clamp(paneWidth * 0.025, 12, 24);
            Check(Math.Abs(origin.ActualWidth - (Math.Min(paneWidth, 1040) - 2 * inset)) < 2 && Math.Abs(cardX - inset) < 2,
                $"wide checklist remains bounded: {origin.ActualWidth} wide at x={cardX}, pane={paneWidth}");
            Console.WriteLine($"PASS: native two-column layout at {paneWidth:F1} DIP, with the cap also verified at a synthetic width above the former breakpoint.");
            var search = Find<TextBox>("TodaySearch");
            Invoke(Find<Button>("SearchToggle"));
            await Wait(() => Visible(search), "wide search is visible");
            var searchX = search.TransformToVisual(root).TransformPoint(new(0, 0)).X;
            var currentCard = (FrameworkElement)queue.Children[1];
            var cardRootX = currentCard.TransformToVisual(root).TransformPoint(new(0, 0)).X;
            Check(Math.Abs(searchX - cardRootX) < 1 && Math.Abs(search.ActualWidth - currentCard.ActualWidth) < 1,
                "wide search aligns with both edges of the checklist");
            Invoke(Find<Button>("SearchToggle"));
            origin = (FrameworkElement)queue.Children[1];
            checks = Tree(origin).OfType<CheckBox>().Take(4).ToArray();
            Resize(510);
            await Wait(() => InColumns(1) && Visible(Find<Button>("AllTasksToggle")), "catalog toolbar fits above the single checklist column");
            CheckStack(queue, "Due fixture", "Due today - " + CalendarChecklist.FormatDate(date));
            Check(AutomationProperties.GetName(Find<Button>("AllTasksToggle")) == "All tasks", "icon-only navigation keeps its accessible label");
            Resize(580);
            await Wait(() => InColumns(1) && Find<Grid>("PagePane").ActualWidth > 550, "widening preserves one column without replacing rows");

            Invoke(Find<Button>("SearchToggle"));
            await Wait(() => Visible(search) && search.FocusState != FocusState.Unfocused, "sticky search field is visible and focused");
            const double offset = 220;
            await Wait(() => scroll.ScrollableHeight > offset, "long checklist has a settled scroll range");
            try
            {
                await Wait(() =>
                {
                    if (Math.Abs(scroll.VerticalOffset - offset) < 1) return true;
                    scroll.ChangeView(null, offset, null, true);
                    return false;
                }, "long checklist settles at the requested offset");
            }
            catch
            {
                Console.Error.WriteLine($"Scroll setup: requested={offset}, actual={scroll.VerticalOffset}, extent={scroll.ScrollableHeight}, viewport={scroll.ViewportHeight}, searchFocus={search.FocusState}");
                throw;
            }
            search.Text = "spare KEYS";
            await Wait(() => queue.Children.Count == 1 && scroll.VerticalOffset < 1, "case-insensitive filter resets to the top");
            var highlighted = Tree(queue).OfType<TextBlock>().Single(text => text.Text == "Spare keys unique");
            Check(highlighted.TextHighlighters.Single().Ranges.Select(range => (range.StartIndex, range.Length))
                .SequenceEqual(new[] { (0, 5), (6, 4) }), "native UTF-16 highlights");
            search.Text = string.Empty;
            try { await Wait(() => Math.Abs(scroll.VerticalOffset - offset) < 1, "clear restores scroll"); }
            catch
            {
                var saved = typeof(MainWindow).GetField("checklistOffset", System.Reflection.BindingFlags.Instance | System.Reflection.BindingFlags.NonPublic)?.GetValue(window);
                Console.Error.WriteLine($"Scroll restore: requested={offset}, saved={saved}, actual={scroll.VerticalOffset}, extent={scroll.ScrollableHeight}, viewport={scroll.ViewportHeight}");
                throw;
            }
            scroll.ChangeView(null, 0, null, true);
            await Wait(() => scroll.VerticalOffset < 1, "scroll to overdue");

            var complete = Tree(queue).OfType<CheckBox>().Single(box => AutomationProperties.GetName(box) == "Complete Spare keys unique");
            Toggle(complete);
            await Wait(() => client.State?.Today.Any(row => row.TaskId == overdueId && row.Completed) == true, "complete readback");
            var disclosure = Find<Button>("CompletedToggle");
            await Wait(() => disclosure.IsLoaded && disclosure.IsEnabled, "completion operation released before opening history");
            Invoke(disclosure);
            await Wait(() => archive.Visibility == Visibility.Visible && Tree(archive).OfType<CheckBox>().Count() == 3, "inline history disclosed");
            var history = Tree(archive).OfType<CheckBox>().ToArray();
            Check(history[0].IsChecked == true && AutomationProperties.GetName(history[0]) == "Restore Spare keys unique", "latest completion first");
            await Wait(() => new[] { "Spare keys unique", "Already done" }.All(title =>
                Tree(archive).OfType<TextBlock>().Any(text => text.Text == title && text.ActualHeight > 0)), "history titles have completed layout");
            CheckStack(archive, "Spare keys unique", "Due 1 day ago - " + CalendarChecklist.FormatDate(date.AddDays(-1)));
            CheckStack(archive, "Already done", "Due today - " + CalendarChecklist.FormatDate(date));
            var locked = history.Single(box => AutomationProperties.GetName(box) == "Expired history, completed; cannot be undone");
            Check(locked is { IsEnabled: false, IsTabStop: false, IsChecked: true }, "expired history is visibly locked");
            await Wait(() => history[0].IsLoaded && history[0].IsEnabled && history[0].ActualHeight > 0, "rendered history checkbox is eligible");
            Toggle(history[0]);
            try { await Wait(() => client.State?.Today.Any(row => row.TaskId == overdueId && !row.Completed) == true, "undo returns to checklist"); }
            catch { Console.Error.WriteLine($"Undo state: checked={history[0].IsChecked} enabled={history[0].IsEnabled} connected={client.IsConnected} notice={Find<TextBlock>("Notice").Text}"); throw; }
            using var readback = new TasksClient(vault);
            Check(await readback.RestoreAsync(date) && readback.State!.Calendar!.Any(row => row.TaskId == overdueId && !row.Completed), "independent undo readback");

            Button? ChecklistButton(string title) => Tree(queue).OfType<Button>()
                .SingleOrDefault(button => AutomationProperties.GetName(button) == title);
            Button? RowButton() => ChecklistButton("Spare keys unique");
            await Wait(() => RowButton() is { IsEnabled: true, IsLoaded: true, ActualHeight: > 0 }, "restored row rendered and actionable");
            Invoke(RowButton()!);
            var details = Find<StackPanel>("TaskDetailsPanel");
            await Wait(() => Visible(details) && Tree(details).OfType<CheckBox>().Any(box => box.IsLoaded && box.ActualHeight > 0), "native details with checkbox");
            Check(!Tree(details).OfType<Button>().Any(button => (button.Content as string) is "Mark done" or "Undo" or "Make current"), "no duplicated detail actions");
            var detailBox = Tree(details).OfType<CheckBox>().Single();
            var painted = Tree(detailBox).OfType<FrameworkElement>().Single(element => element.Name == "NormalRectangle");
            var paintedBounds = painted.TransformToVisual(details).TransformBounds(new(0, 0, painted.ActualWidth, painted.ActualHeight));
            Check(Math.Abs(paintedBounds.Width - 28) < 1 && Math.Abs(paintedBounds.Height - 28) < 1,
                $"header checkbox painted size is 28 DIP (actual {paintedBounds.Width} × {paintedBounds.Height})");
            var options = Tree(details).OfType<Button>().Single(button => button.Flyout is MenuFlyout);
            Check(((MenuFlyout)options.Flyout).Items.OfType<MenuFlyoutItem>().Single().Text == "Delete task", "delete-only detail menu");
            Check(detailBox.Focus(FocusState.Keyboard), "focus details checkbox");
            Toggle(detailBox);
            await Wait(() => Tree(details).OfType<CheckBox>().Any(box => box.IsChecked == true && box.FocusState != FocusState.Unfocused), "replacement detail checkbox retains focus");
            await readback.RefreshAsync(date);
            Check(readback.State!.Calendar!.Any(row => row.TaskId == overdueId && row.Completed), "independent details complete readback");
            var edit = Tree(details).OfType<Button>().Single(button => AutomationProperties.GetName(button) == "Edit task");
            Invoke(edit);
            var editor = Find<StackPanel>("TaskEditorPanel");
            await Wait(() => Visible(editor) && Tree(editor).OfType<TextBlock>().Any(text => text.Text == "What’ll happen"), "in-place live editor");
            var taskName = Tree(editor).OfType<TextBox>().First(box => (box.Header as string) == "Task name");
            Check(taskName.Text == "Spare keys unique", "selected draft opened");
            taskName.Text = "Edited spare keys";
            var save = Tree(editor).OfType<Button>().Single(button => (button.Content as string) == "Save");
            await Wait(() => save.IsLoaded && save.IsEnabled && save.ActualHeight > 0, "rendered Save enabled");
            Invoke(save);
            try { await Wait(() => Visible(details) && Tree(details).OfType<TextBlock>().Any(text => text.Text == "Edited spare keys"), "confirmed save returns to details"); }
            catch { Console.Error.WriteLine($"Save state: editor={editor.Visibility} details={details.Visibility} savedTitle={client.State?.Tasks.SingleOrDefault(task => task.Id == overdueId)?.Title} notice={Find<TextBlock>("Notice").Text}"); throw; }
            await readback.RefreshAsync(date);
            Check(readback.State!.Tasks.Single(task => task.Id == overdueId) is { Title: "Edited spare keys", Notes: "fixture note", Category: "Work", Priority: 1 }, "independent readback preserves hidden fields");

            IEnumerable<DependencyObject> Popups() => VisualTreeHelper.GetOpenPopupsForXamlRoot(root.XamlRoot).SelectMany(popup => Tree(popup.Child));
            bool DialogClosed(string label) => !Popups().OfType<Button>().Any(button => (button.Content as string) == label);
            Button? DialogAction(string label) => Popups().OfType<Button>().FirstOrDefault(button => button.IsLoaded && button.IsEnabled && (button.Content as string) == label);
            async Task PressDialog(string label)
            {
                await Wait(() => DialogAction(label) is not null, "dialog action " + label);
                Invoke(DialogAction(label)!);
            }
            Invoke(Tree(details).OfType<Button>().Single(button => AutomationProperties.GetName(button) == "Edit task"));
            await Wait(() => Visible(editor) && Tree(editor).OfType<TextBox>().Any(box => (box.Header as string) == "Task name"), "reopen editor");
            var reopenName = Tree(editor).OfType<TextBox>().First(box => (box.Header as string) == "Task name");
            reopenName.Text = "Do not save this";
            Invoke(Tree(editor).OfType<Button>().Single(button => (button.Content as string) == "← Back"));
            await PressDialog("Keep editing");
            await Wait(() => DialogClosed("Keep editing"), "keep editing closes dialog");
            var discardOpen = typeof(MainWindow).GetField("discardOpen", System.Reflection.BindingFlags.Instance | System.Reflection.BindingFlags.NonPublic)!;
            await Wait(() => discardOpen.GetValue(window) is false, "native ShowAsync continuation settled");
            await Wait(() => reopenName.FocusState != FocusState.Unfocused, "keeping draft restores the editor name focus");
            Check(Visible(editor) && reopenName.Text == "Do not save this", "keeping the changed draft never writes or leaves edit");
            Invoke(Tree(editor).OfType<Button>().Single(button => (button.Content as string) == "← Back"));
            await PressDialog("Discard");
            await Wait(() => Visible(details) && Tree(details).OfType<TextBlock>().Any(text => text.Text == "Edited spare keys"), "discard returns to unchanged details");

            async Task OpenDelete()
            {
                Button? Overflow() => Tree(details).OfType<Button>().FirstOrDefault(button => button.Flyout is MenuFlyout);
                await Wait(() => Overflow() is { IsLoaded: true, IsEnabled: true }, "detail overflow is actionable after any confirmation");
                var overflow = Overflow()!;
                overflow.Flyout.ShowAt(overflow);
                await Wait(() => Popups().OfType<MenuFlyoutItem>().Any(item => item.Text == "Delete task" && item.IsLoaded), "delete menu item rendered");
                Invoke(Popups().OfType<MenuFlyoutItem>().Single(item => item.Text == "Delete task"));
            }
            await OpenDelete();
            await PressDialog("Cancel");
            await Wait(() => DialogClosed("Cancel"), "cancel delete dialog closes");
            await readback.RefreshAsync(date);
            Check(readback.State!.Tasks.Any(task => task.Id == overdueId), "cancelled deletion leaves task unchanged");
            await OpenDelete();
            await PressDialog("Delete");
            await Wait(() => Visible(today) && client.State?.Tasks.All(task => task.Id != overdueId) == true, "confirmed deletion returns to Today");
            await readback.RefreshAsync(date);
            using var export = await independent.GetFromJsonAsync<System.Text.Json.JsonDocument>(endpoint + "/api/export");
            Check(readback.State!.Tasks.All(task => task.Id != overdueId) && export!.RootElement.GetProperty("completions").EnumerateArray()
                .Any(completion => completion.GetProperty("taskId").GetString() == overdueId), "archive readback leaves recorded completion history intact");
            Button? MonthlyRow() => ChecklistButton("Monthly deadline fixture");
            await Wait(() => MonthlyRow() is { IsLoaded: true, IsEnabled: true, ActualHeight: > 0 }, "monthly fixture row is actionable");
            Invoke(MonthlyRow()!);
            await Wait(() => Visible(details), "monthly fixture details");
            async Task FlipMonthlyToFixed()
            {
                Invoke(Tree(details).OfType<Button>().Single(button => AutomationProperties.GetName(button) == "Edit task"));
                await Wait(() => Visible(editor) && Tree(editor).OfType<ComboBox>().Any(box => (box.Header as string) == "Deadline"), "monthly schedule editor");
                var repeat = Tree(editor).OfType<ComboBox>().Single(box => (box.Header as string) == "Repeat");
                var deadline = Tree(editor).OfType<ComboBox>().Single(box => (box.Header as string) == "Deadline");
                Check((deadline.SelectedItem as string) == "Completion window", "existing monthly window is selected");
                repeat.SelectedItem = "Yearly";
                await Wait(() => (deadline.SelectedItem as string) == "Fixed due day" && deadline.Visibility == Visibility.Visible, "capable server shows yearly deadline, defaulting to fixed");
                repeat.SelectedItem = "Monthly";
                await Wait(() => (deadline.SelectedItem as string) == "Fixed due day" && deadline.Visibility == Visibility.Visible, "returning to monthly shows fixed");
            }
            await FlipMonthlyToFixed();
            Invoke(Tree(editor).OfType<Button>().Single(button => (button.Content as string) == "Cancel"));
            await PressDialog("Discard");
            await Wait(() => Visible(details), "discarding a deadline-only change returns to details");
            await readback.RefreshAsync(date);
            Check(readback.State!.Tasks.Single(task => task.Id == monthlyId).CompletionWindow, "discarding fixed mode leaves the server's monthly window intact");
            await FlipMonthlyToFixed();
            var saveFixed = Tree(editor).OfType<Button>().Single(button => (button.Content as string) == "Save");
            await Wait(() => saveFixed.IsLoaded && saveFixed.IsEnabled && saveFixed.ActualHeight > 0, "fixed-mode Save enabled");
            Invoke(saveFixed);
            await Wait(() => Visible(details), "fixed-mode save returns to details");
            await readback.RefreshAsync(date);
            Check(readback.State!.Tasks.Single(task => task.Id == monthlyId) is { Repeat: "monthly", CompletionWindow: false }, "monthly -> yearly -> monthly saves the displayed fixed due day to Go");
            Invoke(Tree(details).OfType<Button>().Single(button => (button.Content as string) == "← Back"));
            await Wait(() => Visible(today), "back from monthly details returns to Today");
            Invoke(Find<Button>("AllTasksToggle"));
            await Wait(() => Visible(catalog) && HasCatalogSubtitle("Future window", "Every 3 days · Starts " + CalendarChecklist.FormatDate(date.AddDays(1))), "catalog renders the future window schedule");
            Check(HasCatalogSubtitle("Future title", "One time · Due " + CalendarChecklist.FormatDate(date.AddDays(2))), "catalog fixed-date subtitle uses its saved date");
            Invoke(Find<Button>("CatalogBack"));
            await Wait(() => Visible(today), "return to Today for toolbar acceptance");
            await CheckToolbarRefresh();
            Console.WriteLine("PASS: native WinUI one- and two-column reflow and focus, calendar groups, history, search, completion/undo/edit/archive, deadlines, toolbar refresh and confirmation dialogs with independent Go readback; automation peers, not physical gestures.");
            Environment.ExitCode = 0;

            async Task CheckStableRefresh()
            {
                var timer = (DispatcherQueueTimer)typeof(MainWindow).GetField("refreshTimer",
                    System.Reflection.BindingFlags.Instance | System.Reflection.BindingFlags.NonPublic)!.GetValue(window)!;
                timer.Stop();
                Button Row(string title) => Tree(queue).OfType<Button>().Single(button => AutomationProperties.GetName(button) == title);
                var row = Row("Due filler 10");
                var spinner = Find<ProgressRing>("RefreshTasksProgress");
                var refresh = Find<Button>("RefreshTasks");
                var busyProgress = Find<ProgressBar>("BusyProgress");
                await Wait(() => refresh.IsEnabled && Visible(refresh), "refresh is ready after session restore");
                Check(row.Focus(FocusState.Keyboard), "focus an existing row");
                await Wait(() => ReferenceEquals(FocusManager.GetFocusedElement(root.XamlRoot), row) && scroll.ScrollableHeight > 64, "focused row and scroll extent are ready");
                scroll.ChangeView(null, 64, null, disableAnimation: true);
                await Wait(() => Math.Abs(scroll.VerticalOffset - 64) < 1, "scroll the checklist to a known nonzero offset");
                var offset = scroll.VerticalOffset;
                var release = wire.HoldNextState();
                var snapshot = client.State;
                try
                {
                    Invoke(refresh);
                    await Wait(() => wire.IsWaiting && spinner.IsActive && spinner.Visibility == Visibility.Visible, "manual state refresh pending with inline spinner");
                    await Wait(() => Visible(spinner), "inline spinner receives a layout slot");
                    Check(row.IsEnabled && refresh.IsEnabled && !Visible(busyProgress), "manual refresh does not disable the checklist or toolbar");
                    Check(ReferenceEquals(FocusManager.GetFocusedElement(root.XamlRoot), row), "manual refresh does not displace keyboard focus");
                }
                catch
                {
                    Console.Error.WriteLine($"Refresh snapshot: held={wire.IsWaiting}, active={spinner.IsActive}, visibility={spinner.Visibility}, toolbar={refresh.IsEnabled}, connected={client.IsConnected}, notice={Find<TextBlock>("Notice").Text}");
                    throw;
                }
                finally { release.TrySetResult(); }
                await Wait(() => !spinner.IsActive && !ReferenceEquals(snapshot, client.State), "manual refresh settled");
                Check(ReferenceEquals(row, Row("Due filler 10")) && ReferenceEquals(FocusManager.GetFocusedElement(root.XamlRoot), row)
                    && Math.Abs(offset - scroll.VerticalOffset) < 1, "unchanged refresh preserves row identity, keyboard focus and scroll");

                await seed.EditTaskAsync(overdueId, new("Renamed on another client", "fixture note", "Work", "once", 1,
                    date.AddDays(-1).ToString("yyyy-MM-dd"), 1), date);
                snapshot = client.State;
                release = wire.HoldNextState();
                try
                {
                    Invoke(refresh);
                    await Wait(() => wire.IsWaiting && spinner.IsActive, "second manual refresh pending");
                    Check(Row("Spare keys unique").IsEnabled, "stale checklist remains live while refreshing");
                }
                finally { release.TrySetResult(); }
                await Wait(() => !spinner.IsActive && !ReferenceEquals(snapshot, client.State) && Tree(queue).OfType<Button>()
                    .Any(button => AutomationProperties.GetName(button) == "Renamed on another client"), "changed row renders from server state");
                Check(ReferenceEquals(row, Row("Due filler 10")) && ReferenceEquals(FocusManager.GetFocusedElement(root.XamlRoot), row)
                    && Math.Abs(offset - scroll.VerticalOffset) < 1, "changed refresh preserves unrelated row identity, keyboard focus and scroll");

                var check = Tree(queue).OfType<CheckBox>().Single(box => AutomationProperties.GetName(box) == "Complete Due fixture");
                release = wire.HoldNextState();
                try
                {
                    timer.Stop();
                    timer.Interval = TimeSpan.FromMilliseconds(50);
                    timer.Start();
                    await Wait(() => wire.IsWaiting, "periodic refresh reaches real state request");
                    timer.Stop();
                    Check(check.IsEnabled && !spinner.IsActive && !Visible(busyProgress), "periodic refresh leaves both progress indicators hidden and completion available");
                    Toggle(check);
                    await Wait(() => !check.IsEnabled, "completion is accepted while refresh is still held");
                    Check(wire.CompletionWrites == 0, "completion waits for authoritative refresh");
                }
                finally { timer.Stop(); release.TrySetResult(); }
                await Wait(() => client.State?.Today.Any(item => item.Title == "Due fixture" && item.Completed) == true,
                    "completion sent after pending refresh");
                await seed.RefreshAsync(date);
                Check(wire.CompletionWrites == 1 && seed.State!.Today.Any(item => item.Title == "Due fixture" && item.Completed),
                    "exactly one queued completion persists in Go");

                await Wait(() => refresh.IsEnabled && Visible(refresh), "foreground completion finished");
                var stale = Tree(queue).OfType<CheckBox>().Single(box => AutomationProperties.GetName(box) == "Complete Due filler 09");
                await seed.CompleteAsync(seed.State!.Today.Single(item => item.Title == "Due filler 09"), date);
                release = wire.HoldNextState();
                try
                {
                    Invoke(refresh);
                    await Wait(() => wire.IsWaiting && spinner.IsActive, "refresh is pending before a stale click");
                    Toggle(stale);
                    await Wait(() => !stale.IsEnabled, "stale click queues before new snapshot is available");
                }
                finally { release.TrySetResult(); }
                await Wait(() => !spinner.IsActive && refresh.IsEnabled && Find<TextBlock>("Notice").Text.Contains("occurrence changed"),
                    "stale click rejects after authoritative refresh");
                Check(client.IsConnected && wire.CompletionWrites == 1, "stale click sends no write and preserves connected state");

                wire.NextStateStatus = 503;
                Invoke(refresh);
                await Wait(() => !client.IsConnected && Find<Grid>("ConnectionPanel").Visibility == Visibility.Visible && !spinner.IsActive,
                    "refresh failure shows connection view and settles spinner");
                Check(queue.Children.Count == 0 && archive.Children.Count == 0, "refresh failure removes private task controls");
                Console.WriteLine("PASS: native manual and periodic task refresh preserve controls, row identity, focus and scroll; queued and stale clicks serialize; failure hides private UI.");
            }

            async Task CheckCatalog()
            {
                var all = Find<Button>("AllTasksToggle");
                var back = Find<Button>("CatalogBack");
                var search = Find<TextBox>("TodaySearch");
                var details = Find<StackPanel>("TaskDetailsPanel");
                var editor = Find<StackPanel>("TaskEditorPanel");
                string Name(Button button) => AutomationProperties.GetName(button);
                Button[] Rows() => Find<StackPanel>("CatalogRows").Children.OfType<Border>().Select(row => (Button)row.Child).ToArray();
                Button Row(string title) => Rows().Single(button => Name(button) == title);
                Button Action(DependencyObject scope, string key) => Tree(scope).OfType<Button>().Single(button => Equals(button.Tag, key));
                await Wait(() => Visible(today) && !Visible(catalog), "Today checklist is the default");
                Check(root.FindName("TodayNav") is null && root.FindName("UpcomingNav") is null && root.FindName("RoutinesNav") is null,
                    "Today is default, with no old navigation");
                var archived = await Add("Archived fixture", 0);
                await seed.ArchiveTaskAsync(archived, date);
                Invoke(Find<Button>("RefreshTasks"));
                await Wait(() => !Find<ProgressRing>("RefreshTasksProgress").IsActive, "catalog snapshot refresh completes");
                Invoke(all);
                await Wait(() => Visible(catalog) && Rows().Length == seed.State!.Tasks.Count, "all active saved tasks rendered once");
                Check(AutomationProperties.GetItemStatus(all) == "Selected", "catalog announces selection without renaming the toolbar action");
                foreach (var bare in new[] { all, Find<Button>("AddTask") })
                {
                    bare.ApplyTemplate();
                    var presenter = Tree(bare).OfType<ContentPresenter>().First(part => part.Name == "ContentPresenter");
                    foreach (var visualState in new[] { "Normal", "PointerOver", "Pressed" })
                    {
                        Check(VisualStateManager.GoToState(bare, visualState, false), "native toolbar resolves " + visualState);
                        Check(presenter.Background is Microsoft.UI.Xaml.Media.SolidColorBrush brush && brush.Color.A == 0 &&
                            presenter.BorderThickness == new Thickness(0), "native toolbar stays transparent and borderless in " + visualState);
                    }
                    VisualStateManager.GoToState(bare, "Normal", false);
                }
                Check(Rows().Select(Name).SequenceEqual(seed.State!.Tasks.OrderBy(t => t.Title, StringComparer.CurrentCultureIgnoreCase).ThenBy(t => t.Id, StringComparer.Ordinal).Select(t => t.Title)),
                    "catalog is alphabetical and excludes archived tasks");
                Check(!Tree(catalog).OfType<CheckBox>().Any() && Rows().All(row => row.Flyout is null && row.ContextFlyout is null), "catalog rows browse only");
                Check(AutomationProperties.GetHelpText(Row("Already done")) == "One time · Completed " + CalendarChecklist.FormatDate(date), "completed one-off shows completion date");
                Check(AutomationProperties.GetHelpText(Row("Future title")) == "One time · Due " + CalendarChecklist.FormatDate(date.AddDays(2)), "future fixed one-off shows its due date");
                Check(AutomationProperties.GetHelpText(Row("Future window")) == "Every 3 days · Starts " + CalendarChecklist.FormatDate(date.AddDays(1)), "future recurring window shows its opening date, not its reset");
                var future = Row("Future title");
                await Wait(() => future.IsLoaded && future.IsEnabled && Visible(future), "future row is realized before invocation");
                Invoke(future);
                try { await Wait(() => Visible(details) && Tree(details).OfType<TextBlock>().Any(t => t.Text == "Future title"), "future task opens real details"); }
                catch
                {
                    Console.Error.WriteLine($"Catalog transition: rowLoaded={future.IsLoaded}, rowEnabled={future.IsEnabled}, details={details.Visibility}, detailsHeight={details.ActualHeight}, catalog={catalog.Visibility}, scroll={scroll.VerticalOffset}");
                    throw;
                }
                Check(!Tree(details).OfType<CheckBox>().Any(), "future task remains ineligible to complete");
                Invoke(Action(details, "details:back"));
                await Wait(() => Visible(catalog) && Rows().Any(button => Name(button) == "Future title" && button.FocusState != FocusState.Unfocused), "Back returns focus to the same saved task");
                Invoke(Find<Button>("SearchToggle"));
                await Wait(() => Visible(search) && search.FocusState != FocusState.Unfocused && scroll.ScrollableHeight > 130, "catalog search opens");
                search.Text = "due filer";
                await Wait(() => Rows().Length == 20 && scroll.ScrollableHeight > 130, "fuzzy search is scoped to the catalog");
                var target = Row("Due filler 07");
                target.Focus(FocusState.Programmatic);
                await Task.Delay(80);
                scroll.ChangeView(null, 330, null, true);
                await Wait(() => Math.Abs(scroll.VerticalOffset - 330) < 1, "establish filtered catalog scroll");
                Invoke(target);
                await Wait(() => Visible(details), "filtered row opens details");
                Invoke(Action(details, "details:edit"));
                await Wait(() => Visible(editor), "catalog details reuse inline edit");
                Tree(editor).OfType<TextBox>().First().Text = "Due filler 07 updated";
                Invoke(Tree(editor).OfType<Button>().Single(button => Equals(button.Content, "Save")));
                await Wait(() => Visible(details) && Tree(details).OfType<TextBlock>().Any(text => text.Text == "Due filler 07 updated"), "edit confirmed and returns to catalog details");
                var state = await independent.GetFromJsonAsync<DayState>(endpoint + "/api/state?date=" + date.ToString("yyyy-MM-dd"), new System.Text.Json.JsonSerializerOptions(System.Text.Json.JsonSerializerDefaults.Web));
                Check(state!.Tasks.Single(t => t.Id == seed.State!.Tasks.Single(t => t.Title == "Due filler 07").Id).Title == "Due filler 07 updated", "independent exact-ID edit readback");
                Invoke(Action(details, "details:back"));
                await Wait(() => Visible(catalog) && search.Text == "due filer" && Math.Abs(scroll.VerticalOffset - 330) < 1 && Row("Due filler 07 updated").FocusState != FocusState.Unfocused,
                    "Back restores catalog query, position, and focus after a title edit");
                Invoke(back);
                await Wait(() => Visible(today) && Find<StackPanel>("TodayControls").Visibility == Visibility.Collapsed && search.Text == "", "Back to checklist leaves separate search state");
                Invoke(Find<Button>("SearchToggle"));
                await Wait(() => Find<StackPanel>("TodayControls").Visibility == Visibility.Visible, "Today search opens independently");
                search.Text = "Spare keys";
                await Wait(() => queue.Children.Count == 1, "Today search excludes the catalog's matches");
                Invoke(all);
                await Wait(() => Visible(catalog) && search.Text == "due filer" && Math.Abs(scroll.VerticalOffset - 330) < 1 && Row("Due filler 07 updated").FocusState != FocusState.Unfocused,
                    "switching back restores catalog query, position, and focus");
                Invoke(Find<Button>("SettingsNav"));
                await Wait(() => Visible(Find<StackPanel>("SettingsPanel")), "Settings is still reachable from All tasks");
                Invoke(Find<Button>("SettingsBack"));
                await Wait(() => Visible(catalog) && search.Text == "due filer" && Math.Abs(scroll.VerticalOffset - 330) < 1 && Row("Due filler 07 updated").FocusState != FocusState.Unfocused,
                    "Settings Back returns to the same catalog state");
                Invoke(all);
                await Wait(() => Visible(today) && search.Text == "Spare keys" && queue.Children.Count == 1, "Today retains its own query on returning");
                Invoke(all);
                await Wait(() => Visible(catalog) && search.Text == "due filer", "reopen the filtered catalog");
                search.Text = "Soon feeder";
                await Wait(() => Rows().Length == 1 && Row("Soon feeder").IsLoaded, "filtered recurring row realizes");
                Invoke(Row("Soon feeder"));
                await Wait(() => Visible(details) && Tree(details).OfType<CheckBox>().Any(box => box.IsEnabled && box.IsLoaded), "catalog details use the eligible current recurring occurrence");
                var expected = seed.State!.Today.Single(item => item.Title == "Soon feeder");
                async Task<bool> ReadCompleted() => (await independent.GetFromJsonAsync<DayState>(endpoint + "/api/state?date=" + date.ToString("yyyy-MM-dd"),
                    new System.Text.Json.JsonSerializerOptions(System.Text.Json.JsonSerializerDefaults.Web)))!.Today.Single(item => item.OccurrenceId == expected.OccurrenceId).Completed;
                Toggle(Tree(details).OfType<CheckBox>().Single());
                await Wait(() => Tree(details).OfType<CheckBox>().Any(box => box.IsChecked == true && box.IsEnabled && box.IsLoaded), "catalog details complete the current occurrence");
                Check(await ReadCompleted(), "independent readback verifies completion for that exact occurrence");
                Toggle(Tree(details).OfType<CheckBox>().Single());
                await Wait(() => Tree(details).OfType<CheckBox>().Any(box => box.IsChecked == false && box.IsEnabled && box.IsLoaded), "catalog details restore the current occurrence");
                Check(!await ReadCompleted(), "independent readback verifies undo for that exact occurrence");
                Console.WriteLine("PASS: native All tasks catalog, bare toolbar states, search, exact edit/completion/undo readback and navigation restoration.");
            }

            async Task CheckToolbarRefresh()
            {
                var toolbar = new[] { "SearchToggle", "AllTasksToggle", "AddTask", "BurndownLaunch", "RefreshTasks", "SettingsNav" }.Select(Find<Button>).ToArray();
                await Wait(() =>
                {
                    if (!toolbar.All(button => Visible(button) && Math.Abs(button.ActualWidth - 34) < 1 && Math.Abs(button.ActualHeight - 34) < 1)) return false;
                    var xs = toolbar.Select(button => button.TransformToVisual(root).TransformPoint(new(0, 0)).X).ToArray();
                    return xs.SequenceEqual(xs.Order()) && xs.Distinct().Count() == toolbar.Length;
                }, "native toolbar lays out six matching buttons in the approved order");
                Invoke(Find<Button>("AllTasksToggle"));
                await Wait(() => Visible(catalog), "open All tasks for manual refresh");
                await Add("Added on another client", 5);
                var refresh = Find<Button>("RefreshTasks");
                var spinner = Find<ProgressRing>("RefreshTasksProgress");
                var refreshedSubtitle = "One time · Due " + CalendarChecklist.FormatDate(date.AddDays(5));
                Check(!HasCatalogSubtitle("Added on another client", refreshedSubtitle), "new server task starts absent in the native snapshot");
                var release = wire.HoldNextState();
                try
                {
                    Invoke(refresh);
                    await Wait(() => spinner.IsActive && wire.IsWaiting && Visible(spinner), "manual refresh waits on the actual state request with a visible spinner");
                    Check(refresh.IsEnabled && Visible(catalog), "pending refresh keeps the toolbar and existing content usable");
                    Check(!HasCatalogSubtitle("Added on another client", refreshedSubtitle), "held request leaves the existing snapshot in place");
                }
                finally { release.TrySetResult(); }
                await Wait(() => refresh.IsEnabled && !spinner.IsActive && HasCatalogSubtitle("Added on another client", refreshedSubtitle), "manual refresh renders the new server task on the same page");
                Check(string.IsNullOrEmpty(Find<TextBlock>("Notice").Text), "manual refresh succeeds silently");
                Invoke(Find<Button>("CatalogBack"));
                await Wait(() => Visible(today), "return to Today after toolbar acceptance");
                Console.WriteLine("PASS: native toolbar order, matching icon buttons, and explicit refresh with a visible spinner and silent Go API readback.");
            }

            async Task CheckBurndown()
            {
                Resize(540);
                var launcher = Find<Button>("BurndownLaunch");
                var panel = Find<StackPanel>("BurndownPanel");
                var back = Find<Button>("BurndownBack");
                var earlier = Find<Button>("BurndownEarlier");
                var later = Find<Button>("BurndownLater");
                var todayRange = Find<Button>("BurndownDay");
                var weekRange = Find<Button>("BurndownWeek");
                var retry = Find<Button>("BurndownRetry");
                var count = Find<TextBlock>("BurndownCount");
                var inspect = Find<TextBlock>("BurndownPoint");
                var status = Find<TextBlock>("BurndownStatus");
                var steps = Find<Canvas>("BurndownSteps");
                var plot = Find<Canvas>("BurndownPlot");
                var searchToggle = Find<Button>("SearchToggle");
                var search = Find<TextBox>("TodaySearch");
                var zone = TimeZoneInfo.Local;
                var iana = zone.Id == "UTC" || zone.HasIanaId ? zone.Id :
                    TimeZoneInfo.TryConvertWindowsIdToIanaId(zone.Id, out var value) ? value : throw new InvalidOperationException("Expected a device IANA zone");
                var expected = await independent.GetFromJsonAsync<BurndownHistory>(endpoint + "/api/burndown?range=week&zone=" + Uri.EscapeDataString(iana));
                Check(expected is { Points.Count: > 2 } && expected.RecordedFrom > expected.From, "real history has events and a migration coverage gap");
                await Wait(() => Visible(launcher) && launcher.IsEnabled && Visible(searchToggle) &&
                    Find<Grid>("PagePane").ActualWidth < 600, "chart launcher is reachable in the narrow layout");
                Invoke(searchToggle);
                await Wait(() => Visible(search), "search opened before chart");
                search.Text = "Due filler";
                await Wait(() => scroll.ScrollableHeight > 130, "filtered checklist can scroll");
                await Wait(() => { if (Math.Abs(scroll.VerticalOffset - 130) < 1) return true; scroll.ChangeView(null, 130, null, true); return false; }, "filtered checklist reaches requested offset");
                var release = wire.HoldNextBurndown();
                try
                {
                    Invoke(launcher);
                    await Wait(() => Visible(panel) && status.Text == "Loading burndown…" && wire.IsBurndownHeld, "native loading shows while real response is held");
                    Check(count.Text == "" && steps.Children.Count == 0 && !Visible(today), "loading does not expose Today or a guessed zero");
                }
                finally { release.TrySetResult(); }
                await Wait(() => count.Text == expected!.Points[^1].Available.ToString("N0") && earlier.IsEnabled && plot.ActualWidth > 200 && steps.Children.Count > 0, "native chart renders real current count and step series");
                Check(AutomationProperties.GetItemStatus(weekRange) == "Selected" && wire.LastBurndownQuery == "?range=week&zone=" + Uri.EscapeDataString(iana), "opens at seven days with device zone");
                var trace = steps.Children.OfType<Microsoft.UI.Xaml.Shapes.Polyline>().Single().Points;
                Check(trace[0].X > 7 && Math.Abs(trace[^1].X - (plot.ActualWidth - 7)) < 1, "series leaves the pre-coverage span blank and reaches Now");
                Check(trace.Zip(trace.Skip(1)).All(pair => pair.First.X == pair.Second.X || pair.First.Y == pair.Second.Y), "every edge is horizontal or vertical");
                Check(!later.IsEnabled && inspect.Text.Contains(" · Now · "), "chart starts at Now and cannot step further");
                Invoke(earlier);
                await Wait(() => later.IsEnabled && !inspect.Text.Contains(" · Now · "), "earlier button inspects a historical point");
                Invoke(later);
                await Wait(() => !later.IsEnabled && inspect.Text.Contains(" · Now · "), "later button returns to Now");
                Invoke(todayRange);
                await Wait(() => AutomationProperties.GetItemStatus(todayRange) == "Selected" &&
                    count.Text == expected!.Points[^1].Available.ToString("N0"), "Today renders the actual day response");
                Invoke(weekRange);
                await Wait(() => AutomationProperties.GetItemStatus(weekRange) == "Selected" &&
                    count.Text == expected!.Points[^1].Available.ToString("N0"), "7 days renders again");
                wire.NextBurndownStatus = 404;
                Invoke(todayRange);
                await Wait(() => status.Text.Contains("isn’t available") && count.Text == "" && !Visible(retry), "older server is not presented as zero or a retryable error");
                Check(wire.LastBurndownQuery == "?range=day&zone=" + Uri.EscapeDataString(iana), "Today sends the day key");
                wire.NextBurndownStatus = 503;
                Invoke(weekRange);
                await Wait(() => Visible(retry) && count.Text == "" && status.Text.Contains("Try again"), "retryable failure has a distinct action");
                Invoke(retry);
                await Wait(() => count.Text == expected!.Points[^1].Available.ToString("N0") && !Visible(retry), "retry loads the selected range from the real server");
                release = wire.HoldNextBurndown();
                var refresh = Find<Button>("RefreshTasks");
                var refreshSpinner = Find<ProgressRing>("RefreshTasksProgress");
                var cancelled = wire.CancelledHeldBurndown;
                try
                {
                    Invoke(todayRange);
                    await Wait(() => wire.IsBurndownHeld && status.Text == "Loading burndown…", "range reply delayed before refreshing tasks");
                    var releaseState = wire.HoldNextState();
                    try
                    {
                        Invoke(refresh);
                        await Wait(() => wire.IsWaiting && refreshSpinner.IsActive, "state request reaches the API transport while chart reply is held");
                    }
                    finally { releaseState.TrySetResult(); }
                    await Wait(() => refresh.IsEnabled && !refreshSpinner.IsActive && back.IsEnabled && weekRange.IsEnabled, "refresh completes and chart controls unlock before the chart reply");
                    Check(wire.IsBurndownHeld, "refresh did not retire the pending range");
                    Invoke(weekRange);
                    await Wait(() => wire.CancelledHeldBurndown > cancelled && AutomationProperties.GetItemStatus(weekRange) == "Selected" &&
                        count.Text == expected!.Points[^1].Available.ToString("N0"), "range change cancels the pending read and renders the replacement before the retired reply");
                }
                finally { release.TrySetResult(); }
                await Wait(() => !wire.IsBurndownHeld, "superseded range reply released");
                release = wire.HoldNextBurndown();
                cancelled = wire.CancelledHeldBurndown;
                try
                {
                    Invoke(todayRange);
                    await Wait(() => wire.IsBurndownHeld && status.Text == "Loading burndown…", "range reply delayed before Back");
                    Invoke(back);
                    await Wait(() => wire.CancelledHeldBurndown > cancelled && Visible(today) && !Visible(panel) && Math.Abs(scroll.VerticalOffset - 130) < 1, "Back cancels the pending read and restores filtered Today scroll offset");
                }
                finally { release.TrySetResult(); }
                await Wait(() => !wire.IsBurndownHeld, "retired response released");
                Check(Visible(search) && search.Text == "Due filler" && launcher.FocusState != FocusState.Unfocused && count.Text == "" && steps.Children.Count == 0, "Back restored search and focus, and retired native chart contents");
                Invoke(launcher);
                await Wait(() => count.Text == expected!.Points[^1].Available.ToString("N0"), "reopen returns to default range");
                wire.NextStateStatus = 503;
                Invoke(Find<Button>("RefreshTasks"));
                await Wait(() => Visible(Find<Grid>("ConnectionPanel")) && !Visible(panel) && count.Text == "" && steps.Children.Count == 0 &&
                    string.IsNullOrEmpty(AutomationProperties.GetName(count)), "connection failure clears chart, including its automation labels");
                await Wait(() => Find<Button>("RetryConnection").IsEnabled, "reconnect is enabled");
                Invoke(Find<Button>("RetryConnection"));
                await Wait(() => Visible(today) && launcher.IsEnabled, "reconnect returns to Today rather than restoring private chart data");
                Invoke(launcher);
                await Wait(() => count.Text == expected!.Points[^1].Available.ToString("N0"), "chart reloads on verified connection");
                wire.NextBurndownStatus = 401;
                Invoke(todayRange);
                await Wait(() => Visible(Find<ScrollViewer>("SignInPanel")) && !Visible(panel) && count.Text == "" && steps.Children.Count == 0, "expired session clears history and returns to sign-in");
                Console.WriteLine("PASS: native Burndown loading, real authenticated Go history, step geometry, both ranges, inspection, older server, retry, independent task refresh, range/Back cancellation, Today scroll/search/focus, disconnect and expired-session clearing.");
            }
        }
        catch (Exception ex) { Console.Error.WriteLine(ex); }
        finally
        {
            if (process is not null)
            {
                process.StandardInput.Close();
                try { await process.WaitForExitAsync().WaitAsync(TimeSpan.FromSeconds(5)); }
                catch (TimeoutException) { process.Kill(entireProcessTree: true); }
                process.Dispose();
            }
            window?.Close();
            Exit();
        }
    }

    private static bool Visible(FrameworkElement element) => element.Visibility == Visibility.Visible && element.ActualHeight > 0;
    private static IEnumerable<DependencyObject> Tree(DependencyObject element)
    {
        yield return element;
        for (var i = 0; i < VisualTreeHelper.GetChildrenCount(element); ++i)
            foreach (var descendant in Tree(VisualTreeHelper.GetChild(element, i))) yield return descendant;
    }
    private static void Invoke(Control control) => ((IInvokeProvider)(FrameworkElementAutomationPeer.CreatePeerForElement(control)?.GetPattern(PatternInterface.Invoke)
        ?? throw new InvalidOperationException("Invoke provider is not available"))).Invoke();
    private static void Toggle(CheckBox box) => ((IToggleProvider)(FrameworkElementAutomationPeer.CreatePeerForElement(box)?.GetPattern(PatternInterface.Toggle)
        ?? throw new InvalidOperationException("Toggle provider is not available"))).Toggle();
    private static void Check(bool condition, string step) { if (!condition) throw new InvalidOperationException("Native parity: " + step); }
    private static async Task Wait(Func<bool> condition, string step)
    {
        var watch = Stopwatch.StartNew();
        while (!condition() && watch.Elapsed < TimeSpan.FromSeconds(8)) await Task.Delay(35);
        Check(condition(), step);
    }
    private sealed class RefreshWire() : DelegatingHandler(new HttpClientHandler { AllowAutoRedirect = false, UseCookies = false })
    {
        private TaskCompletionSource? next;
        private TaskCompletionSource? nextBurndown;
        private int burndownHeld;
        private int cancelledHeldBurndown;
        private int nextBurndownStatus;
        private int nextStateStatus;
        private int completionWrites;
        public int CompletionWrites => Volatile.Read(ref completionWrites);
        public bool IsBurndownHeld => Volatile.Read(ref burndownHeld) != 0;
        public int CancelledHeldBurndown => Volatile.Read(ref cancelledHeldBurndown);
        public int NextBurndownStatus { set => Interlocked.Exchange(ref nextBurndownStatus, value); }
        public int NextStateStatus { set => Interlocked.Exchange(ref nextStateStatus, value); }
        public string? LastBurndownQuery { get; private set; }
        public TaskCompletionSource HoldNextBurndown()
        {
            var release = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
            Interlocked.Exchange(ref nextBurndown, release);
            return release;
        }
        private int waiting;
        public bool IsWaiting => Volatile.Read(ref waiting) == 1;
        public TaskCompletionSource HoldNextState()
        {
            var release = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
            Interlocked.Exchange(ref next, release);
            return release;
        }
        protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            if (request.RequestUri?.AbsolutePath == "/api/occurrences/complete" && request.Method == HttpMethod.Post)
                Interlocked.Increment(ref completionWrites);
            if (request.RequestUri?.AbsolutePath == "/api/burndown")
            {
                LastBurndownQuery = request.RequestUri.Query;
                var status = Interlocked.Exchange(ref nextBurndownStatus, 0);
                if (status != 0) return new((System.Net.HttpStatusCode)status);
                var response = await base.SendAsync(request, cancellationToken);
                if (Interlocked.Exchange(ref nextBurndown, null) is { } holdBurndown)
                {
                    using var registration = cancellationToken.Register(() => Interlocked.Increment(ref cancelledHeldBurndown));
                    Volatile.Write(ref burndownHeld, 1);
                    try { await holdBurndown.Task; } // Deliberately deliver a reply despite cancellation.
                    finally { Volatile.Write(ref burndownHeld, 0); }
                }
                return response;
            }
            if (request.RequestUri?.AbsolutePath == "/api/state")
            {
                var status = Interlocked.Exchange(ref nextStateStatus, 0);
                if (status != 0) return new((System.Net.HttpStatusCode)status);
                if (Interlocked.Exchange(ref next, null) is { } hold)
                {
                    Volatile.Write(ref waiting, 1);
                    try { await hold.Task.WaitAsync(cancellationToken); }
                    finally { Volatile.Write(ref waiting, 0); }
                }
            }
            return await base.SendAsync(request, cancellationToken);
        }
    }

    private sealed class MemoryVault : ISessionVault
    {
        private SessionProfile? saved;
        public Task<SessionProfile?> LoadAsync(CancellationToken cancellationToken = default) => Task.FromResult(saved);
        public Task SaveAsync(SessionProfile profile, CancellationToken cancellationToken = default) { saved = profile; return Task.CompletedTask; }
        public Task ClearAsync(CancellationToken cancellationToken = default) { saved = null; return Task.CompletedTask; }
    }
}