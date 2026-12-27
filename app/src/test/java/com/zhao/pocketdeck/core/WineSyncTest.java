package com.zhao.pocketdeck.core;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class WineSyncTest {
    @Test public void autoPrefersFsyncWithEsyncFallback() {
        check("auto", true, "WINEESYNC=1", "fsync", "1", "1", "0");
        check("auto", false, "", "esync", "0", "1", "0");
        check("auto", true, "WINEESYNC=0", "fsync", "1", "0", "0");
    }

    @Test public void manualChoiceOverridesConflictingEnvironment() {
        check("ntsync", true, "PROTON_NO_NTSYNC=1", "ntsync-user", "0", "0", "1");
        check("fsync", true, "WINENTSYNC=1", "fsync-user", "1", "1", "0");
        check("esync", true, "PROTON_USE_NTSYNC=1", "esync-user", "0", "1", "0");
        check("auto", true, "WINENTSYNC=1", "ntsync-user", "0", "0", "1");
    }

    @Test public void fsyncPresetKeepsFallbackEvenWithLegacyFlags() {
        check("fsync", true, "WINEESYNC=0", "fsync-user", "1", "1", "0");
        check("fsync", false, "", "fsync-user", "1", "1", "0");
        check("auto", true, "WINEFSYNC=1 WINEESYNC=0", "fsync-user", "1", "0", "0");
    }

    @Test public void gameNativeChoosesKernelFirstOrForcesUserspace() {
        String id = PocketDeckPowerOptimizer.GAMENATIVE_ID;
        EnvVars env = new EnvVars("PROTON_NO_NTSYNC=1 WINEESYNC=1");
        assertEquals("ntsync-userspace", PocketDeckPowerOptimizer.configureWineSync(env, "ntsync-userspace", true, id));
        assertEquals("1", env.get("PROTON_NO_KERNEL_NTSYNC"));
        assertEquals("0", env.get("PROTON_NO_NTSYNC"));
        assertEquals("0", env.get("WINEESYNC"));
        assertEquals("0", env.get("WINEFSYNC"));
        assertEquals("ntsync-auto", PocketDeckPowerOptimizer.configureWineSync(env, "auto", false, id));
        assertEquals("0", env.get("PROTON_NO_KERNEL_NTSYNC"));
        assertEquals("用户态 NTSYNC", PocketDeckPowerOptimizer.reportedWineSync(
                "ntsync: PROTON_NO_KERNEL_NTSYNC set, using userspace ntsync."));
        assertEquals("用户态 NTSYNC", PocketDeckPowerOptimizer.reportedWineSync(
                "ntsync: no usable /dev/ntsync, using userspace ntsync."));
    }

    @Test public void onlyAcceptsBackendStartupMessages() {
        assertEquals("FSYNC", PocketDeckPowerOptimizer.reportedWineSync("fsync: up and running."));
        assertEquals("ESYNC", PocketDeckPowerOptimizer.reportedWineSync("esync: up and running."));
        assertEquals("NTSYNC", PocketDeckPowerOptimizer.reportedWineSync("ntsync: up and running."));
        assertEquals("Wineserver", PocketDeckPowerOptimizer.reportedWineSync(
                "wineserver: using server-side synchronization."));
        assertEquals(null, PocketDeckPowerOptimizer.reportedWineSync("WINEFSYNC=1"));
        assertEquals(null, PocketDeckPowerOptimizer.reportedWineSync("fsync: failed to map page"));
    }

    private static void check(String mode, boolean supported, String vars, String expected,
                              String fsync, String esync, String ntsync) {
        EnvVars env = new EnvVars(vars);
        assertEquals(expected, PocketDeckPowerOptimizer.configureWineSync(env, mode, supported, "proton-11.0-7-arm64ec"));
        assertEquals(fsync, env.get("WINEFSYNC"));
        assertEquals(esync, env.get("WINEESYNC"));
        assertEquals(ntsync, env.get("WINENTSYNC"));
        assertEquals(ntsync, env.get("PROTON_USE_NTSYNC"));
        assertEquals("1".equals(ntsync) ? "0" : "1", env.get("PROTON_NO_NTSYNC"));
    }
}
