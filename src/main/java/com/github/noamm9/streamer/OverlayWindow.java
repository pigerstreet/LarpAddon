package com.github.noamm9.streamer;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * The stream-mode overlay window and its render thread.
 *
 * Owns a layered, click-through, always-on-top Win32 window that tracks the Minecraft client area. The game window
 * never draws the diverted visuals; this window does, and Windows excludes it from capture.
 */
public final class OverlayWindow {
    public interface Painter {
        void paint(Graphics2D g, int width, int height);
    }

    private static final String CLASS_NAME = "NoammAddonsStreamOverlay";
    private static final Object LOCK = new Object();

    private static Thread thread;
    private static volatile boolean running;
    private static volatile boolean zombie;
    private static volatile long hwnd;
    private static volatile long mcWindow;
    private static volatile Painter painter;
    private static volatile boolean reportedPaintError;

    private OverlayWindow() {}

    /** Creates the window and blocks until it exists and is capture-excluded. False means stream mode must not enable. */
    public static boolean start(long mcHwnd, Painter framePainter) {
        synchronized (LOCK) {
            if (running) return true;
            if (zombie) return false; // a previous paint thread never stopped; never share its GDI state
            if (mcHwnd == 0L || !NativeWin32.registerClass(CLASS_NAME)) return false;

            CompletableFuture<Boolean> started = new CompletableFuture<>();
            mcWindow = mcHwnd;
            painter = framePainter;
            reportedPaintError = false;
            running = true;
            thread = new Thread(() -> run(started), "NoammAddons Stream Overlay");
            thread.setDaemon(true);
            thread.start();

            try {
                return started.get(2, TimeUnit.SECONDS);
            } catch (Exception e) {
                stop();
                return false;
            }
        }
    }

    public static void stop() {
        Thread t;
        synchronized (LOCK) {
            if (!running && thread == null) return;
            running = false;
            t = thread;
        }
        // Hide synchronously: the caller flips the game window back to its normal visuals right after this returns.
        long h = hwnd;
        if (h != 0L) NativeWin32.setVisible(h, false);

        if (t != null) {
            t.interrupt();
            try {
                t.join(2000);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            if (t.isAlive()) {
                // The paint thread is still inside a GDI call; freeing the DC/DIB under it would be a native crash.
                // Mark it a zombie so a later start() refuses instead of racing it, and leak the window for the
                // process lifetime (the safe failure).
                zombie = true;
                System.err.println("[stream] overlay thread did not stop; later starts will be refused");
                return;
            }
        }
        synchronized (LOCK) {
            thread = null;
        }
        hwnd = 0L;
        if (h != 0L) NativeWin32.destroyWindow(h);
    }

    /** True while the paint thread is alive and painting; the tick watchdog turns Stream Mode off when this is false. */
    public static boolean isRunning() {
        Thread t = thread;
        return running && t != null && t.isAlive();
    }

    public static boolean isZombie() {
        return zombie;
    }

    private static void run(CompletableFuture<Boolean> started) {
        boolean completed = false;
        try {
            int[] rect = NativeWin32.clientRect(mcWindow);
            if (rect == null) {
                started.complete(false);
                completed = true;
                running = false;
                return;
            }

            long h = NativeWin32.createWindow(CLASS_NAME, rect[0], rect[1], rect[2], rect[3]);
            if (h == 0L) {
                started.complete(false);
                completed = true;
                running = false;
                return;
            }
            if (!NativeWin32.excludeFromCapture(h)) {
                NativeWin32.destroyWindow(h);
                started.complete(false);
                completed = true;
                running = false;
                return;
            }

            hwnd = h;
            NativeWin32.setVisible(h, true);

            BufferedImage image = null;
            int[] lastRect = null;
            boolean visible = true;
            int windowGone = 0;
            int foregroundMismatch = 0;
            int frames = 0;
            started.complete(true);
            completed = true;

            while (running) {
                NativeWin32.pumpMessages();

                int[] cr = NativeWin32.clientRect(mcWindow);
                if (cr == null) {
                    // One transient failure can happen during a display/mode change; only tear down after three.
                    if (++windowGone < 3) {
                        sleep(50);
                        continue;
                    }
                    NativeWin32.destroyWindow(h);
                    hwnd = 0L;
                    break;
                }
                windowGone = 0;

                boolean foreground = NativeWin32.foregroundWindow() == mcWindow;
                boolean show = foreground && !NativeWin32.isMinimized(mcWindow);
                if (!show) {
                    if (++foregroundMismatch < 3) {
                        show = true; // debounce transient focus changes (IME, overlays, alt-tab animations)
                    }
                } else {
                    foregroundMismatch = 0;
                }
                if (!show) {
                    if (visible) {
                        NativeWin32.setVisible(h, false);
                        visible = false;
                    }
                    sleep(50);
                    continue;
                }
                if (!visible) {
                    NativeWin32.setVisible(h, true);
                    visible = true;
                }

                if (cr[2] <= 0 || cr[3] <= 0) {
                    sleep(50);
                    continue;
                }

                if (image == null || image.getWidth() != cr[2] || image.getHeight() != cr[3]) {
                    image = new BufferedImage(cr[2], cr[3], BufferedImage.TYPE_INT_ARGB_PRE);
                }
                Graphics2D g = image.createGraphics();
                try {
                    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                    Painter p = painter;
                    if (p != null) p.paint(g, cr[2], cr[3]);
                } catch (Throwable t) {
                    if (!reportedPaintError) {
                        reportedPaintError = true;
                        t.printStackTrace();
                    }
                } finally {
                    g.dispose();
                }

                boolean moved = lastRect == null || lastRect[0] != cr[0] || lastRect[1] != cr[1]
                        || lastRect[2] != cr[2] || lastRect[3] != cr[3];
                if (moved) {
                    NativeWin32.position(h, cr[0], cr[1], cr[2], cr[3]);
                    lastRect = cr;
                } else if (++frames % 60 == 0) {
                    // Re-assert topmost now and then: another topmost window can otherwise cover the overlay.
                    NativeWin32.position(h, cr[0], cr[1], cr[2], cr[3]);
                }

                int[] px = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
                NativeWin32.updateLayered(h, cr[0], cr[1], cr[2], cr[3], px);
                sleep(16);
            }
        } catch (Throwable t) {
            if (!reportedPaintError) {
                reportedPaintError = true;
                t.printStackTrace();
            }
        } finally {
            if (!completed) started.complete(false);
            running = false;
            // The GDI objects were created on this thread; release them here, never from stop()'s caller.
            NativeWin32.shutdown();
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            running = false;
        }
    }
}
