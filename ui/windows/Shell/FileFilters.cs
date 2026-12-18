using System;
using System.Collections.Generic;
using System.Linq;
using System.Threading.Tasks;
using Microsoft.UI.Xaml;
using Windows.Storage;
using Windows.Storage.Pickers;
using WinRT.Interop;

namespace Drift.Shell;

public static class FileFilters
{
    public static readonly string[] Apps = { ".exe", ".msi", ".msix", ".msixbundle", ".appx", ".appxbundle", ".apk", ".apks", ".xapk", ".apkm", ".aab", ".ipa", ".app", ".dmg", ".pkg", ".deb", ".rpm" };
    public static readonly string[] Media = { ".jpg", ".jpeg", ".png", ".gif", ".webp", ".bmp", ".heic", ".heif", ".tif", ".tiff", ".svg", ".mp4", ".mkv", ".webm", ".mov", ".avi", ".wmv", ".flv", ".m4v", ".3gp", ".mp3", ".m4a", ".aac", ".wav", ".flac", ".ogg", ".opus", ".wma" };

    private static bool IsOneOf(string path, string[] exts)
    {
        var e = System.IO.Path.GetExtension(path).ToLowerInvariant();
        return exts.Contains(e);
    }

    private static async Task<IReadOnlyList<StorageFile>> PickAsync(Window window, string[] filter, string[]? exclude = null)
    {
        var picker = new FileOpenPicker
        {
            SuggestedStartLocation = PickerLocationId.Downloads,
            ViewMode = PickerViewMode.List,
        };
        foreach (var ext in filter) picker.FileTypeFilter.Add(ext);
        InitializeWithWindow.Initialize(picker, WindowNative.GetWindowHandle(window));
        var files = await picker.PickMultipleFilesAsync();
        if (exclude != null && exclude.Length > 0)
            return files.Where(f => !IsOneOf(f.Name, exclude)).ToList();
        return files;
    }

    public static Task<IReadOnlyList<StorageFile>> PickAppsAsync(Window window) => PickAsync(window, Apps);
    public static Task<IReadOnlyList<StorageFile>> PickMediaAsync(Window window) => PickAsync(window, Media);
    public static Task<IReadOnlyList<StorageFile>> PickFilesAsync(Window window) => PickAsync(window, new[] { "*" }, Apps.Concat(Media).ToArray());

    public static async Task<StorageFolder?> PickFolderAsync(Window window)
    {
        var picker = new FolderPicker
        {
            SuggestedStartLocation = PickerLocationId.Downloads,
            ViewMode = PickerViewMode.List,
        };
        picker.FileTypeFilter.Add("*");
        InitializeWithWindow.Initialize(picker, WindowNative.GetWindowHandle(window));
        return await picker.PickSingleFolderAsync();
    }
}
