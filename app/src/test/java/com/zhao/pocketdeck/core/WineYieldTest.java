package com.zhao.pocketdeck.core;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class WineYieldTest {
    private static final String PROTON = "proton-11.0-7-arm64ec";

    @Test public void replayUsesStandardYieldAndKeepsNtSync() {
        EnvVars env = new EnvVars("WINENTSYNC=1");
        PocketDeckPowerOptimizer.applyWineYieldDefault(env, PROTON, "pes2017.EXE", false);
        assertEquals("0", env.get("WINE_FAST_YIELD"));
        assertEquals("1", env.get("WINENTSYNC"));
    }

    @Test public void standardYieldIsIndependentOfFsyncFallback() {
        for (String mode : new String[] {"auto", "fsync", "esync", "ntsync"}) {
            EnvVars env = new EnvVars("WINEESYNC=1");
            PocketDeckPowerOptimizer.configureWineSync(env, mode, true, PROTON);
            String syncSettings = env.toString();
            PocketDeckPowerOptimizer.applyWineYieldDefault(env, PROTON, "PES2017.exe", false);
            assertEquals("0", env.get("WINE_FAST_YIELD"));
            env.remove("WINE_FAST_YIELD");
            assertEquals(syncSettings, env.toString());
        }
    }

    @Test public void existingSettingsAndOtherLaunchesKeepTheirDefaults() {
        assertYield("1", "WINENTSYNC=1 WINE_FAST_YIELD=1", PROTON, "PES2017.exe", false);
        assertYield("1", "WINEFSYNC=1 WINE_FAST_YIELD=1", PROTON, "PES2017.exe", false);
        assertYield("1", "WINENTSYNC=1", PROTON, "other.exe", false);
        assertYield("1", "WINENTSYNC=1", "proton-10-arm64ec", "PES2017.exe", false);
        assertYield("0", "WINENTSYNC=0", PROTON, "other.exe", true);
    }

    @Test public void launcherDetectionNeedsGameEvidence() throws Exception {
        java.io.File dir = java.nio.file.Files.createTempDirectory("launcher").toFile();
        java.io.File exe = new java.io.File(dir, "PES2017.exe");
        try {
            assertLauncher("1", "Other", dir, "ntsync", "auto", "");
            assertLauncher("0", "PES 2017", dir, "ntsync", "auto", "");
            assertLauncher("1", "PES 2017", dir, "ntsync", "auto", "WINE_FAST_YIELD=1");
            exe.createNewFile();
            assertLauncher("0", "launcher1", dir, "ntsync", "auto", "");
            assertLauncher("1", "launcher1", dir, "esync", "auto", "");
        } finally {
            exe.delete();
            dir.delete();
        }
    }

    @Test public void manualYieldOnlyOverridesNtSyncOnOriginalProton() {
        assertLauncher("0", "Unknown", null, "ntsync", "0", "WINE_FAST_YIELD=1");
        assertLauncher("1", "PES2017", null, "ntsync", "1", "WINE_FAST_YIELD=0");
        assertLauncher("1", "PES2017", null, "esync", "0", "WINE_FAST_YIELD=1");
        EnvVars env = new EnvVars("WINENTSYNC=1");
        PocketDeckPowerOptimizer.applyWineYieldDefault(env, PocketDeckPowerOptimizer.GAMENATIVE_ID,
                "launcher1.exe", false, "PES2017", java.util.Collections.emptyList(), "0");
        assertEquals("1", env.get("WINE_FAST_YIELD"));
    }

    private void assertLauncher(String expected, String title, java.io.File dir, String mode,
                                String yieldMode, String settings) {
        EnvVars env = new EnvVars(settings);
        PocketDeckPowerOptimizer.configureWineSync(env, mode, true, PROTON);
        PocketDeckPowerOptimizer.applyWineYieldDefault(env, PROTON, "Launcher1.EXE -start", false,
                title, dir == null ? java.util.Collections.emptyList() : java.util.Collections.singletonList(dir), yieldMode);
        assertEquals(expected, env.get("WINE_FAST_YIELD"));
        assertEquals("ntsync".equals(mode) ? "1" : "0", env.get("WINENTSYNC"));
        assertEquals("esync".equals(mode) ? "1" : "0", env.get("WINEESYNC"));
    }

    private void assertYield(String expected, String settings, String wine, String exe, boolean strictEco) {
        EnvVars env = new EnvVars(settings);
        PocketDeckPowerOptimizer.applyWineYieldDefault(env, wine, exe, strictEco);
        assertEquals(expected, env.get("WINE_FAST_YIELD"));
    }
}
