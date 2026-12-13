// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 davdxpx
// Based on upstream Peanuts Native Android UI by igawa6.

package dev.peanuts.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.os.Handler;
import android.os.Process;
import android.view.View;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import dev.peanuts.PeanutsPrefs;
import dev.peanuts.build.BuildPipeline;
import dev.peanuts.build.BuildQueue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Coordinates pack freshness checks, "Build all" batch confirmation dialogs,
 * and build queue helper formatting for Library.
 */
final class LibraryBuildAll {
    static final long SHEET_MS = 100;

    private static final Map<String, Boolean> packFits = new HashMap<>();
    private static final Set<String> packsBuilt = new HashSet<>();
    private static final Set<String> fitsForgotten = new HashSet<>();
    private static boolean checkingPacks;

    static final class Candidate {
        final LibraryScanner.Title title;
        final boolean ready;
        final boolean queuedOrRunning;

        Candidate(LibraryScanner.Title title, boolean ready, boolean queuedOrRunning) {
            this.title = title;
            this.ready = ready;
            this.queuedOrRunning = queuedOrRunning;
        }
    }

    interface Host {
        View anchor();
        List<Candidate> candidates();
        List<CompanionPort.Item> catalog();
        int startBuilds(List<GameSheet.State> states);
        void askNotify();
        void onQueued();
        void refreshTools();
    }

    private volatile Object buildAllRun;

    static void clearFits() {
        packFits.clear();
    }

    static boolean asksFirst(Activity a, LibraryScanner.Title t) {
        return t.home == null
                || t.versionState == LibraryScanner.VersionState.FILE_GONE
                || t.versionState == LibraryScanner.VersionState.UNSUPPORTED
                || GameSheet.wouldAsk(a, t)
                || GameSheet.differs(a, t);
    }

    static boolean offersBuildAll(Activity a, Handler ui, List<Candidate> candidates, Runnable refreshTools) {
        boolean offer = false;
        List<LibraryScanner.Title> unknown = new ArrayList<>();
        List<String> forget = new ArrayList<>();
        for (Candidate c : candidates) {
            LibraryScanner.Title t = c.title;
            if (t == null || t.base == null) continue;
            if (c.queuedOrRunning) {
                if (t.packDir != null) {
                    packFits.remove(t.packDir.getPath());
                    packsBuilt.add(t.packDir.getPath());
                    if (fitsForgotten.add(t.packDir.getPath())) forget.add(t.packDir.getPath());
                }
                continue;
            }
            if (!c.ready) {
                if (!offer && !asksFirst(a, t)) offer = true;
                continue;
            }
            if (t.launch == null || t.packDir == null) continue;
            Boolean fits = packFits.get(t.packDir.getPath());
            if (fits == null) unknown.add(t);
            else offer |= !fits;
        }
        if (!forget.isEmpty()) BuildPipeline.forgetFits(a, forget);
        if (!unknown.isEmpty()) checkPacks(a, ui, unknown, refreshTools);
        return offer;
    }

    private static void checkPacks(Activity a, Handler ui, List<LibraryScanner.Title> ts, Runnable refreshTools) {
        if (checkingPacks) return;
        checkingPacks = true;
        packsBuilt.clear();
        Context app = a.getApplicationContext();
        new Thread(() -> {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
            Map<String, Boolean> read = new HashMap<>();
            try {
                for (LibraryScanner.Title t : ts) {
                    read.put(t.packDir.getPath(), BuildPipeline.upToDateKept(app, t.launch, t.titleId, t.packDir));
                }
            } finally {
                ui.post(() -> {
                    checkingPacks = false;
                    for (Map.Entry<String, Boolean> e : read.entrySet()) {
                        if (!packsBuilt.contains(e.getKey())) packFits.put(e.getKey(), e.getValue());
                    }
                    refreshTools.run();
                });
            }
        }, "peanuts-build-all-packs").start();
    }

    void ask(Activity a, Handler ui, Host host) {
        if (buildAllRun != null) return;
        if (!PeanutsPrefs.hasKeys(a) || !PeanutsPrefs.hasFonts(a)) {
            Haptics.play(host.anchor(), Haptics.Word.REJECT);
            new Sheet(a).setTitle("Build all")
                    .setMessage(!PeanutsPrefs.hasKeys(a)
                            ? "Add your keys first in Settings \u203a Console, then build."
                            : "Add your firmware first in Settings \u203a Console, then build.")
                    .setPositiveButton("OK", null).show();
            return;
        }
        List<LibraryScanner.Title> other = new ArrayList<>(), ready = new ArrayList<>();
        Map<String, Boolean> known = new HashMap<>();
        for (Candidate c : host.candidates()) {
            LibraryScanner.Title t = c.title;
            if (t == null || t.base == null || c.queuedOrRunning) continue;
            if (c.ready) {
                if (t.launch == null || t.packDir == null) continue;
                ready.add(t);
                Boolean f = packFits.get(t.packDir.getPath());
                if (f != null) known.put(t.packDir.getPath(), f);
            } else {
                other.add(t);
            }
        }
        Haptics.play(host.anchor(), Haptics.Word.TICK);
        Context app = a.getApplicationContext();
        Object run = new Object();
        buildAllRun = run;
        Sheet.Body box = new Sheet.Body(a);
        TextView what = box.text("Checking your games.");
        ProgressBar bar = PUi.progress(a);
        bar.setIndeterminate(true);
        box.group(bar);
        Runnable stop = () -> { if (buildAllRun == run) buildAllRun = null; };
        AlertDialog wait = PUi.sheet(a, "Build all", box).setNegativeButton("Cancel", (d, w) -> stop.run()).create();
        wait.setOnCancelListener(d -> stop.run());
        Runnable show = () -> { if (buildAllRun == run && !a.isFinishing() && !a.isDestroyed()) wait.show(); };
        ui.postDelayed(show, SHEET_MS);
        new Thread(() -> {
            List<LibraryScanner.Title> need = new ArrayList<>(), stale = new ArrayList<>(), unknown = new ArrayList<>();
            List<String> asks = new ArrayList<>();
            Map<String, Boolean> read = new HashMap<>(), answers = new HashMap<>();
            try {
                for (LibraryScanner.Title t : other) {
                    if (buildAllRun != run) return;
                    if (asksFirst(a, t)) asks.add(t.name);
                    else need.add(t);
                }
                for (LibraryScanner.Title t : ready) {
                    if (buildAllRun != run) return;
                    Boolean f = known.get(t.packDir.getPath());
                    if (f == null) f = BuildPipeline.fitsKnown(app, t.launch, t.titleId, t.packDir);
                    if (f == null) unknown.add(t);
                    else answers.put(t.packDir.getPath(), f);
                }
                int n = 0, total = unknown.size();
                for (LibraryScanner.Title t : unknown) {
                    if (buildAllRun != run) return;
                    String line = checkingText(n, total, t.name);
                    int done = n;
                    ui.post(() -> { what.setText(line); bar.setIndeterminate(false); bar.setMax(total); bar.setProgress(done); });
                    boolean fits = BuildPipeline.upToDateKept(app, t.launch, t.titleId, t.packDir);
                    read.put(t.packDir.getPath(), fits);
                    answers.put(t.packDir.getPath(), fits);
                    n++;
                }
                for (LibraryScanner.Title t : ready) {
                    if (Boolean.FALSE.equals(answers.get(t.packDir.getPath()))) stale.add(t);
                }
            } finally {
                ui.post(() -> {
                    ui.removeCallbacks(show);
                    if (wait.isShowing()) wait.dismiss();
                    for (Map.Entry<String, Boolean> e : read.entrySet()) {
                        if (!packsBuilt.contains(e.getKey())) packFits.put(e.getKey(), e.getValue());
                    }
                    if (buildAllRun != run) return;
                    if (a.isFinishing() || a.isDestroyed()) buildAllRun = null;
                    else answer(a, need, stale, asks, host);
                });
            }
        }, "peanuts-build-all").start();
    }

    static String checkingText(int done, int total, String name) {
        return "Checking your built games: " + (done + 1) + " of " + total
                + (name == null || name.isEmpty() ? "" : ", " + name);
    }

    private void answer(
            Activity a, List<LibraryScanner.Title> need, List<LibraryScanner.Title> stale,
            List<String> asks, Host host) {
        String left = asks.isEmpty() ? "" : "\n\n" + names(asks) + (asks.size() == 1 ? " is" : " are") + " left out: "
                + (asks.size() == 1 ? "its" : "their") + " page asks first, for a file that is gone, an untested game version or an import again.";
        if (need.isEmpty() && stale.isEmpty()) {
            new Sheet(a).setTitle("Build all")
                    .setMessage("Every game is built and up to date with this app version." + left)
                    .setPositiveButton("OK", null)
                    .setOnDismissListener(d -> buildAllRun = null).show();
            return;
        }
        List<String> n = new ArrayList<>(), s = new ArrayList<>();
        for (LibraryScanner.Title t : need) n.add(t.name);
        for (LibraryScanner.Title t : stale) s.add(t.name);
        int total = need.size() + stale.size();
        StringBuilder m = new StringBuilder();
        if (!n.isEmpty()) m.append(n.size() == 1 ? names(n) + " needs a build." : names(n) + " need a build.");
        if (!s.isEmpty()) {
            m.append(m.length() > 0 ? " " : "").append(names(s))
                    .append(s.size() == 1
                            ? " is built, but by an earlier app version, so part of its build is made again."
                            : " are built, but by an earlier app version, so part of each build is made again.");
        }
        m.append(total == 1 ? "" : " They build one after the other.")
                .append(" Before each one the queue waits while the phone is hot, the battery is low or a game runs.")
                .append(left);
        new Sheet(a).setTitle(total == 1 ? "Build 1 game?" : "Build " + total + " games?").setMessage(m)
                .setPositiveButton("Build all", (d, w) -> {
                    List<LibraryScanner.Title> all = new ArrayList<>(need);
                    all.addAll(stale);
                    List<GameSheet.State> states = new ArrayList<>();
                    for (LibraryScanner.Title t : all) {
                        states.add(GameSheet.resumeState(a, t, CompanionPort.forTitle(host.catalog(), t.titleId)));
                    }
                    int queued = host.startBuilds(states);
                    Haptics.play(host.anchor(), queued > 0 ? Haptics.Word.HEAVY : Haptics.Word.REJECT);
                    if (queued > 0) {
                        Toasts.makeText(a, queued == 1 ? "1 game is in the build queue." : queued + " games are in the build queue.", Toast.LENGTH_LONG).show();
                        host.askNotify();
                        host.onQueued();
                    }
                })
                .setNegativeButton("Cancel", null)
                .setOnDismissListener(d -> buildAllRun = null).show();
    }

    static String names(List<String> l) {
        if (l.size() <= 1) return l.isEmpty() ? "" : l.get(0);
        return String.join(", ", l.subList(0, l.size() - 1)) + " and " + l.get(l.size() - 1);
    }

    static Library.Build stoppedBuild(BuildQueue.Item i) {
        Library.Build b = new Library.Build(i.id, i.titleId(), i.name());
        b.failed = true;
        b.error = i.message;
        b.code = i.code;
        b.step = i.step.isEmpty() ? "import" : i.step;
        b.reimport = i.request.replaceNup != null;
        return b;
    }

    static void removeAsk(Activity a, View anchor, BuildQueue.Item i) {
        PUi.confirmDanger(a, "Remove from the queue?",
                i.name() + " leaves the build queue and is not built. Its files do not change, and Build adds it again.",
                "Remove", () -> {
                    boolean ok = BuildPipeline.remove(a, i.id);
                    Haptics.play(anchor, ok ? Haptics.Word.CLICK : Haptics.Word.REJECT);
                    if (!ok) Toasts.makeText(a, i.name() + " is being built now.", Toast.LENGTH_LONG).show();
                });
    }
}
