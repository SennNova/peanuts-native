// Peanuts Native Core v2 - Activity-scoped dual-screen companion lifecycle state machine
// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 SennNova

package dev.peanuts;

/**
 * Plain-Java lifecycle state machine for one {@link CompanionDisplayController} bound to a single
 * GameActivity instance. Keeps zero Android framework dependencies so every attach, hide, resume,
 * display hot-plug/unplug, four-finger toggle, and teardown transition is verified on the JVM.
 */
final class CompanionLifecycleState {
    static final int PHASE_IDLE = 0;
    static final int PHASE_ACTIVE = 1;
    static final int PHASE_AWAY = 2;
    static final int PHASE_STOPPED = 3;

    static final int INVALID_DISPLAY = ScreenPlace.INVALID;
    static final int DEFAULT_DISPLAY = ScreenPlace.DEFAULT;
    static final int PAGE_NONE = -1;

    int phase = PHASE_IDLE;
    boolean allowed;
    boolean away;
    boolean hidden;
    boolean stopped;
    boolean screenUp;
    boolean screenPage;
    boolean tvRun;
    boolean perDisplay = true;
    boolean preparedSeen;
    volatile boolean preparing;

    int wanted = PAGE_NONE;
    int home = INVALID_DISPLAY;
    long movedHomeAt;
    long screenOpenedAt;
    long startedAt;

    boolean presentationAttached;
    boolean presentationVisible;
    int presentationDisplayId = INVALID_DISPLAY;

    void begin(int homeDisplayId, boolean tvRunMode, boolean perDisplayFocus, long startedElapsedMs, int initialPage) {
        phase = PHASE_ACTIVE;
        stopped = false;
        startedAt = startedElapsedMs;
        preparedSeen = false;
        preparing = false;
        allowed = false;
        away = false;
        hidden = false;
        screenUp = false;
        screenPage = false;
        tvRun = tvRunMode;
        home = homeDisplayId;
        movedHomeAt = 0;
        screenOpenedAt = 0;
        perDisplay = perDisplayFocus;
        wanted = initialPage;
        presentationAttached = false;
        presentationVisible = false;
        presentationDisplayId = INVALID_DISPLAY;
    }

    void markPreparing(boolean on) {
        preparing = on;
        if (on) preparedSeen = true;
    }

    boolean markAway() {
        if (stopped || away) return false;
        away = true;
        phase = PHASE_AWAY;
        if (presentationAttached) presentationVisible = false;
        if (screenUp) screenUp = false;
        return true;
    }

    boolean markBack() {
        if (!away) return false;
        away = false;
        if (stopped) return false;
        phase = PHASE_ACTIVE;
        return true;
    }

    void markStopped() {
        stopped = true;
        away = false;
        phase = PHASE_STOPPED;
        wanted = PAGE_NONE;
        screenUp = false;
        screenPage = false;
        tvRun = false;
        presentationAttached = false;
        presentationVisible = false;
        presentationDisplayId = INVALID_DISPLAY;
    }

    void attachPresentation(int displayId) {
        presentationAttached = true;
        presentationVisible = true;
        presentationDisplayId = displayId;
        wanted = PAGE_NONE;
    }

    boolean hidePresentation() {
        if (!presentationAttached || !presentationVisible) return false;
        presentationVisible = false;
        return true;
    }

    boolean showPresentation() {
        if (!presentationAttached || presentationVisible || stopped || away || hidden) return false;
        presentationVisible = true;
        return true;
    }

    boolean detachPresentation() {
        if (!presentationAttached) return false;
        presentationAttached = false;
        presentationVisible = false;
        presentationDisplayId = INVALID_DISPLAY;
        return true;
    }

    boolean canShowPresentation() {
        return !presentationAttached && !(screenUp && screenPage) && !away && !hidden && !stopped;
    }

    boolean canOpenPage() {
        return !hidden && wanted >= 0 && !stopped && !away;
    }

    boolean screenWanted() {
        return screenUp && !stopped && !away;
    }

    boolean screenIsUp(int gameScreenMode) {
        return (presentationAttached && presentationVisible) || gameScreenMode >= 0 || (screenUp && screenPage);
    }

    boolean markScreenGone() {
        if (!screenUp) return false;
        screenUp = false;
        return true;
    }

    boolean handleDisplayRemoved(int displayId) {
        boolean clearedHome = (displayId == home);
        if (clearedHome) {
            home = INVALID_DISPLAY;
            if (screenUp) screenUp = false;
        }
        boolean removedPresentation = presentationAttached && presentationDisplayId == displayId;
        if (removedPresentation) detachPresentation();
        return removedPresentation;
    }
}
