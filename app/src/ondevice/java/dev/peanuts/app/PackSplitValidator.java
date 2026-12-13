// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 davdxpx
// Based on upstream Peanuts Native on-device packer by igawa6.

package dev.peanuts.app;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Validates on-device shader split outputs against the profile's shader_map.tsv
 * and diagnoses unreadable or missing shader cases for PackService.
 */
final class PackSplitValidator {
    private static final String TAG = "nxpack";

    static final class Verdict {
        final String error;
        final PrepareText.Failure failure;

        Verdict(String error, PrepareText.Failure failure) {
            this.error = error;
            this.failure = failure;
        }
    }

    private static final class Lack {
        int missing, total, absent, addons;
        List<String> versions;
        String key = "", file = "", absentFile = "";
    }

    private PackSplitValidator() {}

    static List<String> tableRows(byte[] b) {
        List<String> out = new ArrayList<>();
        for (String l : new String(b, StandardCharsets.UTF_8).split("\n")) {
            if (!l.startsWith("#")) out.add(l);
        }
        return out;
    }

    /** Quietly checks whether Rust split output satisfies the profile's shader_map.tsv without mutating failure. */
    static boolean splitOutputMatchesProfile(Job j, File split) {
        try {
            File want = new File(PackNative.repo(), "games/" + j.titleId() + "/shader_map.tsv");
            if (!want.isFile()) return true;
            File have = new File(split, "shader_map.tsv");
            if (tableRows(Files.readAllBytes(want.toPath())).equals(tableRows(Files.readAllBytes(have.toPath())))) return true;
            if (ShaderLibs.absentOptional(want.getParentFile(), have, j.version()) != null) return true;
            return dev.peanuts.build.RuntimeShaderMap.missingRuntime(want, have) != null;
        } catch (IOException | RuntimeException | UnsatisfiedLinkError e) {
            return false;
        }
    }

    static boolean allRuntime(Job j) {
        try {
            return dev.peanuts.build.RuntimeShaderMap.allRuntime(new File(PackNative.repo(), "games/" + j.titleId() + "/shader_map.tsv"));
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /**
     * Returns null when the split matches the app's profile shader_map.tsv,
     * else a Verdict carrying both the log error and the user-facing PrepareText.Failure.
     */
    static Verdict splitMatchesProfile(Context ctx, Job j, File split, boolean simulated) {
        if (simulated) return null;
        File have = new File(split, "shader_map.tsv");
        try {
            File want = new File(PackNative.repo(), "games/" + j.titleId() + "/shader_map.tsv");
            if (!want.isFile() && dev.peanuts.build.PnkStore.installedMeta(ctx, j.titleId()) != null) return null;
            if (tableRows(Files.readAllBytes(want.toPath())).equals(tableRows(Files.readAllBytes(have.toPath())))) return null;
            if (ShaderLibs.absentOptional(want.getParentFile(), have, j.version()) != null) return null;
            if (dev.peanuts.build.RuntimeShaderMap.missingRuntime(want, have) != null) return null;
        } catch (IOException | RuntimeException | UnsatisfiedLinkError e) {
            String why = "cannot compare the dump's shaders with the app's list: " + e.getMessage();
            PrepareText.Failure failure = new PrepareText.Failure(
                    "The app could not compare the shaders in your game files with its list for " + j.name() + ". " + PrepareText.RETRY_SHARE,
                    why, PrepareText.FIX_RETRY);
            return new Verdict(why, failure);
        }
        Lack lack = lack(j, have);
        try {
            Outputs.delete(split);
        } catch (IOException e) {
            Log.w(TAG, "split: " + e.getMessage());
        }
        Job.deleteTree(j.splitScan(ctx));
        j.stepState("split", "pending");
        String log = "Log: " + new File(new File(j.dir(), "logs"), "split.log");
        Verdict unread = splitUnread(j);
        if (unread != null) return unread;
        String logVer = Profile.versionName(j.version()), ver = Profile.shownVersion(j.titleId(), j.version());
        String differs = "The shaders found in the game files (split " + have.getName() + ") differ from the app's list for this game (games/" + j.titleId() + "/shader_map.tsv)";
        if (lack == null) {
            PrepareText.Failure failure = PrepareText.shadersDifferUnread(j.name(), ver, differs + ".\n" + log);
            return new Verdict(
                    "the dump's shaders are not the ones this app knows for " + j.name() + " (" + logVer + ", " + have.getName() + " differs). The dump may be incomplete or "
                            + "modified: dump the game again, then Retry. When the game has add-on content (DLC), it may not have been part of the import",
                    failure);
        }
        if (ShaderLibs.addonCase(lack.missing, lack.absent, lack.addons, lack.versions, j.version())) {
            boolean nup = Nup.isNup(j.dump());
            PrepareText.Failure failure = PrepareText.addonNotImported(j.name(), lack.absent, lack.total, lack.absentFile, nup,
                    differs + ": " + lack.missing + " of its " + lack.total
                            + " shaders are missing, all of them from files that are not in " + j.dump() + " (" + lack.absentFile + "), which has no add-on content.\n" + log);
            String what = nup ? "import" : "dump";
            return new Verdict(
                    "the dump's shaders lack " + lack.absent + " of the " + lack.total + " this app knows for " + j.name() + " (" + logVer + "): all of them come from files the "
                            + what + " does not have (e.g. " + lack.absentFile + "), and it has no add-on content. The " + what + " is incomplete; one possible reason is that the game's "
                            + "add-on content (DLC) was not part of the " + what + ". If you have DLC for this game: " + (nup ? "set the DLC folder in Settings, then Import again in the "
                            + "game's sheet (" + j.dump() + " is made again)" : "dump the game again with its DLC, then Retry") + ". Try anyway builds without them",
                    failure);
        }
        if (lack.missing > 0) {
            String from = lack.file.isEmpty() ? "" : " from " + lack.file;
            PrepareText.Failure failure = PrepareText.shadersDiffer(j.name(), ver, lack.missing, lack.total, lack.file.isEmpty() ? lack.key : lack.file,
                    differs + ": " + lack.missing + " of its " + lack.total + " shaders are missing (" + lack.key + from + "; " + lack.absent
                            + " from files that are not in the dump, which has " + lack.addons + " add-on content package(s)).\n" + log);
            return new Verdict(
                    "the dump's shaders are not the ones this app knows for " + j.name() + " (" + logVer + ", " + have.getName() + " differs: " + lack.missing + " of "
                            + lack.total + " missing, e.g. " + lack.key + from + "). The dump may be incomplete or modified: dump the game again, then Retry",
                    failure);
        }
        PrepareText.Failure failure = PrepareText.shadersDiffer(j.name(), ver, differs + ".\n" + log);
        return new Verdict(
                "the dump's shaders are not the ones this app knows for " + j.name() + " (" + Profile.versionName(j.version()) + ", " + have.getName()
                        + " differs). The dump may be incomplete or modified: dump the game again, then Retry",
                failure);
    }

    /** Returns null when the split map has shaders or the profile has no NVN shaders; else a Verdict explaining why the job stops. */
    static Verdict emptySplit(Context ctx, Job j, File split, boolean simulated) {
        if (simulated) return null;
        try {
            if (!ShaderLibs.mapKeys(new File(split, "shader_map.tsv")).isEmpty()
                    || ShaderLibs.noNvnShaders(new File(PackNative.repo(), "games/" + j.titleId()))) {
                return null;
            }
            if (allRuntime(j)) return null;
        } catch (IOException | RuntimeException | UnsatisfiedLinkError e) {
            return null;
        }
        try {
            Outputs.delete(split);
        } catch (IOException e) {
            Log.w(TAG, "split: " + e.getMessage());
        }
        Job.deleteTree(j.splitScan(ctx));
        j.stepState("split", "pending");
        Verdict unread = splitUnread(j);
        if (unread != null) return unread;
        PrepareText.Failure failure = PrepareText.noShadersRead(j.name(),
                "No shader was found in " + j.dump() + ": the build would have an empty shader library. A game that draws "
                        + "through the Vulkan or OpenGL layer says \"no NVN shaders\" in its profile's shader_note (games/" + j.titleId() + "/game.tsv).\nLog: "
                        + new File(new File(j.dir(), "logs"), "split.log"));
        return new Verdict(
                "the split read no shader from the dump of " + j.name() + ": the pack would have an empty shader library and the game could not draw. The dump is "
                        + "incomplete, or this app version does not read this game's shaders yet",
                failure);
    }

    private static Lack lack(Job j, File splitMap) {
        try {
            File want = new File(PackNative.repo(), "games/" + j.titleId() + "/shader_map.tsv");
            Lack l = new Lack();
            l.total = ShaderLibs.mapKeys(want).size();
            l.versions = ShaderLibs.shaderVersions(want.getParentFile());
            Set<String> may = ShaderLibs.mayLack(want.getParentFile(), j.version());
            Map<String, Boolean> there = new HashMap<>();
            for (Map.Entry<String, String> e : ShaderLibs.missingSources(want, splitMap).entrySet()) {
                String f = e.getValue();
                if (may.contains(e.getKey())) continue;
                if (l.missing++ == 0) { l.key = e.getKey(); l.file = f; }
                if (f.isEmpty()) continue;
                Boolean has = there.get(f);
                if (has == null) there.put(f, has = there.size() >= 512 || inRomfs(j.dump(), j.version(), f));
                if (!has && l.absent++ == 0) l.absentFile = f;
            }
            File dump = j.dump();
            String[] dlc = new File(dump, "dlc").list();
            l.addons = Nup.isNup(dump) ? Nup.open(dump).of(Nup.ADDON).size()
                    : dev.peanuts.build.NspDirect.isDirect(dump) ? dev.peanuts.build.NspDirect.read(dump).aoc.size()
                    : dlc == null ? 0 : dlc.length;
            return l;
        } catch (IOException | RuntimeException | UnsatisfiedLinkError e) {
            Log.w(TAG, "split: what it lacks: " + e);
            return null;
        }
    }

    private static boolean inRomfs(File dump, long version, String path) throws IOException {
        String romfs = DumpCheck.versionPath(dump, version, "romfs");
        boolean direct = dev.peanuts.build.NspDirect.isDirect(dump);
        Nup n = Nup.isNup(dump) ? Nup.open(dump) : null;
        Nup.Pkg p = n == null ? null : n.find(Nup.parse(romfs).selector);
        if (n != null && p == null) throw new IOException(dump.getName() + " has no package for " + romfs);
        for (String s = path; !s.isEmpty(); s = s.substring(0, s.lastIndexOf('/'))) {
            if (n != null) { Nup.Node node = n.lookup(p, "romfs" + s); if (node != null) return !node.dir; }
            else if (direct) { if (dev.peanuts.build.NspDirect.readRomfsFile(romfs, s, 1) != null) return true; }
            else { File f = new File(romfs + s); if (f.exists()) return f.isFile(); }
        }
        return false;
    }

    private static Verdict splitUnread(Job j) {
        List<String> skipped = splitSkipped(new File(new File(j.dir(), "logs"), "split.log"));
        String mem = null;
        for (String w : skipped) if (w.contains("MemoryError")) { mem = w; break; }
        String log = "Log: " + new File(new File(j.dir(), "logs"), "split.log");
        if (mem != null) {
            PrepareText.Failure failure = new PrepareText.Failure(
                    "The phone ran out of memory while finding the shaders. Close other apps, then tap Retry.",
                    "Left out: " + mem + "\n" + log, PrepareText.FIX_RETRY);
            return new Verdict(
                    "the phone ran out of memory while finding the shaders in " + mem.replaceFirst(":.*", "") + " (its shaders were left out). Close other apps, then Retry",
                    failure);
        }
        String rw = null;
        for (String w : skipped) if (w.contains("the rewrite beside the split failed")) { rw = w; break; }
        if (rw != null) {
            PrepareText.Failure failure = new PrepareText.Failure(
                    "Rewriting the game's code stopped, so the app could not unpack the game's compressed files to find its shaders. This is not a fault of your game files. "
                            + PrepareText.RETRY_SHARE,
                    "Not unpacked: " + String.join("\n", skipped) + "\nLog: " + new File(new File(j.dir(), "logs"), "rewrite.log") + "\n" + log,
                    PrepareText.FIX_RETRY);
            return new Verdict(
                    "the rewrite beside the split failed, so the game's own decoder could not unpack " + skipped.size() + (skipped.size() == 1 ? " file" : " files") + " of " + j.name()
                            + " (" + rw + "): see rewrite.log, not the dump's fault",
                    failure);
        }
        String dec = null;
        for (String w : skipped) if (w.contains("own decoder") || w.contains("host failed on a")) { dec = w; break; }
        if (dec != null) {
            PrepareText.Failure failure = new PrepareText.Failure(
                    "This game cannot be built on the phone yet. " + (skipped.size() == 1 ? "One of its compressed files uses" : skipped.size() + " of its compressed files use")
                            + " a format this app version cannot unpack, which is not a fault of your game files. Share the build log so a later version can add it.",
                    "Not unpacked: " + String.join("\n", skipped) + "\n" + log, PrepareText.FIX_NONE);
            return new Verdict(
                    "the split could not decode " + skipped.size() + (skipped.size() == 1 ? " compressed file" : " compressed files") + " of " + j.name() + " (" + dec
                            + "): the app's limit, not the dump's",
                    failure);
        }
        if (!skipped.isEmpty()) {
            PrepareText.Failure failure = new PrepareText.Failure(
                    "The app could not read " + (skipped.size() == 1 ? "one of the game's files, which may be damaged" : String.format(Locale.getDefault(),
                            "%,d of the game's files, which may be damaged", skipped.size())) + ". Dump the game again, then tap Retry.",
                    "Not read: " + String.join("\n", skipped) + "\n" + log, PrepareText.FIX_RETRY);
            return new Verdict(
                    "the split could not read " + skipped.size() + (skipped.size() == 1 ? " file" : " files") + " of the dump (" + skipped.get(0)
                            + "), so its shaders are not the ones this app knows for " + j.name() + ". The file may be damaged: dump the game again, then Retry",
                    failure);
        }
        return null;
    }

    static List<String> splitSkipped(File log) {
        List<String> out = new ArrayList<>();
        try {
            for (String l : Files.readAllLines(log.toPath(), StandardCharsets.UTF_8)) {
                if (l.startsWith("== ")) out.clear();
                else if (l.startsWith("unreadable: ")) out.add(l.substring(12).trim());
            }
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "split log: " + e);
        }
        return out;
    }

    static boolean splitHolds(File split, List<String> selected) {
        File f = new File(new File(split, "pkg"), "selected.txt");
        if (!f.isFile()) return true;
        if (selected == null) return false;
        try {
            Set<String> have = new HashSet<>(Files.readAllLines(f.toPath(), StandardCharsets.UTF_8));
            return have.containsAll(selected);
        } catch (IOException e) {
            return false;
        }
    }
}
