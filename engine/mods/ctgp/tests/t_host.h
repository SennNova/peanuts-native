// The host's table for the CTGP mod library's tests (engine/host/dm_mod.h): a main module of the test's (t_main, none by default), the guest's x18 (t_x18),
// player 1's buttons (t_buttons), no add-on content; the gate a file registers lands in g_gate and its hooks in t_hooks
#include "../ctgp.h"
#include <stdarg.h>
static uint8_t *t_main; static void *t_x18; static uint64_t t_buttons;
static void (*g_gate)(uint64_t *, int); static int t_gate_number; static const dm_mod_hooks_t *t_hooks;
static void t_log(const char *fmt, ...) { va_list a; va_start(a, fmt); vfprintf(stderr, fmt, a); fputc('\n', stderr); va_end(a); }
static uint8_t *t_module(const char *name, uint64_t *size) { if (size) *size = t_main ? 16 : 0; return !strcmp(name, "main") ? t_main : NULL; }
static uint64_t t_guest_x18(void) { return (uint64_t)(uintptr_t)t_x18; }
static void t_pad_raw(uint32_t *npad, uint64_t *buttons, int32_t axes[4]) { (void)npad; (void)axes; if (buttons) *buttons = t_buttons; }
static int t_aoc_usable(int index) { (void)index; return 0; }
static int t_gate(const char *name, int number, void (*fn)(uint64_t *, int)) { (void)name; t_gate_number = number; g_gate = fn; return 0; }
static int t_set_hooks(const dm_mod_hooks_t *h) { t_hooks = h; return 0; }
static const char *t_romfs_overlay(void *ctx) { (void)ctx; return getenv("DM_ROMFS_OVERLAY"); }
static const char *t_save_dir(void *ctx) { (void)ctx; return getenv("DM_SAVE"); }
static const char *t_coop_mode(void *ctx) { (void)ctx; return getenv("DM_COOP"); }
static const char *t_coop_mods(void *ctx) { (void)ctx; return getenv("DM_COOP_MODS"); }
static const char *t_cfg_str(void *ctx, const char *key) { (void)ctx; return key ? getenv(key) : NULL; }
static uint32_t t_cfg_gen(void *ctx) { (void)ctx; return 1u; }
static const struct PnCoreHostApi t_core_api_table = {
    .api_version = PN_CORE_HOST_API_VERSION_1,
    .struct_size = (uint32_t)sizeof(struct PnCoreHostApi),
    .romfs_overlay_dirs = t_romfs_overlay,
    .save_dir = t_save_dir,
    .coop_mode = t_coop_mode,
    .coop_mods_hex = t_coop_mods,
    .config_str = t_cfg_str,
    .config_gen = t_cfg_gen,
};
static const struct PnCoreHostApi *t_core_api(void) { return &t_core_api_table; }
static const dm_mod_host_t t_host = {.abi = DM_MOD_ABI, .size = sizeof(dm_mod_host_t), .log = t_log, .module_base = t_module, .guest_x18 = t_guest_x18,
                                     .pad_raw = t_pad_raw, .aoc_usable = t_aoc_usable, .gate = t_gate, .hooks = t_set_hooks, .core_api = t_core_api};
const dm_mod_host_t *ctgp_host = &t_host;
