package org.kiteos.phone.companion;

import android.annotation.SuppressLint;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.view.Display;

import java.io.BufferedReader;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;

/**
 * Managed sleep (owner, 2026-12-14: "prevent the phone to sleep, but turn off
 * the display ... like sleep but you manage it ... by user perspective on the
 * phone, it same as usual screen timeout"). Apps shown in the computer's
 * windows stop when the phone sleeps (Android switches every display off), so
 * while a computer is connected the phone never really sleeps: whenever
 * Android would put it to sleep (its own screen timeout, the power button),
 * this locks it, wakes it at once and switches the panel off instead. To the
 * owner it looks asleep and locked; the computer's windows keep working. The
 * power button on the dark phone shows the lock screen as usual. The app
 * windows' own displays are kept from timing out (see KEEP), so the phone
 * needs no screen timeout of "never" while windows are open.
 *
 * Switching the panel off without sleeping takes adb's shell (as scrcpy's
 * "turn screen off" does), so this does not run inside the companion: the
 * computer starts it as adb's shell, from the companion's APK,
 *
 *   adb shell CLASSPATH=<the APK> app_process / org.kiteos.phone.companion.ScreenBridge
 *
 * and talks to it through that shell's input and output, one line each way:
 *
 *   computer -> phone   "DARK"    lock the phone and switch the panel off now
 *                                 (on connect, after its own screen's window)
 *   computer -> phone   "LIGHT"   the panel on again (a protected video moved
 *                                 to the phone's own screen)
 *   computer -> phone   "END"     the computer is letting go: as its shell
 *                                 ending (adb may kill this before it can)
 *   phone -> computer   "READY"   listening
 *   phone -> computer   "DARK"    the panel is off, the phone awake and locked:
 *                                 the companion holds the screen on meanwhile
 *                                 (the computer tells it, with CONNECTED dark)
 *   phone -> computer   "LIGHT"   the panel is Android's again
 *   phone -> computer   "ERROR <what>"
 *
 * When the computer goes (its shell ends), a dark phone is put to sleep for
 * real. Android says when the display changes (no polling, unless that
 * cannot be had; then once every POLL_MS while the computer is connected).
 * Written in Java so this one class can be tried on its own (javac + d8 +
 * app_process) without building the companion.
 */
// Never runs inside the app: app_process as adb's shell, where the app's hidden-API limits do not apply (the same
// reflection scrcpy's server uses), so lint's rules for apps' private API use do not either.
@SuppressLint({"BlockedPrivateApi", "DiscouragedPrivateApi", "SoonBlockedPrivateApi", "PrivateApi"})
public final class ScreenBridge {
    private static final int POWER_MODE_OFF = 0;
    private static final int POWER_MODE_NORMAL = 2;
    /** After the display came on, Android finishes turning the panel on;
     * switched off this long after, not before. */
    private static final long SETTLE_MS = 300;
    private static final long POLL_MS = 2000;
    /** App displays in a power group of their own are told they are in use this often (below Android's shortest
     * screen timeout, 15 s). */
    private static final long KEEP_AWAKE_MS = 10_000;
    private static final String SHELL = "com.android.shell";

    private static final PrintStream OUT = new PrintStream(new FileOutputStream(FileDescriptor.out), false);
    private static Handler handler;
    private static Object displays;            // DisplayManagerGlobal
    private static Method displayInfo;         // DisplayManagerGlobal.getDisplayInfo(int)

    /** The panel is off by us: the phone is awake and locked. */
    private static boolean dark;
    /** The phone was woken by us: the panel goes off once the display is on. */
    private static boolean goingDark;
    /** Display 0 is on, as last seen. */
    private static boolean on;
    private static boolean ending;
    private static boolean listening;
    /** "debug" as the first argument: what it sees, as DEBUG lines. */
    private static boolean debug;
    /** "debug-keep-all" (tests only): app displays in group 0 are told they are in use too, to try the call on an
     * emulator, which puts every display in group 0. */
    private static boolean pokeAll;

    private ScreenBridge() {}

    public static void main(String[] args) {
        debug = args.length > 0 && args[0].startsWith("debug");
        pokeAll = args.length > 0 && args[0].equals("debug-keep-all");
        Looper.prepareMainLooper();
        handler = new Handler(Looper.getMainLooper());
        try {
            displays = Class.forName("android.hardware.display.DisplayManagerGlobal")
                    .getMethod("getInstance").invoke(null);
            displayInfo = displays.getClass().getMethod("getDisplayInfo", int.class);
        } catch (Throwable e) {
            say("ERROR display " + e);
        }
        on = displayOn();
        if (!Panel.ready()) say("ERROR panel");
        listening = watchDisplay();
        if (!listening) handler.postDelayed(POLL, POLL_MS);
        handler.post(KEEP);
        Thread reader = new Thread(new Runnable() {
            @Override public void run() { read(); }
        }, "stdin");
        reader.start();
        say("READY");
        Looper.loop();
    }

    // ------------------------------------------------------------- commands
    private static void read() {
        try {
            BufferedReader in = new BufferedReader(new InputStreamReader(System.in, "UTF-8"));
            String line;
            while ((line = in.readLine()) != null) {
                final String word = line.trim();
                handler.post(new Runnable() {
                    @Override public void run() { command(word); }
                });
            }
        } catch (Throwable e) {
            // the shell went: end as if it had closed
        }
        handler.post(new Runnable() {
            @Override public void run() { end(); }
        });
    }

    private static void command(String word) {
        if (ending) return;
        if (word.equals("DARK")) goDark();
        else if (word.equals("LIGHT")) light();
        else if (word.equals("END")) end();
    }

    /** Locked (again: it may have been unlocked meanwhile) and dark. */
    private static void goDark() {
        lockNow();
        if (displayOn()) {
            darkSoon();
        } else {
            goingDark = true;
            wake();
        }
    }

    private static void light() {
        goingDark = false;
        if (dark) {
            dark = false;
            Panel.set(true);
            say("LIGHT");
        }
        if (!displayOn()) wake();
    }

    /** The computer went: a dark phone sleeps for real (locked already). */
    private static void end() {
        if (ending) return;
        ending = true;
        if (dark || goingDark) {
            dark = false;
            goingDark = false;
            sleepNow();
        }
        System.exit(0);
    }

    // ---------------------------------------------------------- the display
    private static final Runnable POLL = new Runnable() {
        @Override public void run() {
            onDisplay();
            if (!ending) handler.postDelayed(this, POLL_MS);
        }
    };

    /**
     * The app windows' own displays never time out (owner, 2026-12-14: the phone follows its own screen timeout,
     * the windows on the computer keep working). On Android 14+ some phones (the Infinix HOT 60 Pro+) give each app
     * display a power group of its own, with its own sleep timer at the phone's screen timeout: an app window left
     * idle went black after 30 s and nothing from the shell woke it again. Telling Android every KEEP_AWAKE_MS that
     * those displays are in use keeps them on, while the phone's own display (group 0) is left to its own timeout.
     * Displays in group 0 are never told: that would keep the phone itself lit.
     */
    private static final Runnable KEEP = new Runnable() {
        @Override public void run() {
            keepAppDisplaysAwake();
            if (!ending) handler.postDelayed(this, KEEP_AWAKE_MS);
        }
    };

    private static Method userActivity;
    private static Object power;
    private static Method displayIds;
    private static boolean keepTried;
    private static final java.util.Set<Integer> KEPT = new java.util.HashSet<>();

    private static void keepAppDisplaysAwake() {
        if (displays == null || displayInfo == null) return;
        if (!keepTried) {
            keepTried = true;
            try {
                IBinder binder = (IBinder) Class.forName("android.os.ServiceManager")
                        .getMethod("getService", String.class).invoke(null, "power");
                power = Class.forName("android.os.IPowerManager$Stub")
                        .getMethod("asInterface", IBinder.class).invoke(null, binder);
                // Android 13+: userActivity(displayId, time, event, flags); before, no display groups
                userActivity = power.getClass().getMethod("userActivity", int.class, long.class, int.class, int.class);
            } catch (Throwable e) {
                if (debug) say("DEBUG no per-display user activity: " + e);
            }
            try {
                displayIds = displays.getClass().getMethod("getDisplayIds");
            } catch (Throwable e) {
                try {
                    displayIds = displays.getClass().getMethod("getDisplayIds", boolean.class);
                } catch (Throwable e2) {
                    if (debug) say("DEBUG no display list: " + e2);
                }
            }
        }
        if (userActivity == null || displayIds == null) return;
        try {
            int[] ids = (int[]) (displayIds.getParameterTypes().length == 0
                    ? displayIds.invoke(displays) : displayIds.invoke(displays, false));
            for (int id : ids) {
                if (id == Display.DEFAULT_DISPLAY) continue;
                Object info = displayInfo.invoke(displays, id);
                if (info == null) continue;
                int group = info.getClass().getField("displayGroupId").getInt(info);
                if (group == 0 && !pokeAll) continue;
                userActivity.invoke(power, id, android.os.SystemClock.uptimeMillis(), 0, 0);
                if (debug && KEPT.add(id)) say("DEBUG keeping display " + id + " (group " + group + ") awake");
            }
        } catch (Throwable e) {
            say("ERROR keep " + e);
            userActivity = null;              // once is enough to say so
        }
    }

    /** Display 0 changed: Android put the phone to sleep, or it came on. */
    private static void onDisplay() {
        boolean now = displayOn();
        if (debug) say("DEBUG display on=" + now + " was=" + on + " dark=" + dark + " goingDark=" + goingDark);
        if (now == on) return;
        on = now;
        if (ending) return;
        if (!now) {
            if (dark && byTimeout()) {
                // dark and nobody pressed anything (the screen hold lapsed):
                // still asleep to the owner
                lockNow();
                goingDark = true;
                wake();
            } else if (dark) {
                // the power button on the dark phone: the lock screen, as a
                // sleeping phone shows it (Android turns the panel on as it wakes)
                dark = false;
                goingDark = false;
                say("LIGHT");
                wake();
            } else {
                // Android's own sleep (screen timeout, power button): ours instead
                lockNow();
                goingDark = true;
                wake();
            }
        } else if (goingDark) {
            darkSoon();
        }
    }

    private static void darkSoon() {
        goingDark = true;
        handler.postDelayed(new Runnable() {
            @Override public void run() {
                if (ending || !goingDark || !displayOn()) return;
                goingDark = false;
                if (Panel.set(false) && !dark) {
                    dark = true;
                    say("DARK");
                }
            }
        }, SETTLE_MS);
    }

    private static boolean displayOn() {
        if (displays == null || displayInfo == null) return true;
        try {
            Object info = displayInfo.invoke(displays, Display.DEFAULT_DISPLAY);
            if (info == null) return true;
            int state = info.getClass().getField("state").getInt(info);
            return state == Display.STATE_ON || state == Display.STATE_VR || state == Display.STATE_ON_SUSPEND;
        } catch (Throwable e) {
            return true;
        }
    }

    /** Android's display listener, whatever this Android's version of the
     * hidden registerDisplayListener takes. */
    private static boolean watchDisplay() {
        if (displays == null) return false;
        DisplayManager.DisplayListener listener = new DisplayManager.DisplayListener() {
            @Override public void onDisplayAdded(int id) {}
            @Override public void onDisplayRemoved(int id) {}
            @Override public void onDisplayChanged(int id) {
                if (id == Display.DEFAULT_DISPLAY) onDisplay();
            }
        };
        long mask = eventMask();
        for (Method m : displays.getClass().getMethods()) {
            if (!m.getName().equals("registerDisplayListener")) continue;
            Class<?>[] types = m.getParameterTypes();
            Object[] values = new Object[types.length];
            boolean firstLong = true;
            boolean usable = true;
            for (int i = 0; i < types.length && usable; i++) {
                Class<?> t = types[i];
                if (t == DisplayManager.DisplayListener.class) values[i] = listener;
                else if (t == Handler.class) values[i] = handler;
                else if (t == Executor.class) values[i] = new Executor() {
                    @Override public void execute(Runnable r) { handler.post(r); }
                };
                else if (t == long.class) { values[i] = firstLong ? mask : 0L; firstLong = false; }
                else if (t == String.class) values[i] = SHELL;
                else if (t == int.class) values[i] = 0;
                else if (t == boolean.class) values[i] = false;
                else usable = false;
            }
            if (!usable) continue;
            try {
                m.invoke(displays, values);
                if (debug) say("DEBUG listening: " + m + " mask=" + mask);
                return true;
            } catch (Throwable e) {
                // another overload may do
            }
        }
        say("ERROR listen");
        return false;
    }

    /** The events that carry a display's state: "changed" (and "state"
     * where this Android has a flag of its own for it). */
    private static long eventMask() {
        long mask = 0;
        List<Class<?>> owners = new ArrayList<>();
        owners.add(displays.getClass());
        owners.add(DisplayManager.class);
        for (Class<?> owner : owners) {
            for (Field f : owner.getDeclaredFields()) {
                String name = f.getName();
                if (!Modifier.isStatic(f.getModifiers()) || f.getType() != long.class) continue;
                if (!name.contains("EVENT_FLAG_DISPLAY_CHANGED") && !name.contains("EVENT_FLAG_DISPLAY_STATE")) continue;
                try {
                    f.setAccessible(true);
                    mask |= f.getLong(null);
                } catch (Throwable e) {
                    // not this one
                }
            }
            if (mask != 0) return mask;
        }
        return 1L << 2;            // DisplayManager.EVENT_FLAG_DISPLAY_CHANGED
    }

    /** PowerManager's GO_TO_SLEEP_REASON_TIMEOUT and _INATTENTIVE. */
    private static final int SLEEP_TIMEOUT = 2;
    private static final int SLEEP_INATTENTIVE = 9;

    /** Android slept by its own timeout, not a button (PowerManager's hidden
     * last sleep reason; unknown counts as a button). */
    private static boolean byTimeout() {
        try {
            IBinder binder = (IBinder) Class.forName("android.os.ServiceManager")
                    .getMethod("getService", String.class).invoke(null, "power");
            Object pm = Class.forName("android.os.IPowerManager$Stub")
                    .getMethod("asInterface", IBinder.class).invoke(null, binder);
            int reason = (Integer) pm.getClass().getMethod("getLastSleepReason").invoke(pm);
            if (debug) say("DEBUG sleep reason " + reason);
            return reason == SLEEP_TIMEOUT || reason == SLEEP_INATTENTIVE;
        } catch (Throwable e) {
            if (debug) say("DEBUG sleep reason unknown " + e);
            return false;
        }
    }

    // --------------------------------------------------------- the phone
    /** Android's lock screen now, without sleeping (WindowManager's lockNow,
     * as a device admin's "lock now" does). */
    private static void lockNow() {
        try {
            IBinder binder = (IBinder) Class.forName("android.os.ServiceManager")
                    .getMethod("getService", String.class).invoke(null, "window");
            Object wm = Class.forName("android.view.IWindowManager$Stub")
                    .getMethod("asInterface", IBinder.class).invoke(null, binder);
            wm.getClass().getMethod("lockNow", Bundle.class).invoke(wm, (Object) null);
        } catch (Throwable e) {
            say("ERROR lock " + e);
        }
    }

    private static void wake() { key("KEYCODE_WAKEUP"); }

    private static void sleepNow() { key("KEYCODE_SLEEP"); }

    private static void key(String code) {
        try {
            Runtime.getRuntime().exec(new String[] {"input", "keyevent", code}).waitFor();
        } catch (Throwable e) {
            say("ERROR key " + e);
        }
    }

    private static void say(String line) {
        synchronized (OUT) {
            OUT.print(line);
            OUT.print("\n");
            OUT.flush();
        }
    }

    /**
     * The phone's panel on or off while Android keeps the phone awake:
     * SurfaceControl.setDisplayPowerMode on every built-in panel, as scrcpy
     * does (its display tokens come from DisplayControl, in services.jar, on
     * Android 14 and newer).
     */
    static final class Panel {
        private static Method setMode;
        private static Method ids;
        private static Method token;
        private static boolean tried;

        private Panel() {}

        static synchronized boolean ready() {
            if (!tried) {
                tried = true;
                try {
                    Class<?> sc = Class.forName("android.view.SurfaceControl");
                    setMode = sc.getMethod("setDisplayPowerMode", IBinder.class, int.class);
                    try {
                        ids = sc.getMethod("getPhysicalDisplayIds");
                        token = sc.getMethod("getPhysicalDisplayToken", long.class);
                    } catch (NoSuchMethodException e) {
                        Class<?> dc = displayControl();
                        ids = dc.getMethod("getPhysicalDisplayIds");
                        token = dc.getMethod("getPhysicalDisplayToken", long.class);
                    }
                } catch (Throwable e) {
                    say("ERROR panel " + e);
                    setMode = null;
                }
            }
            return setMode != null && ids != null && token != null;
        }

        static boolean set(boolean panelOn) {
            if (!ready()) return false;
            try {
                long[] list = (long[]) ids.invoke(null);
                boolean done = false;
                for (long id : list) {
                    IBinder t = (IBinder) token.invoke(null, id);
                    if (t == null) continue;
                    setMode.invoke(null, t, panelOn ? POWER_MODE_NORMAL : POWER_MODE_OFF);
                    done = true;
                }
                return done;
            } catch (Throwable e) {
                say("ERROR panel " + e);
                return false;
            }
        }

        private static Class<?> displayControl() throws Exception {
            Class<?> factory = Class.forName("com.android.internal.os.ClassLoaderFactory");
            Method create = factory.getDeclaredMethod("createClassLoader", String.class, String.class,
                    String.class, ClassLoader.class, int.class, boolean.class, String.class);
            ClassLoader loader = (ClassLoader) create.invoke(null, "/system/framework/services.jar", null, null,
                    ClassLoader.getSystemClassLoader(), 0, true, null);
            Class<?> dc = loader.loadClass("com.android.server.display.DisplayControl");
            Method load = Runtime.class.getDeclaredMethod("loadLibrary0", Class.class, String.class);
            load.setAccessible(true);
            load.invoke(Runtime.getRuntime(), dc, "android_servers");
            return dc;
        }
    }
}
