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

    type HWND = *mut c_void;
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

    #[repr(C)]
    struct RECT {
        left: i32,
        top: i32,
        right: i32,
        bottom: i32,
    }

    #[link(name = "kernel32")]
    extern "system" {
        fn GetCurrentProcessId() -> DWORD;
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
            if rect.left < -10_000 || rect.top < -10_000 {
                let target_w = if width > 320 { width } else { 1100 };
                let target_h = if height > 240 { height } else { 760 };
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
            // toolwindow without taskbar button): leaving Chrome SW_HIDE causes Blink to mark the
            // WebContents hidden and defer MediaSource `sourceopen`, stalling Widevine playback.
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
            let target_w = if width > 320 { width } else { 1100 };
            let target_h = if height > 240 { height } else { 760 };
            SetWindowPos(
                hwnd,
                core::ptr::null_mut(),
                -32_000,
                -32_000,
                target_w,
                target_h,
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
    }
}
