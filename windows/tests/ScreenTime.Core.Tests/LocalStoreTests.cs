using Microsoft.Data.Sqlite;
using ScreenTime.Core.Api;
using ScreenTime.Core.Store;
using Xunit;

namespace ScreenTime.Core.Tests;

/// <summary>CARD-046b: the service's SQLite store. Copied verbatim from the card.</summary>
public sealed class LocalStoreTests : IDisposable
{
    private const string Alex = "S-1-5-21-1-1001";
    private const string Sam = "S-1-5-21-1-1002";

    private readonly string _folder = Path.Combine(Path.GetTempPath(), "st-store-" + Guid.NewGuid().ToString("N"));
    private string DbPath => Path.Combine(_folder, "sub", "state.db");

    public void Dispose()
    {
        if (Directory.Exists(_folder)) Directory.Delete(_folder, recursive: true);
    }

    private static StoredDevice Device(string sid, string id) =>
        new(sid, id, [1, 2, 3, 250], "Alex", "Australia/Sydney");

    private static LocalSegment Segment(string id, string sid, long start, long? end = null) =>
        new(id, sid, start, end, LastSeenAtMs: end ?? start, RecordedOffline: false);

    [Fact]
    public void OpenMakesTheFolderAndTheFileAndCanOpenItAgain()
    {
        using (var store = LocalStore.Open(DbPath))
        {
            store.PutDevice(Device(Alex, "d-1"));
        }
        Assert.True(File.Exists(DbPath));
        using var again = LocalStore.Open(DbPath);
        Assert.Equal("d-1", again.GetDevice(Alex)!.DeviceId);
    }

    [Fact]
    public void DevicesAreKeptPerAccountAndReplaced()
    {
        using var store = LocalStore.Open(DbPath);
        Assert.Empty(store.Devices());
        Assert.Null(store.GetDevice(Alex));

        store.PutDevice(Device(Alex, "d-1"));
        store.PutDevice(Device(Sam, "d-2"));
        store.PutDevice(Device(Alex, "d-3") with { KidName = "Alexandra" });

        var alex = store.GetDevice(Alex)!;
        Assert.Equal("d-3", alex.DeviceId);
        Assert.Equal("Alexandra", alex.KidName);
        Assert.Equal(new byte[] { 1, 2, 3, 250 }, alex.Token);
        Assert.Equal("Australia/Sydney", alex.Timezone);
        Assert.Equal(new[] { Alex, Sam }, store.Devices().Select(d => d.Sid).Order(StringComparer.Ordinal));
    }

    [Fact]
    public void StateRoundTripsAndABrokenRowReadsAsNone()
    {
        using var store = LocalStore.Open(DbPath);
        Assert.Null(store.LoadState(Alex));

        var state = new DeviceState(
            ServerTime: "2026-10-29T08:00:00.000Z",
            StateVersion: "v8",
            Device: new DeviceStateDevice("d-1", "Alex's PC", DeviceForm.Pc, Api.Pool.Screens, HasCellular: false),
            Kid: new DeviceStateKid("k-1", "Alex"),
            Family: new DeviceStateFamily("Australia/Sydney", "000", "not-a-real-secret"),
            Parents: [new DeviceStateParentsItem("p-1", "Dad", PhoneE164: null)],
            Contacts: [],
            MessagePresets: [],
            Schedule: new Schedule(3, 15, 5, [new ScheduleDay(4, 120, 60, "07:00", "21:00")]),
            Today: new DeviceStateToday("2026-10-29", [], [], []),
            ParentMode: new DeviceStateParentMode(false, null, null),
            PendingRequest: null,
            ActiveSos: null,
            UnreadMessages: 0,
            Apps: new DeviceStateApps(false, []));
        store.SaveState(Alex, new CachedState("\"v8\"", state));

        var loaded = store.LoadState(Alex)!;
        Assert.Equal("\"v8\"", loaded.ETag);
        Assert.Equal("v8", loaded.State.StateVersion);
        Assert.Equal(120, loaded.State.Schedule.Days[0].ScreensMin);
        Assert.Null(store.LoadState(Sam));

        store.SaveState(Alex, new CachedState(null, state with { StateVersion = "v9" }));
        Assert.Null(store.LoadState(Alex)!.ETag);
        Assert.Equal("v9", store.LoadState(Alex)!.State.StateVersion);

        // A row that is no longer valid JSON (a crash mid-write, a schema change) is treated as no state.
        using (var raw = new SqliteConnection($"Data Source={DbPath};Pooling=False"))
        {
            raw.Open();
            using var command = raw.CreateCommand();
            command.CommandText = "UPDATE state SET json = '{not json' WHERE sid = $sid";
            command.Parameters.AddWithValue("$sid", Alex);
            Assert.Equal(1, command.ExecuteNonQuery());
        }
        Assert.Null(store.LoadState(Alex));
    }

    [Fact]
    public void ASegmentIsPendingUntilItsVersionIsSent()
    {
        using var store = LocalStore.Open(DbPath);
        store.PutSegment(Segment("s-1", Alex, start: 1_000));

        var pending = Assert.Single(store.PendingSegments(Alex, limit: 10));
        Assert.Equal(1, pending.Version);
        Assert.Null(pending.Segment.EndedAtMs);
        Assert.Equal("s-1", store.OpenSegment(Alex)!.Id);

        // Ended while the first upload was on the way: version 2 must still go up.
        store.PutSegment(Segment("s-1", Alex, start: 1_000, end: 61_000));
        store.MarkSent("s-1", version: 1);
        pending = Assert.Single(store.PendingSegments(Alex, limit: 10));
        Assert.Equal(2, pending.Version);
        Assert.Equal(61_000, pending.Segment.EndedAtMs);
        Assert.Null(store.OpenSegment(Alex));

        store.MarkSent("s-1", version: 2);
        Assert.Empty(store.PendingSegments(Alex, limit: 10));
        // An old answer arriving late does not move sentVersion back.
        store.MarkSent("s-1", version: 1);
        Assert.Empty(store.PendingSegments(Alex, limit: 10));
    }

    [Fact]
    public void TouchMovesLastSeenWithoutAnUpload()
    {
        using var store = LocalStore.Open(DbPath);
        store.PutSegment(Segment("s-1", Alex, start: 1_000));
        store.MarkSent("s-1", version: 1);

        store.Touch("s-1", atMs: 31_000);

        Assert.Equal(31_000, store.OpenSegment(Alex)!.LastSeenAtMs);
        Assert.Empty(store.PendingSegments(Alex, limit: 10));
    }

    [Fact]
    public void SegmentsAreKeptApartPerAccountAndComeOldestFirst()
    {
        using var store = LocalStore.Open(DbPath);
        store.PutSegment(Segment("a-2", Alex, start: 5_000, end: 6_000));
        store.PutSegment(Segment("a-1", Alex, start: 1_000, end: 2_000));
        store.PutSegment(Segment("a-3", Alex, start: 9_000));
        store.PutSegment(Segment("b-1", Sam, start: 3_000));

        Assert.Equal(new[] { "a-1", "a-2", "a-3" }, store.PendingSegments(Alex, limit: 10).Select(p => p.Segment.Id));
        Assert.Equal(new[] { "a-1", "a-2" }, store.PendingSegments(Alex, limit: 2).Select(p => p.Segment.Id));
        Assert.Equal("b-1", Assert.Single(store.PendingSegments(Sam, limit: 10)).Segment.Id);
        // Still open, or ended at or after 5 000.
        Assert.Equal(new[] { "a-2", "a-3" }, store.SegmentsSince(Alex, fromMs: 5_000).Select(s => s.Id));
        Assert.Equal("a-3", store.OpenSegment(Alex)!.Id);
        Assert.Equal("b-1", store.OpenSegment(Sam)!.Id);
    }

    [Fact]
    public void PruneForgetsOnlyOldSentSegments()
    {
        using var store = LocalStore.Open(DbPath);
        store.PutSegment(Segment("old-sent", Alex, start: 1_000, end: 2_000));
        store.PutSegment(Segment("old-unsent", Alex, start: 3_000, end: 4_000));
        store.PutSegment(Segment("new-sent", Alex, start: 8_000, end: 9_000));
        store.MarkSent("old-sent", version: 1);
        store.MarkSent("new-sent", version: 1);

        store.Prune(beforeMs: 5_000);

        Assert.Equal(new[] { "old-unsent", "new-sent" }, store.SegmentsSince(Alex, fromMs: 0).Select(s => s.Id));
    }

    [Fact]
    public void TheOutboxKeepsOrderUntilRemoved()
    {
        using var store = LocalStore.Open(DbPath);
        Assert.Empty(store.PeekOutbox(Alex, limit: 10));

        var first = store.Enqueue(Alex, "event", """{"id":"e-1"}""", createdAtMs: 1_000);
        var second = store.Enqueue(Alex, "time_request", """{"id":"r-1"}""", createdAtMs: 2_000);
        store.Enqueue(Sam, "event", """{"id":"e-2"}""", createdAtMs: 1_500);
        Assert.True(second > first);

        var items = store.PeekOutbox(Alex, limit: 10);
        Assert.Equal(new[] { "event", "time_request" }, items.Select(i => i.Kind));
        Assert.Equal("""{"id":"e-1"}""", items[0].Body);
        Assert.Equal(1_000, items[0].CreatedAtMs);
        Assert.Equal(Alex, items[0].Sid);
        Assert.Equal(first, Assert.Single(store.PeekOutbox(Alex, limit: 1)).Id);

        store.RemoveOutbox(first);
        Assert.Equal(second, Assert.Single(store.PeekOutbox(Alex, limit: 10)).Id);
        Assert.Single(store.PeekOutbox(Sam, limit: 10));
    }

    [Fact]
    public void RemovingADeviceForgetsEverythingForThatAccountOnly()
    {
        using var store = LocalStore.Open(DbPath);
        foreach (var sid in new[] { Alex, Sam })
        {
            store.PutDevice(Device(sid, "d-" + sid));
            store.PutSegment(Segment("s-" + sid, sid, start: 1_000));
            store.Enqueue(sid, "event", "{}", createdAtMs: 1_000);
        }

        store.RemoveDevice(Alex);

        Assert.Null(store.GetDevice(Alex));
        Assert.Null(store.OpenSegment(Alex));
        Assert.Empty(store.PendingSegments(Alex, limit: 10));
        Assert.Empty(store.PeekOutbox(Alex, limit: 10));
        Assert.NotNull(store.GetDevice(Sam));
        Assert.NotNull(store.OpenSegment(Sam));
        Assert.Single(store.PeekOutbox(Sam, limit: 10));
    }

    [Fact]
    public void TheSchemaVersionIsOne()
    {
        using var store = LocalStore.Open(DbPath);
        Assert.Equal(1, store.SchemaVersion);
    }

    // CARD-067: program_days table.
    [Fact]
    public void ProgramDaysAreKeptPerAccountAndAddToExistingRows()
    {
        using var store = LocalStore.Open(DbPath);
        Assert.Empty(store.ProgramDays(Alex));

        store.AddProgramDay(Alex, "2026-11-10", "notepad.exe", "Notepad", 60_000);
        store.AddProgramDay(Alex, "2026-11-10", "notepad.exe", "Notepad", 120_000);
        store.AddProgramDay(Alex, "2026-11-11", "notepad.exe", "Notepad", 30_000);
        store.AddProgramDay(Sam, "2026-11-10", "notepad.exe", "Notepad", 90_000);

        var alex = store.ProgramDays(Alex);
        Assert.Equal(2, alex.Count);
        Assert.Equal("2026-11-10", alex[0].Day);
        Assert.Equal("notepad.exe", alex[0].Id);
        Assert.Equal("Notepad", alex[0].Label);
        Assert.Equal(180_000, alex[0].Ms);
        Assert.Equal("2026-11-11", alex[1].Day);
        Assert.Equal(30_000, alex[1].Ms);

        var sam = store.ProgramDays(Sam);
        Assert.Single(sam);
        Assert.Equal(90_000, sam[0].Ms);

        // A label change replaces the old one.
        store.AddProgramDay(Alex, "2026-11-10", "notepad.exe", "Notepad 2", 0);
        alex = store.ProgramDays(Alex);
        Assert.Equal("Notepad 2", alex[0].Label);
        Assert.Equal(180_000, alex[0].Ms);

        // Prune removes days older than the given date.
        store.PruneProgramDays(Alex, "2026-11-11");
        alex = store.ProgramDays(Alex);
        Assert.Single(alex);
        Assert.Equal("2026-11-11", alex[0].Day);
        Assert.Single(store.ProgramDays(Sam));
    }

    [Fact]
    public void RemovingADeviceForgetsProgramDays()
    {
        using var store = LocalStore.Open(DbPath);
        store.AddProgramDay(Alex, "2026-11-10", "notepad.exe", "Notepad", 60_000);
        store.AddProgramDay(Sam, "2026-11-10", "notepad.exe", "Notepad", 60_000);

        store.RemoveDevice(Alex);

        Assert.Empty(store.ProgramDays(Alex));
        Assert.Single(store.ProgramDays(Sam));
    }

    // CARD-069: site_lookups and title_spans tables.
    [Fact]
    public void SiteLookupsAreKeptPerAccountOldestFirstAndRemovedById()
    {
        using var store = LocalStore.Open(DbPath);
        store.AddSiteLookup(Alex, 3_000, "c.example.com", "msedge.exe");
        store.AddSiteLookup(Alex, 1_000, "a.example.com", "msedge.exe");
        store.AddSiteLookup(Alex, 2_000, "b.example.com", "firefox.exe");
        store.AddSiteLookup(Sam, 1_500, "s.example.com", "chrome.exe");

        var alex = store.PeekSiteLookups(Alex, 3);
        Assert.Equal(new[] { "a.example.com", "b.example.com", "c.example.com" }, alex.Select(l => l.Host).ToArray());

        var oldest2 = store.PeekSiteLookups(Alex, 2);
        store.RemoveSiteLookups(oldest2.Select(l => l.Id).ToArray());

        var left = store.PeekSiteLookups(Alex, 10);
        Assert.Single(left);
        Assert.Equal("c.example.com", left[0].Host);
        Assert.Single(store.PeekSiteLookups(Sam, 10));
    }

    [Fact]
    public void SiteLookupsBeyond50000KeepOnlyTheNewest50000()
    {
        using var store = LocalStore.Open(DbPath);
        var rows = Enumerable.Range(0, 50_000).Select(i => ((long)i, $"h{i}.example.com", "msedge.exe")).ToList();
        store.AddSiteLookups(Alex, rows);
        store.AddSiteLookup(Alex, 50_000, "new.example.com", "msedge.exe");

        var all = store.PeekSiteLookups(Alex, 50_001);
        Assert.Equal(50_000, all.Count);
        // The oldest (h0) is gone; the newest is the last.
        Assert.Equal("h1.example.com", all[0].Host);
        Assert.Equal("new.example.com", all[^1].Host);
    }

    [Fact]
    public void TitleSpansAreKeptPerAccountOldestFirstAndRemovedById()
    {
        using var store = LocalStore.Open(DbPath);
        store.AddTitleSpan(Alex, 2_000, 5, "msedge.exe", "B");
        store.AddTitleSpan(Alex, 1_000, 7, "msedge.exe", "A");
        store.AddTitleSpan(Sam, 1_500, 7, "firefox.exe", "S");

        var alex = store.PeekTitleSpans(Alex, 2);
        Assert.Equal(new[] { "A", "B" }, alex.Select(t => t.Title).ToArray());

        var oldest1 = store.PeekTitleSpans(Alex, 1);
        store.RemoveTitleSpans([oldest1[0].Id]);

        var left = store.PeekTitleSpans(Alex, 10);
        Assert.Single(left);
        Assert.Equal("B", left[0].Title);
        Assert.Single(store.PeekTitleSpans(Sam, 10));
    }

    [Fact]
    public void TitleSpansBeyond20000KeepOnlyTheNewest20000()
    {
        using var store = LocalStore.Open(DbPath);
        var rows = Enumerable.Range(0, 20_000).Select(i => ((long)i, 5, "msedge.exe", "T")).ToList();
        store.AddTitleSpans(Alex, rows);
        store.AddTitleSpan(Alex, 20_000, 5, "msedge.exe", "N");

        var all = store.PeekTitleSpans(Alex, 20_001);
        Assert.Equal(20_000, all.Count);
        Assert.Equal("N", all[^1].Title);
    }

    [Fact]
    public void RemovingADeviceForgetsSiteLookupsAndTitleSpans()
    {
        using var store = LocalStore.Open(DbPath);
        store.AddSiteLookup(Alex, 1_000, "a.example.com", "msedge.exe");
        store.AddSiteLookup(Sam, 1_500, "s.example.com", "chrome.exe");
        store.AddTitleSpan(Alex, 1_000, 5, "msedge.exe", "A");
        store.AddTitleSpan(Sam, 1_500, 7, "firefox.exe", "S");

        store.RemoveDevice(Alex);

        Assert.Empty(store.PeekSiteLookups(Alex, 10));
        Assert.Empty(store.PeekTitleSpans(Alex, 10));
        Assert.Single(store.PeekSiteLookups(Sam, 10));
        Assert.Single(store.PeekTitleSpans(Sam, 10));
    }
}
