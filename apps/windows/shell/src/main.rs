//! Gloam — Chromium-powered (WebView2) Windows browser shell.
//!
//! Developed by Ayush Gupta · © 2026 Ayush Gupta

#![windows_subsystem = "windows"]

use std::cell::RefCell;
use std::rc::Rc;

use gloam_windows::app::{clear_app, install_app, wnd_proc, App};
use windows::core::{w, HSTRING, PCWSTR};
use windows::Win32::Foundation::HINSTANCE;
use windows::Win32::Graphics::Gdi::{InvalidateRect, UpdateWindow};
use windows::Win32::System::Com::{CoInitializeEx, COINIT_APARTMENTTHREADED};
use windows::Win32::System::LibraryLoader::GetModuleHandleW;
use windows::Win32::UI::HiDpi::{SetProcessDpiAwarenessContext, DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2};
use windows::Win32::UI::WindowsAndMessaging::*;

const CLASS_NAME: PCWSTR = w!("GloamBrowser");
const TITLE: PCWSTR = w!("Gloam — The quiet browser. Built for architecture.");

fn main() -> Result<(), String> {
    unsafe {
        let _ = CoInitializeEx(None, COINIT_APARTMENTTHREADED);
        let _ = SetProcessDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);

        let module = GetModuleHandleW(None).map_err(|e| e.to_string())?;
        let hinstance = HINSTANCE(module.0);

        let cursor = LoadCursorW(None, IDC_ARROW).map_err(|e| e.to_string())?;
        let icon = LoadIconW(Some(hinstance), PCWSTR(1 as *const u16)).ok();

        let wc = WNDCLASSEXW {
            cbSize: std::mem::size_of::<WNDCLASSEXW>() as u32,
            style: Default::default(),
            lpfnWndProc: Some(wnd_proc),
            cbClsExtra: 0,
            cbWndExtra: 0,
            hInstance: hinstance,
            hIcon: icon.unwrap_or_default(),
            hCursor: cursor,
            hbrBackground: Default::default(),
            lpszMenuName: PCWSTR::default(),
            lpszClassName: CLASS_NAME,
            hIconSm: icon.unwrap_or_default(),
        };
        if RegisterClassExW(&wc) == 0 {
            return Err("Could not register the Gloam window class".into());
        }

        let hwnd = CreateWindowExW(
            Default::default(),
            CLASS_NAME,
            TITLE,
            WS_OVERLAPPEDWINDOW,
            CW_USEDEFAULT,
            CW_USEDEFAULT,
            1280,
            820,
            None,
            None,
            Some(hinstance),
            None,
        )
        .map_err(|e| e.to_string())?;

        let app = Rc::new(RefCell::new(App::new(hwnd, hinstance)?));
        install_app(app.clone());
        // The EDIT control paints its first frame before `APP` is installed
        // (when its theme brush is not available yet); force a full repaint.
        let _ = InvalidateRect(Some(app.borrow().edit), None, true);

        if let Some(message) = app.borrow_mut().start() {
            clear_app();
            let text = HSTRING::from(message.as_str());
            let caption = HSTRING::from("Gloam");
            let _ = MessageBoxW(
                Some(hwnd),
                PCWSTR::from_raw(text.as_ptr()),
                PCWSTR::from_raw(caption.as_ptr()),
                MB_OK | MB_ICONERROR,
            );
            let _ = DestroyWindow(hwnd);
            return Ok(());
        }

        let _ = ShowWindow(hwnd, SW_SHOW);
        let _ = UpdateWindow(hwnd);

        let mut msg = MSG::default();
        while GetMessageW(&mut msg, None, 0, 0).as_bool() {
            let _ = TranslateMessage(&msg);
            let _ = DispatchMessageW(&msg);
        }

        clear_app();
        Ok(())
    }
}