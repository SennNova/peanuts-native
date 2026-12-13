// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 davdxpx
// Based on upstream Peanuts Native Android UI by igawa6.

package dev.peanuts.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.Toast;

import dev.peanuts.PeanutsPrefs;
import dev.peanuts.app.R;
import dev.peanuts.build.FileChoice;
import dev.peanuts.build.KitNotes;
import dev.peanuts.build.Kits;
import dev.peanuts.build.KitsAhead;
import dev.peanuts.build.UpdateFound;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Kit prompts, update-found dialogs, companion badge, and found-files summary
 * formatting extracted from Library.
 */
final class LibraryKitDialogs {
    private static final String KITS_PAGE = Kits.PAGE;

    private LibraryKitDialogs() {}

    static long today() {
        return System.currentTimeMillis() / 86_400_000L;
    }

    static String updateName(LibraryScanner.Title title, UpdateFound.Found f) {
        String n = title == null ? null : title.profileBuilds.get(f.update);
        return n != null && !n.isEmpty() ? n : String.valueOf(f.update);
    }

    static View[] kitButtons(Activity a, Runnable resume, String titleId) {
        View left = Kits.allowed(a) ? PUi.button(a, "Try again", PUi.Kind.TONAL, v -> resume.run())
                : PUi.button(a, "Allow build kit downloads", PUi.Kind.TONAL, v -> {
                    if (Kits.allow(a, true)) KitsAhead.schedule(a);
                    resume.run();
                });
        return new View[] {left, PUi.button(a, "Use a kit file\u2026", PUi.Kind.SOFT,
                Haptics.on(Haptics.Word.CLICK, v -> kitFile(a, titleId, resume)))};
    }

    static void kitFile(Activity a, String titleId, Runnable taken) {
        String name = Kits.fileName(a, titleId);
        if (name == null) { KitImportUi.pick(a, taken); return; }
        new Sheet(a).setTitle("Use a kit file")
                .setMessage("Download " + name + " on another device, copy it to this one, then pick it here. It is in the release called kits on Peanuts Native's GitHub page.")
                .setPositiveButton("Pick the file", (d, w) -> KitImportUi.pick(a, taken))
                .setNeutralButton("Open that page", (d, w) -> {
                    try { a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(KITS_PAGE))); }
                    catch (RuntimeException e) { Toasts.makeText(a, "This device has no browser.", Toast.LENGTH_LONG).show(); }
                })
                .setNegativeButton("Cancel", null).show();
    }

    static void askKitFix(
            Activity a, String id, String name, String fixKind, File packDir,
            Runnable onRebuild, Runnable onPlayNow) {
        String now = Kits.version(a, id);
        String[] step = Kits.fixStep(fixKind);
        String what = "Build kit " + now + " changes how " + name + " is built. " + step[1] + " Your game files and saves stay as they are.";
        Sheet.Body wrap = new Sheet.Body(a);
        wrap.text(what);
        List<KitNotes.Version> h = Kits.history(a, id);
        if (!h.isEmpty() && h.get(0).version.equals(now)) wrap.group(KitsUi.version(a, null, null, h.get(0).notes, false));
        AlertDialog.Builder d = PUi.sheet(a, "A fix for " + name + " is ready", wrap)
                .setPositiveButton(step[0], (x, w) -> onRebuild.run())
                .setNegativeButton("Play now", (x, w) -> { PeanutsPrefs.kitFixSeen(a, id, today()); onPlayNow.run(); });
        if (!h.isEmpty()) {
            d.setNeutralButton("What's new", (x, w) -> KitsUi.history(a, id, name, Kits.keptVersion(packDir)));
        }
        d.show();
    }

    static void askFound(
            Activity a, String id, String name, LibraryScanner.Title title, UpdateFound.Found f,
            boolean hasGame, Runnable onBuild, Runnable onNotNow, Runnable onPlay) {
        AlertDialog.Builder d = new Sheet(a)
                .setTitle(UpdateFound.what(f, updateName(title, f)))
                .setMessage(UpdateFound.ask(f, name))
                .setPositiveButton("Build", (x, w) -> onBuild.run())
                .setNegativeButton("Not now", (x, w) -> { PeanutsPrefs.foundSeen(a, id, f.key()); onNotNow.run(); });
        if (hasGame) d.setNeutralButton("Play", (x, w) -> onPlay.run());
        d.show();
    }

    static void askUnsignedKit(Activity a, String name, Runnable onRebuild) {
        AlertDialog.Builder d = new Sheet(a).setTitle(name + " needs a signed kit")
                .setMessage("It was built with an unsigned build kit, and Allow unsigned build kits is off. Rebuild it with its signed kit, or turn unsigned kits on again "
                        + "in Settings \u203a App \u203a Build kits. Nothing was deleted.")
                .setNegativeButton("Cancel", null);
        if (onRebuild != null) d.setPositiveButton("Rebuild", (x, w) -> onRebuild.run());
        d.show();
    }

    static View companionBadge(Activity a, boolean aboveStrip) {
        LinearLayout v = new LinearLayout(a);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setGravity(Gravity.CENTER);
        v.setBackground(PUi.round(PUi.col(a, R.color.pn_leaf), PUi.dp(a, 6), 0, 0));
        v.setElevation(PUi.dp(a, 1));
        v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        for (int i = 0; i < 2; i++) {
            View s = new View(a);
            s.setBackground(PUi.round(PUi.col(a, R.color.pn_on_leaf), PUi.dp(a, 1), 0, 0));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(PUi.dp(a, 12), PUi.dp(a, 5));
            if (i > 0) lp.topMargin = PUi.dp(a, 2);
            v.addView(s, lp);
        }
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(PUi.dp(a, 22), PUi.dp(a, 22), Gravity.BOTTOM | Gravity.END);
        int p8 = PUi.dp(a, 8);
        lp.setMargins(p8, p8, p8, aboveStrip ? PUi.dp(a, 20) : p8);
        v.setLayoutParams(lp);
        return v;
    }

    static String foundText(Activity a, LibraryScanner.Title t) {
        if (t == null || t.base == null) return "";
        if (t.versionState == LibraryScanner.VersionState.FILE_GONE) return "Its file is no longer where it was found.";
        LibraryScanner.Source up = LibraryScanner.update(a, t);
        long u = up == null ? 0 : up.version;
        List<String> items = new ArrayList<>();
        items.add(u == 0 && LibraryScanner.baseVersion(t) > 0 ? "the game at " + versionWords(t, LibraryScanner.baseVersion(t)) : "the game");
        if (u > 0) items.add("update " + versionWords(t, u));
        FileChoice c = GameSheet.choice(a, t);
        Set<String> dlc = new HashSet<>();
        for (LibraryScanner.Source d : t.dlcs) if (c.dlc(d.titleId)) dlc.add(d.titleId);
        int n = dlc.size();
        if (n > 0) items.add(n == 1 ? "1 DLC" : n + " DLC");
        StringBuilder s = new StringBuilder("Found ");
        for (int i = 0; i < items.size(); i++) s.append(i == 0 ? "" : i == items.size() - 1 ? " and " : ", ").append(items.get(i));
        s.append('.');
        if (t.versionState == LibraryScanner.VersionState.UNSUPPORTED && t.recommendedVersion > 0) {
            s.append(" This app supports ").append(versionWords(t, t.recommendedVersion)).append('.');
        }
        return s.toString();
    }

    static String versionWords(LibraryScanner.Title t, long v) {
        String d = t.supportedBuilds.get(v);
        if (d != null && !d.isEmpty()) return d;
        return (v & 0xFFFF) == 0 ? "v" + (v >> 16) : "v" + v;
    }
}
