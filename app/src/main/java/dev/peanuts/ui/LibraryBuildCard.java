// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 davdxpx
// Based on upstream Peanuts Native Android UI by igawa6.

package dev.peanuts.ui;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import dev.peanuts.PeanutsPrefs;
import dev.peanuts.app.R;
import dev.peanuts.build.BuildListener;
import dev.peanuts.build.BuildPipeline;
import dev.peanuts.build.BuildQueue;
import dev.peanuts.build.VersionFolder;
import dev.peanuts.folders.FolderKinds;

/**
 * Builds and updates the active/stopped build progress card shown on Home.
 */
final class LibraryBuildCard {
    private static final String GOES_ON = " The build goes on if you leave the app.";

    static final class Handles {
        TextView status;
        TextView body;
        TextView pct;
        Button goOn;
        ProgressBar bar;

        void clear() {
            status = null;
            body = null;
            pct = null;
            goOn = null;
            bar = null;
        }
    }

    interface Host {
        LibraryScanner.Title titleFor(String titleId);
        Bitmap iconFor(String titleId);
        void registerTile(String titleId, TextView tile);
        void openSheet(LibraryScanner.Title t);
        void importAgainWithDlc(LibraryScanner.Title t);
        void tryAnyway(LibraryScanner.Title t);
        void resumeBuild(LibraryScanner.Title t);
        Runnable stopAsk(String name);
        boolean docked();
        void dismissBuild(int buildId);
        void render();
    }

    private LibraryBuildCard() {}

    static CharSequence stepWords(Library.Build b) {
        if (b.failed) return "Build stopped";
        switch (b.step) {
            case "prepare": return PUi.joined("Building", "making the game");
            case "companion": return PUi.joined("Building", "installing the dual-screen companion");
            case "done": return "Ready";
            default: return PUi.joined("Building", "importing the game");
        }
    }

    static View build(
            Activity a,
            Library.Build b,
            Handles h,
            CoverMarks.BuildPill coverPill,
            TextView coverWords,
            TextView factsBuild,
            Host host) {
        LibraryScanner.Title t = host.titleFor(b.titleId);
        String name = t != null ? t.name : b.name;
        LinearLayout c = PUi.card(a);
        int p16 = PUi.dp(a, 16);
        c.setPadding(p16, p16, p16, p16);
        LinearLayout top = PUi.row(a);
        TextView tile = PUi.tile(a, name, 52);
        Bitmap bm = host.iconFor(b.titleId);
        if (bm != null) PUi.tileIcon(tile, bm);
        host.registerTile(b.titleId, tile);
        top.addView(tile);
        LinearLayout info = new LinearLayout(a);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(PUi.dp(a, 14), 0, PUi.dp(a, 4), 0);
        TextView n = PUi.text(a, name, 17, R.color.pn_text, 700);
        n.setMaxLines(2);
        n.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(n);
        CharSequence about = t == null ? "" : PUi.joined(t.versionText(), t.base != null ? t.base.publisher : null);
        if (about.length() > 0) info.addView(PUi.small(a, about));
        h.status = PUi.status(a, "", R.color.pn_accent);
        h.status.setPadding(0, PUi.dp(a, 2), 0, 0);
        info.addView(h.status);
        top.addView(info, PUi.weight());
        top.addView(PUi.more(a, "Manage " + name, Haptics.on(Haptics.Word.CLICK, v -> { if (t != null) host.openSheet(t); })));
        c.addView(top);
        h.body = PUi.body(a, "");
        PUi.add(c, h.body, 12);
        h.bar = Strip.card(a);
        h.bar.setMax(100);
        PUi.add(c, h.bar, 10);
        h.pct = PUi.small(a, "");
        PUi.add(c, h.pct, 6);
        PUi.Details details = PUi.details(a, b.failed ? b.error : "");
        PUi.add(c, details, 4);
        View right;
        View left;
        if (b.failed) {
            Runnable openSheet = () -> { if (t != null) host.openSheet(t); };
            String code = b.reimport && b.step.equals("import") && !BuildListener.OUT_OF_SPACE.equals(b.code)
                    ? BuildListener.FILE_MISSING : b.code;
            switch (code) {
                case BuildListener.ADDON_MISSING: {
                    boolean nup = t != null && t.base != null && t.base.canReimport();
                    if (nup && PeanutsPrefs.addonDirs(a).isEmpty() && !GameSheet.dlcFound(t)) {
                        left = PUi.button(a, "Add a DLC folder", PUi.Kind.TONAL,
                                Haptics.on(Haptics.Word.TICK, v -> LibraryFolders.pick(a, FolderKinds.ADDONS, false)));
                    } else if (nup && GameSheet.dlcFound(t)) {
                        left = PUi.button(a, "Import again with DLC", PUi.Kind.TONAL,
                                Haptics.on(Haptics.Word.TICK, v -> host.importAgainWithDlc(t)));
                    } else {
                        left = PUi.button(a, "Open the game page", PUi.Kind.TONAL,
                                Haptics.on(Haptics.Word.CLICK, v -> openSheet.run()));
                    }
                    right = PUi.button(a, "Try anyway", PUi.Kind.SOFT, v -> PUi.confirmDanger(
                            a, "Try anyway?",
                            "This builds " + name + " without the shaders that come with its DLC. "
                                    + "The base game runs, and what the DLC adds is drawn without them. Import again with DLC makes them later. "
                                    + "Your game files and saves do not change.",
                            "Try anyway", () -> host.tryAnyway(t)));
                    break;
                }
                case BuildListener.FILE_MISSING:
                case BuildListener.FILE_DAMAGED:
                case BuildListener.WRONG_VERSION:
                case BuildListener.INVALID_DUMP:
                case BuildListener.VERSION_UNPLAYABLE:
                    left = PUi.button(a, "Open the game page", PUi.Kind.TONAL,
                            Haptics.on(Haptics.Word.CLICK, v -> openSheet.run()));
                    right = null;
                    break;
                case BuildListener.OUT_OF_SPACE:
                    left = PUi.button(a, "Free up space", PUi.Kind.TONAL, v -> {
                        Haptics.play(v, Haptics.Word.CLICK);
                        try { a.startActivity(new Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS)); }
                        catch (RuntimeException e) { Toasts.makeText(a, "Open Settings \u203a Library \u203a Storage to free some space.", Toast.LENGTH_LONG).show(); }
                    });
                    right = PUi.button(a, "Retry", PUi.Kind.SOFT, Haptics.on(Haptics.Word.CLICK, v -> openSheet.run()));
                    break;
                case BuildListener.NO_KIT: {
                    View[] k = LibraryKitDialogs.kitButtons(a, () -> host.resumeBuild(t), t.titleId);
                    left = k[0];
                    right = k[1];
                    break;
                }
                case BuildListener.STALLED:
                case BuildListener.CANCELLED:
                    left = PUi.button(a, "Resume", PUi.Kind.TONAL, v -> host.resumeBuild(t));
                    right = null;
                    break;
                default:
                    left = PUi.button(a, "Retry", PUi.Kind.TONAL, Haptics.on(Haptics.Word.CLICK, v -> openSheet.run()));
                    right = null;
            }
        } else {
            left = PUi.button(a, "Open Builds", PUi.Kind.TONAL, Haptics.on(Haptics.Word.CLICK, v -> BuildsPage.open(a, b.titleId)));
            right = PUi.button(a, "Stop", PUi.Kind.SOFT, v -> host.stopAsk(name).run());
        }
        PUi.add(c, PUi.pair(a, left, right), 14);
        if (!b.failed) {
            h.goOn = PUi.button(a, "Go on anyway", PUi.Kind.PRIMARY, v -> {
                Haptics.play(v, Haptics.Word.HEAVY);
                BuildPipeline.goOnAnyway(a);
                v.setVisibility(View.GONE);
            });
            h.goOn.setContentDescription("Go on anyway: build " + name + " without pausing for heat");
            h.goOn.setVisibility(View.GONE);
            PUi.add(c, h.goOn, 10);
        }
        if (!b.failed && host.docked()) {
            Button off = PUi.button(a, "Screens off", PUi.Kind.QUIET, Haptics.on(Haptics.Word.CLICK, v -> ScreensOff.show(a)));
            off.setCompoundDrawablesRelativeWithIntrinsicBounds(PUi.icon(a, R.drawable.ic_screens_off, R.color.pn_accent), null, null, null);
            off.setCompoundDrawablePadding(PUi.dp(a, 6));
            PUi.add(c, off, 8, PUi.wrap());
        }
        if (b.failed) {
            LinearLayout quiet = PUi.row(a);
            quiet.addView(PUi.button(a, "Share log", PUi.Kind.QUIET,
                    Haptics.on(Haptics.Word.TICK, v -> BuildLogUi.shareLog(a, b.titleId, name, null, null))), PUi.wrap());
            BuildQueue q = BuildPipeline.queueNow();
            BuildQueue.Item qi = q == null ? null : q.get(b.id);
            if (qi != null && qi.stopped()) {
                LinearLayout.LayoutParams dl = PUi.wrap();
                dl.leftMargin = PUi.dp(a, 8);
                quiet.addView(PUi.button(a, "Dismiss", PUi.Kind.QUIET, v -> {
                    Haptics.play(v, Haptics.Word.TICK);
                    host.dismissBuild(b.id);
                    if (!BuildPipeline.remove(a, b.id)) host.render();
                }), dl);
            }
            PUi.add(c, quiet, 8, PUi.wrap());
        }
        update(a, b, h, coverPill, coverWords, factsBuild, host, true);
        return c;
    }

    static void update(
            Activity a,
            Library.Build b,
            Handles h,
            CoverMarks.BuildPill coverPill,
            TextView coverWords,
            TextView factsBuild,
            Host host,
            boolean fresh) {
        if (coverPill != null && !b.failed) coverPill.percent(b.percent);
        for (TextView w : new TextView[] {coverWords, factsBuild}) {
            if (w == null) continue;
            w.setText(b.failed ? "Build stopped" : PUi.joined("Building", b.percent + " %"));
            w.setTextColor(PUi.col(a, b.failed ? R.color.pn_danger : R.color.pn_accent));
        }
        if (h.status == null) return;
        PUi.status(h.status, stepWords(b), b.failed ? R.color.pn_danger : b.step.equals("done") ? R.color.pn_leaf : R.color.pn_accent);
        if (h.goOn != null) h.goOn.setVisibility(!b.failed && BuildPipeline.goOnOffered(b.titleId) ? View.VISIBLE : View.GONE);
        if (b.failed) {
            String first = b.error.split("\n")[0].trim();
            LibraryScanner.Title bt = host.titleFor(b.titleId);
            boolean btNup = bt != null && bt.base != null && bt.base.canReimport();
            String action = b.reimport && b.step.equals("import") && !BuildListener.OUT_OF_SPACE.equals(b.code)
                    ? " Open the game page and tap Import again."
                    : BuildListener.ADDON_MISSING.equals(b.code)
                            ? (btNup && PeanutsPrefs.addonDirs(a).isEmpty() && !GameSheet.dlcFound(bt)
                                    ? " No update and DLC folder is set. Tap Add a DLC folder, then import the game again."
                                    : btNup && GameSheet.dlcFound(bt)
                                            ? " DLC for this game was found. Tap Import again with DLC to add it."
                                            : " Add the DLC on the game page's DLC card.")
                    : BuildListener.FILE_DAMAGED.equals(b.code) || BuildListener.NO_KIT.equals(b.code) || BuildListener.VERSION_UNPLAYABLE.equals(b.code) ? ""
                    : BuildListener.FILE_MISSING.equals(b.code) ? " Open the game page to pick the file again."
                    : BuildListener.WRONG_VERSION.equals(b.code)
                            ? (first.contains("Build anyway") ? "" : " To try it anyway, open the game page and tap Build anyway. Or choose the version it recommends on its Update card.")
                    : BuildListener.INVALID_DUMP.equals(b.code)
                            ? (bt != null && bt.base != null && VersionFolder.is(bt.base.file) ? "" : " Details says why. Open the game page to check the files, or dump the game again.")
                    : BuildListener.OUT_OF_SPACE.equals(b.code)
                            ? (first.contains("Free up") || first.contains("Free some") ? "" : " Free up some space, then tap Retry.")
                    : BuildListener.STALLED.equals(b.code) || BuildListener.CANCELLED.equals(b.code)
                            ? (first.contains("Resume") ? "" : " Tap Resume to go on from where it stopped.")
                    : BuildListener.TOOL_STOPPED.equals(b.code) || first.contains("Tap ") || first.contains(" tap ") ? "" : " Tap Retry to build again.";
            h.body.setText((first.isEmpty() ? "The build stopped." : first) + action);
            h.bar.setVisibility(View.GONE);
            h.pct.setVisibility(View.GONE);
        } else {
            String d = b.detail.trim();
            h.body.setText((d.isEmpty() ? "Working" : d.endsWith(".") ? d.substring(0, d.length() - 1) : d) + "." + GOES_ON);
            h.bar.setVisibility(View.VISIBLE);
            Motion.progress(h.bar, b.percent, fresh);
            h.pct.setVisibility(View.VISIBLE);
            h.pct.setText(b.percent + " %");
        }
    }
}
