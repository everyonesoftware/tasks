namespace Tasks.Core;

public enum BurndownRange { Day, Week }
public sealed record BurndownPoint(long At, int Available, string Reason);
public sealed record BurndownHistory(long From, long To, long RecordedFrom, IReadOnlyList<BurndownPoint> Points)
{
    internal static BurndownHistory Validate(BurndownHistory? history)
    {
        if (history is null || history.From < -62_135_596_800_000 || history.To > 253_402_300_799_999 ||
            history.From > history.RecordedFrom || history.RecordedFrom > history.To ||
            history.Points is not { Count: > 0 } points ||
            points[0] is not { Reason: "baseline" } baseline || baseline.At != history.RecordedFrom ||
            points[^1]?.At != history.To) throw new TasksClientException();
        for (var i = 0; i < points.Count; ++i)
            if (points[i] is not { Available: >= 0, Reason.Length: > 0 } point ||
                (i > 0 && point.At <= points[i - 1].At)) throw new TasksClientException();
        return history;
    }

    public int PointIndexAt(long instant)
    {
        var lo = 0;
        var hi = Points.Count;
        while (lo < hi)
        {
            var mid = lo + (hi - lo) / 2;
            if (Points[mid].At <= instant) lo = mid + 1;
            else hi = mid;
        }
        return lo - 1;
    }
}