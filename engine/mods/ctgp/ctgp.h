// The CTGP Deluxe mod library (libpn_mod_ctgp.so): Mario Kart 8 Deluxe 4.0.1's extra cups (mk8_cups.c) and race HUD additions (mk8_hud.c), behind the
// observation gates of that game's patches.py. The host opens it only when the loaded modules name one of its gates (engine/host/hle_mod.c); it reaches the host
// only through the table dm_mod_init is given (engine/host/dm_mod.h).
#pragma once
#include "dm_input.h"   // the button bits (only those: its functions are the host's, reached through ctgp_host)
#include "dm_mod.h"
#include "pn_core_host_api.h"
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

// The gate numbers of the game's patches.py rows, pinned in release/obs-gates.tsv: a pack keeps the numbers it was rewritten with
enum { OBS_MK8_CUPS = 35, OBS_MK8_HUD = 36 };

extern const dm_mod_host_t *ctgp_host;   // mod_ctgp.c (the tests give their own)
#define LOG(...) ctgp_host->log(__VA_ARGS__)
#define dm_slot_get(s) ((void *)(uintptr_t)ctgp_host->guest_x18())   // only x18's slot is read (s = 18)
#define dm_aoc_usable(i) ctgp_host->aoc_usable(i)
#define dm_pad_raw(n, b, a) ctgp_host->pad_raw(n, b, a)
static inline uint8_t *ctgp_main(uint64_t *size) { return ctgp_host->module_base("main", size); }

static inline const struct PnCoreHostApi *ctgp_core_api(void) {
    if (!ctgp_host || ctgp_host->size < sizeof(dm_mod_host_t) || !ctgp_host->core_api) return NULL;
    return ctgp_host->core_api();
}
static inline const char *ctgp_romfs_overlay(void) {
    const struct PnCoreHostApi *a = ctgp_core_api();
    return a && a->romfs_overlay_dirs ? a->romfs_overlay_dirs(a->ctx) : NULL;
}
static inline const char *ctgp_save_dir(void) {
    const struct PnCoreHostApi *a = ctgp_core_api();
    return a && a->save_dir ? a->save_dir(a->ctx) : NULL;
}
static inline const char *ctgp_coop_mode(void) {
    const struct PnCoreHostApi *a = ctgp_core_api();
    return a && a->coop_mode ? a->coop_mode(a->ctx) : NULL;
}
static inline const char *ctgp_coop_mods(void) {
    const struct PnCoreHostApi *a = ctgp_core_api();
    return a && a->coop_mods_hex ? a->coop_mods_hex(a->ctx) : NULL;
}

void mk8_cups_attach(void);   // mk8_cups.c: its gate and the host hooks
void mk8_hud_attach(void);    // mk8_hud.c: its gate
