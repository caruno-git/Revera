// SPDX-License-Identifier: GPL-3.0-only
//! Raw Win32 FFI types, constants, ABI structs, and external library bindings.

use core::ffi::c_void;

pub(super) type HWND = *mut c_void;
pub(super) type HANDLE = *mut c_void;
pub(super) type BOOL = i32;
pub(super) type DWORD = u32;
pub(super) type HRESULT = i32;
pub(super) type LPARAM = isize;
pub(super) type UINT = u32;
pub(super) type WNDENUMPROC = unsafe extern "system" fn(HWND, LPARAM) -> BOOL;

pub(super) const DWMWA_USE_IMMERSIVE_DARK_MODE_BEFORE_20H1: DWORD = 19;
pub(super) const DWMWA_USE_IMMERSIVE_DARK_MODE: DWORD = 20;
pub(super) const DWMWA_BORDER_COLOR: DWORD = 34;
pub(super) const DWMWA_CAPTION_COLOR: DWORD = 35;
pub(super) const DWMWA_TEXT_COLOR: DWORD = 36;
pub(super) const COLORREF_MASK: u32 = 0x00FF_FFFF;

pub(super) const SW_HIDE: i32 = 0;
pub(super) const SW_SHOWNORMAL: i32 = 1;
pub(super) const SW_SHOWNOACTIVATE: i32 = 4;
pub(super) const GW_OWNER: UINT = 4;
pub(super) const GWL_EXSTYLE: i32 = -20;

const WS_EX_TRANSPARENT: isize = 0x0000_0020;
const WS_EX_TOOLWINDOW: isize = 0x0000_0080;
pub(super) const WS_EX_APPWINDOW: isize = 0x0004_0000;
const WS_EX_LAYERED: isize = 0x0008_0000;
const WS_EX_NOACTIVATE: isize = 0x0800_0000;
pub(super) const CLOAK_EX_STYLES: isize =
    WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE | WS_EX_LAYERED | WS_EX_TRANSPARENT;

pub(super) const LWA_ALPHA: DWORD = 0x0000_0002;
pub(super) const SWP_NOSIZE: UINT = 0x0001;
pub(super) const SWP_NOMOVE: UINT = 0x0002;
pub(super) const SWP_NOZORDER: UINT = 0x0004;
pub(super) const SWP_NOACTIVATE: UINT = 0x0010;
pub(super) const SWP_FRAMECHANGED: UINT = 0x0020;

pub(super) const PROCESS_SET_QUOTA: DWORD = 0x0100;
pub(super) const PROCESS_TERMINATE: DWORD = 0x0001;
pub(super) const JOB_OBJECT_EXTENDED_LIMIT_INFO_CLASS: DWORD = 9;
pub(super) const JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE: DWORD = 0x0000_2000;

#[repr(C)]
pub(super) struct RECT {
    pub(super) left: i32,
    pub(super) top: i32,
    pub(super) right: i32,
    pub(super) bottom: i32,
}

#[repr(C)]
#[derive(Default)]
pub(super) struct IoCounters {
    read_operation_count: u64,
    write_operation_count: u64,
    other_operation_count: u64,
    read_transfer_count: u64,
    write_transfer_count: u64,
    other_transfer_count: u64,
}

#[repr(C)]
#[derive(Default)]
pub(super) struct JobObjectBasicLimitInformation {
    per_process_user_time_limit: i64,
    per_job_user_time_limit: i64,
    pub(super) limit_flags: DWORD,
    minimum_working_set_size: usize,
    maximum_working_set_size: usize,
    active_process_limit: DWORD,
    affinity: usize,
    priority_class: DWORD,
    scheduling_class: DWORD,
}

#[repr(C)]
#[derive(Default)]
pub(super) struct JobObjectExtendedLimitInformation {
    pub(super) basic_limit_information: JobObjectBasicLimitInformation,
    io_info: IoCounters,
    process_memory_limit: usize,
    job_memory_limit: usize,
    peak_process_memory_used: usize,
    peak_job_memory_used: usize,
}

#[link(name = "kernel32")]
extern "system" {
    pub(super) fn GetCurrentProcessId() -> DWORD;
    pub(super) fn CreateJobObjectW(lp_job_attributes: *mut c_void, lp_name: *const u16) -> HANDLE;
    pub(super) fn SetInformationJobObject(
        h_job: HANDLE,
        job_object_information_class: DWORD,
        lp_job_object_information: *const c_void,
        cb_job_object_information_length: DWORD,
    ) -> BOOL;
    pub(super) fn OpenProcess(
        dw_desired_access: DWORD,
        b_inherit_handle: BOOL,
        dw_process_id: DWORD,
    ) -> HANDLE;
    pub(super) fn AssignProcessToJobObject(h_job: HANDLE, h_process: HANDLE) -> BOOL;
    pub(super) fn CloseHandle(h_object: HANDLE) -> BOOL;
}

#[link(name = "user32")]
extern "system" {
    pub(super) fn EnumWindows(lp_enum_func: WNDENUMPROC, l_param: LPARAM) -> BOOL;
    pub(super) fn GetWindowThreadProcessId(h_wnd: HWND, lpdw_process_id: *mut DWORD) -> DWORD;
    pub(super) fn IsWindowVisible(h_wnd: HWND) -> BOOL;
    pub(super) fn GetWindow(h_wnd: HWND, u_cmd: UINT) -> HWND;
    pub(super) fn GetWindowRect(h_wnd: HWND, lp_rect: *mut RECT) -> BOOL;
    pub(super) fn ShowWindow(h_wnd: HWND, n_cmd_show: i32) -> BOOL;
    pub(super) fn SetForegroundWindow(h_wnd: HWND) -> BOOL;
    pub(super) fn GetWindowLongPtrW(h_wnd: HWND, n_index: i32) -> isize;
    pub(super) fn SetWindowLongPtrW(h_wnd: HWND, n_index: i32, dw_new_long: isize) -> isize;
    pub(super) fn SetLayeredWindowAttributes(
        h_wnd: HWND,
        cr_key: DWORD,
        b_alpha: u8,
        dw_flags: DWORD,
    ) -> BOOL;
    pub(super) fn SetWindowPos(
        h_wnd: HWND,
        h_wnd_insert_after: HWND,
        x: i32,
        y: i32,
        cx: i32,
        cy: i32,
        u_flags: UINT,
    ) -> BOOL;
}

#[link(name = "dwmapi")]
extern "system" {
    pub(super) fn DwmSetWindowAttribute(
        hwnd: HWND,
        dw_attribute: DWORD,
        pv_attribute: *const c_void,
        cb_attribute: DWORD,
    ) -> HRESULT;
}

pub(super) unsafe fn set_dwm_u32(hwnd: HWND, attr: DWORD, value: u32) -> HRESULT {
    DwmSetWindowAttribute(
        hwnd,
        attr,
        (&value as *const u32).cast::<c_void>(),
        core::mem::size_of::<u32>() as DWORD,
    )
}
