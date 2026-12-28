package com.zhao.pocketdeck.core;

import android.app.Activity;
import android.content.Context;
import android.os.Build;
import android.os.PowerManager;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;
import android.view.Display;
import android.view.Surface;
import android.view.WindowManager;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Low-level power efficiency helper for PocketDeck:
 * 1) Prefer fsync with esync fallback. NTSYNC is opt-in.
 * 2) Display refresh-rate matching to target FPS (avoiding 120Hz idle spin at 30/45/60 FPS)
 * 3) Eco-mode Prime-core masking & Android Sustained Performance Mode
 */
public final class PocketDeckPowerOptimizer {
    private static final String TAG = "PocketDeckPower";
    private static final String NTSYNC_DEV = "/dev/ntsync";

    private PocketDeckPowerOptimizer() {}

    public static boolean isEcoMode(int fpsLimit, boolean thermalScaling) {
        return fpsLimit > 0 && fpsLimit <= 30 && thermalScaling;
    }

    public static boolean isBalancedMode(int fpsLimit, boolean thermalScaling) {
        return fpsLimit > 30 && fpsLimit <= 45 && thermalScaling;
    }

    public static final String GAMENATIVE_ID = "proton-11.0-3-arm64ec";

    public static String[] syncModes(String wineId) {
        return GAMENATIVE_ID.equals(wineId) ? new String[]{"auto", "ntsync-userspace"}
                : new String[]{"auto", "fsync", "esync", "ntsync"};
    }

    public static String syncLabel(String mode) {
        if ("ntsync-userspace".equals(mode)) return "用户态 NTSYNC";
        return "auto".equals(mode) ? "自动" : mode.toUpperCase(Locale.ROOT);
    }

    public static String applyWineSyncNegotiation(EnvVars envVars) {
        return applyWineSyncNegotiation(envVars, "auto", null);
    }

    public static String applyWineSyncNegotiation(EnvVars envVars, String preferredMode, String wineId) {
        if (envVars == null) return "esync";
        String mode = preferredMode != null ? preferredMode.trim().toLowerCase(Locale.ROOT) : "auto";
        String requested = configureWineSync(envVars, mode, isFsyncKernelSupported(), wineId);
        Log.i(TAG, "Wine sync requested: " + requested);
        return requested;
    }

    static String configureWineSync(EnvVars env, String mode, boolean fsyncSupported, String wineId) {
        // This GameNative build has no esync and its fsync probe always returns false.
        boolean gameNative = GAMENATIVE_ID.equals(wineId);
        boolean userspace = gameNative && "ntsync-userspace".equals(mode);
        if (gameNative) {
            env.put("PROTON_NO_KERNEL_NTSYNC", userspace ? "1" : "0");
            mode = "ntsync";
        }
        boolean auto = !"ntsync".equals(mode) && !"fsync".equals(mode) && !"esync".equals(mode);
        boolean nt = "ntsync".equals(mode) || (auto && !"1".equals(env.get("PROTON_NO_NTSYNC"))
                && ("1".equals(env.get("WINENTSYNC")) || "1".equals(env.get("PROTON_USE_NTSYNC"))));
        boolean forceFsync = "fsync".equals(mode) || (auto && "1".equals(env.get("WINEFSYNC")));
        boolean fsync = !nt && (forceFsync || (auto && fsyncSupported));

        // Proton 11's wineserver probes /dev/ntsync unless explicitly disabled.
        env.put("PROTON_NO_NTSYNC", nt ? "0" : "1");
        env.put("WINENTSYNC", nt ? "1" : "0");
        env.put("PROTON_USE_NTSYNC", nt ? "1" : "0");
        env.put("WINEFSYNC", fsync ? "1" : "0");
        // Proton tries fsync first. Its 11.0-7 ARM64EC build skips fsync entirely, so even
        // the FSYNC preset needs esync available or the game falls back to wineserver IPC.
        boolean allowEsync = !nt && (!auto || !"0".equals(env.get("WINEESYNC")));
        env.put("WINEESYNC", allowEsync ? "1" : "0");
        if (gameNative) return userspace ? "ntsync-userspace" : "ntsync-auto";
        if (nt) return "ntsync-user";
        if (forceFsync) return "fsync-user";
        if (!auto) return "esync-user";
        return fsync ? "fsync" : "esync";
    }

    /** Only report a backend confirmed by the guest, never infer one from kernel support. */
    public static String reportedWineSync(String line) {
        switch (line.trim()) {
            case "fsync: up and running.": return "FSYNC";
            case "esync: up and running.": return "ESYNC";
            case "ntsync: PROTON_NO_KERNEL_NTSYNC set, using userspace ntsync.":
            case "ntsync: no usable /dev/ntsync, using userspace ntsync.":
                return "用户态 NTSYNC";
            case "ntsync: up and running.": return "NTSYNC";
            case "wineserver: using server-side synchronization.": return "Wineserver";
            default: return null;
        }
    }

    static boolean isPes2017Launch(String executable, String title, List<File> folders) {
        String exe = executable.trim().split(" +", 2)[0];
        if ("PES2017.exe".equalsIgnoreCase(exe)) return true;
        if (!"launcher1.exe".equalsIgnoreCase(exe) && !"launcher1".equalsIgnoreCase(exe)) return false;
        if (title != null && title.matches("(?i).*(?<![a-z0-9])(?:pes|pro evolution soccer)[ _-]*2017(?![0-9]).*"))
            return true;
        for (File folder : folders) {
            if (new File(folder, "PES2017.exe").isFile() || new File(folder, "pes2017.exe").isFile())
                return true;
        }
        return false;
    }

    public static void applyWineYieldDefault(EnvVars envVars, String wineId, String executable, boolean strictEco) {
        applyWineYieldDefault(envVars, wineId, executable, strictEco, null, java.util.Collections.emptyList(), "auto");
    }

    public static void applyWineYieldDefault(EnvVars envVars, String wineId, String executable, boolean strictEco,
                                             String title, List<File> folders, String ntYield) {
        boolean proton11 = wineId.startsWith("proton-11.");
        boolean nt = "1".equals(envVars.get("WINENTSYNC"));
        if (nt && proton11 && !GAMENATIVE_ID.equals(wineId) && ("0".equals(ntYield) || "1".equals(ntYield))) {
            envVars.put("WINE_FAST_YIELD", ntYield);
            return;
        }
        if (envVars.has("WINE_FAST_YIELD")) return;

        // The launcher and its child inherit this setting before Wine starts.
        boolean standardYield = proton11 && ("PES2017.exe".equalsIgnoreCase(executable)
                || (nt && !GAMENATIVE_ID.equals(wineId) && isPes2017Launch(executable, title, folders)));
        envVars.put("WINE_FAST_YIELD", strictEco || standardYield ? "0" : "1");
    }

    public static boolean isNtSyncDevicePresent() {
        try {
            return new File(NTSYNC_DEV).exists();
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean isNtSyncAvailable() {
        try {
            if (Os.access(NTSYNC_DEV, OsConstants.R_OK | OsConstants.W_OK)) return true;
        } catch (Throwable ignored) {}
        try {
            File dev = new File(NTSYNC_DEV);
            return dev.exists() && dev.canRead() && dev.canWrite();
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static String getSyncStatusLabel() {
        String preferred = isFsyncKernelSupported() ? "fsync 优先" : "esync 回退";
        if (isNtSyncAvailable()) return preferred + " · ntsync 可用";
        if (isNtSyncDevicePresent()) return preferred + " · ntsync 无权限";
        return preferred;
    }

    public static boolean isFsyncKernelSupported() {
        try {
            String release = Os.uname().release;
            if (release == null || release.isEmpty()) return false;
            String[] parts = release.split("[^0-9]+");
            if (parts.length < 2) return false;
            int major = Integer.parseInt(parts[0]);
            int minor = Integer.parseInt(parts[1]);
            // futex_waitv landed in Linux 5.16 (widely present on Android 13+ GKI 6.1/6.6 kernels)
            return major > 5 || (major == 5 && minor >= 16);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Picks the lowest power-saving display refresh rate matching the target FPS (preferably
     * an exact integer multiple such as 30->60Hz, 45->90Hz, 60->60Hz).
     */
    public static float pickOptimalRefreshRate(Activity activity, int targetFps, boolean highRefreshFallback) {
        if (activity == null) return 60f;
        try {
            Display display = activity.getWindowManager().getDefaultDisplay();
            if (display == null) return 60f;
            Display.Mode current = display.getMode();
            Display.Mode[] modes = display.getSupportedModes();
            if (modes == null || modes.length == 0) return current != null ? current.getRefreshRate() : 60f;

            int curW = current != null ? current.getPhysicalWidth() : 0;
            int curH = current != null ? current.getPhysicalHeight() : 0;
            List<Float> sameResRates = new ArrayList<>();
            float maxRate = 60f;
            for (Display.Mode m : modes) {
                float r = m.getRefreshRate();
                if (curW > 0 && (m.getPhysicalWidth() != curW || m.getPhysicalHeight() != curH)) continue;
                sameResRates.add(r);
                if (r > maxRate) maxRate = r;
            }
            if (sameResRates.isEmpty()) return current != null ? current.getRefreshRate() : 60f;

            if (targetFps <= 0) {
                return highRefreshFallback ? maxRate : Math.min(maxRate, 60f);
            }

            // 1) Prefer smallest integer multiple of targetFps (e.g. 30->60, 45->90, 60->60)
            float bestMultiple = Float.MAX_VALUE;
            for (float r : sameResRates) {
                int ri = Math.round(r);
                if (ri >= targetFps && ri % targetFps <= 1 && r < bestMultiple) {
                    bestMultiple = r;
                }
            }
            if (bestMultiple < Float.MAX_VALUE) return bestMultiple;

            // 2) Otherwise pick the smallest rate >= targetFps
            float bestAbove = Float.MAX_VALUE;
            for (float r : sameResRates) {
                if (r >= targetFps - 1f && r < bestAbove) {
                    bestAbove = r;
                }
            }
            return bestAbove < Float.MAX_VALUE ? bestAbove : maxRate;
        } catch (Throwable ignored) {
            return 60f;
        }
    }

    public static void applyWindowRefreshRate(Activity activity, float refreshHz) {
        if (activity == null || refreshHz <= 0f) return;
        try {
            WindowManager.LayoutParams lp = activity.getWindow().getAttributes();
            if (Math.abs(lp.preferredRefreshRate - refreshHz) > 0.5f) {
                lp.preferredRefreshRate = refreshHz;
                activity.getWindow().setAttributes(lp);
            }
        } catch (Throwable ignored) {}
    }

    public static void applySurfaceFrameRate(Surface surface, float refreshHz) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || surface == null || !surface.isValid()) return;
        if (refreshHz <= 0f) return;
        try {
            surface.setFrameRate(refreshHz, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT);
        } catch (Throwable ignored) {}
    }

    public static void applySustainedPerformanceMode(Activity activity, boolean enabled) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N || activity == null) return;
        try {
            PowerManager pm = (PowerManager) activity.getSystemService(Context.POWER_SERVICE);
            if (pm != null && pm.isSustainedPerformanceModeSupported()) {
                activity.getWindow().setSustainedPerformanceMode(enabled);
                Log.i(TAG, "SustainedPerformanceMode set to " + enabled);
            }
        } catch (Throwable ignored) {}
    }

    /**
     * For Eco mode on big.LITTLE / tri-cluster SoCs, masks out the highest-frequency Prime core(s)
     * which consume disproportionate watts per frame. Safe fallback: returns currentMask if fewer
     * than 4 cores are active or frequencies cannot be read.
     */
    public static int computeEcoAffinityMask(int currentMask) {
        if (Integer.bitCount(currentMask) < 4) return currentMask;
        try {
            int maxCores = Math.min(16, Runtime.getRuntime().availableProcessors());
            long[] maxFreqs = new long[maxCores];
            long globalMax = 0L;
            long globalMin = Long.MAX_VALUE;
            int validCount = 0;

            for (int i = 0; i < maxCores; i++) {
                if ((currentMask & (1 << i)) == 0) continue;
                long freq = readMaxFreqKhz(i);
                maxFreqs[i] = freq;
                if (freq > 0L) {
                    validCount++;
                    if (freq > globalMax) globalMax = freq;
                    if (freq < globalMin) globalMin = freq;
                }
            }
            if (validCount < 4 || globalMax <= globalMin) return currentMask;

            int filtered = currentMask;
            for (int i = 0; i < maxCores; i++) {
                if ((filtered & (1 << i)) != 0 && maxFreqs[i] == globalMax) {
                    filtered &= ~(1 << i);
                }
            }
            if (Integer.bitCount(filtered) >= 2 && filtered != currentMask) {
                Log.i(TAG, String.format(Locale.US,
                        "Eco mode masked Prime core(s): 0x%x -> 0x%x (maxFreq=%d kHz)",
                        currentMask, filtered, globalMax));
                return filtered;
            }
        } catch (Throwable ignored) {}
        return currentMask;
    }

    private static long readMaxFreqKhz(int cpuIndex) {
        File f = new File("/sys/devices/system/cpu/cpu" + cpuIndex + "/cpufreq/cpuinfo_max_freq");
        if (!f.canRead()) return 0L;
        try (BufferedReader br = new BufferedReader(new FileReader(f))) {
            String line = br.readLine();
            return line != null ? Long.parseLong(line.trim()) : 0L;
        } catch (Throwable ignored) {
            return 0L;
        }
    }
}
