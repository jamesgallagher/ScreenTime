using ScreenTime.Core.Tray;
using Xunit;

namespace ScreenTime.Core.Tests;

/// <summary>Messages both ways on a PC (docs/SPEC.md §12.13): the tray's card, counts and words.</summary>
public class TrayMessagesTests
{
    private static readonly TimeZoneInfo Sydney = TimeZoneInfo.FindSystemTimeZoneById("Australia/Sydney");

    // 8:47 pm on Monday 30 November 2026 in Sydney (UTC+11).
    private static readonly DateTimeOffset Now = DateTimeOffset.Parse("2026-11-30T09:47:00Z");

    private static TrayMessage Parent(string id, string at, string body = "Night love", string by = "Mum", bool question = false, string? answer = null, string? readAt = null) =>
        new(id, "parent", by, body, question, null, answer, DateTimeOffset.Parse(at), null, readAt is null ? null : DateTimeOffset.Parse(readAt));

    private static TrayMessage Kid(string id, string at, string body = "OK, thanks", string? seenBy = null) =>
        new(id, "kid", null, body, false, null, null, DateTimeOffset.Parse(at), seenBy, null);

    private static readonly HashSet<string> None = [];

    [Fact]
    public void TheCardShowsAParentMessageThatIsTheLastOne()
    {
        TrayMessage[] list = [Kid("k1", "2026-11-30T09:40:00Z"), Parent("p1", "2026-11-30T09:46:00Z")];
        Assert.Equal("p1", TrayMessageText.CardMessage(list, None)?.Id);
    }

    [Fact]
    public void NoCardOnceTheKidWroteBack()
    {
        TrayMessage[] list = [Parent("p1", "2026-11-30T09:46:00Z"), Kid("k1", "2026-11-30T09:47:00Z")];
        Assert.Null(TrayMessageText.CardMessage(list, None));
    }

    [Fact]
    public void AnOpenQuestionStaysUntilItIsAnswered()
    {
        TrayMessage[] open = [Parent("q1", "2026-11-30T09:40:00Z", "Did you put the bins out?", question: true), Kid("k1", "2026-11-30T09:41:00Z", "Night Mum")];
        Assert.Equal("q1", TrayMessageText.CardMessage(open, None)?.Id);
        TrayMessage[] answered = [Parent("q1", "2026-11-30T09:40:00Z", question: true, answer: "Yes"), Kid("k1", "2026-11-30T09:41:00Z", "Yes")];
        Assert.Null(TrayMessageText.CardMessage(answered, None));
    }

    [Fact]
    public void AClosedCardStaysClosedAndTheNewerOneWins()
    {
        TrayMessage[] list = [Parent("q1", "2026-11-30T09:40:00Z", question: true), Parent("p2", "2026-11-30T09:45:00Z")];
        Assert.Equal("p2", TrayMessageText.CardMessage(list, None)?.Id);
        Assert.Equal("q1", TrayMessageText.CardMessage(list, new HashSet<string> { "p2" })?.Id);
        Assert.Null(TrayMessageText.CardMessage(list, new HashSet<string> { "p2", "q1" }));
        Assert.Null(TrayMessageText.CardMessage([], None));
    }

    [Fact]
    public void MessagesCountsTheParentMessagesNotReadYet()
    {
        TrayMessage[] list = [Parent("p1", "2026-11-30T09:40:00Z", readAt: "2026-11-30T09:41:00Z"), Parent("p2", "2026-11-30T09:45:00Z"), Kid("k1", "2026-11-30T09:46:00Z")];
        Assert.Equal(1, TrayMessageText.UnreadCount(list));
        Assert.Equal("Messages · 1 new", TrayMessageText.ButtonText(1));
        Assert.Equal("Messages", TrayMessageText.ButtonText(0));
    }

    [Fact]
    public void TheLinesUnderMessages()
    {
        Assert.Equal("Mum · 8:46 pm", TrayMessageText.MetaLine(Parent("p1", "2026-11-30T09:46:00Z"), Sydney));
        Assert.Equal("8:47 pm · Seen by Dad", TrayMessageText.MetaLine(Kid("k1", "2026-11-30T09:47:00Z", seenBy: "Dad"), Sydney));
        Assert.Equal("8:47 pm", TrayMessageText.MetaLine(Kid("k1", "2026-11-30T09:47:00Z"), Sydney));
    }

    [Fact]
    public void TheCardSaysWhen()
    {
        Assert.Equal("Dad · just now", TrayMessageText.CardWhen(Parent("p1", "2026-11-30T09:46:40Z", by: "Dad"), Now, Sydney));
        Assert.Equal("Dad · 3 min ago", TrayMessageText.CardWhen(Parent("p1", "2026-11-30T09:44:00Z", by: "Dad"), Now, Sydney));
        Assert.Equal("Dad · 7:30 pm", TrayMessageText.CardWhen(Parent("p1", "2026-11-30T08:30:00Z", by: "Dad"), Now, Sydney));
    }

    [Fact]
    public void QuestionsAndToasts()
    {
        Assert.Equal("MUM IS ASKING", TrayMessageText.AskingLabel("Mum"));
        Assert.Equal("You said Yes", TrayMessageText.AnsweredLine(Parent("q1", "2026-11-30T09:40:00Z", question: true, answer: "Yes")));
        Assert.Null(TrayMessageText.AnsweredLine(Parent("q1", "2026-11-30T09:40:00Z", question: true)));
        Assert.Equal("Dad: Calling now", TrayMessageText.Toast(Parent("p1", "2026-11-30T09:40:00Z", "Calling now", "Dad")));
        var longBody = new string('a', 70);
        Assert.Equal($"Dad: {new string('a', 59)}…", TrayMessageText.Toast(Parent("p1", "2026-11-30T09:40:00Z", longBody, "Dad")));
    }

    [Fact]
    public void ParentsGetTheColoursAfterTheKidsFirstTwo()
    {
        string[] parents = ["Mum", "Dad"];
        Assert.Equal(2, TrayMessageText.ParentColorIndex("Mum", parents));
        Assert.Equal(3, TrayMessageText.ParentColorIndex("Dad", parents));
        Assert.Equal(2, TrayMessageText.ParentColorIndex(null, parents));
    }

    [Fact]
    public void TheFirstConversationAfterAStartToastsNothing()
    {
        TrayMessage[] after = [Parent("p1", "2026-11-30T09:46:00Z")];
        Assert.Empty(TrayMessageText.ToToast([], after, first: true));
    }

    [Fact]
    public void TheFirstMessageIntoAnEmptyConversationIsToasted()
    {
        // The bug the cross review found: an empty conversation before meant "first", so it never toasted.
        TrayMessage[] after = [Parent("p1", "2026-11-30T09:46:00Z", "Dinner in 10")];
        Assert.Equal(["p1"], TrayMessageText.ToToast([], after, first: false).Select(m => m.Id));
    }

    [Fact]
    public void OnlyNewUnreadParentMessagesAreToasted()
    {
        TrayMessage[] before = [Parent("p1", "2026-11-30T09:40:00Z")];
        TrayMessage[] after =
        [
            Parent("p1", "2026-11-30T09:40:00Z"),
            Kid("k1", "2026-11-30T09:41:00Z"),
            Parent("p2", "2026-11-30T09:42:00Z", readAt: "2026-11-30T09:42:30Z"),
            Parent("p3", "2026-11-30T09:43:00Z", "Bed in 5", by: "Dad"),
        ];
        Assert.Equal(["p3"], TrayMessageText.ToToast(before, after, first: false).Select(m => m.Id));
    }
}
