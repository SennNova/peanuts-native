// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 davdxpx
// Based on upstream Peanuts Native Android launcher by igawa6.

package dev.peanuts.app;

import android.app.Activity;
import android.graphics.Rect;
import android.os.Build;
import android.view.Display;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Builds the launch environment variables for GameActivity from launcher settings,
 * shared fonts, cheats, scene presets, and variant/UI overlays.
 */
final class GameLaunchEnvBuilder {
    static final class SettingsResult {
        String gpuNote;
        boolean gameOwnedAtStart;
        int fpsModeAtStart;
        String fpsVariantAtStart;
        boolean fpsVariantMissing;
        boolean runFill;
        String shapeNote;
        String langNote;
    }

    static final class CheatsResult {
        List<Cheats.Entry> cheatList = Collections.emptyList();
        String cheatNote;
        boolean cheatsMerged;
    }

    static final class SceneResult {
        File sceneOverlay;
        String sceneNote;
        String resNote;
        boolean tuneMainThread;
    }

    private GameLaunchEnvBuilder() {}

    static int displayHz(Activity a) {
        Display d = a.getDisplay();
        int hz = d == null ? 60 : Math.round(d.getRefreshRate());
        return hz >= 30 && hz <= 240 ? hz : 60;
    }

    static int capDisplayHz(Activity a, int maximum) {
        return Math.max(60, Math.min(maximum, Math.max(displayHz(a), Prefs.displayMaxHz(a.getDisplay()))));
    }

    static int onScreen(Activity a, int stored) {
        return FrameRateCaps.onScreen(stored, Prefs.displayMaxHz(a.getDisplay()));
    }

    static int limitRate(Activity a, int stored) {
        return FrameRateCaps.limitRate(stored, Prefs.displayMaxHz(a.getDisplay()));
    }

    static SettingsResult buildSettingsEnv(
            Activity a,
            String id,
            Pack pack,
            List<String> env,
            boolean orientationFixed,
            List<String> unknownNotes,
            List<String> quietNotes) {
        SettingsResult res = new SettingsResult();
        Profile prof = Profile.of(id);
        ScreenMode.env(a, id, env);
        ResScale.env(a, id, env);
        dev.peanuts.Companion.env(a, id, env);
        dev.peanuts.amiibo.AmiiboSwitch.env(a, id, env);   // PN_AMIIBO via AmiiboSwitch
        dev.peanuts.shaders.HostWatch.env(a, id, env);
        if (prof != null) env.addAll(prof.resolutionEnv(Prefs.startWindow(a, id)));
        {
            String tod = Prefs.timeOverride(a);
            if (!tod.isEmpty()) env.add("DM_TIME=" + tod);
        }
        if (prof != null && prof.vegetationDetail && !Prefs.fullVegetation(a, id)) env.add("DM_VK_VEGETATION=0");
        if (prof != null) env.addAll(prof.optionsEnv(optEnv -> Prefs.gameOption(a, id, optEnv)));
        if (env.contains("DM_VK_TU_FLUSHALL=1")) env.add("TU_DEBUG=flushall");
        if (env.contains("DM_VK_BAR_SPLIT=1")) env.add("DM_VK_BAR_KEEP=0");
        Lsfg.env(a, id, env);
        GameUpscaler.env(a, id, env);
        env.add(CrtFilter.line(a, id));
        if (Prefs.drsGame(id)) {
            int[] drs = Prefs.DRS[Prefs.drs(a, id)];
            env.add("DM_DRS=" + drs[0] + "," + drs[1]);
        }
        res.fpsModeAtStart = onScreen(a, Prefs.paceCap(a, id));
        res.fpsVariantAtStart = null;
        res.fpsVariantMissing = false;
        if (prof != null && prof.hasFpsVariant() && Prefs.limited(id) && res.fpsModeAtStart != FrameRateCaps.GAME_OWNED) {
            String fv = prof.fpsVariant(FrameRateCaps.limitRate(res.fpsModeAtStart, Prefs.displayMaxHz(a.getDisplay())));
            if (fv != null && pack != null && pack.variantReady(fv)) {
                res.fpsVariantAtStart = fv;
            } else if (fv != null) {
                res.fpsVariantMissing = true;
                res.fpsModeAtStart = FrameRateCaps.GAME_OWNED;
                String note = "[nxlaunch] frame rate: the build has no complete " + fv + " variant (pack.tsv variant row and " + fv + "/main.patched.bin): started Game owned";
                List<String> to = Prefs.chosenFpsCap(a, id) ? unknownNotes : quietNotes;
                if (!to.contains(note)) to.add(note);
            }
        }
        String mainBuild = BuildCheck.builds(pack).get("main");
        boolean hasFpsPlan = prof == null || prof.fpsLockerPlanMatches(mainBuild);
        res.gameOwnedAtStart = !hasFpsPlan || Prefs.limited(id) && res.fpsModeAtStart == FrameRateCaps.GAME_OWNED;
        if (res.gameOwnedAtStart) env.add("DM_MAIN_HANDOFF_NOTIFY=0");
        else if (prof != null && prof.threadTuningMatches(Build.MODEL, mainBuild)) env.add("DM_MAIN_HANDOFF_NOTIFY=1");
        if (prof != null && !prof.ueMalloc.isEmpty()) env.add("DM_UE_MALLOC=" + prof.ueMalloc);
        if (prof != null && prof.fpsPlan120.isEmpty() && (!prof.fpsLocker.isEmpty() || !prof.fpsLockerPlan.isEmpty()) && !res.gameOwnedAtStart) {
            env.add("DM_FPSLOCKER_INTERVAL=1");
        }
        if (prof != null && hasFpsPlan && !prof.fpsLockerPlan.isEmpty()) env.add("DM_FPSLOCKER_PLAN=" + prof.fpsLockerPlan);
        if (prof != null && prof.fpsPlan120.isEmpty() && !prof.fpsLocker.isEmpty() && !res.gameOwnedAtStart) {
            env.add("DM_FPSLOCKER=" + prof.fpsLocker);
        }
        if (prof != null && !prof.fpsLocks.isEmpty()) env.add("DM_FPS_LOCK_ROWS=" + prof.fpsLocks);
        if (prof != null && !prof.drsFloors.isEmpty()) env.add("DM_DRS_FLOOR_ROWS=" + prof.drsFloors);
        int cap = Prefs.fpsCap(a, id);
        if (res.gameOwnedAtStart) {
            env.add("DM_FPSLOCKER="); env.add("DM_FPSLOCKER_OWNED=1"); env.add("DM_FPSLOCKER_INTERVAL=0");
            env.add("DM_FPS_TARGET=0"); env.add("DM_FPS_LIMIT=0"); env.add("DM_PRESENT_INTERVAL=game");
            env.add("DM_PRESENT_HZ=60"); env.add("DM_VSYNC_HZ=60"); env.add("DM_FPS_DECOUPLE=0");
        } else if (prof != null && !prof.fpsPlan120.isEmpty()) {
            env.addAll(prof.fpsModeEnv(res.fpsModeAtStart));
        } else if (Prefs.paced(id)) {
            int pace = Prefs.paceCap(a, id);
            env.add("DM_PRESENT_INTERVAL=display"); env.add("DM_PRESENT_HZ=" + displayHz(a));
            env.add("DM_FPS_TARGET=0"); env.add("DM_FPS_LIMIT=" + limitRate(a, pace));
            if (!Prefs.decouple(a, id)) env.add("DM_FPS_DECOUPLE=0");
        } else if (Prefs.limited(id)) {
            if (prof != null && prof.usesFpsModeTarget()) env.add("DM_FPS_TARGET=" + prof.fpsModeTarget(res.fpsModeAtStart));
            int maximum = Prefs.paceMax(id);
            if (maximum > 60 || prof != null && prof.optInPresentRate()) {
                int hz = capDisplayHz(a, maximum);
                env.add("DM_PRESENT_HZ=" + hz); env.add("DM_VSYNC_HZ=" + hz);
                if (prof == null || !prof.elapsedFrameStep) env.add("DM_FPS_TARGET=0");
                if (prof != null && (prof.optInPresentRate() || prof.elapsedFrameStep)) env.add("DM_PRESENT_INTERVAL=display");
            }
            if (Prefs.chosenFpsCap(a, id) || FrameRateCaps.ownedBefore(prof)) {
                int pace = Prefs.paceCap(a, id);
                env.add("DM_FPS_LIMIT=" + limitRate(a, pace));
            }
        } else if (cap >= 0) {
            env.add("DM_FPS_TARGET=" + cap);
        }
        if (prof != null && prof.thermalCap) env.add("DM_THERMAL_CAP=1");
        if (prof != null && prof.elapsedFrameStep) env.add("DM_FPS_ELAPSED_STEP=1");
        if (Prefs.steps(id) && Prefs.hold60(a, id)) env.add("DM_FPS_HOLD60=1");
        res.gpuNote = GpuDriver.env(a, id, env);
        dev.peanuts.overlay.Hud.driver(GpuDriver.selected(a, id) != null ? GpuDriver.selected(a, id).label() : Readiness.driverWord(Prefs.facts(a, Recommend.SYSTEM)));
        String ts = Prefs.gpuTs(a, id);
        if (ts != null) env.add("DM_NVN_GPU_TS=" + ts);
        if (Prefs.instancedDraws(a, id)) env.add("DM_VK_INSTANCE=1");
        if (Prefs.classicPasses(a, id)) env.add("DM_VK_CLASSIC_RP=1");
        if (Prefs.skipLayersGame(id) && Prefs.skipLayers(a, id)) env.add("DM_VK_SKIP_FS=" + Prefs.skipLayersKeys(id));
        env.add("DM_VK_PSO_ASYNC=" + (Prefs.psoAsync(a, id) ? 2 : 0));
        if (Prefs.ramSaver(a, id)) { env.add("DM_MEM_FILEBACK=1"); env.add("DM_MEM_FILEBACK_KINDS=shader,texture"); }
        String padMap = Prefs.padMap(a, id);
        if (!padMap.isEmpty()) env.add("DM_PAD_MAP=" + padMap);
        env.add("DM_MOTION_SENS=" + Prefs.motionFactor(a, id));
        if (Prefs.stretch(a, id)) env.add("DM_VK_STRETCH=1");
        String aspect = Prefs.aspect(a, id);
        String variant = aspect == null || Profile.of(id) == null ? null : Profile.of(id).aspectVariant(aspect);
        boolean aspectPlanOk = prof == null || prof.aspectPlanMatches(BuildCheck.builds(pack).get("main"));
        if (prof != null && aspectPlanOk && !prof.aspectPlan.isEmpty()) env.add("DM_ASPECT_PLAN=" + prof.aspectPlan);
        res.runFill = aspectPlanOk && variant == null && ScreenShape.CHOICE.equals(aspect)
                && GameSettings.fillable(Profile.of(id), BuildCheck.builds(pack).get("main"));
        if (res.fpsVariantAtStart != null) {
            env.add("DM_PATCH_VARIANT=" + res.fpsVariantAtStart);
            env.add("DM_PRESENT_INTERVAL=display");
            if (variant != null) {
                res.shapeNote = "[nxlaunch] aspect ratio: the " + variant + " variant is not started with the frame rate's " + res.fpsVariantAtStart + " variant";
            }
            variant = null;
        }
        if (variant != null) {
            env.add("DM_PATCH_VARIANT=" + variant);
            env.add("DM_VK_PICTURE_ASPECT=" + aspect);
        } else if (!aspectPlanOk) {
            res.shapeNote = "[nxlaunch] aspect ratio: the profile's aspect rows are for another game version; 16:9 kept";
        } else if (aspect != null && Profile.of(id) != null && Arrays.asList(Profile.of(id).cameraAspects.split(",")).contains(aspect)) {
            env.add("DM_VK_PICTURE_ASPECT=" + aspect);
        } else if (ScreenShape.CHOICE.equals(aspect) && GameSettings.fillable(Profile.of(id), BuildCheck.builds(pack).get("main"))) {
            Rect b = a.getWindowManager().getCurrentWindowMetrics().getBounds();
            String shape = ScreenShape.ratio(b.width(), b.height(), orientationFixed);
            if (shape != null) env.add("DM_VK_PICTURE_ASPECT=" + shape);
            res.shapeNote = "[nxlaunch] aspect ratio: screen shape, window " + b.width() + "x" + b.height()
                    + (orientationFixed ? " (landscape)" : "") + (shape == null ? ": about 16:9, nothing passed" : " -> " + shape);
        }
        int picSize = Prefs.pictureSize(a, id);
        if (picSize < PictureFit.SIZE_MAX) env.add("DM_VK_PICTURE_SIZE=" + picSize);
        int langs = GameRunDiagnostics.gameLanguages(a.getIntent().getStringExtra("game"));
        String lang = GameLanguage.env(Prefs.gameLang(a, id), GameSettings.phoneTag(), langs);
        if (lang != null) env.add(lang);
        res.langNote = lang != null && !lang.equals(GameLanguage.env(Prefs.gameLang(a, id), GameSettings.phoneTag()))
                ? "[nxlaunch] game language: " + lang + " (the game's NACP languages 0x" + Integer.toHexString(langs) + " lack the one asked for)" : null;
        env.addAll(Users.env(Users.list(a), dev.peanuts.users.WhoPlaysActivity.startUser(a, a.getIntent(), Users.defaultUid(a))));
        return res;
    }

    static CheatsResult buildCheatsEnv(
            Activity a, String id, Pack pack, File packDir, List<File> cheatMods, List<String> env, List<String> unknownNotes) {
        CheatsResult res = new CheatsResult();
        boolean has = Prefs.cheatsGame(id), on = Prefs.cheats(a, id);
        if (!has || !on) return res;
        Set<String> builds = Cheats.builds16(String.join(" ", pack.builds));
        String build = builds.isEmpty() ? null : builds.iterator().next();
        if (build == null) {
            unknownNotes.add("[nxlaunch] Cheats: the pack names no main build; this start runs without cheats");
            return res;
        }
        File folder = CheatsUi.folder(a, id), shipped = Cheats.packFile(packDir, build);
        try {
            Set<String> con = Prefs.cheatsOn(a, id);
            int con0 = con.size();
            List<String> cnotes = new ArrayList<>();
            List<Cheats.Entry> l = ModCheats.install(shipped, folder, build, con, cheatMods, cnotes);
            if (con.size() != con0) Prefs.cheatsOn(a, id, con);
            for (String n : cnotes) unknownNotes.add("[nxlaunch] Cheats: " + n);
            if (l == null) {
                unknownNotes.add("[nxlaunch] Cheats: no cheat file for build " + build + (shipped == null ? " in the pack (Prepare again brings the game's own) and none imported" : ""));
                return res;
            }
            env.addAll(Cheats.env(true, true, folder));
            res.cheatsMerged = true;
            res.cheatList = Cheats.panel(true, true, l);
            res.cheatNote = "[nxlaunch] cheats: " + res.cheatList.size() + " cheats for build " + build
                    + (shipped == null ? " (imported only: the pack has no profile cheat file)" : "") + ", " + Prefs.cheatsOn(a, id).size() + " on";
        } catch (IOException e) {
            unknownNotes.add("[nxlaunch] Cheats: not set up (" + e.getMessage() + "); this start runs without cheats");
        }
        return res;
    }

    static void placeSharedFonts(Activity a, List<String> env, List<String> unknownNotes) {
        try (InputStream fin = a.getAssets().open(GameFonts.ASSET)) {
            File fontDir = new File(a.getFilesDir(), "fonts");
            GameFonts.place(fontDir, GameFonts.STANDARD, Streams.readAll(fin));
            env.add(GameFonts.envLine(fontDir));
        } catch (IOException e) {
            unknownNotes.add("[nxlaunch] the shared font stand-in is not placed (" + e.getMessage() + "): the host uses the phone's own fonts");
        }
        try (InputStream fin = a.getAssets().open(GameFonts.EXT_ASSET)) {
            GameFonts.place(new File(a.getFilesDir(), "fonts"), GameFonts.EXT, Streams.readAll(fin));
        } catch (FileNotFoundException ignored) {
        } catch (IOException e) {
            unknownNotes.add("[nxlaunch] the button-icon font is not placed (" + e.getMessage() + "): button icons in game text draw as '?'");
        }
    }

    static SceneResult applyScenePresets(Activity a, String id, Pack pack, File packDir, List<String> env) {
        SceneResult res = new SceneResult();
        Profile sceneProf = Profile.of(id);
        res.tuneMainThread = sceneProf != null && sceneProf.threadTuningMatches(Build.MODEL, BuildCheck.builds(pack).get("main"));
        List<SceneRes.Preset> scenes = SceneRes.presets(sceneProf);
        List<ResPresets.Preset> resPresets = ResPresets.presets(sceneProf);
        String sceneName = Prefs.startScene(a, id);
        ResPresets.Preset rp = ResPresets.of(resPresets, sceneName);
        if (rp != null) {
            File ov = SceneRes.overlay(pack.scenes, packDir, rp.id);
            if (ov != null) env.add(SceneRes.envLine(ov));
            res.sceneNote = SceneRes.note(rp.id, rp.label + " \u00b7 " + rp.detail(), ov);
            res.sceneOverlay = ov;
        } else if (!scenes.isEmpty()) {
            File ov = SceneRes.overlay(scenes, pack.scenes, packDir, sceneName);
            if (ov != null) env.add(SceneRes.envLine(ov));
            String argLine = SceneRes.argLine(scenes, sceneName);
            if (argLine != null) env.add(argLine);
            res.sceneNote = SceneRes.note(scenes, sceneName, ov);
            res.sceneOverlay = ov;
        }
        res.resNote = resPresets.isEmpty() ? null
                : "[nxlaunch] resolution " + Prefs.resolutionChoice(a, id)
                + (Prefs.resPreset(a, id).isEmpty() ? " (nothing chosen: the earlier settings' match or the default)" : "")
                + ": window " + Prefs.startWindow(a, id) + ", scene " + (sceneName.isEmpty() ? "the game's own palette" : sceneName);
        return res;
    }

    static void appendVariantAndUiOverlays(
            Activity a,
            String id,
            Pack pack,
            File packDir,
            File modHome,
            String fpsVariantAtStart,
            List<String> env,
            List<String> quietNotes) {
        File fpsRomfs = fpsVariantAtStart == null ? null : pack.variantRomfs(fpsVariantAtStart);
        if (fpsRomfs != null) {
            String chain = null;
            for (String kv : env) if (kv.startsWith(SceneRes.ENV + "=")) chain = kv.substring(SceneRes.ENV.length() + 1);
            dev.peanuts.mods.VariantMerge.Result merged = dev.peanuts.mods.VariantMerge.merge(
                    fpsRomfs, pack.variantOriginals(fpsVariantAtStart),
                    dev.peanuts.mods.ModRuntime.romfsDirs(modHome, id, packDir),
                    new File(a.getFilesDir(), "mods_stage/" + id.toUpperCase(Locale.ROOT) + "/variant-romfs"),
                    fpsVariantAtStart);
            for (String n : merged.notes) if (!quietNotes.contains(n)) quietNotes.add(n);
            env.add(SceneRes.ENV + "=" + (merged.root != null ? merged.root.getPath() + ":" : "") + fpsRomfs.getPath()
                    + (chain != null && !chain.isEmpty() ? ":" + chain : ""));
        }
        String uiOverlay = Pack.uiOverlay(pack, packDir, env);
        if (uiOverlay != null) {
            String chain = null;
            for (String kv : env) if (kv.startsWith(SceneRes.ENV + "=")) chain = kv.substring(SceneRes.ENV.length() + 1);
            env.add(SceneRes.ENV + "=" + (chain != null && !chain.isEmpty() ? chain + ":" : "") + uiOverlay);
        }
    }
}
