//! Native Windows 10/11 dark titlebar chrome and single-browser window visibility via Win32 FFI.

pub fn rgb_to_bgr(rgb: u32) -> u32 {
    let r = (rgb >> 16) & 0xFF;
    let g = (rgb >> 8) & 0xFF;
    let b = rgb & 0xFF;
    (b << 16) | (g << 8) | r
}

#[cfg(target_os = "windows")]
mod imp {
    use core::ffi::c_void;
    use std::sync::OnceLock;

    type HWND = *mut c_void;
    type HANDLE = *mut c_void;
    type BOOL = i32;
    type DWORD = u32;
    type HRESULT = i32;
    type LPARAM = isize;
    type UINT = u32;
    type WNDENUMPROC = unsafe extern "system" fn(HWND, LPARAM) -> BOOL;

    const DWMWA_USE_IMMERSIVE_DARK_MODE_BEFORE_20H1: DWORD = 19;
    const DWMWA_USE_IMMERSIVE_DARK_MODE: DWORD = 20;
    const DWMWA_BORDER_COLOR: DWORD = 34;
    const DWMWA_CAPTION_COLOR: DWORD = 35;
    const DWMWA_TEXT_COLOR: DWORD = 36;
    const COLORREF_MASK: u32 = 0x00FF_FFFF;

    const SW_HIDE: i32 = 0;
    const SW_SHOWNORMAL: i32 = 1;
    const SW_SHOWNOACTIVATE: i32 = 4;
    const GW_OWNER: UINT = 4;
    const GWL_EXSTYLE: i32 = -20;
    const WS_EX_TRANSPARENT: isize = 0x0000_0020;
    const WS_EX_TOOLWINDOW: isize = 0x0000_0080;
    const WS_EX_APPWINDOW: isize = 0x0004_0000;
    const WS_EX_LAYERED: isize = 0x0008_0000;
    const WS_EX_NOACTIVATE: isize = 0x0800_0000;
    const LWA_ALPHA: DWORD = 0x0000_0002;
    const SWP_NOSIZE: UINT = 0x0001;
    const SWP_NOMOVE: UINT = 0x0002;
    const SWP_NOZORDER: UINT = 0x0004;
    const SWP_NOACTIVATE: UINT = 0x0010;
    const SWP_FRAMECHANGED: UINT = 0x0020;
    const CLOAKED_WIDTH: i32 = 360;
    const CLOAKED_HEIGHT: i32 = 260;
    const VISIBLE_MIN_WIDTH: i32 = 1040;
    const VISIBLE_MIN_HEIGHT: i32 = 740;
    const PROCESS_SET_QUOTA: DWORD = 0x0100;
    const PROCESS_TERMINATE: DWORD = 0x0001;
    const JOB_OBJECT_EXTENDED_LIMIT_INFO_CLASS: DWORD = 9;
    const JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE: DWORD = 0x0000_2000;

    #[repr(C)]
    struct RECT {
        left: i32,
        top: i32,
        right: i32,
        bottom: i32,
    }

    #[repr(C)]
    #[derive(Default)]
    struct IoCounters {
        read_operation_count: u64,
        write_operation_count: u64,
        other_operation_count: u64,
        read_transfer_count: u64,
        write_transfer_count: u64,
        other_transfer_count: u64,
    }

    #[repr(C)]
    #[derive(Default)]
    struct JobObjectBasicLimitInformation {
        per_process_user_time_limit: i64,
        per_job_user_time_limit: i64,
        limit_flags: DWORD,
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
        basic_limit_information: JobObjectBasicLimitInformation,
        io_info: IoCounters,
        process_memory_limit: usize,
        job_memory_limit: usize,
        peak_process_memory_used: usize,
        peak_job_memory_used: usize,
    }

    #[link(name = "kernel32")]
    extern "system" {
        fn GetCurrentProcessId() -> DWORD;
        fn CreateJobObjectW(lp_job_attributes: *mut c_void, lp_name: *const u16) -> HANDLE;
        fn SetInformationJobObject(
            h_job: HANDLE,
            job_object_information_class: DWORD,
            lp_job_object_information: *const c_void,
            cb_job_object_information_length: DWORD,
        ) -> BOOL;
        fn OpenProcess(
            dw_desired_access: DWORD,
            b_inherit_handle: BOOL,
            dw_process_id: DWORD,
        ) -> HANDLE;
        fn AssignProcessToJobObject(h_job: HANDLE, h_process: HANDLE) -> BOOL;
        fn CloseHandle(h_object: HANDLE) -> BOOL;
    }

    static CHILD_JOB_HANDLE: OnceLock<usize> = OnceLock::new();

    fn get_or_create_child_job() -> HANDLE {
        let raw = *CHILD_JOB_HANDLE.get_or_init(|| unsafe {
            let job = CreateJobObjectW(core::ptr::null_mut(), core::ptr::null());
            if job.is_null() {
                return 0;
            }
            let mut info = JobObjectExtendedLimitInformation::default();
            info.basic_limit_information.limit_flags = JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE;
            let ok = SetInformationJobObject(
                job,
                JOB_OBJECT_EXTENDED_LIMIT_INFO_CLASS,
                (&info as *const JobObjectExtendedLimitInformation).cast::<c_void>(),
                core::mem::size_of::<JobObjectExtendedLimitInformation>() as DWORD,
            );
            if ok == 0 {
                CloseHandle(job);
                return 0;
            }
            job as usize
        });
        raw as HANDLE
    }

    #[link(name = "user32")]
    extern "system" {
        fn EnumWindows(lp_enum_func: WNDENUMPROC, l_param: LPARAM) -> BOOL;
        fn GetWindowThreadProcessId(h_wnd: HWND, lpdw_process_id: *mut DWORD) -> DWORD;
        fn IsWindowVisible(h_wnd: HWND) -> BOOL;
        fn GetWindow(h_wnd: HWND, u_cmd: UINT) -> HWND;
        fn GetWindowRect(h_wnd: HWND, lp_rect: *mut RECT) -> BOOL;
        fn ShowWindow(h_wnd: HWND, n_cmd_show: i32) -> BOOL;
        fn SetForegroundWindow(h_wnd: HWND) -> BOOL;
        fn GetWindowLongPtrW(h_wnd: HWND, n_index: i32) -> isize;
        fn SetWindowLongPtrW(h_wnd: HWND, n_index: i32, dw_new_long: isize) -> isize;
        fn SetLayeredWindowAttributes(
            h_wnd: HWND,
            cr_key: DWORD,
            b_alpha: u8,
            dw_flags: DWORD,
        ) -> BOOL;
        fn SetWindowPos(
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
        fn DwmSetWindowAttribute(
            hwnd: HWND,
            dw_attribute: DWORD,
            pv_attribute: *const c_void,
            cb_attribute: DWORD,
        ) -> HRESULT;
    }

    struct WindowChromeState {
        pid: DWORD,
        caption_bgr: u32,
        border_bgr: u32,
        text_bgr: u32,
        dark_mode: u32,
        applied_any: bool,
    }

    struct WindowVisibilityState {
        pid: DWORD,
        visible: bool,
        affected_any: bool,
    }

    unsafe extern "system" fn enum_chrome_proc(hwnd: HWND, lparam: LPARAM) -> BOOL {
        if lparam == 0 {
            return 0;
        }
        let state = &mut *(lparam as *mut WindowChromeState);
        if IsWindowVisible(hwnd) == 0 {
            return 1;
        }
        let mut window_pid: DWORD = 0;
        GetWindowThreadProcessId(hwnd, &mut window_pid);
        if window_pid != state.pid {
            return 1;
        }

        let attr_size = core::mem::size_of::<u32>() as DWORD;
        let dark_val = state.dark_mode;
        let mut dark_hr = DwmSetWindowAttribute(
            hwnd,
            DWMWA_USE_IMMERSIVE_DARK_MODE,
            (&dark_val as *const u32).cast::<c_void>(),
            attr_size,
        );
        if dark_hr < 0 {
            dark_hr = DwmSetWindowAttribute(
                hwnd,
                DWMWA_USE_IMMERSIVE_DARK_MODE_BEFORE_20H1,
                (&dark_val as *const u32).cast::<c_void>(),
                attr_size,
            );
        }
        if dark_hr >= 0 {
            state.applied_any = true;
        }

        let border_hr = DwmSetWindowAttribute(
            hwnd,
            DWMWA_BORDER_COLOR,
            (&state.border_bgr as *const u32).cast::<c_void>(),
            attr_size,
        );
        let caption_hr = DwmSetWindowAttribute(
            hwnd,
            DWMWA_CAPTION_COLOR,
            (&state.caption_bgr as *const u32).cast::<c_void>(),
            attr_size,
        );
        let text_hr = DwmSetWindowAttribute(
            hwnd,
            DWMWA_TEXT_COLOR,
            (&state.text_bgr as *const u32).cast::<c_void>(),
            attr_size,
        );
        if border_hr >= 0 || caption_hr >= 0 || text_hr >= 0 {
            state.applied_any = true;
        }
        1
    }

    unsafe extern "system" fn enum_visibility_proc(hwnd: HWND, lparam: LPARAM) -> BOOL {
        if lparam == 0 {
            return 0;
        }
        let state = &mut *(lparam as *mut WindowVisibilityState);
        let mut window_pid: DWORD = 0;
        GetWindowThreadProcessId(hwnd, &mut window_pid);
        if window_pid != state.pid {
            return 1;
        }
        if !GetWindow(hwnd, GW_OWNER).is_null() {
            return 1;
        }
        let mut rect = RECT {
            left: 0,
            top: 0,
            right: 0,
            bottom: 0,
        };
        if GetWindowRect(hwnd, &mut rect) == 0 {
            return 1;
        }
        let width = rect.right - rect.left;
        let height = rect.bottom - rect.top;
        // Skip Chromium's tiny/zero-size internal message-only and helper top-level windows.
        if width < 200 || height < 150 {
            return 1;
        }

        let ex_style = GetWindowLongPtrW(hwnd, GWL_EXSTYLE);
        if state.visible {
            let clear_cloak =
                WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE | WS_EX_LAYERED | WS_EX_TRANSPARENT;
            let updated_style = (ex_style & !clear_cloak) | WS_EX_APPWINDOW;
            if updated_style != ex_style {
                ShowWindow(hwnd, SW_HIDE);
                SetWindowLongPtrW(hwnd, GWL_EXSTYLE, updated_style);
            }
            if rect.left < -10_000 || rect.top < -10_000 || width < VISIBLE_MIN_WIDTH / 2 || height < VISIBLE_MIN_HEIGHT / 2 {
                let target_w = width.max(VISIBLE_MIN_WIDTH);
                let target_h = height.max(VISIBLE_MIN_HEIGHT);
                SetWindowPos(
                    hwnd,
                    core::ptr::null_mut(),
                    120,
                    80,
                    target_w,
                    target_h,
                    SWP_NOZORDER | SWP_FRAMECHANGED,
                );
            } else {
                SetWindowPos(
                    hwnd,
                    core::ptr::null_mut(),
                    0,
                    0,
                    0,
                    0,
                    SWP_NOMOVE | SWP_NOSIZE | SWP_NOZORDER | SWP_FRAMECHANGED,
                );
            }
            ShowWindow(hwnd, SW_SHOWNORMAL);
            SetForegroundWindow(hwnd);
            state.affected_any = true;
        } else {
            // Keep the Win32 window WS_VISIBLE while invisible (alpha=0, click-through, offscreen,
            // toolwindow without taskbar button) and shrink to 360x260 to minimize Chromium tile/GPU
            // backing memory without hiding WebContents (SW_HIDE stalls Widevine MediaSource).
            let was_visible = IsWindowVisible(hwnd) != 0;
            let cloak_flags =
                WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE | WS_EX_LAYERED | WS_EX_TRANSPARENT;
            let updated_style = (ex_style | cloak_flags) & !WS_EX_APPWINDOW;
            if updated_style != ex_style || was_visible {
                ShowWindow(hwnd, SW_HIDE);
            }
            if updated_style != ex_style {
                SetWindowLongPtrW(hwnd, GWL_EXSTYLE, updated_style);
            }
            SetLayeredWindowAttributes(hwnd, 0, 0, LWA_ALPHA);
            SetWindowPos(
                hwnd,
                core::ptr::null_mut(),
                -32_000,
                -32_000,
                CLOAKED_WIDTH,
                CLOAKED_HEIGHT,
                SWP_NOZORDER | SWP_NOACTIVATE | SWP_FRAMECHANGED,
            );
            ShowWindow(hwnd, SW_SHOWNOACTIVATE);
            state.affected_any = true;
        }
        1
    }

    pub fn apply_process_dark_titlebar(
        caption_bgr: u32,
        border_bgr: u32,
        text_bgr: u32,
        dark_mode: bool,
    ) -> bool {
        let mut state = WindowChromeState {
            pid: unsafe { GetCurrentProcessId() },
            caption_bgr: caption_bgr & COLORREF_MASK,
            border_bgr: border_bgr & COLORREF_MASK,
            text_bgr: text_bgr & COLORREF_MASK,
            dark_mode: if dark_mode { 1 } else { 0 },
            applied_any: false,
        };
        let state_ptr = (&mut state as *mut WindowChromeState) as LPARAM;
        unsafe {
            let _ = EnumWindows(enum_chrome_proc, state_ptr);
        }
        state.applied_any
    }

    pub fn set_process_windows_visible(target_pid: u32, visible: bool) -> bool {
        if target_pid == 0 {
            return false;
        }
        let mut state = WindowVisibilityState {
            pid: target_pid,
            visible,
            affected_any: false,
        };
        let state_ptr = (&mut state as *mut WindowVisibilityState) as LPARAM;
        unsafe {
            let _ = EnumWindows(enum_visibility_proc, state_ptr);
        }
        state.affected_any
    }

    pub fn bind_child_process_to_parent(child_pid: u32) -> bool {
        if child_pid == 0 {
            return false;
        }
        let job = get_or_create_child_job();
        if job.is_null() {
            return false;
        }
        unsafe {
            let proc_handle = OpenProcess(PROCESS_SET_QUOTA | PROCESS_TERMINATE, 0, child_pid);
            if proc_handle.is_null() {
                return false;
            }
            let assigned = AssignProcessToJobObject(job, proc_handle) != 0;
            CloseHandle(proc_handle);
            assigned
        }
    }
}

#[cfg(target_os = "windows")]
pub fn apply_process_dark_titlebar(
    caption_bgr: u32,
    border_bgr: u32,
    text_bgr: u32,
    dark_mode: bool,
) -> bool {
    imp::apply_process_dark_titlebar(caption_bgr, border_bgr, text_bgr, dark_mode)
}

#[cfg(not(target_os = "windows"))]
pub fn apply_process_dark_titlebar(
    _caption_bgr: u32,
    _border_bgr: u32,
    _text_bgr: u32,
    _dark_mode: bool,
) -> bool {
    false
}

#[cfg(target_os = "windows")]
pub fn set_process_windows_visible(target_pid: u32, visible: bool) -> bool {
    imp::set_process_windows_visible(target_pid, visible)
}

#[cfg(not(target_os = "windows"))]
pub fn set_process_windows_visible(_target_pid: u32, _visible: bool) -> bool {
    false
}

#[cfg(target_os = "windows")]
pub fn bind_child_process_to_parent(child_pid: u32) -> bool {
    imp::bind_child_process_to_parent(child_pid)
}

#[cfg(not(target_os = "windows"))]
pub fn bind_child_process_to_parent(_child_pid: u32) -> bool {
    false
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn converts_rgb_to_windows_colorref_bgr() {
        assert_eq!(rgb_to_bgr(0x00_00_00), 0x00_00_00);
        assert_eq!(rgb_to_bgr(0xFF_FF_FF), 0xFF_FF_FF);
        assert_eq!(rgb_to_bgr(0x1E_D7_60), 0x60_D7_1E);
        assert_eq!(rgb_to_bgr(0x09_07_0B), 0x0B_07_09);
        assert_eq!(rgb_to_bgr(0xFF_12_34_56), 0x56_34_12);
    }

    #[test]
    fn apply_process_dark_titlebar_is_safe_in_headless_test_process() {
        let applied = apply_process_dark_titlebar(
            rgb_to_bgr(0x00_00_00),
            rgb_to_bgr(0x1F_1F_26),
            rgb_to_bgr(0xFF_FF_FF),
            true,
        );
        #[cfg(not(target_os = "windows"))]
        assert!(!applied);
        #[cfg(target_os = "windows")]
        let _ = applied;
    }

    #[test]
    fn set_process_windows_visible_rejects_zero_pid() {
        assert!(!set_process_windows_visible(0, false));
        assert!(!set_process_windows_visible(0, true));
        assert!(!bind_child_process_to_parent(0));
    }

    #[cfg(all(target_os = "windows", target_pointer_width = "64"))]
    #[test]
    fn win32_job_object_extended_limit_info_matches_x64_abi_size() {
        assert_eq!(
            core::mem::size_of::<imp::JobObjectExtendedLimitInformation>(),
            144
        );
    }
}
