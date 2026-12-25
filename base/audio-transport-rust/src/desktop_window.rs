//! Native Windows 10/11 dark titlebar chrome via DWM attributes.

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
    type WNDENUMPROC = unsafe extern "system" fn(HWND, LPARAM) -> BOOL;

    const DWMWA_USE_IMMERSIVE_DARK_MODE_BEFORE_20H1: DWORD = 19;
    const DWMWA_USE_IMMERSIVE_DARK_MODE: DWORD = 20;
    const DWMWA_BORDER_COLOR: DWORD = 34;
    const DWMWA_CAPTION_COLOR: DWORD = 35;
    const DWMWA_TEXT_COLOR: DWORD = 36;
    const COLORREF_MASK: u32 = 0x00FF_FFFF;

    #[link(name = "kernel32")]
    extern "system" {
        fn GetCurrentProcessId() -> DWORD;
    }

    #[link(name = "user32")]
    extern "system" {
        fn EnumWindows(lp_enum_func: WNDENUMPROC, l_param: LPARAM) -> BOOL;
        fn GetWindowThreadProcessId(h_wnd: HWND, lpdw_process_id: *mut DWORD) -> DWORD;
        fn IsWindowVisible(h_wnd: HWND) -> BOOL;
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

    unsafe extern "system" fn enum_window_proc(hwnd: HWND, lparam: LPARAM) -> BOOL {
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
            // Older Windows 10 builds (1903/1909) exposed the dark-mode flag under attribute 19.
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

        // Caption, border, and text color attributes are Windows 11+; unsupported HRESULTs are ignored.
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
            let _ = EnumWindows(enum_window_proc, state_ptr);
        }
        state.applied_any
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
}
