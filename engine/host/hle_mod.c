// Mod libraries (dm_mod.h): a library of its own beside the host serves observation gates no part of the host serves and may take part in the host decisions
// of dm_mod_hooks_t. After the modules are loaded, dm_mod_load looks for gates that the loaded modules name and nothing serves; only then does it open the
// mod libraries this build ships (DM_MOD_LIBS, the names the build passes in: app/host/CMakeLists.txt makes one per engine/mods/<name>) that list one of
// those gates, and calls their init. In every other run nothing is opened, and each dm_mod_* hook below gives the host's own answer (no file redirected,
// none hidden, nothing added to a commit).
// No host header but dm_mod.h and dm_input.h (dm.h brings the platform's): what it needs of the host is declared below, so its test builds on any desktop.
#include "dm_input.h"
#include "dm_mod.h"
#include "../include/pn_core_host_api.h"
#include <dlfcn.h>
#include <stdarg.h>
#if defined(__ANDROID__)
#include <stdatomic.h>
#endif
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#ifndef DM_MOD_LIBS
#define DM_MOD_LIBS ""   // a build with no mod library (the Mac host); a build off Android may name some with the variable DM_MOD_LIBS
#endif
enum { MOD_MAX = 4 };

int dm_aoc_usable(int index);   // hle_fs.c
uint64_t dm_guest_x18(void);    // hle.c, as the next ones (dm.h)
uint8_t *dm_module_base(const char *name, uint64_t *size);
const char *dm_main_build_id(void);
uint64_t vka_frame(void);   // engine/gfx/vk_android: the frame (vka_exec.c), the vertex hook and this thread's viewport request (vka_draw.c)
extern dm_mod_vertex_hook_t vka_vertex_hook;
dm_mod_vp_adjust_t *vka_vp_adjust_get(void);
int gate_obs_present(int id), gate_obs_attached(int id), gate_obs_max(void);
void gate_obs_set(int id, void (*fn)(uint64_t *regs, int param));
#define LOG(...) do { flockfile(stderr); fprintf(stderr, "[dm] " __VA_ARGS__); fputc('\n', stderr); funlockfile(stderr); } while (0)   // as dm.h's
enum { GATES = 256 };   // more than any gate number (OBS_MAX, a gate's low 8 bits)

static const dm_mod_hooks_t *g_hooks[MOD_MAX];
static _Atomic int g_nhooks;
static const char *g_loading = "";   // the library whose init runs (its log lines)

const char *dm_mod_rom_redirect(const char *rest) {
    for (int i = 0; i < g_nhooks; i++) {
        const char *alt = g_hooks[i]->rom_redirect ? g_hooks[i]->rom_redirect(rest) : NULL;
        if (alt) return alt;
    }
    return NULL;
}
void dm_mod_save_commit_extra(const char *name, const char *work_dir) {
    for (int i = 0; i < g_nhooks; i++) if (g_hooks[i]->save_commit_extra) g_hooks[i]->save_commit_extra(name, work_dir);
}
int dm_mod_save_hidden(const char *file) {
    for (int i = 0; i < g_nhooks; i++) if (g_hooks[i]->save_hidden && g_hooks[i]->save_hidden(file)) return 1;
    return 0;
}

static void host_log(const char *fmt, ...) {
    va_list a; va_start(a, fmt);
    flockfile(stderr); fputs("[dm] ", stderr); vfprintf(stderr, fmt, a); fputc('\n', stderr); funlockfile(stderr);
    va_end(a);
}
static int host_gate(const char *name, int number, void (*fn)(uint64_t *, int)) {
    if (number <= 0 || number >= gate_obs_max() || !fn || gate_obs_attached(number)) { LOG("[RED] mod %s: gate %s = %d refused (out of range or already served)", g_loading, name, number); return -1; }
    gate_obs_set(number, fn);
    LOG("mod %s: gate %s = %d", g_loading, name, number);
    return 0;
}
static int host_hooks(const dm_mod_hooks_t *h) {
    if (!h || g_nhooks >= MOD_MAX) return -1;
    g_hooks[g_nhooks] = h; g_nhooks++;
    return 0;
}
static int host_vertex_hook(dm_mod_vertex_hook_t fn) {   // one library's: a second is refused (the draw path calls one hook)
    if (!fn || (vka_vertex_hook && vka_vertex_hook != fn)) { LOG("[RED] mod %s: vertex hook refused (%s)", *g_loading ? g_loading : "library", fn ? "another library's is set" : "none given"); return -1; }
    vka_vertex_hook = fn;
    return 0;
}

#if defined(__ANDROID__)
extern _Atomic uint32_t vka_env_gen __attribute__((weak));
int vka_env_str(const char *key, char *out, size_t n) __attribute__((weak));
#endif

// Single host-side config lookup boundary for mod libraries and peanuts host modules:
// on Android, honors vka_ctl.c live overrides before process environment; on desktop/tests, falls back to process environment.
const char *pn_host_config_str(const char *key) {
    if (!key || !*key) return NULL;
#if defined(__ANDROID__)
    if (&vka_env_str) {
        static __thread char bufs[4][1024];
        static __thread unsigned slot;
        char *buf = bufs[slot++ & 3];
        return vka_env_str(key, buf, sizeof bufs[0]) ? buf : NULL;
    }
#endif
    return getenv(key);
}

uint32_t pn_host_config_gen(void) {
#if defined(__ANDROID__)
    if (&vka_env_gen) return atomic_load(&vka_env_gen);
#endif
    return 1u;
}

static void core_log_line(void *ctx, int32_t level, const char *tag, const char *msg) {
    (void)ctx; (void)level;
    host_log("%s%s%s", tag && *tag ? tag : "", tag && *tag ? ": " : "", msg ? msg : "");
}
static uint64_t core_frame_count(void *ctx) { (void)ctx; return vka_frame(); }
static uint8_t *core_module_base(void *ctx, const char *name, uint64_t *out_size) { (void)ctx; return dm_module_base(name, out_size); }
static const char *core_main_build_id(void *ctx) { (void)ctx; return dm_main_build_id(); }
static uint64_t core_guest_x18(void *ctx) { (void)ctx; return dm_guest_x18(); }
static void core_pad_raw(void *ctx, uint32_t *npad, uint64_t *buttons, int32_t *axes) { (void)ctx; dm_pad_raw(npad, buttons, axes); }
static int32_t core_aoc_usable(void *ctx, int32_t index) { (void)ctx; return dm_aoc_usable(index); }
static int32_t core_register_obs_gate(void *ctx, const char *name, int32_t number, void (*cb)(uint64_t *, int32_t)) { (void)ctx; return host_gate(name, number, cb); }
static const char *core_romfs_overlay_dirs(void *ctx) { (void)ctx; return pn_host_config_str("DM_ROMFS_OVERLAY"); }
static const char *core_save_dir(void *ctx) { (void)ctx; return pn_host_config_str("DM_SAVE"); }
static const char *core_romfs_spec(void *ctx) { (void)ctx; return pn_host_config_str("DM_ROMFS"); }
static const char *core_aoc_dir(void *ctx) { (void)ctx; return pn_host_config_str("DM_AOC_DIR"); }
static const char *core_temp_dir(void *ctx) { (void)ctx; return pn_host_config_str("DM_TEMP"); }
static const char *core_program_id_hex(void *ctx) { (void)ctx; return pn_host_config_str("DM_PROGRAM_ID"); }
static const char *core_full_build_id_hex(void *ctx) { (void)ctx; return pn_host_config_str("PN_BUILD_ID"); }
static const char *core_coop_mode(void *ctx) { (void)ctx; return pn_host_config_str("DM_COOP"); }
static const char *core_coop_mods_hex(void *ctx) { (void)ctx; return pn_host_config_str("DM_COOP_MODS"); }
static const char *core_config_str(void *ctx, const char *key) { (void)ctx; return pn_host_config_str(key); }
static uint32_t core_config_gen(void *ctx) { (void)ctx; return pn_host_config_gen(); }

static const struct PnCoreHostApi g_core_host_api = {
    .api_version = PN_CORE_HOST_API_VERSION_1,
    .struct_size = (uint32_t)sizeof(struct PnCoreHostApi),
    .ctx = NULL,
    .mem_read = NULL,
    .mem_write = NULL,
    .log_line = core_log_line,
    .frame_count = core_frame_count,
    .battery_pct = NULL,
    .romfs_exists = NULL,
    .module_base = core_module_base,
    .main_build_id = core_main_build_id,
    .guest_x18 = core_guest_x18,
    .pad_raw = core_pad_raw,
    .aoc_usable = core_aoc_usable,
    .register_obs_gate = core_register_obs_gate,
    .romfs_overlay_dirs = core_romfs_overlay_dirs,
    .save_dir = core_save_dir,
    .romfs_spec = core_romfs_spec,
    .aoc_dir = core_aoc_dir,
    .temp_dir = core_temp_dir,
    .program_id_hex = core_program_id_hex,
    .full_build_id_hex = core_full_build_id_hex,
    .coop_mode = core_coop_mode,
    .coop_mods_hex = core_coop_mods_hex,
    .config_str = core_config_str,
    .config_gen = core_config_gen,
};
static const struct PnCoreHostApi *host_core_api(void) { return &g_core_host_api; }

static const dm_mod_host_t g_host = {
    .abi = DM_MOD_ABI, .size = sizeof(dm_mod_host_t), .log = host_log, .module_base = dm_module_base, .guest_x18 = dm_guest_x18, .pad_raw = dm_pad_raw,
    .aoc_usable = dm_aoc_usable, .gate = host_gate, .hooks = host_hooks,
    .main_build = dm_main_build_id, .frame = vka_frame, .vertex_hook = host_vertex_hook, .vp_adjust = vka_vp_adjust_get,
    .core_api = host_core_api,
};

// The gates the loaded modules name that nothing serves: 1 for each in need[]
static int unserved(char need[GATES]) {
    int n = 0;
    for (int id = 1; id < gate_obs_max() && id < GATES; id++) n += need[id] = gate_obs_present(id) && !gate_obs_attached(id);
    return n;
}

void dm_mod_load(void) {
    char need[GATES] = {0};
    if (!unserved(need)) return;   // the usual run: no mod library is opened
    const char *names = DM_MOD_LIBS;
#ifndef __ANDROID__
    if (getenv("DM_MOD_LIBS")) names = getenv("DM_MOD_LIBS");   // a desktop build or a test: the libraries' paths
#endif
    char *list = strdup(names), *save = NULL;
    if (!list) { LOG("[RED] mod libraries: no memory for their list"); return; }
    for (char *name = strtok_r(list, ":", &save); name; name = strtok_r(NULL, ":", &save)) {
        void *lib = dlopen(name, RTLD_NOW | RTLD_LOCAL);
        if (!lib) { LOG("[RED] mod %s: not opened (%s)", name, dlerror()); continue; }
        const int *gates = dlsym(lib, DM_MOD_GATES); dm_mod_init_t init = (dm_mod_init_t)dlsym(lib, DM_MOD_INIT);
        int wanted = 0;
        for (int i = 0; gates && gates[i]; i++) wanted |= gates[i] > 0 && gates[i] < GATES && need[gates[i]];
        if (!wanted || !init) { if (!init) LOG("[RED] mod %s: no %s", name, DM_MOD_INIT); dlclose(lib); continue; }   // serves none of this run's gates
        g_loading = name;
        int r = init(&g_host);
        g_loading = "";
        if (r < 0) LOG("[RED] mod %s: its init refused this host (%d)", name, r);
        else LOG("mod %s: loaded", name);
        unserved(need);
    }
    free(list);
    for (int id = 1; id < GATES; id++) if (need[id]) LOG("[RED] observation gate %d: the loaded modules name it and no part of the host or a mod library serves it (the code it stands for does not run)", id);
}
