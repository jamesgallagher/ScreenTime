using ScreenTime.Core.Service;
using Xunit;

namespace ScreenTime.Core.Tests;

/// <summary>CARD-048: the JSON lines between the service and the tray (docs/SPEC.md §12.2). Copied verbatim from the card.</summary>
public class PipeMessageTests
{
    [Fact]
    public void MessagesAreOneCompactLineWithoutNulls()
    {
        Assert.Equal("""{"type":"lock","id":"l1"}""", PipeMessage.Encode(PipeMessage.Lock("l1")));
        Assert.Equal("""{"type":"locked","id":"l1"}""", PipeMessage.Encode(PipeMessage.Locked("l1")));
        Assert.Equal("""{"type":"toast","text":"Out of Screens time. Ask Mum or Dad."}""", PipeMessage.Encode(PipeMessage.Toast("Out of Screens time. Ask Mum or Dad.")));
        Assert.Equal("""{"type":"hello","pid":4242}""", PipeMessage.Encode(PipeMessage.Hello(4242)));
        Assert.Equal(
            """{"type":"status","kidName":"Alex","remainingSec":4320,"locked":false,"offline":true}""",
            PipeMessage.Encode(PipeMessage.Status("Alex", 4320, locked: false, offline: true)));
    }

    [Fact]
    public void ALineDecodesBackToTheSameMessage()
    {
        var status = PipeMessage.Status("Alex", 4320, locked: true, offline: false);
        Assert.Equal(status, PipeMessage.Decode(PipeMessage.Encode(status)));
        Assert.Equal(PipeMessage.Lock("l1"), PipeMessage.Decode("""{"id":"l1","type":"lock"}"""));
    }

    [Theory]
    [InlineData("")]
    [InlineData("not json")]
    [InlineData("null")]
    [InlineData("[1]")]
    [InlineData("""{"id":"l1"}""")]
    [InlineData("""{"type":null}""")]
    public void ABrokenLineIsNull(string line) => Assert.Null(PipeMessage.Decode(line));

    // CARD-067: the front message.
    [Fact]
    public void FrontIsOneLineWithProgramAndLabel()
    {
        Assert.Equal("""{"type":"front","text":"Notepad","program":"notepad.exe"}""", PipeMessage.Encode(PipeMessage.Front("notepad.exe", "Notepad")));
        Assert.Equal("""{"type":"front"}""", PipeMessage.Encode(PipeMessage.Front(null, null)));
    }

    [Fact]
    public void FrontDecodesBack()
    {
        var msg = PipeMessage.Front("notepad.exe", "Notepad");
        Assert.Equal(msg, PipeMessage.Decode(PipeMessage.Encode(msg)));
        Assert.Equal("front", msg.Type);
        Assert.Equal("notepad.exe", msg.Program);
        Assert.Equal("Notepad", msg.Text);
    }

    // CARD-069: the title on the front line (docs/SPEC.md §12.10).
    [Fact]
    public void FrontCarriesAnOptionalTitle()
    {
        Assert.Equal("""{"type":"front","text":"Microsoft Edge","program":"msedge.exe","title":"how to draw - Search"}""",
            PipeMessage.Encode(PipeMessage.Front("msedge.exe", "Microsoft Edge", "how to draw - Search")));
        // A front line without a title (as an old tray sends it) parses with the title null.
        var old = PipeMessage.Decode("""{"type":"front","text":"Microsoft Edge","program":"msedge.exe"}""");
        Assert.NotNull(old);
        Assert.Null(old!.Title);
        // Nothing in front has no title field.
        Assert.Equal("""{"type":"front"}""", PipeMessage.Encode(PipeMessage.Front(null, null)));
    }

    // CARD-078: the messages line (docs/SPEC.md §12.13).
    private static readonly PipeChatMessage KidMessage = new(
        Id: "m1",
        Sender: "kid",
        Body: "OK, thanks",
        Question: false,
        CreatedAt: new DateTimeOffset(2026, 11, 30, 8, 44, 0, TimeSpan.Zero),
        ByName: null,
        AnswerTo: null,
        Answer: null,
        SeenByName: "Dad",
        ReadAt: null);

    private static readonly PipeChatMessage ParentQuestion = new(
        Id: "m2",
        Sender: "parent",
        Body: "Did you put the bins out?",
        Question: true,
        CreatedAt: new DateTimeOffset(2026, 11, 30, 8, 40, 0, TimeSpan.Zero),
        ByName: "Dad",
        AnswerTo: null,
        Answer: "Yes",
        SeenByName: null,
        ReadAt: new DateTimeOffset(2026, 11, 30, 8, 50, 0, TimeSpan.Zero));

    [Fact]
    public void MessagesRoundTripWithTwoMessages()
    {
        var line = PipeMessage.Encode(PipeMessage.MessagesOf([KidMessage, ParentQuestion]));
        var decoded = PipeMessage.Decode(line);

        Assert.NotNull(decoded);
        Assert.Equal("messages", decoded!.Type);
        Assert.NotNull(decoded.Messages);
        Assert.Equal(2, decoded.Messages!.Count);

        var kid = decoded.Messages[0];
        Assert.Equal("m1", kid.Id);
        Assert.Equal("kid", kid.Sender);
        Assert.Null(kid.ByName);
        Assert.Equal("OK, thanks", kid.Body);
        Assert.False(kid.Question);
        Assert.Null(kid.AnswerTo);
        Assert.Null(kid.Answer);
        Assert.Equal(new DateTimeOffset(2026, 11, 30, 8, 44, 0, TimeSpan.Zero), kid.CreatedAt);
        Assert.Equal("Dad", kid.SeenByName);
        Assert.Null(kid.ReadAt);

        var parent = decoded.Messages[1];
        Assert.Equal("m2", parent.Id);
        Assert.Equal("parent", parent.Sender);
        Assert.Equal("Dad", parent.ByName);
        Assert.Equal("Did you put the bins out?", parent.Body);
        Assert.True(parent.Question);
        Assert.Null(parent.AnswerTo);
        Assert.Equal("Yes", parent.Answer);
        Assert.Equal(new DateTimeOffset(2026, 11, 30, 8, 40, 0, TimeSpan.Zero), parent.CreatedAt);
        Assert.Null(parent.SeenByName);
        Assert.Equal(new DateTimeOffset(2026, 11, 30, 8, 50, 0, TimeSpan.Zero), parent.ReadAt);
    }

    [Fact]
    public void ReadRoundTrips()
    {
        var msg = PipeMessage.Read("request-1", ["id-1", "id-2"]);
        var decoded = PipeMessage.Decode(PipeMessage.Encode(msg));

        Assert.NotNull(decoded);
        Assert.Equal("read", decoded!.Type);
        Assert.Equal("request-1", decoded.Id);
        Assert.Equal(new[] { "id-1", "id-2" }, decoded.Ids);
    }

    [Fact]
    public void AnswerQuestionRoundTrips()
    {
        var msg = PipeMessage.AnswerQuestion("request-1", "question-1", yes: true);
        var line = PipeMessage.Encode(msg);
        var decoded = PipeMessage.Decode(line);

        Assert.Equal(msg, decoded);
        Assert.Equal("answer-question", decoded!.Type);
        Assert.Equal("request-1", decoded.Id);
        Assert.Equal("question-1", decoded.QuestionId);
        Assert.True(decoded.Yes);
        Assert.Contains("\"type\":\"answer-question\"", line);
        Assert.Contains("\"questionId\"", line);
        Assert.Contains("\"yes\":true", line);
    }

    // CARD-078 criterion 4: the source-generated context knows every new type. Encode serializes through
    // PipeJsonContext.Default.PipeMessage, so a missing PipeChatMessage entry throws here.
    [Fact]
    public void NewLinesAreInTheAotContext()
    {
        Assert.Equal("""{"type":"messages","messages":[]}""", PipeMessage.Encode(PipeMessage.MessagesOf([])));
        Assert.Equal("""{"type":"read","id":"r1","ids":["id-1","id-2"]}""", PipeMessage.Encode(PipeMessage.Read("r1", ["id-1", "id-2"])));
        Assert.Equal("""{"type":"answer-question","id":"r2","questionId":"question-1","yes":true}""",
            PipeMessage.Encode(PipeMessage.AnswerQuestion("r2", "question-1", yes: true)));

        var messages = PipeMessage.Decode(PipeMessage.Encode(PipeMessage.MessagesOf([KidMessage, ParentQuestion])));
        Assert.NotNull(messages!.Messages);
        Assert.Equal(2, messages.Messages!.Count);

        // A message with every nullable field null serializes (no nulls written) and comes back.
        var bare = new PipeChatMessage("m3", "kid", "hello", false, new DateTimeOffset(2026, 11, 30, 9, 0, 0, TimeSpan.Zero));
        var bareDecoded = PipeMessage.Decode(PipeMessage.Encode(PipeMessage.MessagesOf([bare])));
        Assert.NotNull(bareDecoded!.Messages);
        Assert.Equal(bare, bareDecoded.Messages![0]);
    }
}
