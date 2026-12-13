// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 davdxpx
// Based on upstream Peanuts Native Android UI by igawa6.

package dev.peanuts.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.Switch;

import dev.peanuts.PeanutsPrefs;
import dev.peanuts.app.R;

import java.util.function.Consumer;

/**
 * Dialog builders for Library sorting, title search, and Home view selection.
 */
final class LibraryDialogs {
    private LibraryDialogs() {}

    static void sortDialog(Activity a, Runnable onChanged) {
        String cur = PeanutsPrefs.librarySort(a);
        Sheet.Body wrap = new Sheet.Body(a);
        RadioGroup g = new RadioGroup(a);
        for (int i = 0; i < LibrarySort.MODES.length; i++) {
            RadioButton rb = new RadioButton(a);
            rb.setId(View.generateViewId());
            rb.setText(LibrarySort.HINTS[i] == null ? LibrarySort.LABELS[i] : PUi.joined(LibrarySort.LABELS[i], LibrarySort.HINTS[i]));
            rb.setMinHeight(PUi.dp(a, 48));
            rb.setTag(LibrarySort.MODES[i]);
            g.addView(rb);
            if (i == LibrarySort.index(cur)) rb.setChecked(true);
        }
        wrap.group(g);
        Switch apart = new Switch(a);
        apart.setText("Keep Ready, Build needed and Not supported yet apart");
        apart.setChecked(PeanutsPrefs.librarySortGrouped(a));
        apart.setMinHeight(PUi.dp(a, 48));
        wrap.group(apart);
        g.setOnCheckedChangeListener((x, id) -> {
            View v = g.findViewById(id);
            if (v == null) return;
            Haptics.play(v, Haptics.Word.CLICK);
            PeanutsPrefs.librarySort(a, (String) v.getTag());
            onChanged.run();
        });
        apart.setOnCheckedChangeListener((x, on) -> {
            Haptics.play(x, Haptics.Word.CLICK);
            PeanutsPrefs.librarySortGrouped(a, on);
            onChanged.run();
        });
        PUi.sheet(a, "Sort", wrap).setPositiveButton("Done", null).show();
    }

    static void findDialog(Activity a, String currentFind, Consumer<String> onApply) {
        EditText e = new EditText(a);
        e.setHint("A game's name");
        e.setText(currentFind);
        e.setSingleLine(true);
        e.setSelection(currentFind.length());
        Sheet.Body wrap = new Sheet.Body(a);
        wrap.group(e);
        AlertDialog d = PUi.sheet(a, "Find", wrap)
                .setPositiveButton("Find", (x, w) -> onApply.accept(e.getText().toString().trim()))
                .setNegativeButton("Cancel", null)
                .setNeutralButton(currentFind.isEmpty() ? null : "Clear", (x, w) -> onApply.accept(""))
                .create();
        e.setOnEditorActionListener((v, id, ev) -> {
            d.dismiss();
            onApply.accept(e.getText().toString().trim());
            return true;
        });
        d.show();
        e.requestFocus();
    }

    static void chooseView(Activity a, Runnable after) {
        int cur = HomeViews.of(PeanutsPrefs.homeView(a));
        Sheet.Body wrap = new Sheet.Body(a);
        RadioGroup g = new RadioGroup(a);
        for (int i = 0; i < HomeViews.COUNT; i++) {
            RadioButton rb = new RadioButton(a);
            rb.setId(View.generateViewId());
            rb.setText(HomeViews.NAMES[i]);
            rb.setMinHeight(PUi.dp(a, 48));
            rb.setTag(i);
            Drawable d = CoverMarks.icon(a, HomeViews.ICONS[i], PUi.col(a, R.color.pn_text));
            if (d != null) {
                rb.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, d, null);
                rb.setCompoundDrawablePadding(PUi.dp(a, 12));
            }
            g.addView(rb, new RadioGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            if (i == cur) rb.setChecked(true);
        }
        wrap.group(g);
        AlertDialog[] dlg = new AlertDialog[1];
        g.setOnCheckedChangeListener((x, id) -> {
            View v = g.findViewById(id);
            if (v == null) return;
            Haptics.play(v, Haptics.Word.CLICK);
            PeanutsPrefs.homeView(a, HomeViews.KEYS[(Integer) v.getTag()]);
            if (after != null) after.run();
            if (dlg[0] != null) v.postDelayed(dlg[0]::dismiss, 160);
        });
        dlg[0] = PUi.sheet(a, "Home view", wrap).setNegativeButton("Cancel", null).show();
    }
}
