//! InstanceHub screenshots tab: one page of thumbnails at a time, and the
//! full-size viewer. Everything is decoded off the UI thread and dropped when
//! the hub is left, so an instance with hundreds of screenshots costs a few
//! MB only while its tab is open.

use std::cell::RefCell;
use std::path::{Path, PathBuf};
use std::rc::Rc;

use chrono::TimeZone;
use espectral_engine::screenshots::Screenshot;
use slint::{ComponentHandle, Image, Model, ModelRc, Rgba8Pixel, SharedPixelBuffer, VecModel};

use super::hub::{cx, hub_name};
use crate::{i18n, toast, util, AppWindow, HiShot, HomeBridge};

/// Thumbnails decoded per "load more".
const PAGE: usize = 24;
/// Thumbnail bounds (16:9 tiles, shown at ~240 px wide).
const THUMB: (u32, u32) = (400, 225);
/// The viewer never needs more than the dialog can show.
const VIEW: (u32, u32) = (1920, 1080);
/// Images decoded at once.
const DECODERS: usize = 3;
/// Largest side accepted from a file (a tiny file can declare a huge image).
const MAX_SIDE: u32 = 16384;

#[derive(Default)]
struct State {
    instance: String,
    all: Vec<Screenshot>,
    /// Rows of `all` already in the model.
    shown: usize,
    /// Bumped on every reload / reset: late decodes of an older list are dropped.
    gen: u64,
    /// Bumped on every viewer image request.
    view_gen: u64,
    model: Option<Rc<VecModel<HiShot>>>,
}

thread_local! {
    static STATE: RefCell<State> = RefCell::new(State::default());
}

/// Decode `path` and scale it down to fit `bounds` (never up).
fn decode_scaled(path: &Path, bounds: (u32, u32)) -> Option<SharedPixelBuffer<Rgba8Pixel>> {
    let mut reader = image::ImageReader::open(path).ok()?.with_guessed_format().ok()?;
    let mut limits = image::Limits::default();
    limits.max_image_width = Some(MAX_SIDE);
    limits.max_image_height = Some(MAX_SIDE);
    reader.limits(limits);
    let img = reader.decode().ok()?;
    let img = if img.width() > bounds.0 || img.height() > bounds.1 { img.thumbnail(bounds.0, bounds.1) } else { img };
    let rgba = img.into_rgba8();
    let (w, h) = rgba.dimensions();
    (w > 0 && h > 0).then(|| SharedPixelBuffer::clone_from_slice(rgba.as_raw(), w, h))
}

fn when_label(modified_ms: i64) -> String {
    chrono::Local
        .timestamp_millis_opt(modified_ms)
        .single()
        .filter(|_| modified_ms > 0)
        .map(|d| d.format("%Y-%m-%d %H:%M").to_string())
        .unwrap_or_default()
}

fn row(s: &Screenshot, thumb: Option<Image>) -> HiShot {
    HiShot {
        file: s.file.as_str().into(),
        when: when_label(s.modified_ms).into(),
        size: util::format_bytes(s.size as f64).into(),
        has_thumb: thumb.is_some(),
        thumb: thumb.unwrap_or_default(),
    }
}

pub fn init(ui: &AppWindow) {
    let hb = ui.global::<HomeBridge>();
    let w = ui.as_weak();
    hb.on_shots_load(move || {
        if let Some(ui) = w.upgrade() {
            load(&ui);
        }
    });
    let w = ui.as_weak();
    hb.on_shots_more(move || {
        if let Some(ui) = w.upgrade() {
            load_page(&ui);
        }
    });
    hb.on_shots_open_folder(open_folder);
    let w = ui.as_weak();
    hb.on_shot_view(move |i| {
        if let Some(ui) = w.upgrade() {
            view(&ui, i.max(0) as usize);
        }
    });
    let w = ui.as_weak();
    hb.on_shot_step(move |delta| {
        let Some(ui) = w.upgrade() else { return };
        let next = ui.global::<HomeBridge>().get_shot_index() + delta;
        let total = STATE.with(|s| s.borrow().all.len());
        if next >= 0 && (next as usize) < total {
            view(&ui, next as usize);
        }
    });
    let w = ui.as_weak();
    hb.on_shot_close(move || {
        if let Some(ui) = w.upgrade() {
            close_viewer(&ui);
        }
    });
    hb.on_shot_open_external(|| {
        if let Some(path) = current_path() {
            if let Err(e) = open::that_detached(&path) {
                tracing::warn!("could not open {}: {e}", path.display());
            }
        }
    });
    hb.on_shot_copy(|| {
        let Some(path) = current_path() else { return };
        // The clipboard tools are separate processes: keep them off the UI thread.
        std::thread::spawn(move || {
            if util::copy_image(&path) {
                toast::ok(i18n::t("instance.shotCopied"));
            } else {
                toast::err(i18n::t("instance.shotCopyFailed"));
            }
        });
    });
    hb.on_shot_set_background(|| {
        let (Some(c), Some(path)) = (cx(), current_path()) else { return };
        crate::backdrop::use_file(&c, path, |_ui, ok| {
            if ok {
                toast::ok(i18n::t("instance.shotBackgroundDone"));
            } else {
                toast::err(i18n::t("instance.shotBackgroundFailed"));
            }
        });
    });
    hb.on_shot_delete(delete_current);
}

/// Forget everything (the hub was left or shows another instance).
pub fn reset(ui: &AppWindow) {
    STATE.with(|s| {
        let mut s = s.borrow_mut();
        s.gen += 1;
        s.view_gen += 1;
        s.instance.clear();
        s.all.clear();
        s.shown = 0;
        s.model = None;
    });
    let hb = ui.global::<HomeBridge>();
    hb.set_shots(ModelRc::default());
    hb.set_shots_total(0);
    hb.set_shots_loading(false);
    close_viewer(ui);
}

fn close_viewer(ui: &AppWindow) {
    STATE.with(|s| s.borrow_mut().view_gen += 1);
    let hb = ui.global::<HomeBridge>();
    hb.set_shot_open(false);
    hb.set_shot_confirm_delete(false);
    hb.set_shot_image_ready(false);
    hb.set_shot_image(Image::default());
}

/// Read the folder again and show its first page.
fn load(ui: &AppWindow) {
    let Some(c) = cx() else { return };
    let name = hub_name();
    if name.is_empty() {
        return;
    }
    let gen = STATE.with(|s| {
        let mut s = s.borrow_mut();
        s.gen += 1;
        s.gen
    });
    ui.global::<HomeBridge>().set_shots_loading(true);
    let n = name.clone();
    c.call_with(
        move |e| async move { e.list_screenshots(&n).await },
        move |ui, list| {
            if STATE.with(|s| s.borrow().gen) != gen {
                return;
            }
            let model = Rc::new(VecModel::<HiShot>::default());
            let total = list.len();
            STATE.with(|s| {
                let mut s = s.borrow_mut();
                s.instance = name;
                s.all = list;
                s.shown = 0;
                s.model = Some(model.clone());
            });
            let hb = ui.global::<HomeBridge>();
            hb.set_shots(ModelRc::from(model));
            hb.set_shots_total(total as i32);
            hb.set_shots_loading(false);
            load_page(ui);
        },
        move |ui, e| {
            if STATE.with(|s| s.borrow().gen) == gen {
                ui.global::<HomeBridge>().set_shots_loading(false);
                toast::engine_error(&e);
            }
        },
    );
}

/// Append the next page: rows first (placeholders), thumbnails as they decode.
fn load_page(ui: &AppWindow) {
    let Some(c) = cx() else { return };
    let (gen, start, batch) = STATE.with(|s| {
        let mut s = s.borrow_mut();
        let start = s.shown;
        let end = (start + PAGE).min(s.all.len());
        let batch: Vec<PathBuf> = s.all[start..end].iter().map(|x| PathBuf::from(&x.path)).collect();
        if let Some(m) = &s.model {
            for x in &s.all[start..end] {
                m.push(row(x, None));
            }
        }
        s.shown = end;
        (s.gen, start, batch)
    });
    if batch.is_empty() {
        return;
    }
    ui.global::<HomeBridge>().set_shots_loading(true);
    let c2 = c.clone();
    c.spawn(async move {
        let mut index = start;
        for group in batch.chunks(DECODERS) {
            let tasks: Vec<_> =
                group.iter().cloned().map(|p| tokio::task::spawn_blocking(move || decode_scaled(&p, THUMB))).collect();
            for t in tasks {
                let buf = t.await.ok().flatten();
                let i = index;
                index += 1;
                let Some(buf) = buf else { continue };
                c2.on_ui(move |_ui| {
                    STATE.with(|s| {
                        let s = s.borrow();
                        // A deleted screenshot shifts the rows: match by file, not by index alone.
                        let (Some(m), Some(shot)) = (&s.model, s.all.get(i)) else { return };
                        if s.gen == gen && i < m.row_count() {
                            m.set_row_data(i, row(shot, Some(util::to_image(buf))));
                        }
                    });
                });
            }
            // Stop early when the list was replaced meanwhile.
            let stale = std::sync::Arc::new(std::sync::atomic::AtomicBool::new(false));
            let flag = stale.clone();
            let (tx, rx) = tokio::sync::oneshot::channel();
            c2.on_ui(move |_ui| {
                flag.store(STATE.with(|s| s.borrow().gen) != gen, std::sync::atomic::Ordering::SeqCst);
                let _ = tx.send(());
            });
            let _ = rx.await;
            if stale.load(std::sync::atomic::Ordering::SeqCst) {
                return;
            }
        }
        c2.on_ui(move |ui| {
            if STATE.with(|s| s.borrow().gen) == gen {
                ui.global::<HomeBridge>().set_shots_loading(false);
            }
        });
    });
}

fn current_path() -> Option<PathBuf> {
    let ui = cx()?.ui()?;
    let i = ui.global::<HomeBridge>().get_shot_index().max(0) as usize;
    STATE.with(|s| s.borrow().all.get(i).map(|x| PathBuf::from(&x.path)))
}

/// Show screenshot `index` in the viewer.
fn view(ui: &AppWindow, index: usize) {
    let Some(c) = cx() else { return };
    let Some((shot, view_gen)) = STATE.with(|s| {
        let mut s = s.borrow_mut();
        let shot = s.all.get(index).cloned()?;
        s.view_gen += 1;
        Some((shot, s.view_gen))
    }) else {
        return;
    };
    let hb = ui.global::<HomeBridge>();
    let r = row(&shot, None);
    hb.set_shot_index(index as i32);
    hb.set_shot_file(r.file);
    hb.set_shot_when(r.when);
    hb.set_shot_size(r.size);
    hb.set_shot_confirm_delete(false);
    hb.set_shot_image_ready(false);
    hb.set_shot_open(true);
    let path = PathBuf::from(&shot.path);
    let c2 = c.clone();
    c.spawn(async move {
        let buf = tokio::task::spawn_blocking(move || decode_scaled(&path, VIEW)).await.ok().flatten();
        c2.on_ui(move |ui| {
            if STATE.with(|s| s.borrow().view_gen) != view_gen {
                return;
            }
            let hb = ui.global::<HomeBridge>();
            match buf {
                Some(b) => {
                    hb.set_shot_image(util::to_image(b));
                    hb.set_shot_image_ready(true);
                }
                None => hb.set_shot_image(Image::default()),
            }
        });
    });
}

fn delete_current() {
    let Some(c) = cx() else { return };
    let Some(ui) = c.ui() else { return };
    let index = ui.global::<HomeBridge>().get_shot_index().max(0) as usize;
    let Some((instance, file, gen)) = STATE
        .with(|s| s.borrow().all.get(index).map(|x| (s.borrow().instance.clone(), x.file.clone(), s.borrow().gen)))
    else {
        return;
    };
    let f2 = file.clone();
    c.call(
        move |e| async move { e.delete_screenshot(&instance, &f2).await },
        move |ui, _| {
            let left = STATE.with(|s| {
                let mut s = s.borrow_mut();
                if s.gen != gen {
                    return None;
                }
                let at = s.all.iter().position(|x| x.file == file)?;
                s.all.remove(at);
                if at < s.shown {
                    s.shown -= 1;
                    if let Some(m) = &s.model {
                        if at < m.row_count() {
                            m.remove(at);
                        }
                    }
                }
                Some((at, s.all.len()))
            });
            let Some((at, total)) = left else { return };
            ui.global::<HomeBridge>().set_shots_total(total as i32);
            toast::ok(i18n::t("instance.shotDeleted"));
            if total == 0 {
                close_viewer(ui);
            } else {
                view(ui, at.min(total - 1));
            }
        },
    );
}

fn open_folder() {
    let Some(c) = cx() else { return };
    let name = hub_name();
    if name.is_empty() {
        return;
    }
    c.fire(move |e| async move {
        let dir = espectral_engine::screenshots::screenshots_dir(&e, &name);
        // An instance that never took a screenshot has no folder yet.
        std::fs::create_dir_all(&dir)?;
        e.open_folder(&dir.to_string_lossy()).await
    });
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn decode_scales_down_but_never_up_and_survives_junk() {
        let dir = tempfile::tempdir().unwrap();
        let big = dir.path().join("big.png");
        image::RgbaImage::from_pixel(1600, 900, image::Rgba([10, 20, 30, 255])).save(&big).unwrap();
        let t = decode_scaled(&big, THUMB).unwrap();
        assert_eq!((t.width(), t.height()), (400, 225));
        let small = dir.path().join("small.png");
        image::RgbaImage::from_pixel(64, 32, image::Rgba([1, 2, 3, 255])).save(&small).unwrap();
        let s = decode_scaled(&small, THUMB).unwrap();
        assert_eq!((s.width(), s.height()), (64, 32));
        // a portrait picture keeps its shape inside the bounds
        let tall = dir.path().join("tall.png");
        image::RgbaImage::from_pixel(450, 900, image::Rgba([1, 2, 3, 255])).save(&tall).unwrap();
        let p = decode_scaled(&tall, THUMB).unwrap();
        assert_eq!(p.height(), 225);
        assert!(p.width() <= 113);
        let junk = dir.path().join("junk.png");
        std::fs::write(&junk, b"not a png").unwrap();
        assert!(decode_scaled(&junk, THUMB).is_none());
        assert!(decode_scaled(&dir.path().join("missing.png"), THUMB).is_none());
    }

    #[test]
    fn when_label_is_local_minutes_or_empty() {
        assert_eq!(when_label(0), "");
        let l = when_label(1_700_000_000_000);
        assert_eq!(l.len(), 16, "{l}");
        assert!(l.starts_with("2023-11-1"), "{l}");
    }
}
