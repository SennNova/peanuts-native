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
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Builds step tool paths, command-line arguments, and shader selection state
 * for PackService.step().
 */
final class PackStepArgBuilder {
    private static final String TAG = "nxpack";

    static final class Plan {
        String tool;
        String[] argv;
        List<String> selected;
        String keysFrom = ShaderLibs.SELECTED;
        String absentFile = "";
        String otherVersionsNote;
        String earlyReturn;
        PrepareText.Failure failure;
    }

    interface DropMissingFn {
        List<String> drop(Job j, String when);
    }

    private PackStepArgBuilder() {}

    static List<String> selection(Job j, boolean simulated) throws IOException {
        if (simulated) return null;
        return ShaderLibs.selection(new File(PackNative.repo(), "games/" + j.titleId()));
    }

    static Plan build(
            Context ctx,
            Job j,
            int i,
            String s,
            File od,
            File dump,
            File pack,
            String v,
            String upRomfs,
            String upMain,
            File split,
            File splitTmp,
            File lib,
            boolean simulated,
            boolean checking,
            Set<String> ranNow,
            DropMissingFn dropMissing) throws IOException {
        Plan p = new Plan();
        switch (s) {
            case "rewrite":
                p.tool = "scripts/pack_android.py";
                p.argv = new String[] {dump.getPath(), "--version", v, "--out", pack.getPath(), "--code-only", "-j", "1", "--in-process"};
                if (j.program() > 0) {
                    p.argv = Arrays.copyOf(p.argv, p.argv.length + 2);
                    p.argv[p.argv.length - 2] = "--program";
                    p.argv[p.argv.length - 1] = String.valueOf(j.program());
                }
                p.argv = appendModArgs(p.argv, j.modArgs());
                return p;

            case "split":
                Outputs.begin(split);
                Job.deleteTree(splitTmp);
                p.tool = "packer/shader_split.py";
                p.argv = new String[] {
                        upRomfs, upMain, new File(split, "pkg").getPath(),
                        new File(split, "shader_map.tsv").getPath(),
                        new File(split, "shader_facts.tsv").getPath(),
                        new File(split, "shader_pairs.tsv").getPath(),
                        new File(split, "pso_pairs.tsv").getPath()
                };
                if (dev.peanuts.build.NspDirect.isDirect(dump)) {
                    List<String> aocPaths = dev.peanuts.build.NspDirect.pythonAocPaths(dump);
                    if (!aocPaths.isEmpty()) {
                        p.argv = Arrays.copyOf(p.argv, p.argv.length + 1);
                        p.argv[p.argv.length - 1] = String.join("\u001f", aocPaths);
                    }
                }
                return p;

            case "shaders": {
                if (!Outputs.complete(split)) {
                    if (checking) { p.earlyReturn = "no split to check with"; return p; }
                    j.stepState("split", "pending");
                    p.earlyReturn = "interrupted";
                    return p;
                }
                PackSplitValidator.Verdict empty = PackSplitValidator.emptySplit(ctx, j, split, simulated);
                if (empty != null) {
                    p.failure = empty.failure;
                    p.earlyReturn = empty.error;
                    return p;
                }
                if (!j.tryAnyway()) {
                    PackSplitValidator.Verdict bad = PackSplitValidator.splitMatchesProfile(ctx, j, split, simulated);
                    if (bad != null) {
                        p.failure = bad.failure;
                        p.earlyReturn = bad.error;
                        return p;
                    }
                }
                p.tool = simulated ? "packer/vk_android_build.py" : "engine/peanuts/reuse/shader_reuse.py";
                p.argv = new String[] {"--target", "vulkan", new File(split, "pkg").getPath(), lib.getPath()};
                p.selected = selection(j, simulated);
                List<String> absent = j.tryAnyway() || simulated ? null
                        : ShaderLibs.absentOptional(new File(PackNative.repo(), "games/" + j.titleId()), new File(split, "shader_map.tsv"), j.version());
                if (absent == null && !j.tryAnyway() && !simulated) {
                    absent = dev.peanuts.build.RuntimeShaderMap.missingRuntime(
                            new File(PackNative.repo(), "games/" + j.titleId() + "/shader_map.tsv"),
                            new File(split, "shader_map.tsv"));
                }
                if (absent != null) {
                    if (p.selected == null) {
                        p.selected = new ArrayList<>(new TreeSet<>(ShaderLibs.mapKeys(
                                new File(PackNative.repo(), "games/" + j.titleId() + "/shader_map.tsv"))));
                    }
                    p.selected.removeAll(absent);
                    File excluded = new File(od, "absent-shaders.tsv");
                    Files.write(excluded.toPath(), absent, StandardCharsets.UTF_8);
                    p.absentFile = excluded.getPath();
                    p.keysFrom = "shader_map.tsv without " + absent.size() + " absent shaders";
                    File prof = new File(PackNative.repo(), "games/" + j.titleId());
                    Set<String> theirs = ShaderLibs.otherVersionKeys(prof, j.version());
                    theirs.retainAll(absent);
                    if (!theirs.isEmpty()) {
                        String line = ShaderLibs.otherVersionsLine(
                                theirs.size(), ShaderLibs.mapKeys(new File(prof, "shader_map.tsv")).size(),
                                ShaderLibs.otherVersions(prof, j.version()), j.version());
                        Log.i(TAG, "shaders: " + line);
                        p.otherVersionsNote = line;
                        p.keysFrom = "shader_map.tsv without " + absent.size() + " shaders of other versions of the game";
                    }
                }
                if (p.selected != null && p.selected.isEmpty() && !(absent != null && PackSplitValidator.allRuntime(j))) {
                    p.earlyReturn = "the profile's " + ShaderLibs.SELECTED + " names none of the shaders of its shader_map.tsv";
                    return p;
                }
                if (!PackSplitValidator.splitHolds(split, p.selected)) {
                    if (checking) { p.earlyReturn = "the split holds another selection"; return p; }
                    Outputs.delete(split);
                    j.stepState("split", "pending");
                    p.earlyReturn = "interrupted";
                    return p;
                }
                if (p.selected != null) {
                    String[] a = Arrays.copyOf(p.argv, p.argv.length + p.selected.size());
                    for (int k = 0; k < p.selected.size(); k++) a[p.argv.length + k] = p.selected.get(k);
                    p.argv = a;
                }
                if (checking) {
                    String[] a = new String[p.argv.length + 1];
                    a[0] = "--check";
                    System.arraycopy(p.argv, 0, a, 1, p.argv.length);
                    p.argv = a;
                }
                return p;
            }

            case "pack": {
                List<String> gone = dropMissing.drop(j, "before the pack step");
                if (!gone.isEmpty()) {
                    for (String g : gone) {
                        if (ranNow.contains(g)) {
                            String why = "the " + g + " step's outputs are gone right after it finished (pack folder " + pack + ")";
                            p.failure = new PrepareText.Failure(
                                    Job.STEP_TEXT[i] + " stopped. Some of the build's files for " + j.name() + " went missing. Tap Retry.",
                                    why, PrepareText.FIX_RETRY);
                            p.earlyReturn = why;
                            return p;
                        }
                    }
                    p.earlyReturn = "interrupted";
                    return p;
                }
                p.tool = "scripts/pack_android.py";
                p.argv = new String[] {
                        dump.getPath(), "--version", v, "--out", pack.getPath(),
                        "--shader-cache", j.shaderCache().getPath(), "--keep-code", "-j", "1", "--in-process",
                        "--made-by", "app " + BuildConfig.VERSION_NAME
                };
                if (j.program() > 0) {
                    p.argv = Arrays.copyOf(p.argv, p.argv.length + 2);
                    p.argv[p.argv.length - 2] = "--program";
                    p.argv[p.argv.length - 1] = String.valueOf(j.program());
                }
                p.argv = appendModArgs(p.argv, j.modArgs());
                return p;
            }

            default:
                p.earlyReturn = "unknown step " + s;
                return p;
        }
    }

    private static String[] appendModArgs(String[] argv, String modArgs) {
        if (modArgs == null || modArgs.isEmpty()) return argv;
        String[] extra = modArgs.split("\n");
        String[] withMods = Arrays.copyOf(argv, argv.length + extra.length);
        System.arraycopy(extra, 0, withMods, argv.length, extra.length);
        return withMods;
    }
}
