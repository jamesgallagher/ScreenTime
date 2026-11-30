using Microsoft.UI.Dispatching;
using ScreenTime.Core.Time;
using ScreenTime.Core.Tray;
using ScreenTime.Core.Update;

namespace ScreenTime.Tray;

/// <summary>
/// Fake statuses for <c>--demo [state]</c>, so the front end can be seen without the service. With a state name it
/// shows that one; without, it moves through them all every 5 s and shows the toasts (and one caught) on the way. Its
/// <see cref="ITraySender"/> pretends to send: an ask waits 3 s and Dad says yes; parent mode is refused after 4 s but
/// the code 123456 works; "offline" fails every send.
/// </summary>
internal static class DemoStatus
{
    public static readonly string[] Names = ["plenty", "low", "critical", "offline", "parent", "out", "bedtime", "waiting"];

    private static readonly TrayPreset[] Presets =
    [
        new("p1", "Can I have 5 more minutes?"),
        new("p2", "I've finished my homework"),
        new("p3", "Can you come here please?"),
    ];

    public static TrayStatus For(string name)
    {
        var now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        TrayStatus open(long left) => new("Alex", "Screens", null, left, 7_200 - Math.Min(left, 7_200), now + left * 1000,
            "8:30 pm", null, 15, 5, true, now - 20_000, false, null, ["Mum", "Dad"], Presets);
        return name switch
        {
            "low" => open(14 * 60),
            "critical" => open(4 * 60 + 20),
            "offline" => open(52 * 60) with { Online = false },
            "parent" => open(52 * 60) with { ParentMode = true, LockAtMs = null, ParentModeEnds = "4:15 pm" },
            "out" => open(0) with { LockReason = LockReason.OutOfTime, LockAtMs = null, UsedSec = 7_200 },
            "bedtime" => open(0) with { LockReason = LockReason.Bedtime, LockAtMs = null, Bedtime = null, BackAt = "7:00 am" },
            "waiting" => open(14 * 60) with { PendingMinutes = 30 },
            _ => open(72 * 60),
        };
    }

    /// <summary>Feeds <paramref name="model"/> one state, or all of them in turn, and sets the fake sender.</summary>
    public static void Run(TrayModel model, DispatcherQueue ui, string? name)
    {
        model.Sender = new Sender(model, ui, name);
        model.SetUpdates(new UpdateView(FakeUpdates.Running, UpdateStates.Unknown));
        if (name is not null)
        {
            model.Update(For(name));
            return;
        }
        var i = 0;
        var timer = ui.CreateTimer();
        timer.Interval = TimeSpan.FromSeconds(5);
        void Next()
        {
            var state = Names[i++ % Names.Length];
            model.Update(For(state));
            switch (state)
            {
                case "low": model.Toast("15 minutes of Screens left"); break;
                case "critical": model.Toast("5 minutes left. Save your work."); break;
                case "out": model.Toast("Out of Screens time. Ask Mum or Dad."); break;
                case "plenty" when i > 1: model.Toast("Dad added 15 minutes"); break;
                case "offline": model.Caught(); break;
            }
        }
        timer.Tick += (_, _) => Next();
        Next();
        timer.Start();
    }

    /// <summary>
    /// Pretends to be the service's update lines in <c>--demo</c> (docs/SPEC.md §12.11): <b>Check for updates</b> finds 0.1.131
    /// (34 MB) after a second, and <b>Update now</b> gets it and "installs" it, then says it is up to date. The real tray
    /// shows nothing until the service sends its own <c>update</c> lines (CARD-071).
    /// </summary>
    internal static class FakeUpdates
    {
        public const string Running = "0.1.130";
        private const string Offered = "0.1.131";

        public static async Task CheckAsync(TrayModel model)
        {
            model.SetUpdates(new UpdateView(Running, UpdateStates.Checking));
            await Task.Delay(1_000);
            model.SetUpdates(new UpdateView(Running, UpdateStates.Available, Offered, 34_000_000));
        }

        public static async Task UpdateAsync(TrayModel model)
        {
            model.SetUpdates(new UpdateView(Running, UpdateStates.Downloading, Offered));
            await Task.Delay(2_000);
            model.SetUpdates(new UpdateView(Running, UpdateStates.Installing, Offered));
            await Task.Delay(2_000);
            model.SetUpdates(new UpdateView(Offered, UpdateStates.UpToDate));
        }
    }

    private sealed class Sender(TrayModel model, DispatcherQueue ui, string? state) : ITraySender
    {
        public async Task<bool> CheckForUpdatesAsync()
        {
            TrayLog.Write("demo: check for updates");
            await FakeUpdates.CheckAsync(model);
            return true;
        }

        public async Task<bool> UpdateNowAsync()
        {
            TrayLog.Write("demo: update now");
            await FakeUpdates.UpdateAsync(model);
            return true;
        }

        public async Task<SendResult> AskAsync(int minutes, string? reason)
        {
            TrayLog.Write($"demo: ask {minutes} min, reason {reason ?? "(none)"}");
            await Task.Delay(600);
            if (state == "offline") return SendResult.Offline;
            model.Update(For(state ?? "plenty") with { PendingMinutes = minutes });
            var answer = ui.CreateTimer();
            answer.Interval = TimeSpan.FromSeconds(3);
            answer.IsRepeating = false;
            answer.Tick += (_, _) =>
            {
                model.Update(For(state ?? "plenty"));
                model.Answer($"Dad said yes! +{(minutes < 60 ? $"{minutes} min" : "1h")} 🎉", true);
            };
            answer.Start();
            return SendResult.Sent;
        }

        public async Task<SendResult> MessageAsync(string? presetId, string text)
        {
            TrayLog.Write($"demo: message {presetId ?? "(own words)"}: {text}");
            await Task.Delay(600);
            return state == "offline" ? SendResult.Offline : SendResult.Sent;
        }

        // demo: like MessageAsync, a short wait, and nothing leaves the PC (CARD-078).
        public async Task ReadMessagesAsync(IReadOnlyList<string> ids)
        {
            TrayLog.Write($"demo: read {ids.Count}");
            await Task.Delay(600);
        }

        // demo: like MessageAsync, "offline" cannot reach anyone (CARD-078).
        public async Task<SendResult> AnswerAsync(string questionId, bool yes)
        {
            TrayLog.Write($"demo: answer {(yes ? "yes" : "no")}");
            await Task.Delay(600);
            return state == "offline" ? SendResult.Offline : SendResult.Sent;
        }

        /// <summary>Dad says no after 4 s; "offline" cannot reach anyone. The code is 123456.</summary>
        public async Task<SendResult> RequestParentModeAsync()
        {
            TrayLog.Write("demo: parent mode asked");
            await Task.Delay(600);
            if (state == "offline") return SendResult.Offline;
            var answer = ui.CreateTimer();
            answer.Interval = TimeSpan.FromSeconds(4);
            answer.IsRepeating = false;
            answer.Tick += (_, _) => model.ParentModeNo("Dad said no.");
            answer.Start();
            return SendResult.Sent;
        }

        public async Task<bool> CheckParentCodeAsync(string code)
        {
            TrayLog.Write($"demo: code {code}");
            await Task.Delay(300);
            return code == "123456";
        }

        public async Task<bool> StartParentModeAsync(int? minutes)
        {
            TrayLog.Write($"demo: parent mode for {minutes?.ToString(System.Globalization.CultureInfo.InvariantCulture) ?? "until ended"}");
            await Task.Delay(300);
            model.Update(For("parent") with { ParentModeEnds = minutes is null ? null : "4:15 pm" });
            return true;
        }

        public async Task<bool> EndParentModeAsync()
        {
            TrayLog.Write("demo: parent mode ended");
            await Task.Delay(300);
            model.Update(For(state is null or "parent" ? "plenty" : state));
            return true;
        }
    }
}
