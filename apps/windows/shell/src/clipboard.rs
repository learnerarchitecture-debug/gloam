//! Minimal Win32 clipboard helpers for Gloam's opt-in clipboard sync.
//!
//! Only plain Unicode text (CF_UNICODETEXT) is read or written. Nothing is
//! logged, persisted in plaintext beyond the local sync setting, or touched
//! while clipboard sync is off.
//!
//! Developed by Ayush Gupta A� Ac 2026 Ayush Gupta

use windows::Win32::Foundation::{GlobalFree, HANDLE, HGLOBAL};
use windows::Win32::System::DataExchange::{
    AddClipboardFormatListener, EmptyClipboard, GetClipboardData, IsClipboardFormatAvailable,
    OpenClipboard, RemoveClipboardFormatListener, SetClipboardData,
};
use windows::Win32::System::Memory::{GlobalAlloc, GlobalLock, GlobalSize, GlobalUnlock, GMEM_MOVEABLE};
use windows::Win32::Foundation::HWND;

const CF_UNICODETEXT: u32 = 13;
pub const WM_CLIPBOARDUPDATE: u32 = 0x031D;

pub fn start_listening(hwnd: HWND) -> bool {
    unsafe { AddClipboardFormatListener(hwnd) }.is_ok()
}

pub fn stop_listening(hwnd: HWND) {
    unsafe {
        let _ = RemoveClipboardFormatListener(hwnd);
    }
}

/// Read the current clipboard as UTF-8 text. Returns None for non-text or
/// empty clipboards.
pub fn read_text() -> Option<String> {
    unsafe {
        if IsClipboardFormatAvailable(CF_UNICODETEXT).is_err() {
            return None;
        }
        OpenClipboard(None).ok()?;
        let result = (|| {
            let handle = GetClipboardData(CF_UNICODETEXT).ok()?;
            let hglobal = HGLOBAL(handle.0);
            let ptr = GlobalLock(hglobal) as *const u16;
            if ptr.is_null() {
                return None;
            }
            let byte_len = GlobalSize(hglobal);
            let cap = (byte_len / 2).max(1);
            let slice = std::slice::from_raw_parts(ptr, cap);
            let len = slice.iter().position(|&c| c == 0).unwrap_or(cap);
            let text = String::from_utf16_lossy(&slice[..len]);
            let _ = GlobalUnlock(hglobal);
            Some(text)
        })();
        let _ = windows::Win32::System::DataExchange::CloseClipboard();
        result.filter(|text| !text.is_empty())
    }
}

/// Replace the clipboard contents with `text` (CF_UNICODETEXT, null terminated).
pub fn write_text(text: &str) -> bool {
    let wide: Vec<u16> = text.encode_utf16().chain(std::iter::once(0)).collect();
    let bytes = wide.len() * 2;
    unsafe {
        let Ok(_) = OpenClipboard(None) else {
            return false;
        };
        let outcome = (|| {
            EmptyClipboard().ok()?;
            let hglobal = GlobalAlloc(GMEM_MOVEABLE, bytes).ok()?;
            let ptr = GlobalLock(hglobal) as *mut u16;
            if ptr.is_null() {
                let _ = GlobalFree(Some(hglobal));
                return None;
            }
            std::ptr::copy_nonoverlapping(wide.as_ptr(), ptr, wide.len());
            let _ = GlobalUnlock(hglobal);
            match SetClipboardData(CF_UNICODETEXT, Some(HANDLE(hglobal.0))) {
                Ok(_) => Some(()),
                Err(_) => {
                    let _ = GlobalFree(Some(hglobal));
                    None
                }
            }
        })();
        let _ = windows::Win32::System::DataExchange::CloseClipboard();
        outcome.is_some()
    }
}
