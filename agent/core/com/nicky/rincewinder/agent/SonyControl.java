package com.nicky.rincewinder.agent;

import java.lang.reflect.Method;
import java.util.Calendar;

/**
 * Zápis nastavení těla přes Sony API (reflexí, aby šlo jádro přeložit a testovat na PC bez Sony tříd).
 * Schopnost se ohlásí ([caps]) jen tehdy, když na těle najdeme třídu i metodu s očekávaným podpisem;
 * žádný podpis se nehádá. Na PC všechno vrací „chybí“.
 * Neověřeno na těle: dostupnost `TimeUtil.setCurrentTime(Calendar)` a jednotky `setAutoPowerOffTime` (docs/F0B_STAV.md,
 * Sony API 2.10); proto se hodnota auto power‑off bere jen z nabídky `getSupportedAutoPowerOffTimes()`.
 */
public final class SonyControl {

    private static final String TIME_UTIL = "com.sony.scalar.sysutil.TimeUtil";
    private static final String SETTINGS = "com.sony.scalar.sysutil.didep.Settings";

    private SonyControl() {
    }

    public static String caps() {
        StringBuilder sb = new StringBuilder();
        if (timeSetter() != null) {
            sb.append("settime");
        }
        if (powerOffSetter() != null && powerOffSupported() != null) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append("autopoweroff");
        }
        return sb.toString();
    }

    /** Nabídka hodnot auto power‑off z Sony API, např. `30,60,300`; prázdné = není. */
    public static String supportedAutoPowerOff() {
        int[] a = powerOffSupported();
        if (a == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < a.length; i++) {
            sb.append(i > 0 ? "," : "").append(a[i]);
        }
        return sb.toString();
    }

    public static String setTime(long ms) {
        Method m = timeSetter();
        if (m == null) {
            return "ERR TimeUtil.setCurrentTime(Calendar) na tomto těle není";
        }
        try {
            Calendar c = Calendar.getInstance();
            c.setTimeInMillis(ms);
            m.invoke(newInstance(TIME_UTIL), c);
            return "OK hodiny nastaveny na " + ms;
        } catch (Throwable t) {
            return "ERR " + brief(t);
        }
    }

    public static String setAutoPowerOff(int value) {
        Method m = powerOffSetter();
        int[] ok = powerOffSupported();
        if (m == null || ok == null) {
            return "ERR Settings.setAutoPowerOffTime na tomto těle není";
        }
        boolean allowed = false;
        for (int i = 0; i < ok.length; i++) {
            if (ok[i] == value) {
                allowed = true;
            }
        }
        if (!allowed) {
            return "ERR hodnota " + value + " není v nabídce Sony API [" + supportedAutoPowerOff() + "]";
        }
        try {
            m.invoke(newInstance(SETTINGS), Integer.valueOf(value));
            return "OK nastaveno " + value + " (zpětné čtení po restartu těla je nespolehlivé)";
        } catch (Throwable t) {
            return "ERR " + brief(t);
        }
    }

    // ---- reflexe ----

    private static Method timeSetter() {
        try {
            Class<?> c = Class.forName(TIME_UTIL);
            return c.getMethod("setCurrentTime", Calendar.class);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Method powerOffSetter() {
        try {
            Class<?> c = Class.forName(SETTINGS);
            return c.getMethod("setAutoPowerOffTime", int.class);
        } catch (Throwable t) {
            return null;
        }
    }

    private static int[] powerOffSupported() {
        try {
            Class<?> c = Class.forName(SETTINGS);
            Object v = c.getMethod("getSupportedAutoPowerOffTimes").invoke(newInstance(SETTINGS));
            return v instanceof int[] ? (int[]) v : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static Object newInstance(String cn) throws Exception {
        return Class.forName(cn).getConstructor().newInstance();
    }

    private static String brief(Throwable t) {
        Throwable root = t;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        return root.getClass().getSimpleName() + ": " + root.getMessage();
    }
}
