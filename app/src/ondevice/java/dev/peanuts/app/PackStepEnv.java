// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 davdxpx
// Based on upstream Peanuts Native on-device packer by igawa6.

package dev.peanuts.app;

import android.content.Context;
import android.util.Log;

import dev.peanuts.build.BuildMemory;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;

/**
 * Computes memory-budgeted worker counts and configures PackEngine environment
 * variables for on-device packer steps.
 */
final class PackStepEnv {
    private static final String TAG = "nxpack";

    static final class Prepared {
        final BuildMemory.Plan mem;
        final long ramMb;
        final String pyLib;

        Prepared(BuildMemory.Plan mem, long ramMb, String pyLib) {
            this.mem = mem;
            this.ramMb = ramMb;
            this.pyLib = pyLib;
        }
    }

    interface StepLogger {
        void log(String line);
    }

    private PackStepEnv() {}

    static String capped(String key, String value, BuildMemory.Plan mem) {
        if (key.equals("DMSH_VK_XLATE_J")) return BuildMemory.cap(value, mem.xlate);
        if (key.equals("PN_REWRITE_J")) return BuildMemory.cap(value, mem.workers);
        if (key.equals("J") || key.equals("DMSH_VK_WORKERS") || key.equals("DMSH_VK_PROCS")) return BuildMemory.cap(value, mem.workers);
        return value;
    }

    static Prepared configure(
            Context ctx,
            Job j,
            String s,
            File od,
            File pack,
            File splitScan,
            File xlate,
            String v,
            String absentFile,
            String nupFd,
            String besideDonePath,
            File holdFile,
            File log,
            boolean simulated,
            boolean splitSelected,
            StepLogger logger) throws IOException {
        int workers = Math.max(1, Runtime.getRuntime().availableProcessors() - 2);
        String meminfo = BuildMemory.readMeminfo();
        long ramMb = BuildMemory.meminfoMb(meminfo, "MemTotal");
        long availMb = BuildMemory.meminfoMb(meminfo, "MemAvailable");
        File envRam = new File(od, "env.txt");
        if (envRam.isFile()) {
            for (String l : Files.readAllLines(envRam.toPath(), StandardCharsets.UTF_8)) {
                if (l.startsWith("BUILD_RAM_MB=")) {
                    try { ramMb = Long.parseLong(l.substring(13).trim()); }
                    catch (NumberFormatException ignored) { }
                }
            }
        }
        final BuildMemory.Plan mem = BuildMemory.plan(ramMb, availMb, j.memLevel(), simulated ? 4 : CpuCores.shaderWorkers());
        final int shaderWorkers = mem.workers;
        workers = Math.min(workers, Math.max(1, mem.workers * 2));
        logger.log(s + ": " + mem.why);
        if (j.memLevel() > 0 && (s.equals("split") || s.equals("shaders"))) {
            j.stepNote(s, "slower this time, to use less memory");
        }
        PackEngine.setenv("DM_GAME", j.titleId());
        PackEngine.setenv("DM_REWRITE_J", "1");
        PackEngine.setenv("NX_PACK_JOBS", String.valueOf(workers));
        String pyLib = simulated ? null : ((dalvik.system.BaseDexClassLoader) ctx.getClassLoader()).findLibrary("python3.14");
        PackEngine.setenv("J", s.equals("split") ? String.valueOf(pyLib == null ? 1 : shaderWorkers) : String.valueOf(workers));
        if (s.equals("split")) Log.i(TAG, "split workers: libpython " + pyLib + ", J " + (pyLib == null ? 1 : shaderWorkers));
        String workerCmd = pyLib == null ? "" : "/system/bin/linker64 " + new File(PackNative.repo().getParentFile(), "python/bin/nxpack_worker").getPath();
        PackEngine.setenv("DM_SPLIT_WORKER", workerCmd);
        PackEngine.setenv("PN_REWRITE_J", String.valueOf(pyLib == null ? 1 : mem.workers));
        PackEngine.setenv("LD_LIBRARY_PATH", pyLib == null ? "" : new File(pyLib).getParent());
        PackEngine.setenv("DM_SPLIT_RESUME", splitScan.getPath());
        PackEngine.setenv("DM_SPLIT_SELECTED", s.equals("split") && splitSelected ? "1" : "0");
        PackEngine.setenv("DM_SPLIT_TARGETED", "1");
        PackEngine.setenv("DM_UE_DECODE", j.ueShaders(ctx).getPath());
        PackEngine.setenv("DM_UE_HOST", workerCmd);
        PackEngine.setenv("DM_UE_HOST_LIB", BuildConfig.NX_GENERIC_HOST ? "libnxhost.so" : "libnxhost_" + j.titleId() + ".so");
        for (String kv : dev.peanuts.build.GenericProfile.envLines(ctx, j.titleId())) {
            int eq = kv.indexOf('=');
            PackEngine.setenv(kv.substring(0, eq), kv.substring(eq + 1));
        }
        PackEngine.setenv("DM_UE_MODULES", pack.getPath());
        PackEngine.setenv("PN_REWRITE_BESIDE_DONE", besideDonePath);
        String ooz = pyLib == null ? null : ((dalvik.system.BaseDexClassLoader) ctx.getClassLoader()).findLibrary("unoodle");
        PackEngine.setenv("DM_OODLE_OOZ_LIB", ooz == null ? "" : "libunoodle.so");
        String nxImp = pyLib == null ? null : ((dalvik.system.BaseDexClassLoader) ctx.getClassLoader()).findLibrary("nximport");
        PackEngine.setenv("DM_NXIMPORT_LIB", nxImp == null ? "" : "libnximport.so");
        File nxKeys = dev.peanuts.PeanutsPrefs.keysFile(ctx);
        PackEngine.setenv("DM_NX_KEYS", nxKeys.isFile() ? nxKeys.getPath() : "");
        if (nxKeys.isFile()) dev.peanuts.build.NspDirect.setKeysPath(nxKeys.getPath());
        PackEngine.setenv("DM_SPLIT_DIRECT", "1");
        PackEngine.setenv("DM_PACKER_COMMIT", BuildConfig.NX_COMMIT);
        PackEngine.setenv("NX_PACK_WORK", od.getPath());
        PackEngine.setenv("NX_PACK_VERSION", v);
        PackEngine.setenv("TMPDIR", ctx.getCacheDir().getPath());
        PackEngine.setenv("DM_NUP_FD", nupFd);
        PackEngine.setenv("DMSH_VK_ABSENT_FILE", absentFile);
        PackEngine.setenv("DMSH_VK_RESULTS", xlate.getPath());
        PackEngine.setenv("DMSH_VK_DELTA_FROM", new File(pack, "shaders").getPath());
        PackEngine.setenv("PN_REUSE_DIR", new File(ctx.getNoBackupFilesDir(), "reuse/" + j.titleId()).getPath());
        PackEngine.setenv("XLATE", "libdmsh_xlate.so");
        PackEngine.setenv("SPIRV_VAL", "libSPIRV-Tools-shared.so");
        PackEngine.setenv("DMSH_VK_REQUIRE_ALL", j.tryAnyway() ? "0" : "1");
        PackEngine.setenv("DMSH_VK_ZSTD_LEVEL", "3");   // PEANUTS: the library's modules at zstd 3
        PackEngine.setenv("DMSH_VK_XLATE_J", String.valueOf(Math.min(mem.xlate, 4)));
        PackEngine.setenv("DMSH_VK_PROCS", String.valueOf(shaderWorkers));
        PackEngine.setenv("DMSH_VK_WORKER", workerCmd);
        PackEngine.setenv("DMSH_VK_WORKERS", String.valueOf(pyLib == null ? 1 : shaderWorkers));
        PackEngine.setenv("PN_HOLD_FILE", holdFile.getPath());
        File envFile = new File(od, "env.txt");
        if (envFile.isFile()) {
            for (String l : Files.readAllLines(envFile.toPath(), StandardCharsets.UTF_8)) {
                int eq = l.indexOf('=');
                if (eq > 0 && !l.startsWith("#")) {
                    PackEngine.setenv(l.substring(0, eq).trim(), capped(l.substring(0, eq).trim(), l.substring(eq + 1).trim(), mem));
                    Files.write(log.toPath(), ("[env.txt] " + l.trim() + "\n").getBytes(StandardCharsets.UTF_8), StandardOpenOption.APPEND);
                }
            }
        }
        return new Prepared(mem, ramMb, pyLib);
    }
}
