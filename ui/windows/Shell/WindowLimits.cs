using System.Runtime.InteropServices;

namespace Drift.Shell;

/// Clamps the window to a min and max size (in DIPs, scaled by DPI), and blocks maximization.
public static class WindowLimits
{
    private const uint WM_GETMINMAXINFO = 0x0024;
    private const uint WM_SYSCOMMAND = 0x0112;
    private const uint SC_MAXIMIZE = 0xF030;

    [StructLayout(LayoutKind.Sequential)] private struct POINT { public int X, Y; }
    [StructLayout(LayoutKind.Sequential)] private struct MINMAXINFO
    {
        public POINT ptReserved, ptMaxSize, ptMaxPosition, ptMinTrackSize, ptMaxTrackSize;
    }
    private delegate nint SubclassProc(nint hWnd, uint msg, nint wParam, nint lParam, nuint id, nuint refData);

    [DllImport("comctl32.dll")] private static extern bool SetWindowSubclass(nint hWnd, SubclassProc proc, nuint id, nuint refData);
    [DllImport("comctl32.dll")] private static extern nint DefSubclassProc(nint hWnd, uint msg, nint wParam, nint lParam);
    [DllImport("user32.dll")] private static extern uint GetDpiForWindow(nint hWnd);

    private static SubclassProc? _proc;
    private static nint _hwnd;
    private static double _minW, _minH, _maxW, _maxH;

    public static void Apply(nint hwnd, double minW, double minH, double maxW, double maxH)
    {
        _hwnd = hwnd;
        _minW = minW; _minH = minH;
        _maxW = maxW; _maxH = maxH;
        _proc = Proc;
        SetWindowSubclass(hwnd, _proc, 2, 0);
    }

    private static nint Proc(nint hWnd, uint msg, nint wParam, nint lParam, nuint id, nuint refData)
    {
        if (msg == WM_GETMINMAXINFO)
        {
            var scale = GetDpiForWindow(hWnd) / 96.0;
            var mmi = Marshal.PtrToStructure<MINMAXINFO>(lParam);
            mmi.ptMinTrackSize.X = (int)Math.Round(_minW * scale);
            mmi.ptMinTrackSize.Y = (int)Math.Round(_minH * scale);
            mmi.ptMaxTrackSize.X = (int)Math.Round(_maxW * scale);
            mmi.ptMaxTrackSize.Y = (int)Math.Round(_maxH * scale);
            mmi.ptMaxSize.X = mmi.ptMaxTrackSize.X;
            mmi.ptMaxSize.Y = mmi.ptMaxTrackSize.Y;
            Marshal.StructureToPtr(mmi, lParam, false);
            return 0;
        }
        if (msg == WM_SYSCOMMAND && ((uint)wParam & 0xFFF0) == SC_MAXIMIZE)
        {
            return 0;
        }
        return DefSubclassProc(hWnd, msg, wParam, lParam);
    }
}
