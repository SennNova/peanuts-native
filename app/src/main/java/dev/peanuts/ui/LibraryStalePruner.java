// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 davdxpx
// Based on upstream Peanuts Native Android UI by igawa6.

package dev.peanuts.ui;

import android.app.Activity;
import android.content.Context;
import android.os.Environment;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tracks unmounted volumes and confirmed-absent game files for Library,
 * hiding unmounted entries and removing confirmed-absent entries after the
 * two-scan 60-second verification gate.
 */
final class LibraryStalePruner {
    private static final Set<String> hiddenUnmounted = Collections.synchronizedSet(new HashSet<>());
    private static final Map<String, Long> missingSince = new ConcurrentHashMap<>();
    private static final Map<String, String> canon = new ConcurrentHashMap<>();

    private LibraryStalePruner() {}

    static boolean isHidden(String gameDir) {
        return hiddenUnmounted.contains(gameDir);
    }

    static String canonical(String p) {
        String c = canon.get(p);
        if (c == null) {
            try { c = new File(p).getCanonicalPath(); }
            catch (IOException | RuntimeException e) { c = p; }
            canon.put(p, c);
        }
        return c;
    }

    static boolean samePath(String x, String y) {
        return x.equals(y) || canonical(x).equals(canonical(y));
    }

    static boolean listedIn(List<Upstream.Entry> list, LibraryScanner.Title t) {
        for (Upstream.Entry e : list) {
            if (samePath(e.gameDir, t.launch.getPath()) && !Upstream.otherProgram(e.titleId, t.titleId, e.gameDir)) {
                return true;
            }
        }
        return false;
    }

    static boolean staleGames(List<Upstream.Entry> list, Activity act) {
        if (act == null) return false;
        Set<String> hiddenNow = new HashSet<>();
        Set<String> seenThisPass = new HashSet<>();
        int candidates = 0;
        for (Upstream.Entry e : list) {
            String gameDir = e.gameDir;
            if (gameDir == null || gameDir.isEmpty()) continue;
            seenThisPass.add(gameDir);
            if (new File(gameDir).exists()) { missingSince.remove(gameDir); continue; }
            candidates++;
            Boolean mounted = volumeMounted(act, gameDir);
            if (mounted == null) continue;
            if (!mounted) { hiddenNow.add(gameDir); continue; }
            if (pickedNupStandIn(act, gameDir)) { missingSince.remove(gameDir); continue; }
            if (!readableOutsideApp(act, gameDir)) { missingSince.remove(gameDir); continue; }
            if (!confirmedAbsent(act, gameDir)) { missingSince.remove(gameDir); continue; }
            long now = System.currentTimeMillis();
            Long since = missingSince.putIfAbsent(gameDir, now);
            if (since != null && now - since >= 60_000L) {
                missingSince.remove(gameDir);
                removeEntry(act, gameDir);
            }
        }
        missingSince.keySet().retainAll(seenThisPass);
        boolean changed;
        synchronized (hiddenUnmounted) {
            changed = !hiddenUnmounted.equals(hiddenNow);
            hiddenUnmounted.clear();
            hiddenUnmounted.addAll(hiddenNow);
        }
        if (changed || candidates > 0) {
            Log.i("peanuts", "[library] stale check: " + candidates + " candidates, " + hiddenNow.size() + " hidden (volume not mounted)");
        }
        return changed;
    }

    private static void removeEntry(Activity act, String gameDir) {
        act.runOnUiThread(() -> {
            try {
                synchronized (dev.peanuts.app.Game.class) {
                    List<dev.peanuts.app.Game> games = dev.peanuts.app.Game.load(act);
                    boolean gone = games.removeIf(x -> gameDir.equals(x.gameDir));
                    if (!gone) return;
                    dev.peanuts.app.Game.save(act, games);
                }
                Log.i("peanuts", "[library] removed the entry of a missing game: " + gameDir);
                Library.rescan(act);
            } catch (RuntimeException e) {
                Log.w("peanuts", "[library] could not remove the entry of " + gameDir + ": " + e);
            }
        });
    }

    private static Boolean volumeMounted(Context ctx, String path) {
        try {
            StorageManager sm = ctx.getSystemService(StorageManager.class);
            if (sm == null) return null;
            String target = new File(path).getCanonicalPath();
            for (StorageVolume v : sm.getStorageVolumes()) {
                File dir = v.getDirectory();
                if (dir == null) continue;
                String root = dir.getCanonicalPath();
                if (target.equals(root) || target.startsWith(root + File.separator)) return Boolean.TRUE;
            }
            return Boolean.FALSE;
        } catch (RuntimeException | IOException e) {
            return null;
        }
    }

    private static boolean pickedNupStandIn(Context ctx, String gameDir) {
        try {
            return dev.peanuts.app.PickedNup.is(ctx, gameDir);
        } catch (Throwable t) {
            return true;
        }
    }

    private static boolean readableOutsideApp(Context ctx, String gameDir) {
        try {
            if (Environment.isExternalStorageManager()) return true;
            File appRoot = dev.peanuts.app.AppStorage.root(ctx);
            return dev.peanuts.app.CopyPlan.inApp(appRoot, gameDir);
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean confirmedAbsent(Context ctx, String gameDir) {
        File missing = new File(gameDir);
        File ancestor = missing.getParentFile();
        File child = missing;
        while (ancestor != null && !ancestor.isDirectory()) {
            child = ancestor;
            ancestor = ancestor.getParentFile();
        }
        if (ancestor == null) return false;
        String[] names = ancestor.list();
        if (names == null) return false;
        String nextComponent = child.getName();
        for (String n : names) if (n.equals(nextComponent)) return false;
        Boolean mounted = volumeMounted(ctx, ancestor.getPath());
        if (mounted == null || !mounted) return false;
        return !isVolumeRoot(ctx, ancestor);
    }

    private static boolean isVolumeRoot(Context ctx, File dir) {
        try {
            StorageManager sm = ctx.getSystemService(StorageManager.class);
            if (sm == null) return true;
            String path = dir.getCanonicalPath();
            for (StorageVolume v : sm.getStorageVolumes()) {
                File d = v.getDirectory();
                if (d != null && path.equals(d.getCanonicalPath())) return true;
            }
            return false;
        } catch (RuntimeException | IOException e) {
            return true;
        }
    }
}
