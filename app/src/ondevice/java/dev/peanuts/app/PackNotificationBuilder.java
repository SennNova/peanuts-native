// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 davdxpx
// Based on upstream Peanuts Native on-device packer by igawa6.

package dev.peanuts.app;

import android.app.Notification;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;

/**
 * Builds foreground and completion notifications for PackService jobs.
 */
final class PackNotificationBuilder {
    private PackNotificationBuilder() {}

    static Notification buildJobNotification(
            Context ctx, String channel, Job j, boolean simulated, boolean alive) {
        Intent open = new Intent(ctx, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        Notification.Builder b = new Notification.Builder(ctx, channel)
                .setSmallIcon(R.drawable.ic_peanut_mono)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_PROGRESS)
                .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                .setContentIntent(PendingIntent.getActivity(
                        ctx, 0, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
        String name = j == null ? "a game" : j.name();
        String sim = simulated ? ", simulated" : "";
        if (j == null) return b.setContentTitle("Building " + name + sim).setContentText("Starting\u2026").build();
        String state = j.state();
        int pct = (int) Math.round(j.overall() * 100);
        int i = j.current();
        if (state.equals("done")) {
            return b.setContentTitle(name + " is ready to play" + sim)
                    .setContentText("Open " + ctx.getString(R.string.app_name) + " and tap Play.")
                    .setAutoCancel(true).build();
        }
        boolean running = state.equals("running") && alive;
        boolean waiting = state.equals("paused") && alive;
        b.setContentTitle((running ? "Building " + name
                : waiting ? "Waiting to build " + name
                : state.equals("failed") ? "Building " + name + " stopped"
                : "Paused: " + name) + sim);
        Intent pause = new Intent(ctx, PackService.class)
                .setAction(PackService.ACTION_PAUSE)
                .putExtra(PackService.EXTRA_FROM, "notification");
        Notification.Action pauseAction = new Notification.Action.Builder(null, "Pause",
                PendingIntent.getService(ctx, 1, pause, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT)).build();
        if (waiting) {
            String why = PrepareText.capital(Job.reasonText(j.reason())) + "."
                    + (j.reasonDetail().isEmpty() ? "" : "\n" + PrepareText.capital(j.reasonDetail()) + ".");
            boolean again = j.canGoOn() && j.hotAgain();
            if (again) why += "\n" + PackPolicy.HOT_AGAIN;
            b.setContentText(again ? PackPolicy.HOT_AGAIN : PrepareText.capital(Job.reasonText(j.reason())) + ".")
                    .setStyle(new Notification.BigTextStyle().bigText(j.stepText() + ", " + pct + " %\n" + why))
                    .setSubText("Step " + (i + 1) + " of " + Job.STEPS.length + ", " + pct + " %")
                    .setOngoing(true);
            Notification.Action goOnAction = null;
            if (j.canGoOn()) {
                Intent goOn = new Intent(ctx, PackService.class)
                        .setAction(PackService.ACTION_GO_ON)
                        .putExtra(PackService.EXTRA_FROM, "notification");
                goOnAction = new Notification.Action.Builder(null, "Go on anyway",
                        PendingIntent.getService(ctx, 3, goOn, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT)).build();
            }
            if (again) b.addAction(goOnAction).addAction(pauseAction);
            else { b.addAction(pauseAction); if (goOnAction != null) b.addAction(goOnAction); }
            return b.build();
        }
        if (running) {
            long d = j.stepDone(i), t = j.stepTotal(i);
            if (t > 1) b.setProgress((int) Math.min(t, Integer.MAX_VALUE), (int) Math.min(d, t), false);
            else b.setProgress(100, pct, false);
            b.setContentText(j.stepText() + j.quietText())
                    .setSubText("Step " + (i + 1) + " of " + Job.STEPS.length + ", " + pct + " %")
                    .setOngoing(true).addAction(pauseAction);
        } else {
            String why = state.equals("failed") ? j.failureSummary() : "Paused: " + Job.reasonText(j.reason()) + ".";
            b.setContentText(j.stepText() + ", " + pct + " %")
                    .setStyle(new Notification.BigTextStyle().bigText(j.stepText() + ", " + pct + " %\n" + why))
                    .setOngoing(false);
            Intent resume = new Intent(ctx, PackService.class)
                    .setAction(PackService.ACTION_START)
                    .putExtra(PackService.EXTRA_JOB, j.file.getPath());
            b.addAction(new Notification.Action.Builder(null, state.equals("failed") ? "Retry" : "Resume",
                    PendingIntent.getForegroundService(ctx, 2, resume, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT)).build());
        }
        return b.build();
    }
}
