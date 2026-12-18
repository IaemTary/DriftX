namespace Drift.Shell;

/// Where DriftX keeps its own files (settings, logs): %AppData%\DriftX (Roaming).
/// Kept separate from the original Drift's %AppData%\Drift so both can coexist without sharing settings or trust.
public static class DataDir
{
    public static string Path { get; } = System.IO.Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "DriftX");

    /// DriftX is a fork with its own data folder; nothing to migrate from the original Drift.
    public static void Migrate()
    {
    }
}
