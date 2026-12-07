using Tasks.Core;
using Xunit;

namespace Tasks.Core.Tests;

public class TaskTitleSearchTests
{
    [Theory]
    [InlineData("Water the plants", "WAT", "Wat")]
    [InlineData("Water the plants", "watre", "Water")]
    [InlineData("Water the plants", "wateer", "Water")]
    [InlineData("Water the plants", "plnts", "plants")]
    [InlineData("Water the plants", "plamts", "plants")]
    [InlineData("Water the plants", "plnts WAT", "Wat|plants")]
    [InlineData("Water the plants", "wat water", "Water")]
    [InlineData("Watreed the Water", "water", "Water")]
    [InlineData("📅 RÉSUMÉ review", "rés", "RÉS")]
    [InlineData("  Renew Wi-Fi  ", "wi fi", "Wi|Fi")]
    [InlineData("Water the plants", "  ", "")]
    public void Matches_return_spans_of_the_original_title(string title, string query, string expected)
    {
        var spans = new TaskTitleSearch(query).Match(title);
        Assert.NotNull(spans);
        Assert.Equal(expected, string.Join("|", spans.Select(span => title.Substring(span.Start, span.Length))));
    }

    [Theory]
    [InlineData("zz")]
    [InlineData("water invoice")]
    [InlineData("qwerty")]
    public void Rejects_unrelated_or_partially_matched_queries(string query)
    {
        Assert.Null(new TaskTitleSearch(query).Match("Water the plants"));
    }
}
