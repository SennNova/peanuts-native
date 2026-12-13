// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 davdxpx
// Based on upstream Peanuts Native Android launcher by igawa6.

package dev.peanuts.app;

import android.content.Context;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.LongFunction;

/**
 * Helpers for DLC link creation, version diagnostics, log/cache pruning,
 * and user environment file parsing for GameActivity.
 */
final class GameRunDiagnostics {
    static final class AocResult {
        final File dir;
        final String aocLine;
        final List<String> problems = new ArrayList<>();
        final Map<String, String> links = new LinkedHashMap<>();

        AocResult(File dir, String aocLine) {
            this.dir = dir;
            this.aocLine = aocLine;
        }
    }

    static final class UserEnvResult {
        final List<String> lines;
        final String problem;

        UserEnvResult(List<String> lines, String problem) {
            this.lines = lines;
            this.problem = problem;
        }
    }

    private GameRunDiagnostics() {}

    static int gameLanguages(String game) {
        if (game == null) return 0;
        File g = new File(game);
        try { return Nup.isNup(g) ? Nup.peek(g).gameMeta().languages : Nacp.languages(DumpLayout.controlDir(g)); }
        catch (IOException | RuntimeException e) { return 0; }
    }

    static String switchFrom(Context ctx, String key, File files, String id) {
        String from = "env.txt";
        if (has(envLines(Prefs.gameEnv(ctx, id)), key)) from = "the game's settings";
        if (has(quietEnv(new File(files, "env-" + id + ".txt")), key)) from = "env-" + id + ".txt";
        return from;
    }

    static boolean has(List<String> lines, String key) {
        for (String kv : lines) {
            if (kv.substring(0, kv.indexOf('=')).trim().equals(key)) return true;
        }
        return false;
    }

    static List<String> quietEnv(File f) {
        try { return f.isFile() ? envLines(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8)) : new ArrayList<>(); }
        catch (IOException | SecurityException e) { return new ArrayList<>(); }
    }

    static UserEnvResult userEnv(File f) {
        if (!f.exists()) return new UserEnvResult(new ArrayList<>(), null);
        try {
            return new UserEnvResult(envLines(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8)), null);
        } catch (IOException | SecurityException e) {
            return new UserEnvResult(new ArrayList<>(),
                    f + " exists but cannot be read (" + e + "): no switches from it this run; after writing it with adb, chmod 666 it");
        }
    }

    static List<String> envLines(String text) {
        List<String> out = new ArrayList<>();
        for (String l : text.split("\n")) {
            l = l.trim();
            if (!l.isEmpty() && !l.startsWith("#") && l.indexOf('=') > 0) out.add(l);
        }
        return out;
    }

    static AocResult aocLinks(File dir, File game, Pack pack, int nupFd) {
        List<String> skipped = new ArrayList<>();
        Map<String, String> links = pack.aocLinks(game, skipped);
        String line = "[nxlaunch] DLC: " + links.size() + " link" + (links.size() == 1 ? "" : "s")
                + " in DM_AOC_DIR " + dir + (links.isEmpty() ? "" : " " + links.keySet());
        AocResult res = new AocResult(dir, line);
        for (String p : skipped) res.problems.add("[RED] [nxlaunch] DLC: " + p);
        for (String p : Pack.makeAocLinks(dir, links, t -> nupFd >= 0 ? PickedPath.forHost(t, game, nupFd) : t, (target, path) -> {
            try { Os.symlink(target, path); }
            catch (ErrnoException e) { throw new IOException(OsConstants.errnoName(e.errno) + " (" + e.getMessage() + ")"); }
        })) {
            res.problems.add("[RED] [nxlaunch] DLC: " + p);
        }
        res.links.putAll(links);
        return res;
    }

    static List<String> versionNotes(File game, Pack pack, String id, Map<String, String> aocMap) {
        List<String> out = new ArrayList<>();
        try {
            Profile prof = Profile.of(id);
            LongFunction<String> label = v -> DumpLayout.versionLabel(prof, v);
            out.add(RunVersions.game(DumpLayout.versions(game), pack.gameVersion(game), label));
            out.add(RunVersions.pack(pack.version, label, pack.builds, pack.madeBy, pack.packer, BuildConfig.VERSION_NAME));
            List<RunVersions.Dlc> found = new ArrayList<>();
            if (Nup.isNup(game)) {
                List<File> files = new ArrayList<>();
                files.add(game.getAbsoluteFile());
                for (Nup c : Nup.companions(game)) if (!files.contains(c.file.getAbsoluteFile())) files.add(c.file.getAbsoluteFile());
                for (String t : aocMap.values()) {
                    File f = new File(t).getAbsoluteFile();
                    if (Nup.isNup(f) && !files.contains(f)) files.add(f);
                }
                for (File f : files) {
                    Nup n;
                    try { n = Nup.open(f); } catch (IOException e) { continue; }
                    for (Nup.Pkg p : n.of(Nup.ADDON)) {
                        if (p.romfsDir == Nup.NONE) continue;
                        String name = null;
                        try { byte[] m = n.metaBlock(p); if (m != null) name = Nup.Meta.parse(m).title; }
                        catch (IOException | RuntimeException ignored) { }
                        found.add(new RunVersions.Dlc(p.titleId, p.version, name, f.getName()));
                    }
                }
            } else {
                Set<String> seen = new HashSet<>();
                for (String rel : pack.aoc.values()) {
                    RunVersions.Dlc d = RunVersions.fromRow(rel);
                    if (d != null && new File(game, rel).isDirectory()) {
                        found.add(d);
                        seen.add(RunVersions.hex(d.titleId));
                    }
                }
                File[] dlc = new File(game, "dlc").listFiles(File::isDirectory);
                if (dlc != null) {
                    for (File d : dlc) {
                        if (!d.getName().matches("[0-9A-Fa-f]{16}") || seen.contains(d.getName().toUpperCase(Locale.ROOT))) continue;
                        long v = -1;
                        String[] vs = d.list();
                        if (vs != null) for (String x : vs) if (x.matches("\\d+")) v = Math.max(v, Long.parseLong(x));
                        found.add(new RunVersions.Dlc(Long.parseUnsignedLong(d.getName(), 16), v, null, "dlc/" + d.getName() + (v >= 0 ? "/" + v : "")));
                    }
                }
            }
            out.addAll(RunVersions.dlc(found, aocMap, pack.aoc.keySet()));
        } catch (RuntimeException e) {
            out.add("[nxlaunch] versions: not all read (" + e + ")");
        }
        return out;
    }

    static void pruneLogs(Context ctx, String id, int keepLogs) {
        File[] logs = LogProvider.dir(ctx).listFiles((d, n) -> n.startsWith(id + "-") && n.endsWith(".log"));
        if (logs == null || logs.length < keepLogs) return;
        Arrays.sort(logs, Comparator.comparingLong(File::lastModified));
        for (int i = 0; i <= logs.length - keepLogs; i++) {
            logs[i].delete();
            ExitWatch.digestOf(logs[i]).delete();
        }
    }

    static void pruneLaunchParams(File cacheDir, String keep) {
        File[] list = cacheDir == null ? null : cacheDir.listFiles((d, name) -> name.startsWith("oe-launch-") && name.endsWith(".bin"));
        if (list == null) return;
        long cutoff = System.currentTimeMillis() - 30_000L;
        for (File f : list) {
            if (!f.getAbsolutePath().equals(keep) && f.lastModified() < cutoff && !f.delete()) {
                Log.w("nxnative", "cannot delete " + f);
            }
        }
    }
}
