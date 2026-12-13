// Peanuts Native Core v2 - JVM tests for CompanionLifecycleState
// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 SennNova

package dev.peanuts;

public final class CompanionLifecycleStateJvmTest {
    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    public static void main(String[] args) {
        // 1. Fresh start -> attach presentation -> away -> back -> resume -> stop
        CompanionLifecycleState s = new CompanionLifecycleState();
        s.begin(0, false, true, 1234L, 1);
        check(s.phase == CompanionLifecycleState.PHASE_ACTIVE, "active phase after begin");
        check(s.home == 0 && s.startedAt == 1234L && s.wanted == 1, "initial fields");
        check(!s.hidden && !s.away && !s.stopped, "clean flags");

        s.allowed = true;
        check(s.canShowPresentation(), "can attach before first show");
        s.attachPresentation(2);
        check(s.presentationAttached && s.presentationVisible && s.presentationDisplayId == 2, "attached on display 2");
        check(s.wanted == CompanionLifecycleState.PAGE_NONE, "wanted cleared on attach");
        check(!s.canShowPresentation(), "no duplicate attach");
        check(s.screenIsUp(-1), "screenIsUp while presentation visible");

        // Away (Home/Recents) hides presentation idempotently
        check(s.markAway(), "first markAway transitions");
        check(!s.markAway(), "second markAway is idempotent no-op");
        check(s.phase == CompanionLifecycleState.PHASE_AWAY && s.away, "away phase");
        check(s.presentationAttached && !s.presentationVisible, "presentation hidden while away");
        check(!s.screenIsUp(-1), "not up while away");
        check(!s.showPresentation(), "cannot show presentation while away");

        // Back (GameActivity.onStart) restores active phase and allows resume
        check(s.markBack(), "markBack transitions");
        check(!s.markBack(), "second markBack is idempotent no-op");
        check(s.phase == CompanionLifecycleState.PHASE_ACTIVE && !s.away, "active after back");
        check(s.showPresentation(), "resume presentation after back");
        check(s.presentationVisible, "visible after resume");

        // 2. Four-finger toggle hide/show
        s.hidden = true;
        check(s.hidePresentation(), "hide on four-finger toggle");
        check(!s.hidePresentation(), "second hide is no-op");
        check(!s.canOpenPage(), "cannot open page while hidden");
        check(!s.showPresentation(), "cannot show while hidden");
        s.hidden = false;
        check(s.showPresentation(), "show restored after second four-finger tap");

        // 3. Hot-unplug of secondary display detaches cleanly, allowing reattach on hot-plug
        check(!s.handleDisplayRemoved(99), "unrelated display removal keeps presentation");
        check(s.presentationAttached, "still attached after unrelated removal");
        check(s.handleDisplayRemoved(2), "display 2 removal detaches presentation");
        check(!s.presentationAttached && s.presentationDisplayId == CompanionLifecycleState.INVALID_DISPLAY, "detached cleanly");
        check(s.canShowPresentation(), "ready to reattach when display returns");
        s.attachPresentation(3);
        check(s.presentationAttached && s.presentationDisplayId == 3, "reattached on display 3");

        // 4. Built-in CompanionScreen & home display removal
        s.screenUp = true;
        s.screenPage = true;
        check(s.screenWanted(), "screenWanted while active");
        check(s.markScreenGone(), "screenGone resets screenUp");
        check(!s.markScreenGone(), "second screenGone is no-op");
        check(!s.screenWanted(), "screenWanted false after screenGone");

        s.screenUp = true;
        s.handleDisplayRemoved(0);
        check(s.home == CompanionLifecycleState.INVALID_DISPLAY && !s.screenUp, "home removal clears home and screenUp");

        // 5. Stop / Activity destroy tears everything down cleanly
        s.markStopped();
        check(s.stopped && s.phase == CompanionLifecycleState.PHASE_STOPPED, "stopped phase");
        check(!s.presentationAttached && !s.presentationVisible, "presentation cleared on stop");
        check(!s.screenWanted() && !s.canShowPresentation() && !s.canOpenPage(), "inactive after stop");
        check(!s.markAway() && !s.markBack(), "away/back ignored after stop");

        // 6. New Activity gets fresh isolated state
        CompanionLifecycleState next = new CompanionLifecycleState();
        next.begin(0, false, true, 5678L, -1);
        check(!next.stopped && !next.allowed && !next.presentationAttached && next.startedAt == 5678L, "isolated next session");

        System.out.println("ok");
    }
}
