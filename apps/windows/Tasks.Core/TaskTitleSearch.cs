using System.Globalization;
using System.Text;

namespace Tasks.Core;

public sealed class TaskTitleSearch(string query)
{
    public readonly record struct Span(int Start, int Length);
    private sealed record Word(string Text, int Start)
    {
        public Rune[] Letters { get; } = Text.EnumerateRunes().Select(Rune.ToUpperInvariant).ToArray();
    }

    private readonly string text = query.Trim();
    private readonly Word[] terms = Words(query).ToArray();

    // Null excludes a title; an empty list includes it without highlighting.
    public IReadOnlyList<Span>? Match(string title)
    {
        if (text.Length == 0) return [];
        if (terms.Length == 0)
        {
            var start = title.IndexOf(text, StringComparison.OrdinalIgnoreCase);
            return start < 0 ? null : [new(start, text.Length)];
        }

        var words = Words(title).ToArray();
        var spans = new List<Span>();
        foreach (var term in terms)
        {
            if (MatchTerm(term, words) is not { } span) return null;
            spans.Add(span);
        }

        spans.Sort((left, right) => left.Start.CompareTo(right.Start));
        var merged = new List<Span>();
        foreach (var span in spans)
        {
            if (merged.Count > 0 && merged[^1] is var last && last.Start + last.Length >= span.Start)
                merged[^1] = new(last.Start, Math.Max(last.Start + last.Length, span.Start + span.Length) - last.Start);
            else
                merged.Add(span);
        }
        return merged;
    }

    private static Span? MatchTerm(Word term, Word[] words)
    {
        foreach (var word in words)
        {
            var start = word.Text.IndexOf(term.Text, StringComparison.OrdinalIgnoreCase);
            if (start >= 0) return new(word.Start + start, term.Text.Length);
        }

        var length = term.Letters.Length;
        if (length < 3) return null;
        var limit = length >= 6 ? 2 : 1;
        var bestDistance = limit + 1;
        var bestGap = int.MaxValue;
        Span? best = null;
        foreach (var word in words)
        {
            var width = Math.Min(word.Letters.Length, length + limit);
            if (width < length - limit) continue;
            var distances = PrefixDistances(term.Letters, word.Letters.AsSpan(0, width));
            var utf16Length = 0;
            for (var prefix = 1; prefix <= width; prefix++)
            {
                utf16Length += word.Letters[prefix - 1].Utf16SequenceLength;
                var distance = distances[prefix];
                var gap = Math.Abs(length - prefix);
                if (distance > limit || distance > bestDistance || distance == bestDistance && gap >= bestGap) continue;
                best = new(word.Start, utf16Length);
                bestDistance = distance;
                bestGap = gap;
            }
        }
        return best;
    }

    // One edit-distance pass gives distances for every candidate prefix. The third row permits adjacent swaps.
    private static int[] PrefixDistances(Rune[] term, ReadOnlySpan<Rune> word)
    {
        var older = new int[word.Length + 1];
        var previous = new int[word.Length + 1];
        var current = new int[word.Length + 1];
        for (var j = 0; j <= word.Length; j++) previous[j] = j;
        for (var i = 1; i <= term.Length; i++)
        {
            current[0] = i;
            for (var j = 1; j <= word.Length; j++)
            {
                var substitution = previous[j - 1] + (term[i - 1] == word[j - 1] ? 0 : 1);
                current[j] = Math.Min(substitution, 1 + Math.Min(previous[j], current[j - 1]));
                if (i > 1 && j > 1 && term[i - 1] == word[j - 2] && term[i - 2] == word[j - 1])
                    current[j] = Math.Min(current[j], older[j - 2] + 1);
            }
            (older, previous, current) = (previous, current, older);
        }
        return previous;
    }

    private static IEnumerable<Word> Words(string value)
    {
        var start = -1;
        var offset = 0;
        foreach (var rune in value.EnumerateRunes())
        {
            if (Rune.IsLetterOrDigit(rune) || Rune.GetUnicodeCategory(rune) is
                UnicodeCategory.NonSpacingMark or UnicodeCategory.SpacingCombiningMark or UnicodeCategory.EnclosingMark)
            {
                if (start < 0) start = offset;
            }
            else if (start >= 0)
            {
                yield return new(value[start..offset], start);
                start = -1;
            }
            offset += rune.Utf16SequenceLength;
        }
        if (start >= 0) yield return new(value[start..], start);
    }
}
