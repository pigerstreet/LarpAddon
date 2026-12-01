package com.github.noamm9.streamer;

import java.lang.foreign.*;
import java.lang.invoke.MethodHandle;

import static java.lang.foreign.ValueLayout.*;

/**
 * Minimal Win32 layer for the stream-mode overlay window. FFM only (JDK 25), no JNA and no native binaries.
 *
 * The window is a layered, click-through, always-on-top, non-activating tool window. Per-pixel alpha comes from
 * UpdateLayeredWindow; capture exclusion from SetWindowDisplayAffinity(WDA_EXCLUDEFROMCAPTURE).
 *
 * Buffers are static: the paint loop runs on one thread, and the few entry points that can be called from another
 * thread (clientRect during start/stop) are synchronised. Nothing is allocated per frame, so a long session cannot
 * grow native memory through the shared arena.
 */
public final class NativeWin32 {
    private NativeWin32() {}

    private static final Linker LINKER = Linker.nativeLinker();
    private static final Arena ARENA = Arena.ofShared();
    private static final SymbolLookup USER32 = SymbolLookup.libraryLookup("user32", ARENA);
    private static final SymbolLookup GDI32 = SymbolLookup.libraryLookup("gdi32", ARENA);
    private static final SymbolLookup KERNEL32 = SymbolLookup.libraryLookup("kernel32", ARENA);

    private static MethodHandle fn(SymbolLookup lib, String name, FunctionDescriptor d) {
        MemorySegment sym = lib.find(name).orElseThrow(() -> new RuntimeException("missing symbol " + name));
        return LINKER.downcallHandle(sym, d);
    }

    private static final MethodHandle RegisterClassExW = fn(USER32, "RegisterClassExW", FunctionDescriptor.of(JAVA_SHORT, ADDRESS));
    private static final MethodHandle CreateWindowExW = fn(USER32, "CreateWindowExW",
            FunctionDescriptor.of(ADDRESS, JAVA_INT, ADDRESS, ADDRESS, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT,
                    ADDRESS, ADDRESS, ADDRESS, ADDRESS));
    private static final MethodHandle DestroyWindow = fn(USER32, "DestroyWindow", FunctionDescriptor.of(JAVA_INT, ADDRESS));
    private static final MethodHandle ShowWindow = fn(USER32, "ShowWindow", FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT));
    private static final MethodHandle SetWindowPos = fn(USER32, "SetWindowPos",
            FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT));
    private static final MethodHandle SetWindowDisplayAffinity = fn(USER32, "SetWindowDisplayAffinity",
            FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT));
    private static final MethodHandle GetClientRect = fn(USER32, "GetClientRect", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
    private static final MethodHandle ClientToScreen = fn(USER32, "ClientToScreen", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
    private static final MethodHandle GetForegroundWindow = fn(USER32, "GetForegroundWindow", FunctionDescriptor.of(ADDRESS));
    private static final MethodHandle IsIconic = fn(USER32, "IsIconic", FunctionDescriptor.of(JAVA_INT, ADDRESS));
    private static final MethodHandle IsWindow = fn(USER32, "IsWindow", FunctionDescriptor.of(JAVA_INT, ADDRESS));
    private static final MethodHandle GetDC = fn(USER32, "GetDC", FunctionDescriptor.of(ADDRESS, ADDRESS));
    private static final MethodHandle ReleaseDC = fn(USER32, "ReleaseDC", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
    private static final MethodHandle UpdateLayeredWindow = fn(USER32, "UpdateLayeredWindow",
            FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, JAVA_INT, ADDRESS, JAVA_INT));
    private static final MethodHandle PeekMessageW = fn(USER32, "PeekMessageW",
            FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_INT, JAVA_INT, JAVA_INT));
    private static final MethodHandle TranslateMessage = fn(USER32, "TranslateMessage", FunctionDescriptor.of(JAVA_INT, ADDRESS));
    private static final MethodHandle DispatchMessageW = fn(USER32, "DispatchMessageW", FunctionDescriptor.of(JAVA_LONG, ADDRESS));

    private static final MethodHandle CreateCompatibleDC = fn(GDI32, "CreateCompatibleDC", FunctionDescriptor.of(ADDRESS, ADDRESS));
    private static final MethodHandle CreateDIBSection = fn(GDI32, "CreateDIBSection",
            FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS, JAVA_INT, ADDRESS, ADDRESS, JAVA_INT));
    private static final MethodHandle SelectObject = fn(GDI32, "SelectObject", FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS));
    private static final MethodHandle DeleteObject = fn(GDI32, "DeleteObject", FunctionDescriptor.of(JAVA_INT, ADDRESS));
    private static final MethodHandle DeleteDC = fn(GDI32, "DeleteDC", FunctionDescriptor.of(JAVA_INT, ADDRESS));
    private static final MethodHandle GetModuleHandleW = fn(KERNEL32, "GetModuleHandleW", FunctionDescriptor.of(ADDRESS, ADDRESS));
    private static final MethodHandle GetLastError = fn(KERNEL32, "GetLastError", FunctionDescriptor.of(JAVA_INT));

    private static final int WS_POPUP = 0x80000000;
    private static final int EX_LAYERED = 0x00080000;
    private static final int EX_TRANSPARENT = 0x00000020;
    private static final int EX_TOPMOST = 0x00000008;
    private static final int EX_TOOLWINDOW = 0x00000080;
    private static final int EX_NOACTIVATE = 0x08000000;
    private static final int SW_HIDE = 0;
    private static final int SW_SHOWNOACTIVATE = 4;
    private static final int HWND_TOPMOST = -1;
    private static final int SWP_NOSIZE = 0x0001;
    private static final int SWP_NOACTIVATE = 0x0010;
    private static final int ULW_ALPHA = 0x02;
    private static final int WDA_EXCLUDEFROMCAPTURE = 0x11;
    private static final int PM_REMOVE = 0x0001;
    private static final int WM_QUIT = 0x0012;
    private static final int ERROR_CLASS_ALREADY_EXISTS = 1410;

    private static final StructLayout POINT = MemoryLayout.structLayout(JAVA_INT.withName("x"), JAVA_INT.withName("y"));
    private static final StructLayout SIZE = MemoryLayout.structLayout(JAVA_INT.withName("cx"), JAVA_INT.withName("cy"));
    private static final StructLayout RECT = MemoryLayout.structLayout(
            JAVA_INT.withName("left"), JAVA_INT.withName("top"), JAVA_INT.withName("right"), JAVA_INT.withName("bottom"));
    private static final StructLayout WNDCLASSEXW = MemoryLayout.structLayout(
            JAVA_INT.withName("cbSize"), JAVA_INT.withName("style"),
            ADDRESS.withName("lpfnWndProc"), JAVA_INT.withName("cbClsExtra"), JAVA_INT.withName("cbWndExtra"),
            ADDRESS.withName("hInstance"), ADDRESS.withName("hIcon"), ADDRESS.withName("hCursor"),
            ADDRESS.withName("hbrBackground"), ADDRESS.withName("lpszMenuName"), ADDRESS.withName("lpszClassName"),
            ADDRESS.withName("hIconSm"));
    private static final StructLayout BITMAPINFOHEADER = MemoryLayout.structLayout(
            JAVA_INT.withName("biSize"), JAVA_INT.withName("biWidth"), JAVA_INT.withName("biHeight"),
            JAVA_SHORT.withName("biPlanes"), JAVA_SHORT.withName("biBitCount"),
            JAVA_INT.withName("biCompression"), JAVA_INT.withName("biSizeImage"),
            JAVA_INT.withName("biXPelsPerMeter"), JAVA_INT.withName("biYPelsPerMeter"),
            JAVA_INT.withName("biClrUsed"), JAVA_INT.withName("biClrImportant"));

    private static final MemorySegment hInstance;
    private static final MemorySegment DST = ARENA.allocate(POINT);
    private static final MemorySegment SIZE_SEG = ARENA.allocate(SIZE);
    private static final MemorySegment SRC = ARENA.allocate(POINT);
    private static final MemorySegment BLEND = ARENA.allocate(4);
    private static final MemorySegment MSG = ARENA.allocate(64);
    private static final MemorySegment CLIENT_RECT = ARENA.allocate(RECT);
    private static final MemorySegment CLIENT_POINT = ARENA.allocate(POINT);
    private static final Object BUFFER_LOCK = new Object();

    private static MemorySegment screenDC;
    private static MemorySegment memDC;
    private static MemorySegment dib;
    private static MemorySegment dibBits;
    private static MemorySegment previousDibObject;
    private static int dibW = -1, dibH = -1;

    private static volatile int lastError;

    static {
        try {
            hInstance = (MemorySegment) GetModuleHandleW.invokeExact((MemorySegment) MemorySegment.NULL);
            DST.set(JAVA_INT, 0, 0);
            DST.set(JAVA_INT, 4, 0);
            SRC.set(JAVA_INT, 0, 0);
            SRC.set(JAVA_INT, 4, 0);
            BLEND.set(JAVA_BYTE, 0, (byte) 0);   // AC_SRC_OVER
            BLEND.set(JAVA_BYTE, 1, (byte) 0);
            BLEND.set(JAVA_BYTE, 2, (byte) 255);
            BLEND.set(JAVA_BYTE, 3, (byte) 1);   // AC_SRC_ALPHA
        } catch (Throwable t) {
            throw new ExceptionInInitializerError(t);
        }
    }

    private static MemorySegment wide(Arena arena, String s) {
        MemorySegment m = arena.allocate((long) s.length() * 2 + 2);
        for (int i = 0; i < s.length(); i++) m.setAtIndex(JAVA_SHORT, i, (short) s.charAt(i));
        m.setAtIndex(JAVA_SHORT, s.length(), (short) 0);
        return m;
    }

    /** Registers the overlay window class. Safe to call twice (reuses the already-registered class). */
    public static boolean registerClass(String className) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment cls = arena.allocate(WNDCLASSEXW);
            cls.set(JAVA_INT, 0, (int) WNDCLASSEXW.byteSize());
            cls.set(ADDRESS, 8, USER32.find("DefWindowProcW").orElseThrow());
            cls.set(ADDRESS, 24, hInstance);
            cls.set(ADDRESS, 64, wide(arena, className));
            short atom = (short) RegisterClassExW.invokeExact(cls);
            if (atom != 0) return true;
            lastError = (int) GetLastError.invokeExact();
            // A second start() re-registers the same class; that is the normal case, not a collision.
            return lastError == ERROR_CLASS_ALREADY_EXISTS;
        } catch (Throwable t) {
            lastError = -1;
            return false;
        }
    }

    public static long createWindow(String className, int x, int y, int w, int h) {
        try (Arena arena = Arena.ofConfined()) {
            int exStyle = EX_LAYERED | EX_TRANSPARENT | EX_TOPMOST | EX_TOOLWINDOW | EX_NOACTIVATE;
            // Not WS_VISIBLE: the window is shown only after SetWindowDisplayAffinity succeeded.
            MemorySegment hwnd = (MemorySegment) CreateWindowExW.invokeExact(
                    exStyle, wide(arena, className), wide(arena, ""), WS_POPUP, x, y, w, h,
                    (MemorySegment) MemorySegment.NULL, (MemorySegment) MemorySegment.NULL, hInstance,
                    (MemorySegment) MemorySegment.NULL);
            lastError = (int) GetLastError.invokeExact();
            return hwnd.address();
        } catch (Throwable t) {
            lastError = -1;
            return 0L;
        }
    }

    public static boolean excludeFromCapture(long hwnd) {
        try {
            boolean ok = (int) SetWindowDisplayAffinity.invokeExact(MemorySegment.ofAddress(hwnd), WDA_EXCLUDEFROMCAPTURE) != 0;
            if (!ok) lastError = (int) GetLastError.invokeExact();
            return ok;
        } catch (Throwable t) {
            lastError = -1;
            return false;
        }
    }

    public static boolean setVisible(long hwnd, boolean visible) {
        try {
            int previous = (int) ShowWindow.invokeExact(MemorySegment.ofAddress(hwnd), visible ? SW_SHOWNOACTIVATE : SW_HIDE);
            lastError = (int) GetLastError.invokeExact();
            return true;
        } catch (Throwable t) {
            lastError = -1;
            return false;
        }
    }

    public static boolean position(long hwnd, int x, int y, int w, int h) {
        try {
            return (int) SetWindowPos.invokeExact(MemorySegment.ofAddress(hwnd), MemorySegment.ofAddress(HWND_TOPMOST),
                    x, y, w, h, SWP_NOACTIVATE) != 0;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Client area in screen coordinates: {x, y, width, height}. Null when the handle is invalid. */
    public static int[] clientRect(long hwnd) {
        synchronized (BUFFER_LOCK) {
            try {
                if ((int) IsWindow.invokeExact(MemorySegment.ofAddress(hwnd)) == 0) return null;
                if ((int) GetClientRect.invokeExact(MemorySegment.ofAddress(hwnd), CLIENT_RECT) == 0) return null;
                CLIENT_POINT.set(JAVA_INT, 0, 0);
                CLIENT_POINT.set(JAVA_INT, 4, 0);
                if ((int) ClientToScreen.invokeExact(MemorySegment.ofAddress(hwnd), CLIENT_POINT) == 0) return null;
                int w = CLIENT_RECT.get(JAVA_INT, 8) - CLIENT_RECT.get(JAVA_INT, 0);
                int h = CLIENT_RECT.get(JAVA_INT, 12) - CLIENT_RECT.get(JAVA_INT, 4);
                return new int[]{CLIENT_POINT.get(JAVA_INT, 0), CLIENT_POINT.get(JAVA_INT, 4), w, h};
            } catch (Throwable t) {
                return null;
            }
        }
    }

    public static long foregroundWindow() {
        try {
            return ((MemorySegment) GetForegroundWindow.invokeExact()).address();
        } catch (Throwable t) {
            return 0L;
        }
    }

    public static boolean isMinimized(long hwnd) {
        try {
            return (int) IsIconic.invokeExact(MemorySegment.ofAddress(hwnd)) != 0;
        } catch (Throwable t) {
            return true;
        }
    }

    public static int lastError() {
        return lastError;
    }

    /** Pushes one premultiplied ARGB image (top-down, w*h ints) into the layered window at x,y. */
    public static boolean updateLayered(long hwnd, int x, int y, int w, int h, int[] argb) {
        synchronized (BUFFER_LOCK) {
            try {
                if (w <= 0 || h <= 0 || argb.length < w * h) return false;
                ensureDib(w, h);
                if (dibBits == null) return false;
                MemorySegment.copy(argb, 0, dibBits, JAVA_INT, 0, w * h);

                DST.set(JAVA_INT, 0, x);
                DST.set(JAVA_INT, 4, y);
                SIZE_SEG.set(JAVA_INT, 0, w);
                SIZE_SEG.set(JAVA_INT, 4, h);
                return (int) UpdateLayeredWindow.invokeExact(MemorySegment.ofAddress(hwnd), screenDC, DST, SIZE_SEG,
                        memDC, SRC, 0, BLEND, ULW_ALPHA) != 0;
            } catch (Throwable t) {
                return false;
            }
        }
    }

    private static void ensureDib(int w, int h) {
        if (dib != null && w == dibW && h == dibH) return;
        try {
            if (screenDC == null) screenDC = (MemorySegment) GetDC.invokeExact((MemorySegment) MemorySegment.NULL);
            if (memDC == null) memDC = (MemorySegment) CreateCompatibleDC.invokeExact(screenDC);
            if (dib != null) {
                // Select the previous bitmap back before deleting: a bitmap selected into a DC must not be deleted.
                if (previousDibObject != null && previousDibObject.address() != 0L) {
                    MemorySegment restored = (MemorySegment) SelectObject.invokeExact(memDC, previousDibObject);
                }
                int deleted = (int) DeleteObject.invokeExact(dib);
                dib = null;
                dibBits = null;
            }
            MemorySegment bi = ARENA.allocate(BITMAPINFOHEADER);
            bi.set(JAVA_INT, 0, 40);
            bi.set(JAVA_INT, 4, w);
            bi.set(JAVA_INT, 8, -h);
            bi.set(JAVA_SHORT, 12, (short) 1);
            bi.set(JAVA_SHORT, 14, (short) 32);
            bi.set(JAVA_INT, 16, 0);
            MemorySegment ppv = ARENA.allocate(ADDRESS);
            dib = (MemorySegment) CreateDIBSection.invokeExact(memDC, bi, 0, ppv, (MemorySegment) MemorySegment.NULL, 0);
            if (dib.address() == 0) {
                dib = null;
                return;
            }
            dibBits = ppv.get(ADDRESS, 0).reinterpret((long) w * h * 4);
            previousDibObject = (MemorySegment) SelectObject.invokeExact(memDC, dib);
            dibW = w;
            dibH = h;
        } catch (Throwable t) {
            dib = null;
            dibBits = null;
            dibW = -1;
            dibH = -1;
        }
    }

    public static void destroyWindow(long hwnd) {
        try {
            int destroyed = (int) DestroyWindow.invokeExact(MemorySegment.ofAddress(hwnd));
        } catch (Throwable ignored) {
        }
    }

    public static void pumpMessages() {
        try {
            while ((int) PeekMessageW.invokeExact(MSG, (MemorySegment) MemorySegment.NULL, 0, 0, PM_REMOVE) != 0) {
                if (MSG.get(JAVA_INT, 8) == WM_QUIT) return;
                int translated = (int) TranslateMessage.invokeExact(MSG);
                long dispatched = (long) DispatchMessageW.invokeExact(MSG);
            }
        } catch (Throwable ignored) {
        }
    }

    public static void shutdown() {
        synchronized (BUFFER_LOCK) {
            try {
                if (dib != null) {
                    if (previousDibObject != null && previousDibObject.address() != 0L) {
                        MemorySegment restored = (MemorySegment) SelectObject.invokeExact(memDC, previousDibObject);
                    }
                    int deletedShutdown = (int) DeleteObject.invokeExact(dib);
                }
                if (memDC != null) {
                    int deletedDcShutdown = (int) DeleteDC.invokeExact(memDC);
                }
                // Released on the paint thread: shutdown() runs from that thread's finally, the same thread GetDC ran on.
                if (screenDC != null) {
                    int releasedShutdown = (int) ReleaseDC.invokeExact((MemorySegment) MemorySegment.NULL, screenDC);
                }
            } catch (Throwable ignored) {
            }
            dib = null;
            dibBits = null;
            previousDibObject = null;
            memDC = null;
            screenDC = null;
            dibW = -1;
            dibH = -1;
        }
    }
}
