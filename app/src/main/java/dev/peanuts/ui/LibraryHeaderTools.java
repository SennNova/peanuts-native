// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 davdxpx
// Based on upstream Peanuts Native Android UI by igawa6.

package dev.peanuts.ui;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import dev.peanuts.app.R;

/**
 * Builds Home header actions, header bar tools, dock tools, and header
 * text normalization for Library.
 */
final class LibraryHeaderTools {
    static final int HEADER_CELL = 66;

    interface Actions {
        void onFind(boolean dock);
        void onSort();
        void onNextView(View anchor);
        void onChooseView();
        void onBuildAll();
        View.OnKeyListener keys(Activity a);
    }

    static final class Tools {
        final boolean dock;
        final View find, sort, view, buildAll;
        final TextView findCaption;
        final ImageView viewIcon;

        Tools(Activity a, boolean dock, Actions actions) {
            this.dock = dock;
            find = tool(a, dock, R.drawable.ic_search, "Find", "Find a game",
                    Haptics.on(Haptics.Word.CLICK, v -> actions.onFind(dock)));
            sort = tool(a, dock, R.drawable.ic_sort, "Sort", "Sort",
                    Haptics.on(Haptics.Word.CLICK, v -> actions.onSort()));
            view = tool(a, dock, R.drawable.ic_sort, "View", "View",
                    Haptics.on(Haptics.Word.CLICK, v -> actions.onNextView(dock ? (View) v.getParent() : v)));
            buildAll = tool(a, dock, R.drawable.ic_build, "Build all", "Build all that need it",
                    v -> actions.onBuildAll());
            findCaption = (TextView) ((ViewGroup) find).getChildAt(1);
            findCaption.setMaxWidth(PUi.dp(a, 88));
            findCaption.setEllipsize(TextUtils.TruncateAt.END);
            viewIcon = (ImageView) ((ViewGroup) view).getChildAt(0);
            press(view).setOnLongClickListener(v -> { actions.onChooseView(); return true; });
            View.OnKeyListener keyListener = actions.keys(a);
            for (View t : new View[] {find, sort, view, buildAll}) press(t).setOnKeyListener(keyListener);
        }

        private static View tool(Activity a, boolean dock, int icon, String label, String description, View.OnClickListener l) {
            if (!dock) return HomeBar.item(a, icon, label, description, null, l);
            View t = headerAction(a, icon, label, description, null, l);
            ((ViewGroup) t).getChildAt(0).setBackground(
                    ThemeParts.pressable(a, ThemeParts.Part.BUTTON, Color.TRANSPARENT, PUi.dp(a, 14), 0, 0));
            return t;
        }

        private static View press(View t) {
            return t instanceof HomeBar.Item ? t : ((ViewGroup) t).getChildAt(0);
        }

        void show(Activity a, String findText, int homeView, boolean[] on) {
            View[] all = {find, sort, view, buildAll};
            for (int i = 0; i < all.length; i++) all[i].setVisibility(on[i] ? View.VISIBLE : View.GONE);
            findCaption.setText(findText.isEmpty() ? "Find" : findText);
            if (!dock) findCaption.setVisibility(findText.isEmpty() ? View.GONE : View.VISIBLE);
            press(find).setContentDescription(findText.isEmpty() ? "Find a game" : "Find: " + findText);
            Drawable d = CoverMarks.icon(a, HomeViews.ICONS[homeView], PUi.col(a, R.color.pn_text));
            if (d != null) viewIcon.setImageDrawable(d);
            press(view).setContentDescription("View: " + HomeViews.NAMES[homeView] + ". Press for the next view, hold to choose");
        }
    }

    private LibraryHeaderTools() {}

    static View headerAction(Activity a, int iconRes, String label, String description, Drawable key, View.OnClickListener action) {
        LinearLayout column = new LinearLayout(a);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setGravity(Gravity.CENTER_HORIZONTAL);
        column.setMinimumWidth(PUi.dp(a, HEADER_CELL));
        column.addView(PUi.iconButton(a, iconRes, description, PUi.Kind.TONAL, action));

        TextView caption = PUi.text(a, label, 10, R.color.pn_accent, 700);
        caption.setSingleLine(true);
        caption.setEllipsize(TextUtils.TruncateAt.END);
        caption.setGravity(Gravity.CENTER);
        caption.setPadding(0, PUi.dp(a, 2), 0, 0);
        caption.setMinHeight(PUi.dp(a, 16));
        caption.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        if (key != null) {
            caption.setCompoundDrawablesRelativeWithIntrinsicBounds(key, null, null, null);
            caption.setCompoundDrawablePadding(PUi.dp(a, 4));
        }
        column.addView(caption, PUi.wrap());
        return column;
    }

    static LinearLayout createHeaderBar(Activity a, Tools tools, View.OnKeyListener keys) {
        HomeBar bar = new HomeBar(a);
        bar.keys = keys;
        for (View t : new View[] {tools.find, tools.sort, tools.view, tools.buildAll}) {
            t.setVisibility(View.GONE);
            bar.addView(t);
        }
        bar.addView(UpdateHint.button(a));
        return bar;
    }

    static LinearLayout homeHeader(LinearLayout header) {
        plainText(header);
        oneLine(header);
        Themes.markIn(header);
        return header;
    }

    private static boolean oneLine(View v) {
        if (v instanceof TextView && v.isAccessibilityHeading()) {
            TextView t = (TextView) v;
            int max = Math.round(t.getTextSize());
            t.setMaxLines(1);
            t.setAutoSizeTextTypeUniformWithConfiguration(
                    Math.min(max - 1, PUi.dp(t.getContext(), 13)), max, 1, TypedValue.COMPLEX_UNIT_PX);
            return true;
        }
        if (v instanceof ViewGroup) {
            for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) {
                if (oneLine(((ViewGroup) v).getChildAt(i))) return true;
            }
        }
        return false;
    }

    private static void plainText(View v) {
        if (v instanceof TextView && ((TextView) v).isTextSelectable()) {
            TextView t = (TextView) v;
            t.setTextIsSelectable(false);
            v.setFocusable(false);
            t.setText(t.getText().toString().replace("-", "-\u200B"));
        }
        if (v instanceof ViewGroup) {
            for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) plainText(((ViewGroup) v).getChildAt(i));
        }
    }
}
