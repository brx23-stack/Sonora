//! Previous, play/pause and next buttons under the Windows taskbar preview.

use tauri::{AppHandle, Emitter, WebviewWindow};
use windows::Win32::Foundation::{HWND, LPARAM, LRESULT, WPARAM};
use windows::Win32::System::Com::{CoCreateInstance, CoInitializeEx, CLSCTX_INPROC_SERVER, COINIT_APARTMENTTHREADED};
use windows::Win32::UI::Shell::{
    DefSubclassProc, ITaskbarList3, SetWindowSubclass, TaskbarList, THBF_ENABLED, THBN_CLICKED, THB_FLAGS, THB_ICON, THB_TOOLTIP, THUMBBUTTON,
};
use windows::Win32::UI::WindowsAndMessaging::{CreateIconFromResourceEx, HICON, LR_DEFAULTCOLOR, WM_COMMAND};

const PREVIOUS: &[u8] = include_bytes!("../../assets/previous.png");
const PLAY: &[u8] = include_bytes!("../../assets/play.png");
const PAUSE: &[u8] = include_bytes!("../../assets/pause.png");
const NEXT: &[u8] = include_bytes!("../../assets/next.png");
const SUBCLASS: usize = 0x534F;

struct State {
    list: ITaskbarList3,
    icons: [HICON; 4],
    added: bool,
}

thread_local! {
    static STATE: std::cell::RefCell<Option<State>> = const { std::cell::RefCell::new(None) };
}

unsafe extern "system" fn clicks(window: HWND, message: u32, wparam: WPARAM, lparam: LPARAM, _id: usize, data: usize) -> LRESULT {
    if message == WM_COMMAND && (wparam.0 >> 16) as u32 == THBN_CLICKED {
        // `data` is the AppHandle leaked in `set`, alive as long as the program.
        let app = unsafe { &*(data as *const AppHandle) };
        let name = ["previous", "toggle", "next"].get(wparam.0 & 0xFFFF);
        if let Some(name) = name {
            app.emit("command", name).ok();
            return LRESULT(0);
        }
    }
    unsafe { DefSubclassProc(window, message, wparam, lparam) }
}

fn icon(png: &[u8]) -> HICON {
    unsafe { CreateIconFromResourceEx(png, true, 0x0003_0000, 16, 16, LR_DEFAULTCOLOR) }.unwrap_or_default()
}

fn button(id: u32, icon: HICON, tip: &str) -> THUMBBUTTON {
    let mut b = THUMBBUTTON { dwMask: THB_ICON | THB_TOOLTIP | THB_FLAGS, iId: id, hIcon: icon, dwFlags: THBF_ENABLED, ..Default::default() };
    for (slot, c) in b.szTip.iter_mut().zip(tip.encode_utf16().take(259)) {
        *slot = c;
    }
    b
}

/// Must run on the window's own thread.
fn set(app: &AppHandle, window: HWND, playing: bool) {
    STATE.with(|state| {
        let mut state = state.borrow_mut();
        if state.is_none() {
            unsafe {
                let _ = CoInitializeEx(None, COINIT_APARTMENTTHREADED);
                let Ok(list) = CoCreateInstance::<_, ITaskbarList3>(&TaskbarList, None, CLSCTX_INPROC_SERVER) else { return };
                if list.HrInit().is_err() {
                    return;
                }
                let data = Box::into_raw(Box::new(app.clone())) as usize;
                let _ = SetWindowSubclass(window, Some(clicks), SUBCLASS, data);
                *state = Some(State { list, icons: [icon(PREVIOUS), icon(PLAY), icon(PAUSE), icon(NEXT)], added: false });
            }
        }
        let Some(state) = state.as_mut() else { return };
        let buttons = [
            button(0, state.icons[0], "Previous"),
            button(1, state.icons[if playing { 2 } else { 1 }], if playing { "Pause" } else { "Play" }),
            button(2, state.icons[3], "Next"),
        ];
        unsafe {
            if state.added {
                let _ = state.list.ThumbBarUpdateButtons(window, &buttons);
            } else {
                state.added = state.list.ThumbBarAddButtons(window, &buttons).is_ok();
            }
        }
    });
}

pub fn update(window: &WebviewWindow, app: &AppHandle, playing: bool) {
    let (target, app) = (window.clone(), app.clone());
    let _ = window.run_on_main_thread(move || {
        if let Ok(handle) = target.hwnd() {
            set(&app, HWND(handle.0 as _), playing);
        }
    });
}
