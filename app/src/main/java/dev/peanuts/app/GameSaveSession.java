// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 davdxpx
// Based on upstream Peanuts Native Android launcher by igawa6.

package dev.peanuts.app;

import android.content.Context;
import android.os.Environment;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Resolves, migrates, locks, recovers, and pre-build backs up the active
 * game's save directory for GameActivity.
 */
final class GameSaveSession {
    static final class State {
        String saveHow = "new";
        String saveNote;
    }

    private static SaveStore.Lock saveLock;
    private static File saveLocked;

    private GameSaveSession() {}

    static File runSave() { return saveLocked; }

    static synchronized void holdLock(File save) throws IOException {
        if (saveLock != null && SaveStore.same(saveLocked, save)) return;
        SaveStore.Lock l = SaveStore.tryLock(save);
        if (l == null) {
            throw new IOException("The save " + save + " is in use: a backup or restore of it is working. Try again when it is done.");
        }
        if (saveLock != null) saveLock.close();
        saveLock = l;
        saveLocked = save;
    }

    static synchronized void releaseLock() {
        if (saveLock != null) {
            try { saveLock.close(); } catch (Exception ignored) { }
            saveLock = null;
            saveLocked = null;
        }
    }

    static File resolveSaveDir(Context ctx, File files, File game, String id, String testSave, State state) throws IOException {
        File priv = new File(files, "save/" + id);
        String chosen = Prefs.folder(ctx, "save_" + id);
        if (testSave == null && chosen == null) {
            String why = AppStorage.saveFolderProblem(ctx, id);
            if (why != null) throw new IOException(why + " " + DefaultSaves.NOT_STARTED);
        }
        File dir = testSave != null ? new File(testSave) : chosen != null ? new File(chosen) : defaultSave(ctx, game, id, state);
        if (testSave == null && chosen != null && !dir.isDirectory()) throw new IOException(GameFile.saveGoneText(dir.getName()));
        holdLock(dir);
        try {
            if (SaveStore.recoverLocked(dir)) state.saveNote = "a save restore or swap that was stopped was finished first";
            String users = UserSaveDirs.recoverUsers(dir);
            if (users != null) state.saveNote = users;
        } catch (IOException e) {
            throw new IOException("The save folder has an unfinished restore that cannot be finished: " + e.getMessage());
        }
        if (testSave != null) {
            if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot create the test save folder " + dir);
            state.saveHow = "DM_SAVE from env-" + id + ".txt (test app)";
            return dir;
        }
        try {
            File root = game.getAbsoluteFile().getParentFile();
            for (String x : new String[] {".old", ".pend1", ".pend2"}) {
                if (new File(dir.getPath() + x).exists()) {
                    state.saveHow = "recovering";
                    return dir;
                }
            }
            if (!dir.isDirectory() && !dir.mkdirs() || !dir.canWrite()) throw new IOException("cannot create " + dir);
            if (chosen == null) DefaultSaves.played(ctx, id, dir);
            if (chosen != null) { state.saveHow = isEmpty(dir) ? "chosen, new" : "chosen"; return dir; }
            if (!isEmpty(dir)) { state.saveHow = "existing"; return dir; }
            if (!isEmpty(priv)) { copyTree(priv, dir); state.saveHow = "migrated"; return dir; }
            File seed = new File(root, "save-seed/" + id);
            if (!isEmpty(seed)) { copyTree(seed, dir); state.saveHow = "seeded"; return dir; }
            return dir;
        } catch (IOException | RuntimeException e) {
            String sf = dev.peanuts.PeanutsPrefs.saveDir(ctx);
            if (chosen == null && sf != null && !sf.isEmpty() && SaveStore.inside(dir, new File(sf))) {
                throw new IOException("The save folder " + dir + " in the saves folder cannot be used (" + e.getMessage() + "). " + DefaultSaves.NOT_STARTED);
            }
            state.saveNote = "save folder " + dir + " unusable (" + e.getMessage() + "), using the app's private folder";
            state.saveHow = isEmpty(priv) ? "new" : "existing";
            return mkdirs(priv);
        }
    }

    private static File defaultSave(Context ctx, File game, String id, State state) {
        File app = AppStorage.save(ctx, id), old = Prefs.oldSaveDefault(game, id);
        if (Prefs.migratedFrom(ctx, id) != null) return app;
        SaveMigrate.Result r = SaveMigrate.migrate(old, app);
        String into = SaveStore.same(app, AppStorage.appSave(ctx, id)) ? "the app's storage" : "your saves folder";
        switch (r.state) {
            case COPIED:
                Prefs.migratedFrom(ctx, id, old.getPath());
                state.saveNote = "copied once from " + old + " (" + r.copied.files + " files, " + SaveStore.size(r.copied.bytes) + ", checked); that folder is kept as it was";
                dev.peanuts.ui.Toasts.makeText(ctx, "Your save was copied into " + into + " (" + app + "). The old folder " + old + " is kept as it was.", Toast.LENGTH_LONG).show();
                return app;
            case FAILED:
                state.saveNote = "not copied into " + into + " (" + r.message + "): this start plays the save in " + old + "; the next start tries again";
                dev.peanuts.ui.Toasts.makeText(ctx, "Your save could not be copied into " + into + " (" + r.message + "). This start plays it where it is, " + old + ".", Toast.LENGTH_LONG).show();
                return old;
            default:
                return app;
        }
    }

    static void beforeNewBuild(
            Context ctx, File save, File game, String id, String saveId, File packDir, String testSave, State state) throws IOException {
        if (testSave != null || "recovering".equals(state.saveHow)) return;
        if (!dev.peanuts.settings.ModsSection.codeModsOn(ctx, id, game, packDir)) return;
        File shared = Prefs.backupsDir(game, saveId), appRoot = AppStorage.root(ctx);
        File backups = SaveZip.export(shared, appRoot, Environment.isExternalStorageManager() && SaveZip.writable(shared))
                ? SaveZip.appBackups(appRoot, saveId) : shared;
        String start = BuildConfig.VERSION_NAME + " " + BuildConfig.NX_COMMIT + "\t" + packDir.getAbsolutePath() + "\t" + save.getAbsolutePath();
        String note;
        try {
            List<SaveStore.Backup> made = SaveStore.beforeNewBuild(
                    save, new ArrayList<>(UserSaveDirs.others(save).values()), backups,
                    new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date()),
                    new File(ctx.getFilesDir(), "save-starts/" + saveId + ".txt"), start);
            if (made.isEmpty()) return;
            note = "backed up before the first start of this build: " + made.get(0).dir + (made.size() > 1 ? " and " + (made.size() - 1) + " more" : "");
        } catch (IOException | RuntimeException e) {
            String why = e.getMessage() != null ? e.getMessage() : e.toString();
            if (!dev.peanuts.build.ModdedBuild.isVariantPack(packDir)) {
                throw new IOException("Your save could not be backed up (" + why + "), so the game does not start without its code mods: it could write over the save you made with them. "
                        + "Back up saves on the game's Saves tab, or wait for the build with mods.");
            }
            note = "not backed up before the first start after an update or a pack change (" + why + ")";
            dev.peanuts.ui.Toasts.makeText(ctx, "Your save could not be backed up before the first start after an update or a pack change: " + why, Toast.LENGTH_LONG).show();
        }
        state.saveNote = state.saveNote == null ? note : state.saveNote + "; " + note;
    }

    static boolean isEmpty(File d) {
        String[] l = d.list();
        return l == null || l.length == 0;
    }

    static File mkdirs(File d) throws IOException {
        if (!d.isDirectory() && !d.mkdirs()) throw new IOException("cannot create " + d);
        return d;
    }

    static void copyTree(File from, File to) throws IOException {
        if (from.isDirectory()) {
            if (!to.isDirectory() && !to.mkdirs()) throw new IOException("cannot create " + to);
            File[] l = from.listFiles();
            if (l != null) for (File f : l) copyTree(f, new File(to, f.getName()));
        } else {
            Files.copy(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
