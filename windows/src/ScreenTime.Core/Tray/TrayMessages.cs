using System.Globalization;

namespace ScreenTime.Core.Tray;

/// <summary>
/// One message of the kid's conversation with Mum and Dad on a PC (docs/SPEC.md §12.13, Q45), either way: the shape of
/// <c>GET /v1/device/messages</c>. The service fetches the conversation and passes it to the tray over the pipe; the
/// tray never calls the server. The card adds the pipe line; until then the tray keeps an example conversation.
/// </summary>
/// <param name="Sender"><c>kid</c> or <c>parent</c>.</param>
/// <param name="ByName">The parent who wrote it; null for the kid's own.</param>
/// <param name="Question">A parent's Yes / No question.</param>
/// <param name="AnswerTo">The question this "Yes" or "No" answers.</param>
/// <param name="Answer">On a question: "Yes" or "No", or null while it is open.</param>
/// <param name="SeenByName">The kid's message: the parent who saw it.</param>
/// <param name="ReadAt">A parent's message: when one of the kid's devices showed it.</param>
public sealed record TrayMessage(
    string Id,
    string Sender,
    string? ByName,
    string Body,
    bool Question,
    string? AnswerTo,
    string? Answer,
    DateTimeOffset CreatedAt,
    string? SeenByName,
    DateTimeOffset? ReadAt)
{
    public bool FromParent => Sender == "parent";
}

/// <summary>The words and choices of the tray's messages (docs/SPEC.md §12.13), kept pure so they can be tested.</summary>
public static class TrayMessageText
{
    /// <summary>The kid's one-tap answer to a parent's message.</summary>
    public const string OkThanks = "OK, thanks";

    /// <summary>
    /// The parent message on the flyout's card: the newest question nobody answered, or the conversation's last message
    /// when a parent wrote it, whichever is newer; never one the kid closed. Being on the card counts as read; it stays
    /// until the kid answers, opens Messages or closes it.
    /// </summary>
    public static TrayMessage? CardMessage(IReadOnlyList<TrayMessage> messages, IReadOnlySet<string> closed)
    {
        var open = messages.LastOrDefault(m => m.FromParent && m.Question && m.Answer is null && !closed.Contains(m.Id));
        var last = messages.Count > 0 && messages[^1].FromParent && !closed.Contains(messages[^1].Id) ? messages[^1] : null;
        if (open is null) return last;
        if (last is null) return open;
        return last.CreatedAt >= open.CreatedAt ? last : open;
    }

    /// <summary>
    /// The parent messages to toast when the service sends the conversation: unread ones whose id was not in the last
    /// one. Nothing on the first conversation after the tray starts (<paramref name="first"/>), so a login never toasts
    /// the whole history; after that even an empty conversation counts, so a kid's very first message from a parent is
    /// toasted (docs/SPEC.md §12.13).
    /// </summary>
    public static IReadOnlyList<TrayMessage> ToToast(IReadOnlyList<TrayMessage> before, IReadOnlyList<TrayMessage> after, bool first)
    {
        if (first) return [];
        var known = before.Select(m => m.Id).ToHashSet();
        return [.. after.Where(m => m.FromParent && m.ReadAt is null && !known.Contains(m.Id))];
    }

    /// <summary>Parent messages not read yet: the number on Messages.</summary>
    public static int UnreadCount(IReadOnlyList<TrayMessage> messages) => messages.Count(m => m.FromParent && m.ReadAt is null);

    /// <summary>"Messages", or "Messages · 2 new".</summary>
    public static string ButtonText(int unread) => unread > 0 ? $"Messages · {unread} new" : "Messages";

    /// <summary>"MUM IS ASKING".</summary>
    public static string AskingLabel(string? byName) => $"{(byName ?? "Mum or Dad").ToUpperInvariant()} IS ASKING";

    /// <summary>"You said Yes" under an answered question; null otherwise.</summary>
    public static string? AnsweredLine(TrayMessage m) => m.Question && m.Answer is not null ? $"You said {m.Answer}" : null;

    /// <summary>"8:46 pm" in the given zone.</summary>
    public static string TimeOfDay(DateTimeOffset at, TimeZoneInfo zone) =>
        TimeZoneInfo.ConvertTime(at, zone).ToString("h:mm tt", CultureInfo.InvariantCulture).ToLowerInvariant();

    /// <summary>The small line under a message: "Mum · 8:46 pm", or the kid's "8:47 pm · Seen by Dad".</summary>
    public static string MetaLine(TrayMessage m, TimeZoneInfo zone)
    {
        var time = TimeOfDay(m.CreatedAt, zone);
        if (m.FromParent) return $"{m.ByName ?? "Mum or Dad"} · {time}";
        return m.SeenByName is null ? time : $"{time} · Seen by {m.SeenByName}";
    }

    /// <summary>"Dad · just now", "Dad · 3 min ago", then the time of day: the card's first line.</summary>
    public static string CardWhen(TrayMessage m, DateTimeOffset now, TimeZoneInfo zone)
    {
        var minutes = (long)Math.Floor((now - m.CreatedAt).TotalMinutes);
        var ago = minutes < 1 ? "just now" : minutes < 60 ? $"{minutes} min ago" : TimeOfDay(m.CreatedAt, zone);
        return $"{m.ByName ?? "Mum or Dad"} · {ago}";
    }

    /// <summary>The toast for a parent's new message: "Dad: Ten more minutes…" (the words cut at 60 characters).</summary>
    public static string Toast(TrayMessage m)
    {
        var body = m.Body.Length > 60 ? m.Body[..59].TrimEnd() + "…" : m.Body;
        return $"{m.ByName ?? "Mum or Dad"}: {body}";
    }

    /// <summary>A parent's avatar colour: their place in the family's list, after the kids' first two (teal, violet).</summary>
    public static int ParentColorIndex(string? name, IReadOnlyList<string> parentNames)
    {
        var i = name is null ? -1 : parentNames.ToList().IndexOf(name);
        return 2 + (i < 0 ? 0 : i) % 6;
    }
}
