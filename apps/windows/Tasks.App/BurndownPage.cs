using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Automation.Peers;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Shapes;
using Tasks.Core;
using Windows.Foundation;
using Windows.UI;

namespace Tasks.App;

internal sealed class BurndownPage
{
    private const double PlotInset = 7;
    private const int Ticks = 4;
    private readonly FrameworkElement root;
    private readonly Canvas plot, steps, probe, axis;
    private readonly Button earlier, later, retry, day, week;
    private readonly TextBlock count, pointText, reason, status, start, middle;
    private readonly SolidColorBrush mint = Brush(190, 223, 199), muted = Brush(178, 192, 192),
        rule = Brush(59, 75, 80), card = Brush(41, 55, 61), selected = Brush(52, 75, 65), clear = Brush(0, 0, 0, 0),
        shade = Brush(190, 223, 199, 18);
    private BurndownHistory? history;
    private TimeZoneInfo zone = TimeZoneInfo.Utc;
    private int index = -1;
    private long tickSize = 1;
    private bool enabled;

    public BurndownPage(FrameworkElement root, Func<BurndownRange, Task> selectRange, Func<Task> reload)
    {
        this.root = root;
        plot = Find<Canvas>("BurndownPlot"); steps = Find<Canvas>("BurndownSteps");
        probe = Find<Canvas>("BurndownProbe"); axis = Find<Canvas>("BurndownAxis");
        earlier = Find<Button>("BurndownEarlier"); later = Find<Button>("BurndownLater"); retry = Find<Button>("BurndownRetry");
        day = Find<Button>("BurndownDay"); week = Find<Button>("BurndownWeek");
        count = Find<TextBlock>("BurndownCount"); pointText = Find<TextBlock>("BurndownPoint"); reason = Find<TextBlock>("BurndownReason");
        status = Find<TextBlock>("BurndownStatus"); start = Find<TextBlock>("BurndownStart"); middle = Find<TextBlock>("BurndownMiddle");
        Find<Grid>("BurndownHeader").SizeChanged += (_, args) =>
        {
            var narrow = args.NewSize.Width < 290;
            var ranges = Find<Border>("BurndownRanges");
            Grid.SetRow(ranges, narrow ? 1 : 0);
            Grid.SetColumn(ranges, narrow ? 0 : 1);
            ranges.HorizontalAlignment = narrow ? HorizontalAlignment.Left : HorizontalAlignment.Right;
        };
        plot.SizeChanged += (_, _) => Draw();
        plot.Tapped += (_, args) => Inspect(args.GetPosition(plot).X);
        earlier.Click += (_, _) => Move(-1, earlier, later);
        later.Click += (_, _) => Move(1, later, earlier);
        day.Click += async (_, _) => await selectRange(BurndownRange.Day);
        week.Click += async (_, _) => await selectRange(BurndownRange.Week);
        retry.Click += async (_, _) => await reload();
    }

    private T Find<T>(string name) where T : class => (T)root.FindName(name);
    private static SolidColorBrush Brush(byte r, byte g, byte b, byte a = 255) => new(Color.FromArgb(a, r, g, b));
    private static Visibility Visible(bool shown) => shown ? Visibility.Visible : Visibility.Collapsed;
    public bool HasHistory => history is not null;
    public bool UsesZone(TimeZoneInfo value) => zone.HasSameRules(value) && zone.Id == value.Id;
    public void SetEnabled(bool value)
    {
        enabled = value;
        earlier.IsEnabled = enabled && history is not null && index > 0;
        later.IsEnabled = enabled && history is not null && index < history.Points.Count - 1;
    }

    public void Loading(BurndownRange range)
    {
        MarkSelected(day, range == BurndownRange.Day);
        MarkSelected(week, range == BurndownRange.Week);
        Clear();
        SetStatus("Loading burndown…", loading: true);
    }

    public void Unavailable()
    {
        Clear();
        SetStatus("Burndown isn’t available on this server. Update your Tasks server to view availability history.");
    }

    public void Failed()
    {
        Clear();
        SetStatus("Couldn’t load burndown. Try again.", canRetry: true);
    }

    public void Clear()
    {
        history = null;
        index = -1;
        count.Text = pointText.Text = reason.Text = start.Text = middle.Text = string.Empty;
        count.ClearValue(AutomationProperties.NameProperty);
        steps.Children.Clear(); probe.Children.Clear(); axis.Children.Clear();
        Find<StackPanel>("BurndownGraph").Visibility = Find<StackPanel>("BurndownMetric").Visibility = Visibility.Collapsed;
        SetStatus(string.Empty);
        SetEnabled(enabled);
    }

    public void Show(BurndownHistory data, BurndownRange range, TimeZoneInfo deviceZone)
    {
        long? inspected = history is { } old && index >= 0 && index < old.Points.Count - 1 ? old.Points[index].At : null;
        history = data;
        zone = deviceZone;
        index = inspected is { } at ? data.PointIndexAt(at) : data.Points.Count - 1;
        tickSize = Math.Max(1, (data.Points.Max(p => (long)p.Available) + Ticks - 1) / Ticks);
        var format = range == BurndownRange.Day ? "t" : "MMM d";
        count.Text = data.Points[^1].Available.ToString("N0");
        AutomationProperties.SetName(count, $"{count.Text} available now");
        start.Text = Local(data.From).ToString(format);
        middle.Text = data.From == data.To ? string.Empty : Local(data.From + (data.To - data.From) / 2).ToString(format);
        Find<StackPanel>("BurndownGraph").Visibility = Find<StackPanel>("BurndownMetric").Visibility = Visibility.Visible;
        SetStatus(data.RecordedFrom > data.From ? $"History since {Local(data.RecordedFrom):MMM d, t}. Earlier availability wasn’t recorded." : string.Empty);
        Draw();
        RenderPoint();
    }

    private void MarkSelected(Button button, bool active)
    {
        button.Background = active ? selected : clear;
        button.Foreground = active ? mint : muted;
        AutomationProperties.SetItemStatus(button, active ? "Selected" : string.Empty);
    }

    private void SetStatus(string message, bool loading = false, bool canRetry = false)
    {
        status.Text = message;
        status.Visibility = Visible(message.Length > 0);
        Find<ProgressBar>("BurndownProgress").Visibility = Visible(loading);
        retry.Visibility = Visible(canRetry);
        Announce(status);
    }

    private DateTimeOffset Local(long timestamp) => TimeZoneInfo.ConvertTime(DateTimeOffset.FromUnixTimeMilliseconds(timestamp), zone);
    private double Bottom => plot.ActualHeight - PlotInset;
    private double Right => plot.ActualWidth - PlotInset;
    private bool PlotReady => Right > PlotInset && Bottom > PlotInset;
    private double X(BurndownHistory data, long at) => data.To == data.From ? Right :
        PlotInset + (Right - PlotInset) * (at - data.From) / (data.To - data.From);
    private double Y(long count) => Bottom - (Bottom - PlotInset) * count / (Ticks * tickSize);

    private void Draw()
    {
        steps.Children.Clear(); axis.Children.Clear();
        if (history is not { } data || !PlotReady) return;
        var labelWidth = 24d;
        for (var i = 0; i <= Ticks; ++i)
        {
            var value = i * tickSize;
            var y = Y(value);
            var label = new TextBlock { Text = value.ToString("N0"), FontSize = 12, Foreground = muted };
            label.Measure(new Size(double.PositiveInfinity, double.PositiveInfinity));
            labelWidth = Math.Max(labelWidth, label.DesiredSize.Width + 2);
            Canvas.SetTop(label, y - label.DesiredSize.Height / 2);
            axis.Children.Add(label);
            steps.Children.Add(Line(PlotInset, y, Right, y, rule));
        }
        axis.Width = labelWidth;
        foreach (var child in axis.Children.OfType<TextBlock>()) Canvas.SetLeft(child, labelWidth - child.DesiredSize.Width);
        start.Margin = new Thickness(labelWidth - 17, 0, 0, 0);
        steps.Children.Add(Line(PlotInset, PlotInset, PlotInset, Bottom, rule));
        var first = data.Points[0];
        var trace = new PointCollection { new(X(data, first.At), Y(first.Available)) };
        var previous = first.Available;
        foreach (var next in data.Points.Skip(1))
        {
            var x = X(data, next.At);
            trace.Add(new(x, Y(previous)));
            if (previous != next.Available) trace.Add(new(x, Y(next.Available)));
            previous = next.Available;
        }
        var fill = new PointCollection();
        foreach (var vertex in trace) fill.Add(vertex);
        fill.Add(new(Right, Bottom));
        fill.Add(new(X(data, data.RecordedFrom), Bottom));
        steps.Children.Add(new Polygon { Points = fill, Fill = shade });
        steps.Children.Add(new Polyline { Points = trace, Stroke = mint, StrokeThickness = 2.4, StrokeLineJoin = PenLineJoin.Round });
        DrawProbe();
    }

    private static Line Line(double x1, double y1, double x2, double y2, Brush stroke) =>
        new() { X1 = x1, Y1 = y1, X2 = x2, Y2 = y2, Stroke = stroke, StrokeThickness = 1 };

    private void DrawProbe()
    {
        probe.Children.Clear();
        if (history is not { } data || index < 0 || !PlotReady) return;
        var point = data.Points[index];
        var x = X(data, point.At);
        var line = Line(x, PlotInset, x, Bottom, muted);
        line.StrokeDashArray = new DoubleCollection { 4, 4 };
        probe.Children.Add(line);
        var dot = new Ellipse { Width = 10, Height = 10, Fill = mint, Stroke = card, StrokeThickness = 1.5 };
        Canvas.SetLeft(dot, x - 5);
        Canvas.SetTop(dot, Y(point.Available) - 5);
        probe.Children.Add(dot);
    }

    private void Inspect(double x)
    {
        if (!enabled || history is not { } data || !PlotReady) return;
        var fraction = Math.Clamp((x - PlotInset) / (Right - PlotInset), 0, 1);
        index = data.PointIndexAt(data.From + (long)(fraction * (data.To - data.From)));
        RenderPoint();
    }

    private void Move(int delta, Button source, Button other)
    {
        if (!enabled || history is not { } data || !source.IsEnabled) return;
        index = Math.Clamp(index + delta, 0, data.Points.Count - 1);
        var keyboard = source.FocusState == FocusState.Keyboard;
        RenderPoint();
        if (keyboard && !source.IsEnabled && other.IsEnabled) other.Focus(FocusState.Keyboard);
    }

    private void RenderPoint()
    {
        if (history is not { } data) return;
        if (index < 0)
        {
            pointText.Text = "No recorded history here";
            reason.Text = "Select a later point to inspect availability.";
        }
        else
        {
            var point = data.Points[index];
            var local = Local(point.At);
            var time = point.At == data.To ? "Now" : local.ToString("t");
            pointText.Text = $"{local:ddd, MMM d} · {time} · {point.Available:N0} available";
            reason.Text = point.Reason switch
            {
                "baseline" => "Start of recorded history",
                "opened" => "Tasks opened",
                "completed" => "Tasks completed",
                "reopened" => "Tasks reopened",
                "archived" => "Tasks archived",
                "schedule" => "Schedule changed",
                "mixed" => "Multiple changes at this time",
                "now" => "Current availability",
                _ => "Availability changed"
            };
        }
        Announce(pointText);
        DrawProbe();
        SetEnabled(enabled);
    }

    private static void Announce(TextBlock text)
    {
        if (text.Visibility == Visibility.Visible && text.XamlRoot is not null && AutomationPeer.ListenerExists(AutomationEvents.LiveRegionChanged))
            FrameworkElementAutomationPeer.CreatePeerForElement(text)?.RaiseAutomationEvent(AutomationEvents.LiveRegionChanged);
    }
}
