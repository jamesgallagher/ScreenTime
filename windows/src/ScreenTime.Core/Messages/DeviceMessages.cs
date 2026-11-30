using System.Globalization;
using ScreenTime.Core.Api;
using ScreenTime.Core.Tray;

namespace ScreenTime.Core.Messages;

/// <summary>
/// The server's conversation (docs/SPEC.md §12.13, Q45) turned into the tray's shape. <c>GET /v1/device/messages</c>
/// answers newest first; the tray wants it oldest first, which is the server's own order reversed: never sorted by
/// <c>createdAt</c>, because two messages may share a second.
/// </summary>
public static class DeviceMessages
{
    /// <summary>The page's messages, oldest first, with every field the tray needs.</summary>
    public static IReadOnlyList<TrayMessage> ToTray(DeviceMessagePage page)
    {
        var messages = page.Messages;
        var result = new List<TrayMessage>(messages.Count);
        for (var i = messages.Count - 1; i >= 0; i--)
        {
            var m = messages[i];
            result.Add(new TrayMessage(
                m.Id,
                m.Sender == MessageSender.Parent ? "parent" : "kid",
                m.ByName,
                m.Body,
                m.Question,
                m.AnswerTo,
                m.Answer,
                DateTimeOffset.Parse(m.CreatedAt, CultureInfo.InvariantCulture),
                m.SeenByName,
                m.ReadAt is null ? null : DateTimeOffset.Parse(m.ReadAt, CultureInfo.InvariantCulture)));
        }

        return result;
    }
}
