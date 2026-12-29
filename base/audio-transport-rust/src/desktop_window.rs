// SPDX-License-Identifier: GPL-3.0-only
//! Native Windows 10/11 dark titlebar chrome and single-browser window visibility via Win32 FFI.

#[cfg(target_os = "windows")]
mod win32_ffi;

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

    use super::win32_ffi::{
        set_dwm_u32, AssignProcessToJobObject, CloseHandle, CreateJobObjectW, EnumWindows,
        GetCurrentProcessId, GetWindow, GetWindowLongPtrW, GetWindowRect, GetWindowThreadProcessId,
        IsWindowVisible, JobObjectExtendedLimitInformation, OpenProcess, SetForegroundWindow,
        SetInformationJobObject, SetLayeredWindowAttributes, SetWindowLongPtrW, SetWindowPos,
        ShowWindow, BOOL, CLOAK_EX_STYLES, COLORREF_MASK, DWORD, DWMWA_BORDER_COLOR,
        DWMWA_CAPTION_COLOR, DWMWA_TEXT_COLOR, DWMWA_USE_IMMERSIVE_DARK_MODE,
        DWMWA_USE_IMMERSIVE_DARK_MODE_BEFORE_20H1, GWL_EXSTYLE, GW_OWNER, HANDLE, HWND,
        JOB_OBJECT_EXTENDED_LIMIT_INFO_CLASS, JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE, LPARAM,
        LWA_ALPHA, PROCESS_SET_QUOTA, PROCESS_TERMINATE, RECT, SWP_FRAMECHANGED, SWP_NOACTIVATE,
        SWP_NOMOVE, SWP_NOSIZE, SWP_NOZORDER, SW_HIDE, SW_SHOWNORMAL, SW_SHOWNOACTIVATE,
        WS_EX_APPWINDOW,
    };

    const CLOAKED_WIDTH: i32 = 360;
    const CLOAKED_HEIGHT: i32 = 260;
    const VISIBLE_MIN_WIDTH: i32 = 1040;
    const VISIBLE_MIN_HEIGHT: i32 = 740;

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

        let mut dark_hr = set_dwm_u32(hwnd, DWMWA_USE_IMMERSIVE_DARK_MODE, state.dark_mode);
        if dark_hr < 0 {
            dark_hr = set_dwm_u32(
                hwnd,
                DWMWA_USE_IMMERSIVE_DARK_MODE_BEFORE_20H1,
                state.dark_mode,
            );
        }
        if dark_hr >= 0 {
            state.applied_any = true;
        }

        let border_hr = set_dwm_u32(hwnd, DWMWA_BORDER_COLOR, state.border_bgr);
        let caption_hr = set_dwm_u32(hwnd, DWMWA_CAPTION_COLOR, state.caption_bgr);
        let text_hr = set_dwm_u32(hwnd, DWMWA_TEXT_COLOR, state.text_bgr);
        if border_hr >= 0 || caption_hr >= 0 || text_hr >= 0 {
            state.applied_any = true;
        }
        1
    }

    unsafe fn restore_window_visible(hwnd: HWND, rect: &RECT, width: i32, height: i32, ex_style: isize) {
        let updated_style = (ex_style & !CLOAK_EX_STYLES) | WS_EX_APPWINDOW;
        if updated_style != ex_style {
            ShowWindow(hwnd, SW_HIDE);
            SetWindowLongPtrW(hwnd, GWL_EXSTYLE, updated_style);
        }
        if rect.left < -10_000
            || rect.top < -10_000
            || width < VISIBLE_MIN_WIDTH / 2
            || height < VISIBLE_MIN_HEIGHT / 2
        {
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
    }

    unsafe fn cloak_window_offscreen(hwnd: HWND, ex_style: isize) {
        // Keep the Win32 window WS_VISIBLE while invisible (alpha=0, click-through, offscreen,
        // toolwindow without taskbar button) and shrink to 360x260 to minimize Chromium tile/GPU
        // backing memory without hiding WebContents (SW_HIDE stalls Widevine MediaSource).
        let was_visible = IsWindowVisible(hwnd) != 0;
        let updated_style = (ex_style | CLOAK_EX_STYLES) & !WS_EX_APPWINDOW;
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
            restore_window_visible(hwnd, &rect, width, height, ex_style);
        } else {
            cloak_window_offscreen(hwnd, ex_style);
        }
        state.affected_any = true;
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
            core::mem::size_of::<win32_ffi::JobObjectExtendedLimitInformation>(),
            144
        );
    }
}
