using System.Diagnostics;
using System.Runtime.InteropServices;

namespace ScreenTime.Tray;

/// <summary>
/// Waits for a program of this user to start and ends it at once, keeping only its command line (docs/SPEC.md §12.6).
/// </summary>
internal static partial class ProcessCatcher
{
    private const uint Terminate = 0x0001;
    private const uint SuspendResume = 0x0800;
    private const uint QueryLimited = 0x1000;
    private const int CommandLineInformation = 60;
    private static readonly TimeSpan StarterFinishes = TimeSpan.FromMilliseconds(100);

    [LibraryImport("kernel32.dll", SetLastError = true)]
    private static partial nint OpenProcess(uint access, [MarshalAs(UnmanagedType.Bool)] bool inherit, int pid);

    [LibraryImport("kernel32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static partial bool CloseHandle(nint handle);

    [LibraryImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static partial bool TerminateProcess(nint process, uint exitCode);

    [LibraryImport("kernel32.dll", EntryPoint = "QueryFullProcessImageNameW", SetLastError = true, StringMarshalling = StringMarshalling.Utf16)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static partial bool QueryFullProcessImageName(nint process, uint flags, [Out] char[] name, ref int size);

    [LibraryImport("ntdll.dll")]
    private static partial int NtSuspendProcess(nint process);

    [LibraryImport("ntdll.dll")]
    private static partial int NtResumeProcess(nint process);

    [LibraryImport("ntdll.dll")]
    private static partial int NtQueryInformationProcess(nint process, int kind, nint buffer, int size, out int needed);

    /// <summary>
    /// The command line of the first process that runs <paramref name="exePath"/>, which is ended; null when none starts
    /// within <paramref name="wait"/>. It is stopped first, so it does nothing while its command line is read. Another
    /// program with the same file name is left alone.
    /// </summary>
    public static string? Catch(string exePath, TimeSpan wait)
    {
        var name = Path.GetFileNameWithoutExtension(exePath);
        var waited = Stopwatch.StartNew();
        while (waited.Elapsed < wait)
        {
            foreach (var process in Process.GetProcessesByName(name))
            {
                using (process)
                {
                    // Without a thread there is nothing to stop yet: the next look, 2 ms later, finds one.
                    if (process.Threads.Count == 0) continue;
                    if (TryEnd(process.Id, exePath) is { } commandLine) return commandLine;
                }
            }
            Thread.Sleep(2);
        }
        return null;
    }

    private static string? TryEnd(int pid, string exePath)
    {
        var handle = OpenProcess(QueryLimited | SuspendResume | Terminate, false, pid);
        if (handle == 0) return null;
        try
        {
            var path = new char[1024];
            var length = path.Length;
            if (!QueryFullProcessImageName(handle, 0, path, ref length)) return null;
            if (!string.Equals(new string(path, 0, length), exePath, StringComparison.OrdinalIgnoreCase)) return null;
            if (NtSuspendProcess(handle) < 0) return null;
            var commandLine = CommandLine(handle);
            if (commandLine is not null)
            {
                // It is stopped, so this costs nothing; ended sooner, the program that is still starting it gets an error.
                Thread.Sleep(StarterFinishes);
                if (TerminateProcess(handle, 0)) return commandLine;
            }
            _ = NtResumeProcess(handle);
            return null;
        }
        finally
        {
            CloseHandle(handle);
        }
    }

    /// <summary>A UNICODE_STRING (length in bytes, then a pointer) with its text after it.</summary>
    private static string? CommandLine(nint process)
    {
        _ = NtQueryInformationProcess(process, CommandLineInformation, 0, 0, out var size);
        if (size <= 0) return null;
        var buffer = Marshal.AllocHGlobal(size);
        try
        {
            if (NtQueryInformationProcess(process, CommandLineInformation, buffer, size, out _) < 0) return null;
            return Marshal.PtrToStringUni(Marshal.ReadIntPtr(buffer, nint.Size), (ushort)Marshal.ReadInt16(buffer) / 2);
        }
        finally
        {
            Marshal.FreeHGlobal(buffer);
        }
    }
}
