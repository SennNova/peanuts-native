// Peanuts Native Core v2 — Core Host API v1 Table
// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 davdxpx

use core::ffi::{c_char, c_void, CStr};
use core::mem::size_of;
use core::ptr::null_mut;

/// ABI version 1 for [`PnCoreHostApi`] and [`crate::PnRuntimeExtension`].
pub const PN_CORE_HOST_API_VERSION_1: u32 = 1;

/// Versioned host capability table exposed by the Horizon/Vulkan host to `rt-companion`
/// and modular native runtime extensions (`PnRuntimeExtension`).
#[repr(C)]
#[derive(Clone, Copy)]
pub struct PnCoreHostApi {
    /// Must equal [`PN_CORE_HOST_API_VERSION_1`].
    pub api_version: u32,
    /// Must equal `sizeof(PnCoreHostApi)` (at least the v1 layout size).
    pub struct_size: u32,
    /// Opaque host context pointer passed back to every host callback.
    pub ctx: *mut c_void,
    /// Copies `len` guest bytes at `addr` into `out_buf`. Returns non-zero (`1`) on success, `0` on fault/unmapped.
    pub mem_read: Option<
        unsafe extern "C" fn(ctx: *mut c_void, addr: u64, out_buf: *mut u8, len: usize) -> i32,
    >,
    /// Writes `len` bytes from `data` to guest `addr`. Returns non-zero (`1`) on success, `0` on failure.
    pub mem_write: Option<
        unsafe extern "C" fn(ctx: *mut c_void, addr: u64, data: *const u8, len: usize) -> i32,
    >,
    /// Emits a structured diagnostic line (`level`: 0=trace .. 5=critical).
    pub log_line: Option<
        unsafe extern "C" fn(ctx: *mut c_void, level: i32, tag: *const c_char, msg: *const c_char),
    >,
    /// Returns the total number of presented game frames.
    pub frame_count: Option<unsafe extern "C" fn(ctx: *mut c_void) -> u64>,
    /// Returns battery percentage (`0..=100`), or `-1` if unavailable; writes `0`/`1` into `out_charging` when non-null.
    pub battery_pct: Option<unsafe extern "C" fn(ctx: *mut c_void, out_charging: *mut i32) -> i32>,
    /// Returns `1` if `rel_path` exists in the active RomFS / layered mod VFS, `0` otherwise.
    pub romfs_exists: Option<unsafe extern "C" fn(ctx: *mut c_void, rel_path: *const c_char) -> i32>,
    /// Returns the loaded guest module base (`name`, e.g. `"main"`) and optional `out_size`, or null if unloaded.
    pub module_base: Option<
        unsafe extern "C" fn(ctx: *mut c_void, name: *const c_char, out_size: *mut u64) -> *mut u8,
    >,
    /// Returns the main module's build ID as hex (`""` before load).
    pub main_build_id: Option<unsafe extern "C" fn(ctx: *mut c_void) -> *const c_char>,
    /// Returns the guest's x18 register slot at an observation gate.
    pub guest_x18: Option<unsafe extern "C" fn(ctx: *mut c_void) -> u64>,
    /// Reads player 1's raw controller state before companion gating (`out_axes` points to 4 `i32`s).
    pub pad_raw: Option<
        unsafe extern "C" fn(
            ctx: *mut c_void,
            out_npad: *mut u32,
            out_buttons: *mut u64,
            out_axes: *mut i32,
        ),
    >,
    /// Returns non-zero if add-on content `index` is present and usable.
    pub aoc_usable: Option<unsafe extern "C" fn(ctx: *mut c_void, index: i32) -> i32>,
    /// Registers an observation gate handler (`0` on success, `-1` if out of range or already attached).
    pub register_obs_gate: Option<
        unsafe extern "C" fn(
            ctx: *mut c_void,
            name: *const c_char,
            number: i32,
            callback: Option<unsafe extern "C" fn(*mut u64, i32)>,
        ) -> i32,
    >,
    /// Returns colon-separated RomFS overlay directories (`DM_ROMFS_OVERLAY`), or null if none.
    pub romfs_overlay_dirs: Option<unsafe extern "C" fn(ctx: *mut c_void) -> *const c_char>,
    /// Returns the active title save directory (`DM_SAVE`), or null if unset.
    pub save_dir: Option<unsafe extern "C" fn(ctx: *mut c_void) -> *const c_char>,
    /// Returns the RomFS root path or `.nup`/`nsp:` spec (`DM_ROMFS`), or null if unset.
    pub romfs_spec: Option<unsafe extern "C" fn(ctx: *mut c_void) -> *const c_char>,
    /// Returns the add-on content directory (`DM_AOC_DIR`), or null if unset.
    pub aoc_dir: Option<unsafe extern "C" fn(ctx: *mut c_void) -> *const c_char>,
    /// Returns the host temporary directory (`DM_TEMP`), or null if unset.
    pub temp_dir: Option<unsafe extern "C" fn(ctx: *mut c_void) -> *const c_char>,
    /// Returns the program ID hex string (`DM_PROGRAM_ID`), or null if unset.
    pub program_id_hex: Option<unsafe extern "C" fn(ctx: *mut c_void) -> *const c_char>,
    /// Returns the full 64-hex build ID string (`PN_BUILD_ID`), or null if unset.
    pub full_build_id_hex: Option<unsafe extern "C" fn(ctx: *mut c_void) -> *const c_char>,
    /// Returns the co-op mode string (`DM_COOP`), or null if unset.
    pub coop_mode: Option<unsafe extern "C" fn(ctx: *mut c_void) -> *const c_char>,
    /// Returns the 16-hex co-op mods hash string (`DM_COOP_MODS`), or null if unset.
    pub coop_mods_hex: Option<unsafe extern "C" fn(ctx: *mut c_void) -> *const c_char>,
    /// Looks up a typed host configuration/live-control string by key without scanning `environ`.
    pub config_str:
        Option<unsafe extern "C" fn(ctx: *mut c_void, key: *const c_char) -> *const c_char>,
    /// Returns the monotonic host configuration generation counter (bumped on live control updates).
    pub config_gen: Option<unsafe extern "C" fn(ctx: *mut c_void) -> u32>,
}

// SAFETY: Host callback functions and context pointers registered into PnCoreHostApi
// are contractually thread-safe and live for the lifetime of the active companion session.
unsafe impl Send for PnCoreHostApi {}
// SAFETY: Shared read-only snapshots of PnCoreHostApi are safe to dispatch across threads.
unsafe impl Sync for PnCoreHostApi {}

impl Default for PnCoreHostApi {
    fn default() -> Self {
        Self::v1_empty()
    }
}

impl PnCoreHostApi {
    /// Constructs a zero-callback v1 [`PnCoreHostApi`] descriptor ready for host binding.
    pub const fn v1_empty() -> Self {
        Self {
            api_version: PN_CORE_HOST_API_VERSION_1,
            struct_size: size_of::<Self>() as u32,
            ctx: null_mut(),
            mem_read: None,
            mem_write: None,
            log_line: None,
            frame_count: None,
            battery_pct: None,
            romfs_exists: None,
            module_base: None,
            main_build_id: None,
            guest_x18: None,
            pad_raw: None,
            aoc_usable: None,
            register_obs_gate: None,
            romfs_overlay_dirs: None,
            save_dir: None,
            romfs_spec: None,
            aoc_dir: None,
            temp_dir: None,
            program_id_hex: None,
            full_build_id_hex: None,
            coop_mode: None,
            coop_mods_hex: None,
            config_str: None,
            config_gen: None,
        }
    }

    /// Returns `true` when `api_version` and `struct_size` match v1 ABI expectations.
    pub const fn is_valid(&self) -> bool {
        self.api_version == PN_CORE_HOST_API_VERSION_1
            && self.struct_size >= size_of::<Self>() as u32
    }

    /// Reads guest memory into `buf` via `mem_read`, returning `false` when unbound or on read failure.
    pub fn read_bytes(&self, addr: u64, buf: &mut [u8]) -> bool {
        if buf.is_empty() {
            return true;
        }
        let Some(read_fn) = self.mem_read else {
            return false;
        };
        // SAFETY: `buf` is valid writable memory of `buf.len()` bytes for the duration of the call.
        unsafe { read_fn(self.ctx, addr, buf.as_mut_ptr(), buf.len()) != 0 }
    }

    /// Writes `data` to guest memory via `mem_write`, returning `false` when unbound or on write failure.
    pub fn write_bytes(&self, addr: u64, data: &[u8]) -> bool {
        if data.is_empty() {
            return true;
        }
        let Some(write_fn) = self.mem_write else {
            return false;
        };
        // SAFETY: `data` is valid readable memory of `data.len()` bytes for the duration of the call.
        unsafe { write_fn(self.ctx, addr, data.as_ptr(), data.len()) != 0 }
    }

    /// Emits a log line through `log_line` if bound.
    pub fn log(&self, level: i32, tag: &CStr, msg: &CStr) {
        if let Some(log_fn) = self.log_line {
            // SAFETY: `tag` and `msg` are valid NUL-terminated C strings.
            unsafe { log_fn(self.ctx, level, tag.as_ptr(), msg.as_ptr()) };
        }
    }

    /// Queries the host presented frame count, returning `0` if unbound.
    pub fn frames(&self) -> u64 {
        let Some(frame_fn) = self.frame_count else {
            return 0;
        };
        // SAFETY: Host context and function pointer follow PnCoreHostApi contract.
        unsafe { frame_fn(self.ctx) }
    }

    /// Queries `(battery_pct, is_charging)` from the host, returning `(-1, false)` if unbound.
    pub fn battery(&self) -> (i32, bool) {
        let Some(bat_fn) = self.battery_pct else {
            return (-1, false);
        };
        let mut charging: i32 = 0;
        // SAFETY: `charging` is a valid aligned `i32` on the stack.
        let pct = unsafe { bat_fn(self.ctx, &mut charging) };
        if !(0..=100).contains(&pct) {
            (-1, false)
        } else {
            (pct, charging != 0)
        }
    }

    /// Checks whether `rel_path` exists in the host RomFS, returning `false` if unbound.
    pub fn has_romfs_path(&self, rel_path: &CStr) -> bool {
        let Some(exists_fn) = self.romfs_exists else {
            return false;
        };
        // SAFETY: `rel_path` is a valid NUL-terminated C string.
        unsafe { exists_fn(self.ctx, rel_path.as_ptr()) != 0 }
    }

    /// Queries the base address and size of a loaded guest module, returning `None` if unbound or unloaded.
    pub fn module_region(&self, name: &CStr) -> Option<(*mut u8, u64)> {
        let base_fn = self.module_base?;
        let mut size: u64 = 0;
        // SAFETY: `name` is a valid NUL-terminated C string and `size` is writable stack memory.
        let ptr = unsafe { base_fn(self.ctx, name.as_ptr(), &mut size) };
        if ptr.is_null() {
            None
        } else {
            Some((ptr, size))
        }
    }

    /// Queries a string from a zero-arg host callback, returning `None` if unbound or null/empty.
    fn query_opt_str(&self, f: Option<unsafe extern "C" fn(*mut c_void) -> *const c_char>) -> Option<&str> {
        let cb = f?;
        // SAFETY: Host callback follows the `PnCoreHostApi` contract and returns a NUL-terminated string or null.
        let ptr = unsafe { cb(self.ctx) };
        if ptr.is_null() {
            return None;
        }
        // SAFETY: Non-null return pointer is a valid NUL-terminated C string.
        unsafe { CStr::from_ptr(ptr) }.to_str().ok().filter(|s| !s.is_empty())
    }

    /// Queries the main module build ID hex string, returning `None` if unbound or empty.
    pub fn main_build(&self) -> Option<&str> {
        self.query_opt_str(self.main_build_id)
    }

    /// Queries the guest x18 register slot, returning `0` if unbound.
    pub fn x18(&self) -> u64 {
        let Some(x18_fn) = self.guest_x18 else {
            return 0;
        };
        // SAFETY: Host context and callback follow `PnCoreHostApi` contract.
        unsafe { x18_fn(self.ctx) }
    }

    /// Checks whether add-on content `index` is usable, returning `false` if unbound.
    pub fn is_aoc_usable(&self, index: i32) -> bool {
        let Some(aoc_fn) = self.aoc_usable else {
            return false;
        };
        // SAFETY: Host context and callback follow `PnCoreHostApi` contract.
        unsafe { aoc_fn(self.ctx, index) != 0 }
    }

    /// Queries colon-separated RomFS overlay directories, returning `None` if unbound or empty.
    pub fn romfs_overlays(&self) -> Option<&str> {
        self.query_opt_str(self.romfs_overlay_dirs)
    }

    /// Queries the active save directory path, returning `None` if unbound or empty.
    pub fn save_path(&self) -> Option<&str> {
        self.query_opt_str(self.save_dir)
    }

    /// Queries a typed host configuration value by key, returning `None` if unbound or unset.
    pub fn config_value(&self, key: &CStr) -> Option<&str> {
        let cfg_fn = self.config_str?;
        // SAFETY: `key` is a valid NUL-terminated C string.
        let ptr = unsafe { cfg_fn(self.ctx, key.as_ptr()) };
        if ptr.is_null() {
            return None;
        }
        // SAFETY: Non-null return pointer is a valid NUL-terminated C string.
        unsafe { CStr::from_ptr(ptr) }.to_str().ok()
    }

    /// Queries the monotonic host configuration generation counter, returning `0` if unbound.
    pub fn config_generation(&self) -> u32 {
        let Some(gen_fn) = self.config_gen else {
            return 0;
        };
        // SAFETY: Host context and callback follow `PnCoreHostApi` contract.
        unsafe { gen_fn(self.ctx) }
    }

    /// Evaluates whether extra cups are allowed under the active co-op mode and mods hash.
    pub fn coop_allows_extra_cups(&self) -> bool {
        let mode = self.query_opt_str(self.coop_mode);
        let mods = self.query_opt_str(self.coop_mods_hex);
        coop_allows_extra_cups_str(mode, mods)
    }
}

/// Pure policy rule for extra-cup visibility under local wireless co-op:
/// allowed when co-op is off/empty/`"0"`/`"off"`, or when `coop_mods_hex` is a non-zero 16-hex hash.
pub fn coop_allows_extra_cups_str(coop_mode: Option<&str>, coop_mods_hex: Option<&str>) -> bool {
    match coop_mode {
        None | Some("") | Some("off") | Some("0") => true,
        Some(_) => match coop_mods_hex {
            Some(m) if m.len() == 16 && m.bytes().all(|b| b.is_ascii_hexdigit()) => {
                u64::from_str_radix(m, 16).is_ok_and(|v| v != 0)
            }
            _ => false,
        },
    }
}

/// Evaluates whether extra cups are allowed for the given co-op mode and 16-hex mods hash strings.
///
/// # Safety
/// `coop_mode` and `coop_mods_hex` must each be null or point to a valid NUL-terminated C string.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn pn_companion_coop_allows_extra_cups(
    coop_mode: *const c_char,
    coop_mods_hex: *const c_char,
) -> bool {
    let mode = if coop_mode.is_null() {
        None
    } else {
        // SAFETY: Caller guarantees `coop_mode` is a valid NUL-terminated C string.
        unsafe { CStr::from_ptr(coop_mode) }.to_str().ok()
    };
    let mods = if coop_mods_hex.is_null() {
        None
    } else {
        // SAFETY: Caller guarantees `coop_mods_hex` is a valid NUL-terminated C string.
        unsafe { CStr::from_ptr(coop_mods_hex) }.to_str().ok()
    };
    coop_allows_extra_cups_str(mode, mods)
}

/// Returns a clean v1 [`PnCoreHostApi`] struct with `api_version = 1` and `struct_size` populated.
#[unsafe(no_mangle)]
pub extern "C" fn pn_core_host_api_v1() -> PnCoreHostApi {
    PnCoreHostApi::v1_empty()
}

/// Validates a [`PnCoreHostApi`] pointer for non-nullness, v1 version, and sufficient struct size.
///
/// # Safety
/// `api` must either be null or point to a readable, aligned [`PnCoreHostApi`].
#[unsafe(no_mangle)]
pub unsafe extern "C" fn pn_core_host_api_validate(api: *const PnCoreHostApi) -> bool {
    if api.is_null() {
        return false;
    }
    // SAFETY: Caller guarantees `api` points to a valid `PnCoreHostApi`.
    let table = unsafe { &*api };
    table.is_valid()
}
