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
            using var client = new TasksClient(vault);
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
            await Wait(() => queue.ActualWidth > 0 && queue.Children.Count == 4, "overdue and three dated groups, no Open windows");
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
            void CheckStack(string title, string dateLabel)
            {
                var button = Tree(queue).OfType<Button>().Single(control => AutomationProperties.GetName(control) == title);
                var heading = Tree(button).OfType<TextBlock>().Single(text => text.Text == title);
                var metadata = Tree(button).OfType<TextBlock>().SingleOrDefault(text => text.Text == dateLabel);
                Check(metadata is not null, $"{title} shows {dateLabel}");
                var h = heading.TransformToVisual(button).TransformPoint(new(0, 0));
                var m = metadata!.TransformToVisual(button).TransformPoint(new(0, 0));
                Check(Math.Abs(h.X - m.X) < 1 && m.Y >= h.Y + heading.ActualHeight - 1, $"{title} aligns its date directly below the title");
            }
            CheckStack("Due fixture", "Due " + CalendarChecklist.FormatDate(date));
            CheckStack("Later camera", "Finish by " + CalendarChecklist.FormatDate(date.AddDays(8)));
            Check(checks[0].Focus(FocusState.Keyboard), "focus a Today checkbox before resizing");
            Resize(1440);
            await Wait(() => InColumns(3), "wide window reflows into three row-major columns");
            Check(ReferenceEquals(FocusManager.GetFocusedElement(root.XamlRoot), checks[0]), "reflow preserves the focused native checkbox");
            var cardX = origin.TransformToVisual(scroll).TransformPoint(new(0, 0)).X;
            Check(origin.ActualWidth is >= 930 and <= 1000 && cardX is >= 12 and <= 32,
                $"wide checklist remains bounded beside the sidebar: {origin.ActualWidth} wide at x={cardX}");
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
            await Wait(() => InColumns(1) && Find<TextBlock>("TodayNavLabel").Visibility == Visibility.Collapsed, "compact rail fits alongside the single checklist column");
            CheckStack("Due fixture", "Due " + CalendarChecklist.FormatDate(date));
            Check(AutomationProperties.GetName(Find<Button>("TodayNav")) == "Today, selected", "icon-only navigation keeps its accessible label");
            Resize(640);
            await Wait(() => InColumns(1) && Visible(Find<TextBlock>("TodayNavLabel")), "widening restores navigation labels without replacing rows");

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
            Console.WriteLine("PASS: native WinUI 1/2/3-column reflow and focus, calendar groups, history, search, completion/undo/edit/archive, deadlines and confirmation dialogs with independent Go readback; automation peers, not physical gestures.");
            Environment.ExitCode = 0;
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
    private sealed class MemoryVault : ISessionVault
    {
        private SessionProfile? saved;
        public Task<SessionProfile?> LoadAsync(CancellationToken cancellationToken = default) => Task.FromResult(saved);
        public Task SaveAsync(SessionProfile profile, CancellationToken cancellationToken = default) { saved = profile; return Task.CompletedTask; }
        public Task ClearAsync(CancellationToken cancellationToken = default) { saved = null; return Task.CompletedTask; }
    }
}
