// Peanuts Native Core v2 - Activity-scoped dual-screen companion display controller
// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 SennNova

package dev.peanuts;

import android.app.Activity;
import android.content.Context;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Display;

import dev.peanuts.settings.CompanionSection;
import dev.peanuts.ui.GameScreen;

/**
 * Activity-scoped controller owning the companion presentation, secondary-display listener,
 * built-in CompanionScreen lifecycle, TV cover mode, and in-game CompanionDialog for a single
 * running GameActivity instance.
 *
 * Replaces static global state in {@link Companion} with one controller instance per game session
 * and a single unified attach / hide / resume / dismiss path for {@link CompanionPresentation}.
 */
public final class CompanionDisplayController {
    private static final int DECIDE_POLL_MS = 200;
    private static final long LOADING_MAX_MS = 60000;
    private static final long DISPLAY_SETTLE_MS = 700;
    private static final long MOVE_HOME_MS = 3000;
    private static final long SCREEN_OPENING_MS = 1500;

    private final Activity game;
    private final String gameName;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final CompanionLifecycleState state = new CompanionLifecycleState();

    private DisplayManager listenerDm;
    private DisplayManager.DisplayListener listener;
    private Context held;
    private CompanionPresentation shown;
    private CompanionDialog here;

    private final Runnable loadingLimit = new Runnable() {
        @Override public void run() {
            if (state.allowed || state.stopped) return;
            boolean preparing = state.preparing;
            if (preparing) {
                ui.postDelayed(this, 1000);
            } else if (!state.preparedSeen) {
                settle();
            } else {
                state.preparedSeen = false;
                ui.postDelayed(this, LOADING_MAX_MS);
            }
            if (preparing) state.preparedSeen = true;
        }
    };

    public CompanionDisplayController(Activity game, String gameName) {
        this.game = game;
        this.gameName = gameName;
    }

    boolean owns(Activity candidate) {
        return candidate != null && candidate == game;
    }

    String runningTitleId() {
        return state.stopped ? null : titleId(game);
    }

    long startedAt() {
        return state.startedAt;
    }

    void preparing(boolean on) {
        state.markPreparing(on);
    }

    boolean screenWanted() {
        return state.screenWanted();
    }

    boolean screenPage() {
        return state.screenPage;
    }

    /** Starts the game hold, display listener, and companion decision loop for this Activity. */
    public void start() {
        if (listener != null) return;
        try { dev.peanuts.pack.PackUpgrade.atGameStart(game); } catch (RuntimeException e) { Log.w(Companion.TAG, "pack upgrade: " + e); }
        int homeId = displayOf(game);
        boolean tvRun = game.getIntent().getBooleanExtra(Screens.TV, false);
        boolean perDisplay = perDisplayFocus();
        int initialPage = firstPage(game);
        state.begin(homeId, tvRun, perDisplay, SystemClock.elapsedRealtime(), initialPage);
        Screens.log(game, "the game starts on display " + state.home);

        DisplayManager dm = (DisplayManager) game.getSystemService(Activity.DISPLAY_SERVICE);
        listener = new DisplayManager.DisplayListener() {
            @Override public void onDisplayAdded(int id) {
                if (state.stopped) return;
                Screens.log(game, "display " + id + " came");
                toTv(id);
                Display d = dm.getDisplay(id);
                if (state.allowed && shown != null && companionOnTv(game) && d != null
                        && Screens.role(game, d) == ScreenRole.TV && !Screens.onTv(game)) {
                    Log.i(Companion.TAG, "a TV or monitor came: the companion moves there (Companion on a TV)");
                    closeWindows();
                }
                if (state.allowed) show(); else if (!state.away) openPage();
                CompanionBeside.update();
            }

            @Override public void onDisplayRemoved(int id) {
                if (state.stopped) return;
                Log.i(Companion.TAG, "display " + id + " went away");
                if (id == state.home && state.screenUp) {
                    state.screenUp = false;
                    CompanionScreen.close();
                    Log.i(Companion.TAG, "the game's display went away: the built-in screen is cleared before Android moves the game there");
                }
                if (id == state.home) state.home = Display.INVALID_DISPLAY;
                if (state.allowed && shown != null && shown.getDisplay().getDisplayId() == id) {
                    dismissPresentation();
                    show();
                }
                if (!state.allowed) {
                    GameScreen.close();
                    if (!state.away) openPage();
                }
                CompanionBeside.update();
                ui.postDelayed(() -> { if (!state.stopped) place(); }, DISPLAY_SETTLE_MS);
            }

            @Override public void onDisplayChanged(int id) {}
        };
        if (dm != null) {
            dm.registerDisplayListener(listener, null);
            listenerDm = dm;
        }
        openPage();
        tellPage("free");
        if (state.wanted == GameScreen.LOADING) ui.postDelayed(loadingLimit, LOADING_MAX_MS);
        decide();
        cover();
        Display tv = PeanutsPrefs.tvPlay(game) && !Screens.onTv(game) ? Screens.tv(game, state.home) : null;
        if (tv != null) toTv(tv.getDisplayId());
        GameHold.start(game, gameName);
        held = game.getApplicationContext();
    }

    /** GameActivity.onStop: takes the companion off the second display and pauses polling cleanly. */
    public void away() {
        if (!state.markAway()) return;
        closeHere();
        CompanionBeside.update();
        tell(game, "away");
        if (CompanionScreen.current != null) {
            CompanionScreen.close();
            Log.i(Companion.TAG, "the game left the foreground: the companion's screen is closed until it is back");
        }
        GameScreen.away();
        if (hidePresentation()) {
            Log.i(Companion.TAG, "the game left the foreground: the companion is off the second display until it is back");
        }
    }

    /** GameActivity.onStart: restores the companion or Peanuts page once the game returns. */
    public void back() {
        if (!state.markBack()) return;
        tellPage("free");
        if (state.wanted >= 0 && !state.hidden) {
            if (GameScreen.mode() < 0) openPage(); else GameScreen.back();
        }
        place();
    }

    /** GameActivity.onTopResumedActivityChanged(true): reconciles game and companion display placement. */
    public void gameOnTop() {
        if (state.stopped || state.away) return;
        place();
    }

    /** GameActivity.onDestroy: releases Presentation, DisplayListener, Handler callbacks, and GameHold. */
    public void stop() {
        tell(held, "stopped");
        closeHere();
        CompanionBeside.stop();
        state.markStopped();
        GameScreen.close();
        ui.removeCallbacksAndMessages(null);
        if (held != null) { GameHold.stop(held); held = null; }
        dismissPresentation();
        CompanionScreen.close();
        if (listenerDm != null && listener != null) {
            try { listenerDm.unregisterDisplayListener(listener); } catch (RuntimeException ignored) {}
        }
        listener = null;
        listenerDm = null;
    }

    /** Four-finger tap toggle: hides/restores companion or Peanuts page via the unified hide/resume path. */
    public Boolean toggleScreen() {
        if (!canToggle()) return null;
        if (!state.hidden) {
            if (screenIsUp()) {
                state.hidden = true;
                GameScreen.away();
                hidePresentation();
                if (state.screenUp && state.screenPage) {
                    state.screenUp = false;
                    state.screenPage = false;
                    CompanionScreen.close();
                }
                tell(game, "none");
                Log.i(Companion.TAG, "four-finger tap: the second screen is Android's until the next one");
                return false;
            }
            if (!state.allowed && state.wanted < 0) state.wanted = GameScreen.PLAYING;
        }
        state.hidden = false;
        Log.i(Companion.TAG, "four-finger tap: the " + (state.allowed ? "companion" : "game's page") + " is back on the second screen");
        if (state.allowed) {
            place();
        } else {
            if (GameScreen.mode() < 0) openPage(); else GameScreen.back();
            tellPage("none");
        }
        return true;
    }

    Boolean screenShown() {
        return canToggle() ? !state.hidden && screenIsUp() : null;
    }

    private boolean canToggle() {
        return !state.stopped && !state.away && listenerDm != null && secondDisplay(game, listenerDm) != null;
    }

    private boolean screenIsUp() {
        return (shown != null && shown.isShowing()) || GameScreen.mode() >= 0 || (state.screenUp && state.screenPage);
    }

    /** Unified hide path: hides the Presentation and stops CompanionPage polling cleanly. */
    private boolean hidePresentation() {
        if (shown == null) return false;
        state.hidePresentation();
        try { shown.hide(); } catch (RuntimeException ignored) {}
        try { shown.pausePage(); } catch (RuntimeException ignored) {}
        return true;
    }

    /** Unified resume path: shows an existing Presentation and requests a fresh frame. */
    private boolean resumePresentation() {
        if (shown == null) return false;
        if (shown.isShowing()) return true;
        try {
            shown.show();
            shown.resumePage();
            state.showPresentation();
            return true;
        } catch (RuntimeException e) {
            Log.w(Companion.TAG, "companion not shown again: " + e);
            dismissPresentation();
            return false;
        }
    }

    /** Unified teardown path: stops page polling and dismisses the Presentation completely. */
    private void dismissPresentation() {
        CompanionPresentation p = shown;
        shown = null;
        state.detachPresentation();
        if (p == null) return;
        try { p.pausePage(); } catch (RuntimeException ignored) {}
        try { p.dismiss(); } catch (RuntimeException ignored) {}
    }

    private void closeWindows() {
        if (state.screenUp) {
            state.screenUp = false;
            CompanionScreen.close();
        }
        dismissPresentation();
    }

    private void place() {
        placeCompanion();
        cover();
        TvPicture.fit(game);
        CompanionBeside.update();
    }

    private void placeCompanion() {
        DisplayManager dm = listenerDm;
        if (dm == null || state.stopped || state.away || game.isFinishing() || game.isDestroyed()) return;
        int g = displayOf(game);
        if (state.home != Display.INVALID_DISPLAY) {
            Display h = dm.getDisplay(state.home);
            if (h == null || !h.isValid()) state.home = Display.INVALID_DISPLAY;
        }
        boolean tried = false;
        if (state.movedHomeAt != 0) {
            if (state.home == Display.INVALID_DISPLAY || g == state.home) state.movedHomeAt = 0;
            else if (SystemClock.uptimeMillis() - state.movedHomeAt < MOVE_HOME_MS) return;
            else tried = true;
        }
        Display sd = shown != null ? shown.getDisplay() : null;
        int on = sd != null ? sd.getDisplayId() : Display.INVALID_DISPLAY;
        switch (ScreenPlace.decide(g, state.home, tried, game.isTaskRoot(), state.allowed, state.screenUp, on)) {
            case ScreenPlace.MOVE_BACK:
                state.movedHomeAt = SystemClock.uptimeMillis();
                if (moveHome(game, state.home)) {
                    Log.i(Companion.TAG, "the game came to the front on display " + g + ", not on display " + state.home + " where it was started: it goes back there");
                    ui.postDelayed(() -> { if (!state.stopped) place(); }, MOVE_HOME_MS + 100);
                    return;
                }
                // fall through: refused
            case ScreenPlace.FOLLOW:
                Log.i(Companion.TAG, "the game stays on display " + g + " (display " + state.home + " refused it or is gone, or the game shares Home's task): the companion takes the other display");
                state.home = Display.INVALID_DISPLAY;
                state.movedHomeAt = 0;
                if (state.allowed) { closeWindows(); show(); }
                return;
            case ScreenPlace.RESHOW:
                Log.i(Companion.TAG, "the companion was on the game's display " + g + ": it moves to the other one");
                closeWindows();
                show();
                return;
            case ScreenPlace.SHOW:
                if (state.hidden) return;
                if (shown != null) {
                    if (resumePresentation()) return;
                }
                if (!state.screenUp || !state.screenPage) {
                    show();
                } else if (!CompanionScreen.inFront() && SystemClock.uptimeMillis() - state.screenOpenedAt > SCREEN_OPENING_MS) {
                    Log.i(Companion.TAG, "the companion's screen was behind another one on its display: it comes to the front");
                    screenToFront();
                }
                return;
            default:
        }
    }

    private void decide() {
        if (state.stopped || game.isFinishing() || game.isDestroyed()) return;
        int rt = Bridge.rtStateSafe();
        boolean developerReadout = PeanutsPrefs.developerReadout(game);
        if (rt == Bridge.RT_PENDING && !developerReadout) {
            ui.postDelayed(this::decide, DECIDE_POLL_MS);
            return;
        }
        if (CompanionSection.secondScreen(game, titleId(game)).equals(CompanionSection.OFF)) {
            Log.i(Companion.TAG, "second screen is Off in this title's settings: companion not shown");
            settle();
            return;
        }
        if (rt != Bridge.RT_LOADED && !developerReadout) {
            Log.i(Companion.TAG, "no companion loaded for this title (state=" + rt + "): the second display is left to Android, not taken over");
            settle();
            return;
        }
        if (rt == Bridge.RT_FAILED) {
            Log.w(Companion.TAG, "a companion package was found but the runtime refused it (see earlier \"peanuts\" logs); "
                    + (developerReadout ? "showing the developer readout instead" : "second display left to Android"));
        }
        state.allowed = true;
        show();
        CompanionBeside.update();
    }

    private void show() {
        DisplayManager dm = listenerDm;
        if (dm == null || shown != null || (state.screenUp && state.screenPage) || state.away || state.hidden
                || state.stopped || game.isFinishing() || game.isDestroyed()) return;
        Display d = companionDisplay(game, dm);
        if (d == null) {
            Log.i(Companion.TAG, "no second display: companion not shown");
            tell(game, "none");
            return;
        }
        if (d.getDisplayId() == Display.DEFAULT_DISPLAY) {
            try {
                boolean wasBlack = state.screenUp;
                state.screenUp = true;
                state.screenPage = true;
                state.screenOpenedAt = SystemClock.uptimeMillis();
                startScreen(game, gameName);
                Log.i(Companion.TAG, "companion on the built-in display (the game is on another one"
                        + (wasBlack ? ", the black screen gives way" : "") + "; per-display focus "
                        + (state.perDisplay ? "on" : "off: this display stays on top, the controller goes to the game through it") + ")");
                state.wanted = CompanionLifecycleState.PAGE_NONE;
                GameScreen.close();
                tell(game, "shown");
            } catch (RuntimeException e) {
                state.screenUp = false;
                Log.w(Companion.TAG, "companion not shown on the built-in display: " + e);
                settle();
            }
            return;
        }
        try {
            CompanionPresentation p = new CompanionPresentation(game, d, gameName);
            p.show();
            shown = p;
            state.attachPresentation(d.getDisplayId());
            Log.i(Companion.TAG, "companion on display " + d.getDisplayId() + " \"" + d.getName() + "\"");
            GameScreen.closeSoon();
            tell(game, "shown");
        } catch (RuntimeException e) {
            Log.w(Companion.TAG, "companion not shown on display " + d.getDisplayId() + ": " + e);
            dismissPresentation();
            settle();
        }
    }

    private void settle() {
        state.wanted = PeanutsPrefs.bottomScreen(game) && PeanutsPrefs.bottomScreenInGames(game) ? GameScreen.PLAYING : -1;
        if (state.wanted < 0) GameScreen.close(); else if (!state.away) openPage();
        tellPage("none");
    }

    private void openPage() {
        if (state.hidden || state.wanted < 0 || listenerDm == null) return;
        Display d = secondDisplay(game, listenerDm);
        if (d != null && d.getDisplayId() != Display.DEFAULT_DISPLAY) {
            GameScreen.open(game, d, titleId(game), gameName, state.wanted);
        }
    }

    private void tellPage(String otherwise) {
        int m = GameScreen.mode();
        tell(game, m == GameScreen.LOADING ? "loading" : m == GameScreen.PLAYING ? "playing" : otherwise);
    }

    private void cover() {
        if (state.stopped || state.away || game.isFinishing() || game.isDestroyed()) return;
        if (!(state.tvRun && Screens.onTv(game))) {
            if (state.screenUp && !state.screenPage) {
                state.screenUp = false;
                CompanionScreen.close();
                Log.i(Companion.TAG, "the game is on a screen of the device again: the black screen goes");
            }
            return;
        }
        if (state.screenUp) {
            if (!state.screenPage && !CompanionScreen.inFront() && SystemClock.uptimeMillis() - state.screenOpenedAt > SCREEN_OPENING_MS) {
                screenToFront();
            }
            return;
        }
        Display builtIn = listenerDm != null ? listenerDm.getDisplay(Display.DEFAULT_DISPLAY) : null;
        if (builtIn == null || !builtIn.isValid()) return;
        if (builtIn.getState() == Display.STATE_OFF) {
            Log.i(Companion.TAG, "the game is on the TV and the system has turned the built-in screen off: nothing of Peanuts goes there");
            return;
        }
        try {
            state.screenUp = true;
            state.screenPage = false;
            state.screenOpenedAt = SystemClock.uptimeMillis();
            startScreen(game, gameName);
            Log.i(Companion.TAG, "the game is on the TV: the built-in screen is black meanwhile");
        } catch (RuntimeException e) {
            state.screenUp = false;
            Log.w(Companion.TAG, "the built-in screen was not made black: " + e);
        }
    }

    private void toTv(int id) {
        DisplayManager dm = listenerDm;
        if (dm == null || state.stopped || state.away || game.isFinishing() || !PeanutsPrefs.tvPlay(game) || Screens.onTv(game)) return;
        Display d = dm.getDisplay(id);
        if (d == null || !d.isValid() || Screens.role(game, d) != ScreenRole.TV) return;
        if (!game.isTaskRoot()) {
            Log.i(Companion.TAG, "a TV or monitor came: the game shares Home's task, so it stays on this screen and starts on the TV next time");
            return;
        }
        if (!moveHome(game, id)) return;
        Log.i(Companion.TAG, "a TV or monitor came: the game moves there (" + Screens.describe(game, d) + ")");
        state.tvRun = true;
        state.home = id;
        state.movedHomeAt = SystemClock.uptimeMillis();
        GameReturn.startedOn(game, id);
        ui.postDelayed(() -> { if (!state.stopped) place(); }, MOVE_HOME_MS + 100);
    }

    void refocusGame() {
        Display d = game.getDisplay();
        if (!state.perDisplay || d == null || state.stopped || state.away || game.isFinishing()) return;
        try {
            game.startActivity(new android.content.Intent(game, game.getClass()).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                            | android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | android.content.Intent.FLAG_ACTIVITY_NO_ANIMATION),
                    android.app.ActivityOptions.makeBasic().setLaunchDisplayId(d.getDisplayId()).toBundle());
        } catch (RuntimeException e) { Log.w(Companion.TAG, "the game's display did not take the focus back: " + e); }
    }

    void screenGone() {
        if (!state.markScreenGone()) return;
        Log.i(Companion.TAG, "the companion's screen was closed on its display: it opens again when the game is back in front");
    }

    boolean gameKey(android.view.KeyEvent e) {
        return !state.stopped && !game.isFinishing() && game.dispatchKeyEvent(e);
    }

    boolean gameMotion(android.view.MotionEvent e) {
        return !state.stopped && !game.isFinishing() && game.dispatchGenericMotionEvent(e);
    }

    void screenTouched() {
        CompanionScreen s = CompanionScreen.current;
        if (state.perDisplay || !screenWanted() || s == null || CompanionScreen.onTop() || s.isFinishing()) return;
        screenToFront();
    }

    @SuppressWarnings("deprecation")
    void gameBack() {
        if (!state.stopped && !game.isFinishing()) game.onBackPressed();
    }

    boolean besideFree() {
        return state.allowed && !state.stopped && !state.away && shown == null
                && !(state.screenUp && state.screenPage) && !Screens.onTv(game) && !Companion.hasSecondDisplay(game);
    }

    String notHere() {
        if (state.stopped || state.away || game.isFinishing()) return "Not now";
        if (shown != null) return "On the TV";
        if (CompanionBeside.on()) return "Beside the game";
        if (state.screenUp && state.screenPage) return "On the device's screen";
        if (!state.allowed) return Bridge.rtStateSafe() == Bridge.RT_PENDING ? "Still loading" : "Did not load";
        return null;
    }

    void openHere() {
        if (here != null || notHere() != null) return;
        here = new CompanionDialog(game, gameName);
        here.setOnDismissListener(d -> here = null);
        try {
            here.show();
        } catch (RuntimeException e) {
            Log.w(Companion.TAG, "the companion's page did not open over the game: " + e);
            here = null;
            return;
        }
        Log.i(Companion.TAG, "the companion's page is open over the game (in-game menu)");
    }

    private void closeHere() {
        if (here == null) return;
        try { here.dismiss(); } catch (RuntimeException ignored) {}
        here = null;
    }

    private static void screenToFront() {
        CompanionScreen s = CompanionScreen.current;
        if (s == null || s.isFinishing()) return;
        try {
            s.startActivity(new android.content.Intent(s, CompanionScreen.class).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                            | android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | android.content.Intent.FLAG_ACTIVITY_NO_ANIMATION),
                    android.app.ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY).toBundle());
        } catch (RuntimeException e) { Log.w(Companion.TAG, "the built-in display did not come to the top: " + e); }
    }

    private static void startScreen(Activity game, String gameName) {
        game.startActivity(new android.content.Intent(game, CompanionScreen.class).putExtra("name", gameName)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK | android.content.Intent.FLAG_ACTIVITY_NO_ANIMATION),
                android.app.ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY).toBundle());
    }

    private static boolean moveHome(Activity game, int id) {
        try {
            game.startActivity(new android.content.Intent(game, game.getClass()).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                            | android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | android.content.Intent.FLAG_ACTIVITY_NO_ANIMATION),
                    android.app.ActivityOptions.makeBasic().setLaunchDisplayId(id).toBundle());
            return true;
        } catch (RuntimeException e) { Log.w(Companion.TAG, "the game could not go back to display " + id + ": " + e); return false; }
    }

    private static void tell(Context c, String state) {
        if (c == null) return;
        Display d = c instanceof Activity ? ((Activity) c).getDisplay() : null;
        try {
            c.sendBroadcast(new android.content.Intent(Companion.STATE).setPackage(c.getPackageName()).putExtra("state", state)
                    .putExtra("game_display", d == null ? Display.INVALID_DISPLAY : d.getDisplayId()));
        } catch (RuntimeException ignored) {}
    }

    private static int firstPage(Activity game) {
        if (!PeanutsPrefs.bottomScreen(game)) return -1;
        String id = titleId(game);
        boolean off = CompanionSection.secondScreen(game, id).equals(CompanionSection.OFF);
        if (!off && companionInstalled(game, id)) return GameScreen.LOADING;
        return PeanutsPrefs.bottomScreenInGames(game) ? GameScreen.PLAYING : -1;
    }

    static boolean companionInstalled(Activity game, String id) {
        String pack = game.getIntent().getStringExtra("pack");
        java.io.File parent = pack == null ? null : new java.io.File(pack).getAbsoluteFile().getParentFile();
        return parent != null && CompanionSection.packageFor(new java.io.File(parent, "peanuts"), id) != null;
    }

    static String titleId(Activity game) {
        return String.valueOf(game.getIntent().getStringExtra("title_id"));
    }

    private static int displayOf(Activity game) {
        Display d = game.getDisplay();
        return d != null ? d.getDisplayId() : Display.DEFAULT_DISPLAY;
    }

    private static boolean perDisplayFocus() {
        try {
            android.content.res.Resources r = android.content.res.Resources.getSystem();
            int id = r.getIdentifier("config_perDisplayFocusEnabled", "bool", "android");
            return id != 0 && r.getBoolean(id);
        } catch (RuntimeException e) { return false; }
    }

    static Display secondDisplay(Activity game, DisplayManager dm) {
        int own = displayOf(game);
        Display second = Screens.deviceScreen(game, dm, own);
        if (own == Display.DEFAULT_DISPLAY || second != null) return second;
        Display builtIn = dm.getDisplay(Display.DEFAULT_DISPLAY);
        return builtIn != null && builtIn.isValid() ? builtIn : null;
    }

    private static Display companionDisplay(Activity game, DisplayManager dm) {
        Display tv = companionOnTv(game) && !Screens.onTv(game) ? Screens.tv(game, displayOf(game)) : null;
        return tv != null ? tv : secondDisplay(game, dm);
    }

    private static boolean companionOnTv(Activity game) {
        return PeanutsPrefs.tvCompanion(game) && !PeanutsPrefs.tvPlay(game);
    }
}
