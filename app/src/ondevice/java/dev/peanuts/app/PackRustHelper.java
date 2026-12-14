// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 davdxpx
// Based on upstream Peanuts Native on-device packer by igawa6.

package dev.peanuts.app;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Pure helper utilities for resolving Rust split/rewrite cutover inputs,
 * checking CPython fallback gates, and finalizing main.android.key files.
 */
final class PackRustHelper {
    static final class SplitInput {
        final File splitIn;
        final String splitMode;
        final boolean hasExtraAddons;

        SplitInput(File splitIn, String splitMode, boolean hasExtraAddons) {
            this.splitIn = splitIn;
            this.splitMode = splitMode;
            this.hasExtraAddons = hasExtraAddons;
        }
    }

    private PackRustHelper() {}

    static SplitInput resolveSplitInput(File dump, String upRomfs, String upMain) throws IOException {
        boolean hasExtraAddons = false;
        File splitIn = null;
        String splitMode = "auto";
        if (dev.peanuts.build.NspDirect.isDirect(dump)) {
            hasExtraAddons = !dev.peanuts.build.NspDirect.pythonAocPaths(dump).isEmpty();
        } else if (Nup.isNup(dump)) {
            try {
                if (!Nup.open(dump).of(Nup.ADDON).isEmpty() || !Nup.companions(dump).isEmpty()) {
                    hasExtraAddons = true;
                }
            } catch (IOException ignored) {
                hasExtraAddons = true;
            }
            Nup.Ref romfsRef = Nup.parse(upRomfs);
            Nup.Ref mainRef = Nup.parse(upMain);
            if (!hasExtraAddons && romfsRef != null && mainRef != null
                    && romfsRef.path.equals(mainRef.path)
                    && Objects.equals(romfsRef.selector, mainRef.selector)) {
                splitIn = new File(romfsRef.path);
                splitMode = romfsRef.selector != null ? "nup:" + romfsRef.selector : "nup";
            }
        } else {
            String[] dlc = new File(dump, "dlc").list();
            if (dlc != null && dlc.length > 0) {
                hasExtraAddons = true;
            } else {
                File romfsDir = new File(upRomfs);
                File mainFile = new File(upMain);
                File romfsRoot = romfsDir.getParentFile();
                File exefsDir = mainFile.getParentFile();
                File mainRoot = exefsDir != null ? exefsDir.getParentFile() : null;
                if (romfsRoot != null && romfsRoot.equals(mainRoot) && romfsDir.isDirectory()) {
                    splitIn = romfsRoot;
                    splitMode = "directory";
                }
            }
        }
        return new SplitInput(splitIn, splitMode, hasExtraAddons);
    }

    static boolean requiresPythonRewrite(Job j, File dump, String upRomfs, File mainFile, boolean simulated) {
        if (simulated || j.program() > 0 || Nup.isNup(dump) || mainFile == null || !mainFile.isFile()) {
            return true;
        }
        Profile prof = Profile.of(j.titleId());
        if (prof != null && !prof.variants.isEmpty()) {
            return true;
        }
        File exefsDir = mainFile.getParentFile();
        String[] siblings = exefsDir != null ? exefsDir.list() : null;
        if (siblings != null) {
            for (String name : siblings) {
                if (!"main".equals(name) && !"main.npdm".equals(name)) {
                    return true;
                }
            }
        }
        if (upRomfs != null && hasNrrFiles(new File(upRomfs))) {
            return true;
        }
        try {
            File repo = PackNative.repo();
            File profDir = new File(repo, "games/" + j.titleId());
            if (new File(profDir, "patches.tsv").isFile() || new File(profDir, "patches.py").isFile()) {
                return true;
            }
            File gameTsv = new File(profDir, "game.tsv");
            if (!gameTsv.isFile()) {
                return true;
            }
            for (String raw : Files.readAllLines(gameTsv.toPath(), StandardCharsets.UTF_8)) {
                String line = raw.trim();
                if (line.isEmpty() || line.startsWith("#")) continue;
                String[] cols = raw.split("\t", -1);
                if ("variant".equals(cols[0]) || "fps_decouple".equals(cols[0])) {
                    return true;
                }
                if ("modules".equals(cols[0])) {
                    for (int k = 1; k < cols.length; k++) {
                        String m = cols[k].trim();
                        if (!m.isEmpty() && !"main".equals(m)) return true;
                    }
                }
            }
            File sdkTsv = new File(repo, "packer/sdk_patches.tsv");
            if (sdkTsv.isFile() && hasSdkPatchRowsForBuild(sdkTsv, mainFile)) {
                return true;
            }
            return false;
        } catch (IOException | RuntimeException | UnsatisfiedLinkError e) {
            return true;
        }
    }

    static boolean hasNrrFiles(File dir) {
        if (dir == null || !dir.isDirectory()) return false;
        File[] kids = dir.listFiles();
        if (kids == null) return false;
        for (File k : kids) {
            if (k.isDirectory()) {
                if (hasNrrFiles(k)) return true;
            } else if (k.getName().endsWith(".nrr")) {
                return true;
            }
        }
        return false;
    }

    static boolean hasSdkPatchRowsForBuild(File sdkTsv, File mainFile) throws IOException {
        byte[] head = new byte[0x60];
        try (InputStream in = Files.newInputStream(mainFile.toPath())) {
            int off = 0;
            while (off < head.length) {
                int n = in.read(head, off, head.length - off);
                if (n < 0) break;
                off += n;
            }
            if (off < 0x50) return true;
        }
        String buildId = RewriteKey.buildId(head);
        if (buildId == null) return true;
        for (String line : Files.readAllLines(sdkTsv.toPath(), StandardCharsets.UTF_8)) {
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] cols = line.split("\t", -1);
            if (("cut".equals(cols[0]) || "keep".equals(cols[0])) && cols.length > 1 && buildId.equals(cols[1].trim())) {
                return true;
            }
        }
        return false;
    }

    static void writeRustRewriteKey(String titleId, File mainFile, File pack) throws IOException {
        File repo = PackNative.repo();
        Map<String, byte[]> tools = new HashMap<>();
        File packerDir = new File(repo, "packer");
        File[] packerFiles = packerDir.listFiles();
        if (packerFiles != null) {
            for (File f : packerFiles) {
                if (f.isFile()) tools.put("packer/" + f.getName(), Files.readAllBytes(f.toPath()));
            }
        }
        File equivDir = new File(packerDir, "rewriter_equiv");
        File[] equivFiles = equivDir.listFiles();
        if (equivFiles != null) {
            for (File f : equivFiles) {
                if (f.isFile()) tools.put(RewriteKey.EQUIV + f.getName(), Files.readAllBytes(f.toPath()));
            }
        }
        String gd = "games/" + titleId + "/";
        File gameDir = new File(repo, gd);
        for (String name : new String[] {"game.tsv", "patches.py", "patches.tsv"}) {
            File f = new File(gameDir, name);
            if (f.isFile()) tools.put(gd + name, Files.readAllBytes(f.toPath()));
        }
        List<String> keys = RewriteKey.keys(
                tools,
                BuildConfig.NX_REWRITER.split(" "),
                gd,
                "main",
                h -> {
                    byte[] buf = new byte[65536];
                    try (InputStream in = Files.newInputStream(mainFile.toPath())) {
                        int n;
                        while ((n = in.read(buf)) > 0) h.update(buf, 0, n);
                    }
                },
                null);
        if (keys.isEmpty()) throw new IOException("RewriteKey returned no keys");
        if (!pack.isDirectory() && !pack.mkdirs()) throw new IOException("cannot create pack directory " + pack);
        File tmp = new File(pack, "main.android.key.tmp");
        File dst = new File(pack, "main.android.key");
        Files.write(tmp.toPath(), (keys.get(0) + "\n").getBytes(StandardCharsets.UTF_8));
        Files.move(tmp.toPath(), dst.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
    }
}
