using System.Globalization;
using ScreenTime.Core.Api;
using ScreenTime.Core.Messages;
using ScreenTime.Core.Tray;
using Xunit;

namespace ScreenTime.Core.Tests;

/// <summary>The server's conversation mapped for the tray (docs/SPEC.md §12.13): newest first in, oldest first out.</summary>
public class DeviceMessagesTests
{
    private static DeviceMessage Message(
        string id,
        MessageSender sender,
        string createdAt,
        string body,
        string? byName = null,
        string? deviceName = "Alex's PC",
        bool question = false,
        string? answerTo = null,
        string? answer = null,
        string? seenByName = null,
        string? readAt = null) =>
        new(id, sender, byName, deviceName, body, question, answerTo, answer, createdAt, seenByName, readAt);

    private static DateTimeOffset At(string iso) => DateTimeOffset.Parse(iso, CultureInfo.InvariantCulture);

    [Fact]
    public void APageOfThreeBecomesThreeOldestFirstWithEveryField()
    {
        // Newest first, as GET /v1/device/messages answers.
        DeviceMessagePage page = new(
            [
                Message("m3", MessageSender.Parent, "2026-11-30T09:46:00Z", "Ten more minutes then come and set the table please",
                    byName: "Dad", readAt: "2026-11-30T09:47:00Z"),
                Message("m2", MessageSender.Kid, "2026-11-30T09:45:00Z", "Yes", answerTo: "m1", seenByName: "Dad"),
                Message("m1", MessageSender.Parent, "2026-11-30T09:40:00Z", "Did you put the bins out?",
                    byName: "Dad", question: true, answer: "Yes"),
            ],
            NextBefore: null);

        var list = DeviceMessages.ToTray(page);

        Assert.Equal(3, list.Count);

        // Oldest first: the reverse of the page's order.
        Assert.Equal(["m1", "m2", "m3"], list.Select(m => m.Id));

        var first = list[0];
        Assert.Equal("m1", first.Id);
        Assert.Equal("parent", first.Sender);
        Assert.Equal("Dad", first.ByName);
        Assert.Equal("Did you put the bins out?", first.Body);
        Assert.True(first.Question);
        Assert.Null(first.AnswerTo);
        Assert.Equal("Yes", first.Answer);
        Assert.Equal(At("2026-11-30T09:40:00Z"), first.CreatedAt);
        Assert.Null(first.SeenByName);
        Assert.Null(first.ReadAt);

        var second = list[1];
        Assert.Equal("m2", second.Id);
        Assert.Equal("kid", second.Sender);
        Assert.Null(second.ByName);
        Assert.Equal("Yes", second.Body);
        Assert.False(second.Question);
        Assert.Equal("m1", second.AnswerTo);
        Assert.Null(second.Answer);
        Assert.Equal(At("2026-11-30T09:45:00Z"), second.CreatedAt);
        Assert.Equal("Dad", second.SeenByName);
        Assert.Null(second.ReadAt);

        var third = list[2];
        Assert.Equal("m3", third.Id);
        Assert.Equal("parent", third.Sender);
        Assert.Equal("Dad", third.ByName);
        Assert.Equal("Ten more minutes then come and set the table please", third.Body);
        Assert.False(third.Question);
        Assert.Null(third.AnswerTo);
        Assert.Null(third.Answer);
        Assert.Equal(At("2026-11-30T09:46:00Z"), third.CreatedAt);
        Assert.Null(third.SeenByName);
        Assert.Equal(At("2026-11-30T09:47:00Z"), third.ReadAt);
    }

    [Fact]
    public void AnEmptyPageGivesAnEmptyList()
    {
        DeviceMessagePage page = new([], NextBefore: null);

        var list = DeviceMessages.ToTray(page);

        Assert.Empty(list);
    }

    [Fact]
    public void ToPipeAndFromPipeKeepEveryField()
    {
        // A parent with readAt, a kid with seenByName, and a parent question answered "Yes".
        var parent = new TrayMessage("p1", "parent", "Dad", "Ten more minutes then come and set the table please",
            Question: false, AnswerTo: null, Answer: null,
            CreatedAt: At("2026-11-30T09:46:00Z"), SeenByName: null, ReadAt: At("2026-11-30T09:47:00Z"));
        var kid = new TrayMessage("k1", "kid", null, "Yes",
            Question: false, AnswerTo: "q1", Answer: null,
            CreatedAt: At("2026-11-30T09:45:00Z"), SeenByName: "Dad", ReadAt: null);
        var question = new TrayMessage("q1", "parent", "Dad", "Did you put the bins out?",
            Question: true, AnswerTo: null, Answer: "Yes",
            CreatedAt: At("2026-11-30T09:40:00Z"), SeenByName: null, ReadAt: null);

        var roundTripped = DeviceMessages.FromPipe(DeviceMessages.ToPipe([parent, kid, question]));

        Assert.Equal(3, roundTripped.Count);

        void Same(TrayMessage expected, TrayMessage actual)
        {
            Assert.Equal(expected.Id, actual.Id);
            Assert.Equal(expected.Sender, actual.Sender);
            Assert.Equal(expected.ByName, actual.ByName);
            Assert.Equal(expected.Body, actual.Body);
            Assert.Equal(expected.Question, actual.Question);
            Assert.Equal(expected.AnswerTo, actual.AnswerTo);
            Assert.Equal(expected.Answer, actual.Answer);
            Assert.Equal(expected.CreatedAt, actual.CreatedAt);
            Assert.Equal(expected.SeenByName, actual.SeenByName);
            Assert.Equal(expected.ReadAt, actual.ReadAt);
        }

        Same(parent, roundTripped[0]);
        Same(kid, roundTripped[1]);
        Same(question, roundTripped[2]);
    }
}
