// Peanuts Native Core v2 — rt-companion Unit & FFI Header Parity Tests
// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 davdxpx

use core::ffi::{c_char, c_void, CStr};
use std::path::{Path, PathBuf};
use std::process::Command;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Mutex;

use rt_companion::{
    parse_anchors_toml, pn_companion_coop_allows_extra_cups, pn_companion_extension_count,
    pn_companion_get_host_api, pn_companion_init, pn_companion_is_active,
    pn_companion_register_extension, pn_companion_reset, pn_companion_tick_zero_idle,
    pn_core_host_api_v1, pn_core_host_api_validate, AnchorKind, AnchorParseError,
    CompanionRegistry, PnCompanionStatus, PnCoreHostApi, PnRuntimeExtension, MAX_ANCHOR_OFFSET,
    MAX_ANCHOR_SIZE_BYTES, PN_CORE_HOST_API_VERSION_1,
};

static FFI_TEST_LOCK: Mutex<()> = Mutex::new(());

fn find_cbindgen() -> Option<PathBuf> {
    if let Ok(path) = std::env::var("CBINDGEN") {
        let pb = PathBuf::from(path);
        if pb.is_file() {
            return Some(pb);
        }
    }
    let exe_name = if cfg!(windows) {
        "cbindgen.exe"
    } else {
        "cbindgen"
    };
    if let Ok(path_env) = std::env::var("PATH") {
        for dir in std::env::split_paths(&path_env) {
            let cand = dir.join(exe_name);
            if cand.is_file() {
                return Some(cand);
            }
        }
    }
    None
}

struct MockHostState {
    mem: [u8; 64],
    frames: AtomicU64,
    battery_pct: i32,
    charging: i32,
    romfs_calls: AtomicU64,
}

unsafe extern "C" fn mock_mem_read(
    ctx: *mut c_void,
    addr: u64,
    out_buf: *mut u8,
    len: usize,
) -> i32 {
    if ctx.is_null() || out_buf.is_null() {
        return 0;
    }
    // SAFETY: Caller passes `&MockHostState` as `ctx`.
    let st = unsafe { &*(ctx as *const MockHostState) };
    let Ok(off) = usize::try_from(addr) else {
        return 0;
    };
    if off.checked_add(len).is_none_or(|end| end > st.mem.len()) {
        return 0;
    }
    // SAFETY: `out_buf` is valid for `len` bytes and does not overlap `st.mem`.
    unsafe { core::ptr::copy_nonoverlapping(st.mem[off..].as_ptr(), out_buf, len) };
    1
}

unsafe extern "C" fn mock_mem_write(
    ctx: *mut c_void,
    addr: u64,
    data: *const u8,
    len: usize,
) -> i32 {
    if ctx.is_null() || data.is_null() {
        return 0;
    }
    // SAFETY: Caller passes `&mut MockHostState` as `ctx`.
    let st = unsafe { &mut *(ctx as *mut MockHostState) };
    let Ok(off) = usize::try_from(addr) else {
        return 0;
    };
    if off.checked_add(len).is_none_or(|end| end > st.mem.len()) {
        return 0;
    }
    // SAFETY: `data` is valid for `len` bytes.
    unsafe { core::ptr::copy_nonoverlapping(data, st.mem[off..].as_mut_ptr(), len) };
    1
}

unsafe extern "C" fn mock_frame_count(ctx: *mut c_void) -> u64 {
    if ctx.is_null() {
        return 0;
    }
    // SAFETY: Caller passes `&MockHostState` as `ctx`.
    let st = unsafe { &*(ctx as *const MockHostState) };
    st.frames.load(Ordering::Relaxed)
}

unsafe extern "C" fn mock_battery_pct(ctx: *mut c_void, out_charging: *mut i32) -> i32 {
    if ctx.is_null() {
        return -1;
    }
    // SAFETY: Caller passes `&MockHostState` as `ctx`.
    let st = unsafe { &*(ctx as *const MockHostState) };
    if !out_charging.is_null() {
        // SAFETY: `out_charging` is a valid `i32` pointer.
        unsafe { *out_charging = st.charging };
    }
    st.battery_pct
}

unsafe extern "C" fn mock_romfs_exists(ctx: *mut c_void, rel_path: *const c_char) -> i32 {
    if ctx.is_null() || rel_path.is_null() {
        return 0;
    }
    // SAFETY: `ctx` is `&MockHostState` and `rel_path` is a C string.
    let st = unsafe { &*(ctx as *const MockHostState) };
    st.romfs_calls.fetch_add(1, Ordering::Relaxed);
    let path = unsafe { CStr::from_ptr(rel_path) };
    i32::from(path.to_bytes() == b"Course/Map.szs")
}

struct ExtState {
    inits: AtomicU64,
    ticks: AtomicU64,
    last_frame: AtomicU64,
    shutdowns: AtomicU64,
    fail_init: bool,
}

unsafe extern "C" fn ext_on_init(ud: *mut c_void, host: *const PnCoreHostApi) -> i32 {
    if ud.is_null() || host.is_null() {
        return -1;
    }
    // SAFETY: `ud` is `&ExtState`.
    let st = unsafe { &*(ud as *const ExtState) };
    if st.fail_init {
        return -42;
    }
    st.inits.fetch_add(1, Ordering::SeqCst);
    0
}

unsafe extern "C" fn ext_on_tick(ud: *mut c_void, host: *const PnCoreHostApi, frame: u64) {
    if ud.is_null() || host.is_null() {
        return;
    }
    // SAFETY: `ud` is `&ExtState` and `host` is `&PnCoreHostApi`.
    let st = unsafe { &*(ud as *const ExtState) };
    let api = unsafe { &*host };
    let _ = api.frames();
    st.ticks.fetch_add(1, Ordering::SeqCst);
    st.last_frame.store(frame, Ordering::SeqCst);
}

unsafe extern "C" fn ext_on_shutdown(ud: *mut c_void) {
    if ud.is_null() {
        return;
    }
    // SAFETY: `ud` is `&ExtState`.
    let st = unsafe { &*(ud as *const ExtState) };
    st.shutdowns.fetch_add(1, Ordering::SeqCst);
}

#[test]
fn host_api_v1_table_and_callbacks() {
    let mut state = MockHostState {
        mem: [0u8; 64],
        frames: AtomicU64::new(123),
        battery_pct: 87,
        charging: 1,
        romfs_calls: AtomicU64::new(0),
    };
    let mut api = pn_core_host_api_v1();
    assert_eq!(api.api_version, PN_CORE_HOST_API_VERSION_1);
    assert_eq!(api.struct_size, core::mem::size_of::<PnCoreHostApi>() as u32);
    assert!(unsafe { pn_core_host_api_validate(&api) });
    assert!(!unsafe { pn_core_host_api_validate(core::ptr::null()) });

    let mut bad = api;
    bad.api_version = 99;
    assert!(!unsafe { pn_core_host_api_validate(&bad) });
    let mut small = api;
    small.struct_size = 8;
    assert!(!unsafe { pn_core_host_api_validate(&small) });

    api.ctx = (&mut state as *mut MockHostState).cast();
    api.mem_read = Some(mock_mem_read);
    api.mem_write = Some(mock_mem_write);
    api.frame_count = Some(mock_frame_count);
    api.battery_pct = Some(mock_battery_pct);
    api.romfs_exists = Some(mock_romfs_exists);

    assert!(api.write_bytes(8, b"PNV2"));
    let mut read_back = [0u8; 4];
    assert!(api.read_bytes(8, &mut read_back));
    assert_eq!(&read_back, b"PNV2");
    assert!(!api.read_bytes(60, &mut [0u8; 16]));

    assert_eq!(api.frames(), 123);
    assert_eq!(api.battery(), (87, true));
    assert!(api.has_romfs_path(c"Course/Map.szs"));
    assert!(!api.has_romfs_path(c"Missing/File.bin"));
}

#[test]
fn registry_enforces_zero_idle_cost_when_empty_or_disabled() {
    let reg = CompanionRegistry::new();
    assert!(!reg.is_active());
    assert_eq!(reg.extension_count(), 0);
    assert_eq!(reg.tick_zero_idle(1), 0);

    let mut host_state = MockHostState {
        mem: [0u8; 64],
        frames: AtomicU64::new(5),
        battery_pct: 90,
        charging: 0,
        romfs_calls: AtomicU64::new(0),
    };
    let mut api = pn_core_host_api_v1();
    api.ctx = (&mut host_state as *mut MockHostState).cast();
    api.frame_count = Some(mock_frame_count);

    // Init enabled, but 0 extensions registered -> zero idle cost.
    assert_eq!(unsafe { reg.init(api, true) }, PnCompanionStatus::Ok);
    assert!(!reg.is_active());
    assert_eq!(reg.tick_zero_idle(2), 0);

    // Register a disabled extension -> still zero idle cost.
    let disabled_state = ExtState {
        inits: AtomicU64::new(0),
        ticks: AtomicU64::new(0),
        last_frame: AtomicU64::new(0),
        shutdowns: AtomicU64::new(0),
        fail_init: false,
    };
    let disabled_ext = PnRuntimeExtension {
        struct_size: core::mem::size_of::<PnRuntimeExtension>() as u32,
        api_version: PN_CORE_HOST_API_VERSION_1,
        name: c"mk8_cups".as_ptr(),
        enabled: false,
        user_data: (&disabled_state as *const ExtState).cast_mut().cast(),
        on_init: Some(ext_on_init),
        on_tick: Some(ext_on_tick),
        on_anchor_hit: None,
        on_shutdown: Some(ext_on_shutdown),
    };
    assert_eq!(
        unsafe { reg.register_extension(&disabled_ext) },
        PnCompanionStatus::Ok
    );
    assert_eq!(reg.extension_count(), 1);
    assert!(!reg.is_active());
    assert_eq!(reg.tick_zero_idle(3), 0);
    assert_eq!(disabled_state.inits.load(Ordering::SeqCst), 0);
    assert_eq!(disabled_state.ticks.load(Ordering::SeqCst), 0);

    // Register an active companion extension -> active & ticks.
    let active_state = ExtState {
        inits: AtomicU64::new(0),
        ticks: AtomicU64::new(0),
        last_frame: AtomicU64::new(0),
        shutdowns: AtomicU64::new(0),
        fail_init: false,
    };
    let active_ext = PnRuntimeExtension {
        struct_size: core::mem::size_of::<PnRuntimeExtension>() as u32,
        api_version: PN_CORE_HOST_API_VERSION_1,
        name: c"companion".as_ptr(),
        enabled: true,
        user_data: (&active_state as *const ExtState).cast_mut().cast(),
        on_init: Some(ext_on_init),
        on_tick: Some(ext_on_tick),
        on_anchor_hit: None,
        on_shutdown: Some(ext_on_shutdown),
    };
    assert_eq!(
        unsafe { reg.register_extension(&active_ext) },
        PnCompanionStatus::Ok
    );
    assert_eq!(reg.extension_count(), 2);
    assert!(reg.is_active());
    assert_eq!(reg.tick_zero_idle(42), 1);
    assert_eq!(active_state.inits.load(Ordering::SeqCst), 1);
    assert_eq!(active_state.ticks.load(Ordering::SeqCst), 1);
    assert_eq!(active_state.last_frame.load(Ordering::SeqCst), 42);

    // Disabling host switches immediately back to zero idle cost.
    assert_eq!(unsafe { reg.init(api, false) }, PnCompanionStatus::Ok);
    assert!(!reg.is_active());
    assert_eq!(reg.tick_zero_idle(43), 0);
    assert_eq!(active_state.ticks.load(Ordering::SeqCst), 1);

    reg.reset();
    assert_eq!(reg.extension_count(), 0);
    assert!(!reg.is_active());
    assert_eq!(active_state.shutdowns.load(Ordering::SeqCst), 1);
}

#[test]
fn global_c_ffi_registry_lifecycle_and_validation() {
    let _guard = FFI_TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
    pn_companion_reset();
    assert_eq!(pn_companion_is_active(), 0);
    assert_eq!(pn_companion_extension_count(), 0);
    assert_eq!(pn_companion_tick_zero_idle(10), 0);

    // Null host allowed when disabled, rejected when enabled.
    assert_eq!(unsafe { pn_companion_init(core::ptr::null(), false) }, 0);
    assert_eq!(
        unsafe { pn_companion_init(core::ptr::null(), true) },
        PnCompanionStatus::InvalidArg as i32
    );

    let api = pn_core_host_api_v1();
    assert_eq!(unsafe { pn_companion_init(&api, true) }, 0);

    let st = ExtState {
        inits: AtomicU64::new(0),
        ticks: AtomicU64::new(0),
        last_frame: AtomicU64::new(0),
        shutdowns: AtomicU64::new(0),
        fail_init: false,
    };
    let ext = PnRuntimeExtension {
        struct_size: core::mem::size_of::<PnRuntimeExtension>() as u32,
        api_version: PN_CORE_HOST_API_VERSION_1,
        name: c"companion".as_ptr(),
        enabled: true,
        user_data: (&st as *const ExtState).cast_mut().cast(),
        on_init: Some(ext_on_init),
        on_tick: Some(ext_on_tick),
        on_anchor_hit: None,
        on_shutdown: Some(ext_on_shutdown),
    };
    assert_eq!(unsafe { pn_companion_register_extension(&ext) }, 0);
    assert_eq!(pn_companion_extension_count(), 1);
    assert_eq!(pn_companion_is_active(), 1);
    assert_eq!(pn_companion_tick_zero_idle(99), 1);
    assert_eq!(st.ticks.load(Ordering::SeqCst), 1);
    assert_eq!(st.last_frame.load(Ordering::SeqCst), 99);

    // Duplicate registration rejected cleanly.
    assert_eq!(
        unsafe { pn_companion_register_extension(&ext) },
        PnCompanionStatus::DuplicateExtension as i32
    );

    // Invalid name / failing init rejected cleanly.
    let bad_name = PnRuntimeExtension {
        name: c"../evil".as_ptr(),
        ..ext
    };
    assert_eq!(
        unsafe { pn_companion_register_extension(&bad_name) },
        PnCompanionStatus::InvalidName as i32
    );

    let fail_st = ExtState {
        inits: AtomicU64::new(0),
        ticks: AtomicU64::new(0),
        last_frame: AtomicU64::new(0),
        shutdowns: AtomicU64::new(0),
        fail_init: true,
    };
    let fail_ext = PnRuntimeExtension {
        name: c"failing_mod".as_ptr(),
        user_data: (&fail_st as *const ExtState).cast_mut().cast(),
        ..ext
    };
    assert_eq!(
        unsafe { pn_companion_register_extension(&fail_ext) },
        PnCompanionStatus::InitFailed as i32
    );
    assert_eq!(pn_companion_extension_count(), 1);

    pn_companion_reset();
    assert_eq!(pn_companion_is_active(), 0);
    assert_eq!(pn_companion_extension_count(), 0);
    assert_eq!(st.shutdowns.load(Ordering::SeqCst), 1);
}

#[test]
fn parse_valid_anchors_toml_with_companion_and_mk8_cups() {
    let toml = r#"
format = "pnk-anchors/1"
title_id = "0100152000022000"

[[extension]]
name = "companion"
enabled = true
kind = "companion"

[[extension]]
name = "mk8_cups"
enabled = true
kind = "mod"

[[anchor]]
name = "race_state_ptr"
extension = "companion"
module = "main"
kind = "pointer_chain"
offset = "0x01a2b3c0"
chain = ["0x10", "0x240"]
size = 4
writable = false
build_id = "00112233445566778899aabbccddeeff"

[[anchor]]
name = "cup_table_hook"
extension = "mk8_cups"
module = "main"
kind = "code"
offset = "0x00440010"
size = 8

[[anchor]]
name = "item_override"
extension = "mk8_cups"
module = "subsdk0"
kind = "data"
offset = "0x1200"
size = 16
writable = true
"#;

    let parsed = parse_anchors_toml(toml).expect("valid anchors.toml");
    assert_eq!(parsed.format, "pnk-anchors/1");
    assert_eq!(parsed.title_id.as_deref(), Some("0100152000022000"));
    assert_eq!(parsed.extensions.len(), 2);
    assert!(parsed.is_extension_enabled("companion"));
    assert!(parsed.is_extension_enabled("mk8_cups"));
    assert_eq!(parsed.anchors_for_extension("mk8_cups").len(), 2);

    let race = parsed.find_anchor("race_state_ptr").expect("race_state_ptr");
    assert_eq!(race.kind, AnchorKind::PointerChain);
    assert_eq!(race.offset, 0x01a2b3c0);
    assert_eq!(race.chain, vec![0x10, 0x240]);
    assert_eq!(race.size, 4);

    let hook = parsed.find_anchor("cup_table_hook").expect("cup_table_hook");
    assert_eq!(hook.kind, AnchorKind::Code);
    assert!(!hook.writable);
    assert_eq!(hook.size, 8);
}

#[test]
fn reject_malformed_or_out_of_bounds_anchors_toml() {
    // Bad format
    assert!(matches!(
        parse_anchors_toml("format = \"pnk-anchors/99\"\n"),
        Err(AnchorParseError::UnsupportedFormat(_))
    ));

    // Bad hex offset
    let bad_hex = r#"
format = "pnk-anchors/1"
[[anchor]]
name = "a"
module = "main"
kind = "data"
offset = "1234"
size = 4
"#;
    assert!(matches!(
        parse_anchors_toml(bad_hex),
        Err(AnchorParseError::InvalidHexOffset(_))
    ));

    // Offset over MAX_ANCHOR_OFFSET
    let over_off = format!(
        "format = \"pnk-anchors/1\"\n[[anchor]]\nname = \"a\"\nmodule = \"main\"\nkind = \"data\"\noffset = \"{:#x}\"\nsize = 4\n",
        MAX_ANCHOR_OFFSET + 4
    );
    assert!(matches!(
        parse_anchors_toml(&over_off),
        Err(AnchorParseError::InvalidHexOffset(_))
    ));

    // Size 0 and size > MAX_ANCHOR_SIZE_BYTES
    let size_zero = r#"
format = "pnk-anchors/1"
[[anchor]]
name = "a"
module = "main"
kind = "data"
offset = "0x100"
size = 0
"#;
    assert!(matches!(
        parse_anchors_toml(size_zero),
        Err(AnchorParseError::InvalidSize { .. })
    ));

    let size_huge = format!(
        "format = \"pnk-anchors/1\"\n[[anchor]]\nname = \"a\"\nmodule = \"main\"\nkind = \"data\"\noffset = \"0x100\"\nsize = {}\n",
        MAX_ANCHOR_SIZE_BYTES + 1
    );
    assert!(matches!(
        parse_anchors_toml(&size_huge),
        Err(AnchorParseError::InvalidSize { .. })
    ));

    // Code anchor cannot be writable or unaligned
    let writable_code = r#"
format = "pnk-anchors/1"
[[anchor]]
name = "a"
module = "main"
kind = "code"
offset = "0x100"
size = 4
writable = true
"#;
    assert!(matches!(
        parse_anchors_toml(writable_code),
        Err(AnchorParseError::InvalidCodeAnchor { .. })
    ));

    // Bad name
    let bad_name = r#"
format = "pnk-anchors/1"
[[anchor]]
name = "../escape"
module = "main"
kind = "data"
offset = "0x100"
size = 4
"#;
    assert!(matches!(
        parse_anchors_toml(bad_name),
        Err(AnchorParseError::InvalidName { .. })
    ));

    // Undeclared extension when [[extension]] block exists
    let undecl_ext = r#"
format = "pnk-anchors/1"
[[extension]]
name = "companion"
[[anchor]]
name = "x"
extension = "unknown_ext"
module = "main"
kind = "data"
offset = "0x100"
size = 4
"#;
    assert!(matches!(
        parse_anchors_toml(undecl_ext),
        Err(AnchorParseError::UndeclaredExtension { .. })
    ));
}

#[test]
fn checked_in_header_matches_cbindgen() {
    let crate_dir = Path::new(env!("CARGO_MANIFEST_DIR"));
    let repo_root = crate_dir
        .parent()
        .and_then(|p| p.parent())
        .expect("crates/rt-companion lives two levels below repo root");
    let header_path = repo_root
        .join("engine")
        .join("include")
        .join("pn_core_host_api.h");
    assert!(
        header_path.is_file(),
        "missing checked-in header at {}",
        header_path.display()
    );

    let Some(cbindgen_bin) = find_cbindgen() else {
        if std::env::var("CI").is_ok() {
            panic!("cbindgen binary must be installed in CI to verify header parity");
        }
        eprintln!("skipping checked_in_header_matches_cbindgen: cbindgen not found locally");
        return;
    };

    let output = Command::new(cbindgen_bin)
        .arg("--config")
        .arg(crate_dir.join("cbindgen.toml"))
        .arg("--crate")
        .arg("rt-companion")
        .arg(crate_dir)
        .output()
        .expect("failed to invoke cbindgen");
    assert!(
        output.status.success(),
        "cbindgen failed: {}",
        String::from_utf8_lossy(&output.stderr)
    );

    let generated = String::from_utf8(output.stdout)
        .expect("cbindgen output must be UTF-8")
        .replace("\r\n", "\n");
    let checked_in = std::fs::read_to_string(&header_path).expect("read pn_core_host_api.h");
    assert!(
        !checked_in.contains('\r'),
        "pn_core_host_api.h must use LF line endings"
    );
    assert_eq!(
        checked_in, generated,
        "engine/include/pn_core_host_api.h is out of date; regenerate with cbindgen"
    );
}

unsafe extern "C" fn mock_module_base(
    ctx: *mut c_void,
    name: *const c_char,
    out_size: *mut u64,
) -> *mut u8 {
    if ctx.is_null() || name.is_null() {
        return core::ptr::null_mut();
    }
    let st = unsafe { &mut *(ctx as *mut MockHostState) };
    let nm = unsafe { CStr::from_ptr(name) }.to_bytes();
    if nm == b"main" {
        if !out_size.is_null() {
            unsafe { *out_size = st.mem.len() as u64 };
        }
        st.mem.as_mut_ptr()
    } else {
        if !out_size.is_null() {
            unsafe { *out_size = 0 };
        }
        core::ptr::null_mut()
    }
}

unsafe extern "C" fn mock_main_build_id(_ctx: *mut c_void) -> *const c_char {
    c"39adb54619956c8e93d3a37777f32ece".as_ptr()
}

unsafe extern "C" fn mock_guest_x18(_ctx: *mut c_void) -> u64 {
    0x1234_5678
}

unsafe extern "C" fn mock_aoc_usable(_ctx: *mut c_void, index: i32) -> i32 {
    i32::from(index == 1)
}

unsafe extern "C" fn mock_romfs_overlays(_ctx: *mut c_void) -> *const c_char {
    c"/mods/a:/mods/b".as_ptr()
}

unsafe extern "C" fn mock_save_dir(_ctx: *mut c_void) -> *const c_char {
    c"/saves/mk8".as_ptr()
}

unsafe extern "C" fn mock_coop_mode(_ctx: *mut c_void) -> *const c_char {
    c"auto".as_ptr()
}

unsafe extern "C" fn mock_coop_mods(_ctx: *mut c_void) -> *const c_char {
    c"0123456789abcdef".as_ptr()
}

unsafe extern "C" fn mock_config_str(_ctx: *mut c_void, key: *const c_char) -> *const c_char {
    if key.is_null() {
        return core::ptr::null();
    }
    match unsafe { CStr::from_ptr(key) }.to_bytes() {
        b"DM_VK_PICTURE_ASPECT" => c"4:3".as_ptr(),
        b"DM_DBFZ_HEIGHT" => c"1440".as_ptr(),
        _ => core::ptr::null(),
    }
}

unsafe extern "C" fn mock_config_gen(ctx: *mut c_void) -> u32 {
    if ctx.is_null() {
        return 0;
    }
    let st = unsafe { &*(ctx as *const MockHostState) };
    st.frames.load(Ordering::SeqCst) as u32
}

#[test]
fn unified_mod_host_and_config_queries_without_env() {
    let mut state = MockHostState {
        mem: [0u8; 64],
        frames: AtomicU64::new(7),
        battery_pct: 80,
        charging: 1,
        romfs_calls: AtomicU64::new(0),
    };
    let mut api = pn_core_host_api_v1();
    api.ctx = (&mut state as *mut MockHostState).cast();
    api.module_base = Some(mock_module_base);
    api.main_build_id = Some(mock_main_build_id);
    api.guest_x18 = Some(mock_guest_x18);
    api.aoc_usable = Some(mock_aoc_usable);
    api.romfs_overlay_dirs = Some(mock_romfs_overlays);
    api.save_dir = Some(mock_save_dir);
    api.coop_mode = Some(mock_coop_mode);
    api.coop_mods_hex = Some(mock_coop_mods);
    api.config_str = Some(mock_config_str);
    api.config_gen = Some(mock_config_gen);

    assert!(api.is_valid());
    let (base, size) = api.module_region(c"main").expect("main base");
    assert_eq!(base, state.mem.as_mut_ptr());
    assert_eq!(size, 64);
    assert!(api.module_region(c"sdk").is_none());
    assert_eq!(api.main_build(), Some("39adb54619956c8e93d3a37777f32ece"));
    assert_eq!(api.x18(), 0x1234_5678);
    assert!(api.is_aoc_usable(1));
    assert!(!api.is_aoc_usable(2));
    assert_eq!(api.romfs_overlays(), Some("/mods/a:/mods/b"));
    assert_eq!(api.save_path(), Some("/saves/mk8"));
    assert_eq!(api.config_value(c"DM_VK_PICTURE_ASPECT"), Some("4:3"));
    assert_eq!(api.config_value(c"DM_DBFZ_HEIGHT"), Some("1440"));
    assert_eq!(api.config_value(c"DM_UNKNOWN"), None);
    assert_eq!(api.config_generation(), 7);
    assert!(api.coop_allows_extra_cups());

    // C FFI policy checks for extra-cup visibility under co-op.
    assert!(unsafe { pn_companion_coop_allows_extra_cups(core::ptr::null(), core::ptr::null()) });
    assert!(unsafe { pn_companion_coop_allows_extra_cups(c"off".as_ptr(), core::ptr::null()) });
    assert!(unsafe { pn_companion_coop_allows_extra_cups(c"0".as_ptr(), core::ptr::null()) });
    assert!(!unsafe { pn_companion_coop_allows_extra_cups(c"auto".as_ptr(), core::ptr::null()) });
    assert!(!unsafe {
        pn_companion_coop_allows_extra_cups(c"auto".as_ptr(), c"0000000000000000".as_ptr())
    });
    assert!(!unsafe { pn_companion_coop_allows_extra_cups(c"auto".as_ptr(), c"1234".as_ptr()) });
    assert!(!unsafe {
        pn_companion_coop_allows_extra_cups(c"auto".as_ptr(), c"zzzzzzzzzzzzzzzz".as_ptr())
    });
    assert!(unsafe {
        pn_companion_coop_allows_extra_cups(c"auto".as_ptr(), c"0000000000000001".as_ptr())
    });

    // Global host API snapshot accessor lifecycle.
    let _guard = FFI_TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
    pn_companion_reset();
    let mut out = pn_core_host_api_v1();
    assert!(!unsafe { pn_companion_get_host_api(core::ptr::null_mut()) });
    assert!(!unsafe { pn_companion_get_host_api(&mut out) });
    assert_eq!(unsafe { pn_companion_init(&api, false) }, 0);
    assert!(unsafe { pn_companion_get_host_api(&mut out) });
    assert_eq!(out.config_generation(), 7);
    assert_eq!(out.save_path(), Some("/saves/mk8"));
    pn_companion_reset();
    assert!(!unsafe { pn_companion_get_host_api(&mut out) });
}
