package dev.peanuts;

import android.app.Activity;
import android.hardware.display.DisplayManager;
import android.view.Display;

import dev.peanuts.settings.CompanionSection;

/**
 * Peanuts Native: entry facade for the running game's companion screen, backed by a single
 * Activity-scoped {@link CompanionDisplayController} instance per game session.
 *
 * GameActivity calls {@link #start}, {@link #away}, {@link #back}, {@link #gameOnTop}, and
 * {@link #stop}; all display-listener, Presentation, CompanionScreen, and dialog state lives on
 * the active {@link CompanionDisplayController} and is discarded cleanly on {@link #stop}.
 */
public final class Companion {
    static final String TAG = "peanuts";
    /** To the launcher's bottom screen (BottomScreen, the main process): the second display is the companion's, or will not be */
    public static final String STATE = "dev.peanuts.COMPANION_STATE";

    private static CompanionDisplayController active;

    private Companion() {}

    /** Starts an Activity-scoped controller for {@code game} (stopping any previous controller first). */
    public static void start(Activity game, String gameName) {
        if (active != null && active.owns(game)) return;
        if (active != null) active.stop();
        CompanionDisplayController controller = new CompanionDisplayController(game, gameName);
        active = controller;
        controller.start();
    }

    public static void stop() {
        CompanionDisplayController controller = active;
        active = null;
        if (controller != null) controller.stop();
    }

    /** GameActivity.prewarmTick: the host is preparing shaders before the game starts */
    public static void preparing(boolean on) {
        CompanionDisplayController controller = active;
        if (controller != null) controller.preparing(on);
    }

    /** GameActivity.onStop: takes the companion off the second display until {@link #back}. */
    public static void away() {
        CompanionDisplayController controller = active;
        if (controller != null) controller.away();
    }

    /** GameActivity.onStart: restores the companion when this run had it. */
    public static void back(Activity game) {
        CompanionDisplayController controller = active;
        if (controller != null && controller.owns(game)) controller.back();
    }

    /** GameActivity.onTopResumedActivityChanged: reconciles display placement on return to front. */
    public static void gameOnTop(Activity game) {
        CompanionDisplayController controller = active;
        if (controller != null && controller.owns(game)) controller.gameOnTop();
    }

    /** Four-finger tap toggle on the game screen. */
    public static Boolean toggleScreen(Activity game) {
        CompanionDisplayController controller = active;
        return controller != null && controller.owns(game) ? controller.toggleScreen() : null;
    }

    /** Whether the second display currently shows the companion or Peanuts' page. */
    public static Boolean screenShown(Activity game) {
        CompanionDisplayController controller = active;
        return controller != null && controller.owns(game) ? controller.screenShown() : null;
    }

    /** When this run started (SystemClock.elapsedRealtime): the stats page's run clock. */
    public static long startedAt() {
        CompanionDisplayController controller = active;
        return controller != null ? controller.startedAt() : 0L;
    }

    /** The running game's title ID (null between games): CompanionPage asks it for the game's CRT filter. */
    static String runningTitleId() {
        CompanionDisplayController controller = active;
        return controller != null ? controller.runningTitleId() : null;
    }

    static boolean screenWanted() {
        CompanionDisplayController controller = active;
        return controller != null && controller.screenWanted();
    }

    static boolean screenPage() {
        CompanionDisplayController controller = active;
        return controller != null && controller.screenPage();
    }

    static void refocusGame() {
        CompanionDisplayController controller = active;
        if (controller != null) controller.refocusGame();
    }

    static void screenGone() {
        CompanionDisplayController controller = active;
        if (controller != null) controller.screenGone();
    }

    static boolean gameKey(android.view.KeyEvent e) {
        CompanionDisplayController controller = active;
        return controller != null && controller.gameKey(e);
    }

    static boolean gameMotion(android.view.MotionEvent e) {
        CompanionDisplayController controller = active;
        return controller != null && controller.gameMotion(e);
    }

    static void screenTouched() {
        CompanionDisplayController controller = active;
        if (controller != null) controller.screenTouched();
    }

    static void gameBack() {
        CompanionDisplayController controller = active;
        if (controller != null) controller.gameBack();
    }

    static Display secondDisplay(Activity game, DisplayManager dm) {
        return CompanionDisplayController.secondDisplay(game, dm);
    }

    /** The second display for the game's in-game menu on the bottom screen (dev.peanuts.app.InGamePanel). */
    public static Display second(Activity game, DisplayManager dm) {
        return CompanionDisplayController.secondDisplay(game, dm);
    }

    static boolean besideFree(Activity game) {
        CompanionDisplayController controller = active;
        return controller != null && controller.owns(game) && controller.besideFree();
    }

    public static boolean inMenu(Activity game) {
        String id = CompanionDisplayController.titleId(game);
        return !hasSecondDisplay(game)
                && !CompanionSection.secondScreen(game, id).equals(CompanionSection.OFF)
                && CompanionDisplayController.companionInstalled(game, id);
    }

    /** Why the in-game menu's Companion row cannot open the page now; null when it can. */
    public static String notHere(Activity game) {
        CompanionDisplayController controller = active;
        return controller != null && controller.owns(game) ? controller.notHere() : "Not now";
    }

    /** Opens the companion page over the game from the in-game menu. */
    public static void openHere(Activity game) {
        CompanionDisplayController controller = active;
        if (controller != null && controller.owns(game)) controller.openHere();
    }

    /** Whether the device has a second screen of its own now (a TV or cast does not count). */
    public static boolean hasSecondDisplay(android.content.Context c) {
        try {
            DisplayManager dm = (DisplayManager) c.getSystemService(android.content.Context.DISPLAY_SERVICE);
            return dm == null || Screens.deviceScreen(c, dm, Display.DEFAULT_DISPLAY) != null;
        } catch (RuntimeException e) { return true; }
    }

    /** The game's launch environment: PN_COMPANION=off when the title's Second screen is Off. */
    public static void env(android.content.Context c, String titleId, java.util.List<String> env) {
        if (!CompanionSection.secondScreen(c, titleId).equals(CompanionSection.OFF)) return;
        for (String s : env) if (s.startsWith("PN_COMPANION=")) return;
        env.add("PN_COMPANION=off");
    }
}
