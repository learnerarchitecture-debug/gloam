//! Native Win32 Blue Hour chrome: layout, painting, hit-testing and menus.
//!
//! Developed by Ayush Gupta · © 2026 Ayush Gupta

use windows::core::{w, PCWSTR};
use windows::Win32::Foundation::{COLORREF, HWND, RECT};
use windows::Win32::Graphics::Gdi::*;
use windows::Win32::UI::Input::KeyboardAndMouse::GetFocus;
use windows::Win32::UI::WindowsAndMessaging::*;

use crate::app::{App, CMD_ABOUT, CMD_BOOKMARKS, CMD_CHECK_UPDATES, CMD_DOWNLOADS, CMD_EXIT, CMD_HISTORY, CMD_NEW_PRIVATE_TAB, CMD_NEW_TAB, CMD_RECIPES, CMD_SETTINGS, CMD_TOGGLE_SHIELDS, InternalPage};

pub const GLYPH_BACK: &str = "\u{E72B}";
pub const GLYPH_FORWARD: &str = "\u{E72A}";
pub const GLYPH_REFRESH: &str = "\u{E72C}";
pub const GLYPH_STOP: &str = "\u{E711}";
pub const GLYPH_HOME: &str = "\u{E80F}";
pub const GLYPH_SHIELD: &str = "\u{E83D}";
pub const GLYPH_LOCK: &str = "\u{E72E}";
pub const GLYPH_STAR: &str = "\u{E734}";
pub const GLYPH_STAR_FILL: &str = "\u{E735}";
pub const GLYPH_MORE: &str = "\u{E712}";
pub const GLYPH_ADD: &str = "\u{E710}";
pub const GLYPH_SEARCH: &str = "\u{E721}";
pub const GLYPH_SETTING: &str = "\u{E713}";

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Hit {
    Tab(usize),
    TabClose(usize),
    NewTab,
    Back,
    Forward,
    Reload,
    Home,
    Shield,
    Private,
    Star,
    Settings,
    Menu,
    None,
}

#[derive(Debug, Clone, Copy)]
pub struct TabHit {
    pub index: usize,
    pub rect: RECT,
    pub close: RECT,
}

#[derive(Debug, Clone)]
pub struct Layout {
    pub width: i32,
    pub height: i32,
    pub scale: f32,
    pub tab_h: i32,
    pub tool_h: i32,
    pub content_top: i32,
    pub tabs: Vec<TabHit>,
    pub new_tab: RECT,
    pub back: RECT,
    pub forward: RECT,
    pub reload: RECT,
    pub home: RECT,
    pub omnibox: RECT,
    pub edit: RECT,
    pub shield: RECT,
    pub private: RECT,
    pub star: RECT,
    pub settings: RECT,
    pub menu: RECT,
}

pub struct MenuRequest {
    pub x: i32,
    pub y: i32,
}

pub fn make_font(height: i32, weight: i32, family: PCWSTR) -> HFONT {
    unsafe {
        CreateFontW(
            height,
            0,
            0,
            0,
            weight,
            0,
            0,
            0,
            DEFAULT_CHARSET,
            OUT_DEFAULT_PRECIS,
            CLIP_DEFAULT_PRECIS,
            ANTIALIASED_QUALITY,
            0,
            family,
        )
    }
}

fn rect(x: i32, y: i32, width: i32, height: i32) -> RECT {
    RECT {
        left: x,
        top: y,
        right: x + width,
        bottom: y + height,
    }
}

fn contains(r: &RECT, x: i32, y: i32) -> bool {
    x >= r.left && x < r.right && y >= r.top && y < r.bottom
}

impl App {
    pub fn layout(&self) -> Layout {
        let mut client = RECT::default();
        unsafe {
            let _ = GetClientRect(self.hwnd, &mut client);
        }
        let width = client.right - client.left;
        let height = client.bottom - client.top;
        let s = |v: i32| ((v as f32) * self.scale).round() as i32;

        let tab_h = s(38);
        let tool_h = s(48);
        let content_top = if self.fullscreen { 0 } else { tab_h + tool_h };

        let gap = s(4);
        let plus = s(30);
        let min_w = s(72);
        let max_w = s(210);
        let strip_inner = width - s(16);
        let avail = (strip_inner - plus - gap).max(min_w);
        let count = self.tabs.len().max(1);
        let tab_w = ((avail - gap * (count as i32 - 1)) / count as i32).clamp(min_w, max_w);
        let visible_max = (((avail + gap) / (min_w + gap)).max(1)) as usize;
        let n = self.tabs.len();
        let start = if n > visible_max {
            self.active.saturating_sub(visible_max - 1).min(n - visible_max)
        } else {
            0
        };
        let visible = visible_max.min(n.saturating_sub(start));

        let mut tabs = Vec::with_capacity(visible);
        let mut x = s(8);
        for k in 0..visible {
            let index = start + k;
            let active = index == self.active;
            let top = if active { s(5) } else { s(7) };
            let bottom = if active { tab_h + 1 } else { tab_h - s(3) };
            let r = rect(x, top, tab_w, bottom - top);
            let close_size = s(22);
            let close = rect(
                r.right - close_size - s(5),
                r.top + (r.bottom - r.top - close_size) / 2,
                close_size,
                close_size,
            );
            tabs.push(TabHit { index, rect: r, close });
            x += tab_w + gap;
        }
        let new_tab = rect(x + gap, s(6), plus, tab_h - s(12));

        let btn = s(34);
        let btn_y = tab_h + s(7);
        let back = rect(s(10), btn_y, btn, btn);
        let forward = rect(back.right + s(2), btn_y, btn, btn);
        let reload = rect(forward.right + s(2), btn_y, btn, btn);
        let home = rect(reload.right + s(2), btn_y, btn, btn);

        let menu_w = s(34);
        let gear_w = s(34);
        let private_w = s(86);
        let shield_w = s(86);
        let star_w = s(34);
        let margin = s(10);
        let menu = rect(width - margin - menu_w, btn_y, menu_w, btn);
        let settings = rect(menu.left - gap - gear_w, btn_y, gear_w, btn);
        let private = rect(settings.left - gap - private_w, tab_h + s(9), private_w, s(30));
        let shield = rect(private.left - gap - shield_w, tab_h + s(9), shield_w, s(30));
        let star = rect(shield.left - gap - star_w, btn_y, star_w, btn);
        let omnibox_left = home.right + s(12);
        let omnibox = rect(omnibox_left, tab_h + s(8), (star.left - s(6) - omnibox_left).max(s(120)), s(32));
        let edit = rect(
            omnibox.left + s(32),
            tab_h + s(13),
            (omnibox.right - s(10) - (omnibox.left + s(32))).max(s(40)),
            s(22),
        );

        Layout {
            width,
            height,
            scale: self.scale,
            tab_h,
            tool_h,
            content_top,
            tabs,
            new_tab,
            back,
            forward,
            reload,
            home,
            omnibox,
            edit,
            shield,
            private,
            star,
            settings,
            menu,
        }
    }

    pub fn resize_webviews(&self) {
        let bounds = self.content_rect();
        for tab in &self.tabs {
            if let Some(controller) = &tab.controller {
                let _ = unsafe { controller.SetBounds(bounds) };
            }
        }
        let layout = self.layout();
        unsafe {
            let _ = SetWindowPos(
                self.edit,
                None,
                layout.edit.left,
                layout.edit.top,
                layout.edit.right - layout.edit.left,
                layout.edit.bottom - layout.edit.top,
                SWP_NOACTIVATE | SWP_NOZORDER,
            );
        }
    }

    pub fn invalidate_chrome(&self) {
        unsafe {
            let _ = InvalidateRect(Some(self.hwnd), None, false);
        }
    }

    pub fn paint(&self, hdc: HDC) {
        if self.fullscreen {
            return;
        }
        let layout = self.layout();
        let pal = self.chrome_palette();
        let s = |v: i32| ((v as f32) * self.scale).round() as i32;

        let client = RECT {
            left: 0,
            top: 0,
            right: layout.width,
            bottom: layout.height,
        };
        let toolbar = rect(0, layout.tab_h, layout.width, layout.tool_h);
        unsafe {
            let brush = CreateSolidBrush(pal.chrome);
            let _ = FillRect(hdc, &client, brush);
            let _ = DeleteObject(brush.into());
            let brush = CreateSolidBrush(pal.toolbar);
            let _ = FillRect(hdc, &toolbar, brush);
            let _ = DeleteObject(brush.into());
            let brush = CreateSolidBrush(pal.line);
            let divider = rect(0, layout.content_top - s(1), layout.width, s(1));
            let _ = FillRect(hdc, &divider, brush);
            let _ = DeleteObject(brush.into());

            let f_ui = make_font(-s(13), 400, w!("Segoe UI"));
            let f_ui_bold = make_font(-s(13), 600, w!("Segoe UI"));
            let f_tab = make_font(-s(13), 600, w!("Segoe UI"));
            let f_icon = make_font(-s(16), 400, w!("Segoe MDL2 Assets"));
            let f_icon_small = make_font(-s(11), 400, w!("Segoe MDL2 Assets"));
            let f_count = make_font(-s(12), 700, w!("Segoe UI"));

            for tab_hit in &layout.tabs {
                let Some(tab) = self.tabs.get(tab_hit.index) else {
                    continue;
                };
                let active = tab_hit.index == self.active;
                let fill = if active { pal.toolbar } else { pal.tab_inactive };
                let border = if active { Some((pal.line, s(1))) } else { None };
                fill_round_rect(hdc, &tab_hit.rect, s(9), fill, border);
                if active {
                    let radius = s(9);
                    let bottom = RECT {
                        left: tab_hit.rect.left + radius,
                        top: tab_hit.rect.bottom - radius,
                        right: tab_hit.rect.right - radius,
                        bottom: tab_hit.rect.bottom + s(1),
                    };
                    let brush = CreateSolidBrush(pal.toolbar);
                    let _ = FillRect(hdc, &bottom, brush);
                    let _ = DeleteObject(brush.into());

                    let line_color = if tab.private { pal.private } else { pal.accent };
                    let line = RECT {
                        left: tab_hit.rect.left + s(12),
                        top: tab_hit.rect.top + s(3),
                        right: tab_hit.rect.right - s(12),
                        bottom: tab_hit.rect.top + s(5),
                    };
                    let brush = CreateSolidBrush(line_color);
                    let _ = FillRect(hdc, &line, brush);
                    let _ = DeleteObject(brush.into());
                }

                let mut text_left = tab_hit.rect.left + s(12);
                if tab.private {
                    let lock = rect(
                        tab_hit.rect.left + s(8),
                        tab_hit.rect.top + (tab_hit.rect.bottom - tab_hit.rect.top - s(12)) / 2,
                        s(14),
                        s(12),
                    );
                    draw_glyph(hdc, GLYPH_LOCK, &lock, f_icon_small, pal.private);
                    text_left += s(16);
                }
                let title = if tab.title.trim().is_empty() {
                    if tab.private { "Private tab" } else { "New tab" }
                } else {
                    tab.title.as_str()
                };
                let title_rect = RECT {
                    left: text_left,
                    top: tab_hit.rect.top,
                    right: tab_hit.rect.right - s(26),
                    bottom: tab_hit.rect.bottom,
                };
                draw_text(
                    hdc,
                    title,
                    &title_rect,
                    f_tab,
                    if active { pal.text } else { pal.muted },
                    DT_SINGLELINE | DT_VCENTER | DT_END_ELLIPSIS,
                );

                draw_glyph(hdc, GLYPH_STOP, &tab_hit.close, f_icon_small, pal.muted);
            }

            fill_round_rect(hdc, &layout.new_tab, s(9), pal.tab_inactive, None);
            draw_glyph(hdc, GLYPH_ADD, &layout.new_tab, f_icon, pal.text);

            let back_color = if self.active_tab().map(|t| t.can_back).unwrap_or(false) { pal.text } else { pal.muted };
            let forward_color = if self.active_tab().map(|t| t.can_forward).unwrap_or(false) { pal.text } else { pal.muted };
            draw_glyph(hdc, GLYPH_BACK, &layout.back, f_icon, back_color);
            draw_glyph(hdc, GLYPH_FORWARD, &layout.forward, f_icon, forward_color);
            let reload_glyph = if self.active_tab().map(|t| t.loading).unwrap_or(false) { GLYPH_STOP } else { GLYPH_REFRESH };
            draw_glyph(hdc, reload_glyph, &layout.reload, f_icon, pal.text);
            draw_glyph(hdc, GLYPH_HOME, &layout.home, f_icon, pal.text);

            let active_private = self.active_tab().map(|t| t.private).unwrap_or(false);
            let edit_focused = GetFocus().0 == self.edit.0;
            fill_round_rect(
                hdc,
                &layout.omnibox,
                s(11),
                pal.surface,
                Some((
                    if active_private {
                        pal.private
                    } else if edit_focused {
                        pal.accent
                    } else {
                        pal.line
                    },
                    s(1),
                )),
            );
            let search_rect = rect(
                layout.omnibox.left + s(10),
                layout.omnibox.top + (layout.omnibox.bottom - layout.omnibox.top - s(14)) / 2,
                s(14),
                s(14),
            );
            draw_glyph(
                hdc,
                if active_private { GLYPH_LOCK } else { GLYPH_SEARCH },
                &search_rect,
                f_icon_small,
                if active_private { pal.private } else { pal.muted },
            );

            let shields_on = self.settings.shields_enabled;
            fill_round_rect(
                hdc,
                &layout.shield,
                s(15),
                pal.surface,
                Some((if shields_on { pal.accent } else { pal.line }, s(1))),
            );
            let shield_icon = rect(
                layout.shield.left + s(10),
                layout.shield.top + s(8),
                s(14),
                s(14),
            );
            draw_glyph(hdc, GLYPH_SHIELD, &shield_icon, f_icon_small, if shields_on { pal.accent } else { pal.muted });
            let blocked = self.active_tab().map(|t| t.blocked).unwrap_or(self.session_blocked);
            let count_text = if shields_on { compact_count(blocked) } else { "Off".into() };
            let count_rect = RECT {
                left: layout.shield.left + s(28),
                top: layout.shield.top,
                right: layout.shield.right - s(10),
                bottom: layout.shield.bottom,
            };
            draw_text(hdc, &count_text, &count_rect, f_count, if shields_on { pal.text } else { pal.muted }, DT_SINGLELINE | DT_VCENTER | DT_RIGHT);

            fill_round_rect(hdc, &layout.private, s(15), pal.surface, Some((pal.private, s(1))));
            let private_icon = rect(
                layout.private.left + s(10),
                layout.private.top + s(8),
                s(14),
                s(14),
            );
            draw_glyph(hdc, GLYPH_LOCK, &private_icon, f_icon_small, pal.private);
            let private_label = rect(
                layout.private.left + s(28),
                layout.private.top,
                layout.private.right - layout.private.left - s(34),
                layout.private.bottom - layout.private.top,
            );
            draw_text(hdc, "Private", &private_label, f_ui_bold, pal.private, DT_SINGLELINE | DT_VCENTER);

            let bookmarked = self
                .active_tab()
                .map(|tab| self.settings.contains_url(&tab.url))
                .unwrap_or(false);
            draw_glyph(
                hdc,
                if bookmarked { GLYPH_STAR_FILL } else { GLYPH_STAR },
                &layout.star,
                f_icon,
                if bookmarked { pal.accent } else { pal.muted },
            );
            let settings_color = if matches!(
                self.active_tab().and_then(|tab| tab.internal.as_ref()),
                Some(InternalPage::Settings { .. })
            ) {
                pal.accent
            } else {
                pal.text
            };
            draw_glyph(hdc, GLYPH_SETTING, &layout.settings, f_icon, settings_color);
            draw_glyph(hdc, GLYPH_MORE, &layout.menu, f_icon, pal.text);

            if self.env_failed {
                let message = "Gloam needs Microsoft Edge WebView2 Runtime.\nInstall or repair it, then open Gloam again.";
                let message_rect = rect(layout.width / 4, layout.content_top + s(60), (layout.width * 3) / 4, s(90));
                draw_text(hdc, message, &message_rect, f_ui, pal.text, DT_CENTER | DT_VCENTER | DT_WORDBREAK);
            }

            let _ = DeleteObject(f_ui.into());
            let _ = DeleteObject(f_ui_bold.into());
            let _ = DeleteObject(f_tab.into());
            let _ = DeleteObject(f_icon.into());
            let _ = DeleteObject(f_icon_small.into());
            let _ = DeleteObject(f_count.into());
        }
    }

    /// Paint the omnibox suggestion popup (history matches + continue/search).
    pub fn paint_suggestions(&self, hdc: HDC) {
        if self.suggest_items.is_empty() {
            return;
        }
        let pal = self.chrome_palette();
        let s = |v: i32| ((v as f32) * self.scale).round() as i32;
        let mut client = RECT::default();
        unsafe {
            let _ = GetClientRect(self.suggest_hwnd, &mut client);
        }
        let whole = RECT {
            left: 0,
            top: 0,
            right: client.right,
            bottom: client.bottom,
        };
        let _ = self.layout();
        unsafe {
            let brush = CreateSolidBrush(pal.bg);
            let _ = FillRect(hdc, &whole, brush);
            let _ = DeleteObject(brush.into());
            fill_round_rect(
                hdc,
                &whole,
                s(8),
                pal.panel,
                Some((pal.line, 1)),
            );

            let row_h = ((48.0 * self.scale).round() as i32).max(30);
            let pad = ((5.0 * self.scale).round() as i32).max(2);
            let f_label = make_font(-s(13), 600, w!("Segoe UI"));
            let f_detail = make_font(-s(11), 400, w!("Segoe UI"));
            let f_icon = make_font(-s(14), 400, w!("Segoe MDL2 Assets"));
            for (index, item) in self.suggest_items.iter().enumerate() {
                let top = pad + index as i32 * row_h;
                let row = RECT {
                    left: s(4),
                    top,
                    right: whole.right - s(4),
                    bottom: top + row_h,
                };
                let selected = index == self.suggest_selected;
                if selected {
                    fill_round_rect(hdc, &row, s(6), pal.chrome, None);
                    let bar = RECT {
                        left: row.left + s(2),
                        top: row.top + s(8),
                        right: row.left + s(5),
                        bottom: row.bottom - s(8),
                    };
                    let brush = CreateSolidBrush(pal.accent);
                    let _ = FillRect(hdc, &bar, brush);
                    let _ = DeleteObject(brush.into());
                }
                let icon_rect = RECT {
                    left: row.left + s(10),
                    top: row.top,
                    right: row.left + s(30),
                    bottom: row.bottom,
                };
                let glyph = if matches!(item.kind, crate::app::SuggestKind::Search) {
                    GLYPH_SEARCH
                } else {
                    GLYPH_HOME
                };
                draw_glyph(hdc, glyph, &icon_rect, f_icon, if selected { pal.accent } else { pal.muted });
                let label_rect = RECT {
                    left: row.left + s(34),
                    top: row.top + s(5),
                    right: row.right - s(10),
                    bottom: row.top + row_h / 2 + s(2),
                };
                draw_text(
                    hdc,
                    &item.label,
                    &label_rect,
                    f_label,
                    pal.text,
                    DT_LEFT | DT_SINGLELINE | DT_END_ELLIPSIS | DT_VCENTER,
                );
                let detail_rect = RECT {
                    left: row.left + s(34),
                    top: row.top + row_h / 2 + s(1),
                    right: row.right - s(10),
                    bottom: row.bottom - s(3),
                };
                draw_text(
                    hdc,
                    &item.detail,
                    &detail_rect,
                    f_detail,
                    pal.muted,
                    DT_LEFT | DT_SINGLELINE | DT_END_ELLIPSIS | DT_VCENTER,
                );
            }
            let _ = DeleteObject(f_label.into());
            let _ = DeleteObject(f_detail.into());
            let _ = DeleteObject(f_icon.into());
        }
    }
}

pub fn hit_test(layout: &Layout, x: i32, y: i32) -> Hit {
    if y < layout.tab_h {
        for tab in &layout.tabs {
            if contains(&tab.close, x, y) {
                return Hit::TabClose(tab.index);
            }
        }
        for tab in &layout.tabs {
            if contains(&tab.rect, x, y) {
                return Hit::Tab(tab.index);
            }
        }
        if contains(&layout.new_tab, x, y) {
            return Hit::NewTab;
        }
        return Hit::None;
    }
    if y < layout.content_top {
        if contains(&layout.back, x, y) {
            return Hit::Back;
        }
        if contains(&layout.forward, x, y) {
            return Hit::Forward;
        }
        if contains(&layout.reload, x, y) {
            return Hit::Reload;
        }
        if contains(&layout.home, x, y) {
            return Hit::Home;
        }
        if contains(&layout.shield, x, y) {
            return Hit::Shield;
        }
        if contains(&layout.private, x, y) {
            return Hit::Private;
        }
        if contains(&layout.star, x, y) {
            return Hit::Star;
        }
        if contains(&layout.settings, x, y) {
            return Hit::Settings;
        }
        if contains(&layout.menu, x, y) {
            return Hit::Menu;
        }
    }
    Hit::None
}

pub fn show_menu(hwnd: HWND, x: i32, y: i32) {
    unsafe {
        let Ok(menu) = CreatePopupMenu() else {
            return;
        };
        let _ = AppendMenuW(menu, MF_STRING, CMD_NEW_TAB as usize, w!("New tab\tCtrl+T"));
        let _ = AppendMenuW(menu, MF_STRING, CMD_NEW_PRIVATE_TAB as usize, w!("New private tab\tCtrl+Shift+N"));
        let _ = AppendMenuW(menu, MF_STRING, CMD_BOOKMARKS as usize, w!("Bookmarks & arrangement"));
        let _ = AppendMenuW(menu, MF_STRING, CMD_HISTORY as usize, w!("History"));
        let _ = AppendMenuW(menu, MF_STRING, CMD_DOWNLOADS as usize, w!("Downloads\tCtrl+J"));
        let _ = AppendMenuW(menu, MF_STRING, CMD_SETTINGS as usize, w!("Settings\tCtrl+,"));
        let _ = AppendMenuW(menu, MF_SEPARATOR, 0, PCWSTR::null());
        let _ = AppendMenuW(menu, MF_STRING, CMD_TOGGLE_SHIELDS as usize, w!("Toggle shields"));
        let _ = AppendMenuW(menu, MF_STRING, CMD_RECIPES as usize, w!("Recipes log"));
        let _ = AppendMenuW(menu, MF_STRING, CMD_CHECK_UPDATES as usize, w!("Check for updates"));
        let _ = AppendMenuW(menu, MF_STRING, CMD_ABOUT as usize, w!("About Gloam"));
        let _ = AppendMenuW(menu, MF_SEPARATOR, 0, PCWSTR::null());
        let _ = AppendMenuW(menu, MF_STRING, CMD_EXIT as usize, w!("Exit"));

        let command = TrackPopupMenu(
            menu,
            TPM_LEFTALIGN | TPM_TOPALIGN | TPM_RETURNCMD | TPM_RIGHTBUTTON,
            x,
            y,
            None,
            hwnd,
            None,
        );
        let _ = DestroyMenu(menu);
        if command.0 != 0 {
            crate::app::with_app(|app| app.handle_menu_command(command.0 as u32));
        }
    }
}

unsafe fn draw_text(hdc: HDC, text: &str, rect: &RECT, font: HFONT, color: COLORREF, format: DRAW_TEXT_FORMAT) {
    let mut buffer: Vec<u16> = text.encode_utf16().collect();
    let mut r = *rect;
    let _ = SelectObject(hdc, font.into());
    let _ = SetTextColor(hdc, color);
    let _ = SetBkMode(hdc, TRANSPARENT);
    let _ = DrawTextW(hdc, &mut buffer, &mut r, format);
}

unsafe fn draw_glyph(hdc: HDC, glyph: &str, rect: &RECT, font: HFONT, color: COLORREF) {
    draw_text(
        hdc,
        glyph,
        rect,
        font,
        color,
        DT_CENTER | DT_VCENTER | DT_SINGLELINE,
    );
}

unsafe fn fill_round_rect(hdc: HDC, rect: &RECT, radius: i32, fill: COLORREF, border: Option<(COLORREF, i32)>) {
    let brush = CreateSolidBrush(fill);
    let old_brush = SelectObject(hdc, brush.into());
    if let Some((color, width)) = border {
        let pen = CreatePen(PS_SOLID, width.max(1), color);
        let old_pen = SelectObject(hdc, pen.into());
        let _ = RoundRect(
            hdc,
            rect.left,
            rect.top,
            rect.right,
            rect.bottom,
            radius.max(1) * 2,
            radius.max(1) * 2,
        );
        let _ = SelectObject(hdc, old_pen);
        let _ = DeleteObject(pen.into());
    } else {
        let _ = RoundRect(
            hdc,
            rect.left,
            rect.top,
            rect.right,
            rect.bottom,
            radius.max(1) * 2,
            radius.max(1) * 2,
        );
    }
    let _ = SelectObject(hdc, old_brush);
    let _ = DeleteObject(brush.into());
}

fn compact_count(value: u64) -> String {
    if value < 1000 {
        value.to_string()
    } else if value < 1_000_000 {
        format!("{:.1}k", value as f64 / 1000.0)
    } else {
        format!("{:.1}M", value as f64 / 1_000_000.0)
    }
}