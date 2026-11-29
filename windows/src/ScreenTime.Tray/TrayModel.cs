using Microsoft.UI.Dispatching;
using ScreenTime.Core.Tray;
using ScreenTime.Core.Update;

namespace ScreenTime.Tray;

/// <summary>
/// The seam between the tray's front end and its pipe (docs/SPEC.md §16.3). The pipe (or the demo) calls
/// <see cref="Update"/>, <see cref="Toast"/>, <see cref="Answer"/>, <see cref="Caught"/> and <see cref="Quit"/> from
/// any thread, and sets <see cref="Sender"/> for the flyout's panels; the icon, the flyout and the toasts listen on the
/// UI thread. Between updates the UI counts down from the last status itself.
/// </summary>
internal sealed class TrayModel(DispatcherQueue ui)
{
    private long _statusTick;
    private int _caughtTurn;

    /// <summary>The last status from the service; null until the first one arrives.</summary>
    public TrayStatus? Status { get; private set; }

    /// <summary>A new status arrived (UI thread).</summary>
    public event Action? Changed;

    /// <summary>Where the PC's own update stands (docs/SPEC.md §12.11); null until the service sends its first update line.</summary>
    public UpdateView? Updates { get; private set; }

    /// <summary>The update view changed (UI thread).</summary>
    public event Action? UpdatesChanged;

    /// <summary>Called by the pipe on every <c>update</c> message.</summary>
    public void SetUpdates(UpdateView view) => ui.TryEnqueue(() =>
    {
        Updates = view;
        UpdatesChanged?.Invoke();
    });

    /// <summary>A toast to show (UI thread).</summary>
    public event Action<string>? ToastRequested;

    /// <summary>The tray should close: it removes its icon and exits (UI thread).</summary>
    public event Action? QuitRequested;

    /// <summary>A parent answered the kid's ask: the text, and whether it was a yes (UI thread).</summary>
    public event Action<string, bool>? AnswerReceived;

    /// <summary>A tamper attempt was caught (docs/SPEC.md §14): the caught line for the toast and the card (UI thread).</summary>
    public event Action<string>? CaughtReceived;

    /// <summary>Called by the pipe on every <c>caught</c> message; the three lines take turns.</summary>
    public void Caught() => ui.TryEnqueue(() => CaughtReceived?.Invoke(TrayText.Caught(Status?.KidName ?? "", _caughtTurn++)));

    /// <summary>A parent said no to parent mode: "Dad said no." (UI thread).</summary>
    public event Action<string>? ParentModeRefused;

    /// <summary>Called by the pipe when a parent says no to the kid's parent mode request.</summary>
    public void ParentModeNo(string text) => ui.TryEnqueue(() => ParentModeRefused?.Invoke(text));

    /// <summary>Sends asks, messages and parent mode; set by the pipe (or the demo) before the flyout opens.</summary>
    public ITraySender? Sender { get; set; }

    /// <summary>Called by the pipe on every <c>answer</c> message: "Dad said yes! +30 min 🎉" or "Dad said not this time".</summary>
    public void Answer(string text, bool approved) => ui.TryEnqueue(() => AnswerReceived?.Invoke(text, approved));

    /// <summary>Called by the pipe on every <c>view</c> message.</summary>
    public void Update(TrayStatus status) => ui.TryEnqueue(() =>
    {
        Status = status;
        _statusTick = Environment.TickCount64;
        Changed?.Invoke();
    });

    /// <summary>Called by the pipe on every <c>toast</c> message.</summary>
    public void Toast(string text) => ui.TryEnqueue(() => ToastRequested?.Invoke(text));

    /// <summary>Called by the pipe when the service has been gone too long: a new service starts a new tray.</summary>
    public void Quit() => ui.TryEnqueue(() => QuitRequested?.Invoke());

    // ---- Messages both ways (docs/SPEC.md §12.13). The seam: the pipe calls SetMessages with the conversation the
    // service fetched. Until the card adds that pipe line, an example conversation stands in, and reading and answering
    // stay in the tray. The kid's own messages really go, through Sender.MessageAsync. ----

    private List<TrayMessage> _messages = [];
    private bool _exampled;

    /// <summary>The kid's conversation with Mum and Dad, oldest first.</summary>
    public IReadOnlyList<TrayMessage> Messages => _messages;

    /// <summary>The cards the kid closed (×, OK, thanks, or opening Messages), for as long as the tray runs.</summary>
    public HashSet<string> ClosedCards { get; } = [];

    /// <summary>The conversation changed (UI thread).</summary>
    public event Action? MessagesChanged;

    /// <summary>Called by the pipe with the whole conversation; a parent message that is new since the last one is toasted.</summary>
    public void SetMessages(IReadOnlyList<TrayMessage> messages) => ui.TryEnqueue(() =>
    {
        var known = _messages.Select(m => m.Id).ToHashSet();
        var fresh = messages.Where(m => m.FromParent && m.ReadAt is null && !known.Contains(m.Id)).ToList();
        _exampled = true;
        _messages = [.. messages.OrderBy(m => m.CreatedAt)];
        MessagesChanged?.Invoke();
        if (known.Count > 0) foreach (var m in fresh) ToastRequested?.Invoke(TrayMessageText.Toast(m));
    });

    /// <summary>The example conversation, from the family's first parent, until the pipe sends the real one.</summary>
    public void ExampleMessages()
    {
        if (_exampled || Status is not { ParentNames.Count: > 0 } s) return;
        _exampled = true;
        var first = s.ParentNames[0];
        var now = DateTimeOffset.UtcNow;
        _messages =
        [
            new("ex-1", "kid", null, "Can I have more time?", false, null, null, now.AddMinutes(-70), first, null),
            new("ex-2", "parent", first, "Homework first, then yes", false, null, null, now.AddMinutes(-68), null, now.AddMinutes(-67)),
            new("ex-3", "parent", first, "Ten more minutes then come and set the table please", false, null, null, now.AddMinutes(-2), null, null),
        ];
        MessagesChanged?.Invoke();
    }

    /// <summary>These parent messages were on screen.</summary>
    public void MarkRead(IReadOnlyList<string> ids)
    {
        var now = DateTimeOffset.UtcNow;
        var changed = false;
        _messages = [.. _messages.Select(m =>
        {
            if (!ids.Contains(m.Id) || !m.FromParent || m.ReadAt is not null) return m;
            changed = true;
            return m with { ReadAt = now };
        })];
        if (!changed) return;
        MessagesChanged?.Invoke();
        _ = Sender?.ReadMessagesAsync(ids);
    }

    /// <summary>The kid's own message went: it shows at once, before the next fetch.</summary>
    public void AddOwn(string id, string body)
    {
        if (_messages.Any(m => m.Id == id)) return;
        _messages = [.. _messages, new TrayMessage(id, "kid", null, body, false, null, null, DateTimeOffset.UtcNow, null, null)];
        MessagesChanged?.Invoke();
    }

    /// <summary>Yes or No under a question; the answer shows at once.</summary>
    public async Task<SendResult> AnswerAsync(string questionId, bool yes)
    {
        var result = Sender is { } send ? await send.AnswerAsync(questionId, yes) : SendResult.Offline;
        if (result != SendResult.Sent) return result;
        var word = yes ? "Yes" : "No";
        var now = DateTimeOffset.UtcNow;
        _messages =
        [
            .. _messages.Select(m => m.Id == questionId ? m with { Answer = word, ReadAt = m.ReadAt ?? now } : m),
            new TrayMessage(Guid.NewGuid().ToString(), "kid", null, word, false, questionId, null, now, null, null),
        ];
        MessagesChanged?.Invoke();
        return result;
    }

    /// <summary>Seconds left now, counted down from the last status.</summary>
    public long LeftSecNow() => Status?.LeftSecAfter(Environment.TickCount64 - _statusTick) ?? 0;
}
