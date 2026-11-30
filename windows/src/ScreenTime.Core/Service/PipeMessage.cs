using System.Text.Json;
using System.Text.Json.Serialization;
using ScreenTime.Core.Games;
using ScreenTime.Core.Tray;
using ScreenTime.Core.Update;

namespace ScreenTime.Core.Service;

/// <summary>
/// The JSON lines between the service and the tray (docs/SPEC.md §12.2). The parameters stay in this order: it is the
/// JSON order.
/// </summary>
public sealed record PipeMessage(string Type, string? Id = null, string? Text = null, int? Pid = null,
    string? KidName = null, long? RemainingSec = null, [property: JsonPropertyName("locked")] bool? IsLocked = null, bool? Offline = null, TrayStatus? View = null,
    int? Minutes = null, string? Reason = null, string? PresetId = null, SendResult? Result = null, bool? Approved = null, IReadOnlyList<GameShortcut>? Games = null,
    string? Program = null, string? Title = null, UpdateView? Update = null,
    IReadOnlyList<PipeChatMessage>? Messages = null, IReadOnlyList<string>? Ids = null, string? QuestionId = null, bool? Yes = null)
{
    /// <summary>"Check for updates" (tray to service, parent mode only): one extra check at the next tick (docs/SPEC.md §12.11).</summary>
    public static PipeMessage CheckForUpdates(string id) => new("update-check", Id: id);

    /// <summary>"Update now" (tray to service, parent mode only): download if needed, then install at once.</summary>
    public static PipeMessage UpdateNow(string id) => new("update-now", Id: id);

    /// <summary>Where the update stands (service to tray, on hello and whenever it changes).</summary>
    public static PipeMessage UpdateOf(UpdateView update) => new("update", Update: update);

    /// <summary>Lock the PC now (service to tray).</summary>
    public static PipeMessage Lock(string id) => new("lock", Id: id);

    /// <summary><c>LockWorkStation</c> worked for the <c>lock</c> with this id (tray to service).</summary>
    public static PipeMessage Locked(string id) => new("locked", Id: id);

    /// <summary>Show <c>text</c> (service to tray; CARD-049 shows it, this card only logs it).</summary>
    public static PipeMessage Toast(string text) => new("toast", Text: text);

    /// <summary>Connected; <c>pid</c> is the tray's process id (tray to service).</summary>
    public static PipeMessage Hello(int pid) => new("hello", Pid: pid);

    /// <summary>After every sync of that account (service to tray; the flyout uses it in CARD-049).</summary>
    public static PipeMessage Status(string kidName, long remainingSec, bool locked, bool offline) =>
        new("status", KidName: kidName, RemainingSec: remainingSec, IsLocked: locked, Offline: offline);

    /// <summary>What the tray shows (service to tray, after every sync and on hello).</summary>
    public static PipeMessage ViewOf(TrayStatus status) => new("view", View: status);

    /// <summary>Ask for more time (tray to service).</summary>
    public static PipeMessage Ask(string id, int minutes, string? reason) => new("ask", Id: id, Minutes: minutes, Reason: reason);

    /// <summary>A message to the parents (tray to service).</summary>
    public static PipeMessage Message(string id, string? presetId, string text) => new("message", Id: id, Text: text, PresetId: presetId);

    /// <summary>How the <c>ask</c> or <c>message</c> with this id went (service to tray).</summary>
    public static PipeMessage Reply(string id, SendResult result) => new("reply", Id: id, Result: result);

    /// <summary>A parent's answer, already worded (service to tray).</summary>
    public static PipeMessage Answer(string text, bool approved) => new("answer", Text: text, Approved: approved);

    /// <summary>"I'm the parent": ask every parent to approve parent mode (tray to service).</summary>
    public static PipeMessage ParentAsk(string id) => new("parent-ask", Id: id);

    /// <summary>Is this the parent code? (tray to service).</summary>
    public static PipeMessage ParentCode(string id, string code) => new("parent-code", Id: id, Text: code);

    /// <summary>Start parent mode for that long; null is "Until I end it" (tray to service).</summary>
    public static PipeMessage ParentStart(string id, int? minutes) => new("parent-start", Id: id, Minutes: minutes);

    /// <summary>"End now" (tray to service).</summary>
    public static PipeMessage ParentEnd(string id) => new("parent-end", Id: id);

    /// <summary>The answer to <c>parent-code</c>, <c>parent-start</c> or <c>parent-end</c> (service to tray).</summary>
    public static PipeMessage Done(string id, bool ok) => new("done", Id: id, Approved: ok);

    /// <summary>"Dad said no." (service to tray).</summary>
    public static PipeMessage ParentNo(string text) => new("parent-no", Text: text);

    /// <summary>A tamper attempt was caught: the tray shows the caught toast and card (service to tray).</summary>
    public static PipeMessage Caught() => new("caught");

    /// <summary>Quit now (service to tray, before an update installs): the tray exits at once.</summary>
    public static PipeMessage Quit() => new("quit");

    /// <summary>The games that get a desktop shortcut, after every sync and on hello; empty takes them all away (service to tray).</summary>
    public static PipeMessage GamesOf(IReadOnlyList<GameShortcut> games) => new("games", Games: games);

    /// <summary>The program in front (tray to service); null program means nothing (docs/SPEC.md §12.9). The title is the
    /// browser window's title, cleaned, only for the four browsers (docs/SPEC.md §12.10); it is left out when null.</summary>
    public static PipeMessage Front(string? program, string? label, string? title = null) => new("front", Text: label, Program: program, Title: title);

    /// <summary>The kid's conversation with Mum and Dad, oldest first, the newest page of 50 (the server's default: the generated client sends no limit; service to tray; docs/SPEC.md §12.13).</summary>
    public static PipeMessage MessagesOf(IReadOnlyList<PipeChatMessage> messages) => new("messages", Messages: messages);

    /// <summary>Mark these messages read (tray to service), answered with <c>reply</c>.</summary>
    public static PipeMessage Read(string id, IReadOnlyList<string> ids) => new("read", Id: id, Ids: ids);

    /// <summary>The kid's "Yes" or "No" to a parent's question (tray to service), answered with <c>reply</c>.</summary>
    public static PipeMessage AnswerQuestion(string id, string questionId, bool yes) => new("answer-question", Id: id, QuestionId: questionId, Yes: yes);

    /// <summary>One line, no newline at the end.</summary>
    public static string Encode(PipeMessage message) => JsonSerializer.Serialize(message, PipeJsonContext.Default.PipeMessage);

    /// <summary>Null when the line is not a JSON object with a string <c>type</c>.</summary>
    public static PipeMessage? Decode(string line)
    {
        try
        {
            return JsonSerializer.Deserialize(line, PipeJsonContext.Default.PipeMessage);
        }
        catch (JsonException)
        {
            return null;
        }
    }
}

/// <summary>
/// One message of the kid's conversation with Mum and Dad on the <c>messages</c> pipe line (docs/SPEC.md §12.13).
/// Its nullable members are last and defaulted, so a line can leave them out (the context writes no nulls) and still
/// be read back under <c>RespectRequiredConstructorParameters</c>.
/// </summary>
public sealed record PipeChatMessage(string Id, string Sender, string Body, bool Question, DateTimeOffset CreatedAt,
    string? ByName = null, string? AnswerTo = null, string? Answer = null, string? SeenByName = null, DateTimeOffset? ReadAt = null);

[JsonSourceGenerationOptions(PropertyNamingPolicy = JsonKnownNamingPolicy.CamelCase, DefaultIgnoreCondition = JsonIgnoreCondition.WhenWritingNull, RespectNullableAnnotations = true, RespectRequiredConstructorParameters = true, UseStringEnumConverter = true)]
[JsonSerializable(typeof(PipeMessage))]
internal sealed partial class PipeJsonContext : JsonSerializerContext;
