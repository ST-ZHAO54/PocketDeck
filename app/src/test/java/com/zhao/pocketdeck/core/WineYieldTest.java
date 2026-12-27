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

    private void assertYield(String expected, String settings, String wine, String exe, boolean strictEco) {
        EnvVars env = new EnvVars(settings);
        PocketDeckPowerOptimizer.applyWineYieldDefault(env, wine, exe, strictEco);
        assertEquals(expected, env.get("WINE_FAST_YIELD"));
    }
}
