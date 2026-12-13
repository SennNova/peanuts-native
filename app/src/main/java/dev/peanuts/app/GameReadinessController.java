// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 davdxpx
// Based on upstream Peanuts Native Android launcher by igawa6.

package dev.peanuts.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Build;
import android.os.Handler;
import android.widget.CheckBox;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Runs the pre-launch Vulkan readiness check and shows the readiness dialog
 * when required GPU features or Android version requirements are missing.
 */
final class GameReadinessController {
    private static final long READINESS_WAIT_MS = 8000;

    interface Host {
        void collectSettingsEnv(String id, Pack pack, List<String> env);
        void onReadyToStart();
        void onFail(String why);
        void onEnd();
    }

    boolean readinessDone;
    boolean triedAnyway;
    int readinessEnv;
    String readinessLine;
    String badDriverLine;
    Map<String, String> rFacts;
    List<Readiness.Check> rChecks;

    private volatile String probeFacts;
    private volatile boolean probeDone;
    private String probedChoice;

    boolean hold(Activity a, Handler ui, TextView overlay, String id, Pack pack, Set<String> protectedKeys, Host host) {
        if (readinessDone) return false;
        File files = a.getExternalFilesDir(null);
        Prefs.pinDriver(a, id);
        List<String> genv = new ArrayList<>();
        host.collectSettingsEnv(id, pack, genv);
        genv.addAll(AdvancedSettings.lines(a, id, protectedKeys));
        genv.addAll(GameRunDiagnostics.quietEnv(new File(files, "env.txt")));
        genv.addAll(GameRunDiagnostics.envLines(Prefs.gameEnv(a, id)));
        genv.addAll(GameRunDiagnostics.quietEnv(new File(files, "env-" + id + ".txt")));
        String[] denv = Readiness.gameEnv(genv, protectedKeys);
        readinessEnv = denv.length;
        probedChoice = probedChoice(a, denv, id);
        overlay.setText(a.getIntent().getStringExtra("name") + ": checking this phone's GPU\u2026");
        final boolean[] answered = {false};
        Runnable decide = () -> {
            if (answered[0] || a.isFinishing()) return;
            answered[0] = true;
            decide(a, id, probeFacts, host);
        };
        new Thread(() -> {
            probeFacts = Native.readiness(denv);
            probeDone = true;
            ui.post(decide);
        }, "nxreadiness").start();
        ui.postDelayed(() -> {
            if (!probeDone) probeFacts = "unchecked=the GPU check did not answer in " + READINESS_WAIT_MS / 1000 + " s";
            decide.run();
        }, READINESS_WAIT_MS);
        return true;
    }

    private static String probedChoice(Activity a, String[] denv, String id) {
        String line = null;
        for (String kv : denv) if (kv.startsWith("DM_VK_DRIVER=")) line = kv;
        GpuDriver.Info i = GpuDriver.selected(a, id);
        String own = i == null ? null : "DM_VK_DRIVER=" + i.dir.getPath();
        return Recommend.probedChoice(line, own, Prefs.driverChoice(a, id));
    }

    private void decide(Activity a, String id, String vulkan, Host host) {
        Profile p = Profile.of(id);
        Map<String, String> f = Readiness.merge(vulkan, ReadinessActivity.ramGib(a), Build.VERSION.SDK_INT);
        if (probedChoice != null) Prefs.rememberFacts(a, probedChoice, vulkan);
        List<Readiness.Check> l = new ArrayList<>();
        Readiness.Check st = Readiness.status(p != null ? p.status : null);
        if (st != null) l.add(st);
        l.addAll(Readiness.evaluate(f, Readiness.parseReqs(p != null ? p.reqs : null)));
        rFacts = f;
        rChecks = l;
        readinessLine = Readiness.summary(id, f, l);
        GpuDriver.Info picked = GpuDriver.selected(a, id);
        boolean ownPick = picked != null && picked.dir.getName().equals(probedChoice);
        KnownDrivers.Bad bad = ownPick ? KnownDrivers.find(f, null, picked.name, picked.description, picked.version) : KnownDrivers.find(f, null);
        badDriverLine = bad == null ? null : KnownDrivers.logLine(bad, ownPick ? picked.label() : null);
        String report = Readiness.report(ReadinessActivity.header(a, (p != null ? p.name + " " : "") + id + " (start-up check)"), f, l);
        try {
            Files.write(new File(a.getExternalFilesDir(null), "readiness-" + id + ".txt").toPath(), report.getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) { }
        readinessDone = true;
        List<Readiness.Check> fails = Readiness.of(l, Readiness.Status.FAIL);
        List<Readiness.Check> warns = Readiness.of(l, Readiness.Status.WARNING);
        String gpu = "GPU: " + Readiness.gpu(f) + "\nMemory: " + f.get("ram_gib") + " GiB as Android reports it.";
        if (!fails.isEmpty()) {
            if (dev.peanuts.build.ShaderCapture.active(a)) { host.onFail(readinessLine); return; }
            StringBuilder m = new StringBuilder("Missing: ");
            for (Readiness.Check c : fails) m.append(c.title).append(", ");
            m.setLength(m.length() - 2);
            boolean placed = false;
            for (Readiness.Check c : fails) {
                placed |= "ext.VK_KHR_map_memory2".equals(c.fact)
                        || "ext.VK_EXT_map_memory_placed".equals(c.fact)
                        || "feature.memoryMapPlaced".equals(c.fact);
            }
            GpuDriver.Info drv = GpuDriver.selected(a, id);
            boolean custom = Readiness.customDriversFit(f);
            boolean android12 = Build.VERSION.SDK_INT < 33 && Readiness.failed(fails, "android.sdk");
            if (android12) m.append(android12Note(custom));
            else if (placed && dev.peanuts.ui.MaliDriver.arm(f)) m.append(dev.peanuts.ui.MaliDriver.advice(drv == null ? null : drv.label(), f));
            else if (placed && drv == null && !custom) {
                m.append(".\n\nThis GPU's own driver has no placed memory maps, so nothing is drawn: the screen stays black while the game runs. "
                        + "The custom drivers the app can install are for Adreno GPUs only, so this phone cannot draw the game yet.");
            } else if (placed) {
                m.append(".\n\nWith this GPU driver (").append(drv == null ? "System" : drv.label()).append(") nothing is drawn: the screen stays black while the game runs. ")
                        .append(drv == null ? "Pick a custom driver that has placed memory maps" : "Pick System (the phone's own driver)")
                        .append(" in Settings \u203a GPU driver, or in this game's Game settings.");
            } else {
                m.append(custom ? ".\n\nThe game may stop or draw wrongly. A custom GPU driver (Settings \u203a GPU driver) may help." : ".\n\nThe game may stop or draw wrongly.");
            }
            showDialog(a, id, "Not ready for this game", m.toString(), details(fails, warns, gpu), report,
                    placed ? "Start anyway (black screen)" : "Try anyway", true, host);
        } else {
            host.onReadyToStart();
        }
    }

    static String android12Note(boolean adreno) {
        return "\n\nAndroid 12: games need Android 13 or newer"
                + (adreno ? ", or a Snapdragon GPU driver that provides Vulkan 1.3 (Settings \u203a GPU driver). Without one the game may stop at start or draw nothing."
                          : ". The custom GPU drivers are for Snapdragon (Adreno) GPUs only, so they cannot help on this phone.")
                + "\n\nThe rest of the app works on Android 12: library, settings, imports and saves.";
    }

    private static String details(List<Readiness.Check> fails, List<Readiness.Check> warns, String gpu) {
        StringBuilder m = new StringBuilder();
        for (Readiness.Check c : fails) m.append("\u2715 ").append(c.title).append(": ").append(c.message).append("\n\n");
        for (Readiness.Check c : warns) m.append("! ").append(c.title).append(": ").append(c.message).append("\n\n");
        return m.append(gpu).toString();
    }

    private static String warnKey(Map<String, String> f, List<Readiness.Check> warns) {
        StringBuilder s = new StringBuilder(Readiness.gpu(f));
        for (Readiness.Check c : warns) s.append('|').append(c.title);
        return Integer.toHexString(s.toString().hashCode());
    }

    private void showDialog(
            Activity a, String id, String title, String msg, String details, String report, String go, boolean required, Host host) {
        CheckBox again = required ? null : new CheckBox(a);
        AlertDialog.Builder b = new dev.peanuts.ui.Sheet(a).setTitle(title).setCancelable(false).setNeutralButton("Details", null);
        if (again == null) b.setMessage(msg);
        else {
            dev.peanuts.ui.Sheet.Body box = new dev.peanuts.ui.Sheet.Body(a);
            box.text(msg + "\n\nDetails are also in Settings \u203a Readiness check.");
            again.setText("Don't show this again");
            box.group(again);
            b.setView(box);
        }
        b.setPositiveButton(go, (d, w) -> {
            if (again != null && again.isChecked()) {
                Prefs.of(a).edit().putString(Prefs.gameKey("readiness_seen", id), warnKey(rFacts, Readiness.of(rChecks, Readiness.Status.WARNING))).apply();
            }
            triedAnyway = required;
            host.onReadyToStart();
        });
        b.setNegativeButton("Back", (d, w) -> host.onEnd());
        AlertDialog d = b.create();
        d.setOnShowListener(x -> d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
            AlertDialog dd = new dev.peanuts.ui.Sheet(a).setTitle("Readiness check").setMessage(details)
                    .setPositiveButton("Close", null).setNeutralButton("Copy report", null).create();
            dd.setOnShowListener(y -> dd.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(u -> ReadinessActivity.copy(a, report)));
            dd.show();
        }));
        d.show();
    }
}
