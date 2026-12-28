package com.zhao.pocketdeck.core;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Optional, per-shortcut overlay for the exact Proton 11.0-7 ARM64EC release. */
public final class NtSyncZeroWait {
    public static final String VERSION = "proton-11.0-7-arm64ec";
    public static final String KEY = "ntSyncZeroWait";
    private static final String UNIX = "lib/wine/aarch64-unix";
    private static final String ORIGINAL = "81b32e7f33013627666b34f8e2235facbe0c6f18ad1d005e3ad8269dc9f01c9a";
    private static final String FIXED = "56c2396ffb54b0b7f58aee9344ff5abe31b5f5c5447403e4447a3c1fc83c7e3a";

    private NtSyncZeroWait() {}

    private static void verify(byte[] data, String expected) throws IOException {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(data);
            for (int i = 0; i < hash.length; i++) {
                if ((hash[i] & 255) != Integer.parseInt(expected.substring(2*i, 2*i+2), 16))
                    throw new IOException("Unsupported Proton ntdll.so checksum");
            }
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    // Called before starting Wine. Never modify the installed runtime, even on failure.
    public static synchronized String prepare(Path original, Path privateDir) throws IOException {
        Path unix = original.resolve(UNIX);
        byte[] data = Files.readAllBytes(unix.resolve("ntdll.so"));
        verify(data, ORIGINAL);
        // At VA 0x6ed40 x8 holds the signed NT timeout. Zero goes directly to
        // the existing deadline store; negative and positive keep their conversions.
        ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(0x6dd40, 0xb40002e8)  // cbz x8, 0x6ed9c
                .putInt(0x6dd44, 0xb7f80128); // tbnz x8, #63, 0x6ed68
        verify(data, FIXED);

        Path view = privateDir.resolve("ntsync-zero-11-7");
        if (Files.exists(view, LinkOption.NOFOLLOW_LINKS)) removeView(view);
        Path target = Files.createDirectories(view.resolve(UNIX));
        Path bin = Files.createDirectory(view.resolve("bin"));
        Files.write(target.resolve("ntdll.so"), data);
        // The loader resolves /proc/self/exe, so a symlink to the old loader
        // would silently select the original ntdll.so.
        for (String name : new String[]{"wine", "wine-preloader"}) {
            Path loader = Files.copy(unix.resolve(name), target.resolve(name));
            if (!loader.toFile().setExecutable(true, true)) throw new IOException("Cannot set loader permissions");
            Files.createSymbolicLink(bin.resolve(name), loader);
        }
        linkOthers(original.resolve("bin"), bin);
        linkOthers(original.resolve("lib/wine"), view.resolve("lib/wine"));
        linkOthers(unix, target);
        Files.createSymbolicLink(view.resolve("share"), original.resolve("share"));
        return bin.toString();
    }

    private static void linkOthers(Path source, Path target) throws IOException {
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(source)) {
            for (Path entry : entries) {
                Path link = target.resolve(entry.getFileName());
                if (!Files.exists(link, LinkOption.NOFOLLOW_LINKS))
                    Files.createSymbolicLink(link, Files.isSymbolicLink(entry) ? Files.readSymbolicLink(entry) : entry);
            }
        }
    }

    private static void removeView(Path path) throws IOException {
        if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            try (DirectoryStream<Path> entries = Files.newDirectoryStream(path)) {
                for (Path entry : entries) removeView(entry);
            }
        }
        Files.delete(path);
    }
}
