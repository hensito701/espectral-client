//! Small helpers: the `Util` global (pure formatting callbacks used from
//! bindings), URL opening, clipboard, PNG -> slint::Image. FOUNDATION-OWNED.

use slint::{ComponentHandle, Image, Rgba8Pixel, SharedPixelBuffer, SharedString};

use crate::i18n::{self, Lang};
use crate::{AppState, AppWindow, Util};

/// Wire the Util global + AppState.open-url / copy-text (UI thread, once).
pub fn init(ui: &AppWindow) {
    let u = ui.global::<Util>();
    u.on_initial(|name| SharedString::from(initial(&name)));
    u.on_name_hue(|name, hue| name_hue(&name, hue));
    u.on_format_bytes(|n| SharedString::from(format_bytes(n as f64)));
    u.on_relative_time(|s, lang| SharedString::from(time_ago(&s, Lang::parse(&lang).unwrap_or(Lang::Es))));
    u.on_format_memory(|mb| SharedString::from(mem_label(mb as f64)));

    let s = ui.global::<AppState>();
    s.on_open_url(|url| open_url(&url));
    s.on_copy_text(|text| copy_text(&text));
}

/// MonogramTile letter.
pub fn initial(name: &str) -> String {
    name.trim().chars().next().map(|c| c.to_uppercase().collect()).unwrap_or_else(|| "?".into())
}

/// MonogramTile hue: explicit hue, else the JS `(hash << 5) - hash + code` hash of the name.
pub fn name_hue(name: &str, hue: i32) -> i32 {
    if hue >= 0 {
        return hue.rem_euclid(360);
    }
    let clean = if name.is_empty() { "espectral" } else { name };
    let mut hash: i32 = 0;
    for unit in clean.encode_utf16() {
        hash = hash.wrapping_shl(5).wrapping_sub(hash).wrapping_add(unit as i32);
    }
    (hash % 360).abs()
}

fn trim_zero(s: String) -> String {
    s.strip_suffix(".0").map(str::to_string).unwrap_or(s)
}

/// lib/format.ts formatBytes.
pub fn format_bytes(n: f64) -> String {
    if !n.is_finite() || n < 0.0 {
        return "—".into();
    }
    if n < 1024.0 {
        return format!("{} B", n.round());
    }
    let units = ["KB", "MB", "GB", "TB"];
    let mut value = n;
    let mut unit = 0usize;
    value /= 1024.0;
    while value >= 1024.0 && unit < units.len() - 1 {
        value /= 1024.0;
        unit += 1;
    }
    let num = if value >= 100.0 { format!("{}", value.round()) } else { trim_zero(format!("{value:.1}")) };
    format!("{num} {}", units[unit])
}

/// lib/format.ts memLabel.
pub fn mem_label(mb: f64) -> String {
    if !mb.is_finite() || mb <= 0.0 {
        return "—".into();
    }
    if mb >= 1024.0 && mb % 1024.0 == 0.0 {
        return format!("{} GB", mb / 1024.0);
    }
    if mb >= 1024.0 {
        return format!("{} GB", trim_zero(format!("{:.1}", mb / 1024.0)));
    }
    format!("{} MB", mb.round())
}

/// Parse an ISO-8601 date or epoch-ms string to epoch ms.
pub fn parse_time_ms(s: &str) -> Option<f64> {
    if let Ok(ms) = s.trim().parse::<f64>() {
        return Some(ms);
    }
    chrono::DateTime::parse_from_rfc3339(s.trim()).ok().map(|d| d.timestamp_millis() as f64)
}

/// lib/format.ts timeAgo.
pub fn time_ago(input: &str, lang: Lang) -> String {
    let Some(ts) = parse_time_ms(input) else { return "—".into() };
    let now = chrono::Utc::now().timestamp_millis() as f64;
    let diff = now - ts;
    let tr = |k: &str| i18n::lookup(k, lang);
    if diff.abs() < 5000.0 {
        return tr("time.now");
    }
    let key = if diff < 0.0 { "time.in" } else { "time.ago" };
    let fmt = |n: f64, unit: &str| i18n::format_template(&tr(key), &[("n", &format!("{n}")), ("unit", unit)]);
    let s = (diff.abs() / 1000.0).round();
    if s < 60.0 {
        return fmt(s, "s");
    }
    let m = (s / 60.0).round();
    if m < 60.0 {
        return fmt(m, "min");
    }
    let h = (m / 60.0).round();
    if h < 24.0 {
        return fmt(h, "h");
    }
    let d = (h / 24.0).round();
    if d < 30.0 {
        return fmt(d, "d");
    }
    let mo = (d / 30.0).round();
    if mo < 12.0 {
        return fmt(mo, &tr(if mo == 1.0 { "time.unit.month.one" } else { "time.unit.month.other" }));
    }
    let y = (mo / 12.0).round();
    fmt(y, &tr(if y == 1.0 { "time.unit.year.one" } else { "time.unit.year.other" }))
}

/// Open an http(s) URL in the system browser (other schemes are refused).
pub fn open_url(url: &str) {
    let u = url.trim();
    if !(u.starts_with("https://") || u.starts_with("http://")) {
        tracing::warn!(url = u, "refusing to open non-http URL");
        return;
    }
    if let Err(e) = open::that_detached(u) {
        crate::toast::err(format!("{}: {e}", i18n::t("actions.open")));
    }
}

/// Copy text to the clipboard (through Slint's TextInput clipboard support is
/// not reachable from Rust, so this shells out to the platform tool).
pub fn copy_text(text: &str) {
    use std::io::Write;
    use std::process::{Command, Stdio};
    #[cfg(windows)]
    let candidates: &[(&str, &[&str])] = &[("clip", &[])];
    #[cfg(not(windows))]
    let candidates: &[(&str, &[&str])] =
        &[("wl-copy", &[]), ("xclip", &["-selection", "clipboard"]), ("xsel", &["--clipboard", "--input"])];
    for (cmd, args) in candidates {
        let Ok(mut child) =
            Command::new(cmd).args(*args).stdin(Stdio::piped()).stdout(Stdio::null()).stderr(Stdio::null()).spawn()
        else {
            continue;
        };
        if let Some(mut stdin) = child.stdin.take() {
            let _ = stdin.write_all(text.as_bytes());
        }
        let _ = child.wait();
        return;
    }
    tracing::warn!("no clipboard tool found");
}

/// MIME type of a picture the clipboard tools accept, by extension.
fn image_mime(path: &std::path::Path) -> Option<&'static str> {
    match path.extension()?.to_str()?.to_ascii_lowercase().as_str() {
        "png" => Some("image/png"),
        "jpg" | "jpeg" => Some("image/jpeg"),
        _ => None,
    }
}

/// Copy a picture file to the clipboard as an image (to paste into a chat).
/// Shells out like [`copy_text`]: PowerShell on Windows, `wl-copy` / `xclip`
/// on Linux. False when no tool took it.
pub fn copy_image(path: &std::path::Path) -> bool {
    use std::process::{Command, Stdio};
    let Some(mime) = image_mime(path) else { return false };
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        let _ = mime;
        let quoted = path.to_string_lossy().replace('\'', "''");
        let script = format!(
            "Add-Type -AssemblyName System.Windows.Forms, System.Drawing; $i = [System.Drawing.Image]::FromFile('{quoted}'); [System.Windows.Forms.Clipboard]::SetImage($i); $i.Dispose()"
        );
        // -STA: the clipboard is a COM single-threaded-apartment API.
        Command::new("powershell")
            .args(["-NoProfile", "-NonInteractive", "-STA", "-Command", &script])
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .creation_flags(0x0800_0000)
            .status()
            .map(|s| s.success())
            .unwrap_or(false)
    }
    #[cfg(not(windows))]
    {
        let candidates: [(&str, Vec<&str>); 2] =
            [("wl-copy", vec!["--type", mime]), ("xclip", vec!["-selection", "clipboard", "-t", mime, "-i"])];
        for (cmd, args) in candidates {
            let Ok(file) = std::fs::File::open(path) else { return false };
            let spawned = Command::new(cmd).args(&args).stdin(file).stdout(Stdio::null()).stderr(Stdio::null()).spawn();
            // Both tools keep serving the selection in the background: do not wait for them.
            if spawned.is_ok() {
                return true;
            }
        }
        tracing::warn!("no clipboard tool found");
        false
    }
}

/// Largest PNG side / pixel count decoded (8K agent screenshots fit: 7680×4320).
/// The decoder's own memory limit does not cover the output buffer, so a tiny
/// file declaring a huge image would otherwise allocate gigabytes and abort.
const PNG_MAX_SIDE: u32 = 8192;
const PNG_MAX_PIXELS: u64 = 36_000_000;

/// Decode PNG bytes to an RGBA pixel buffer (Send: decode off the UI thread,
/// then turn it into an Image on the UI thread with [`to_image`]). None for
/// invalid data and for images over [`PNG_MAX_SIDE`] / [`PNG_MAX_PIXELS`].
pub fn decode_png(bytes: &[u8]) -> Option<SharedPixelBuffer<Rgba8Pixel>> {
    let mut decoder = png::Decoder::new(std::io::Cursor::new(bytes));
    decoder.set_transformations(png::Transformations::normalize_to_color8() | png::Transformations::ALPHA);
    let mut reader = decoder.read_info().ok()?;
    let (w, h) = (reader.info().width, reader.info().height);
    if w == 0 || h == 0 || w > PNG_MAX_SIDE || h > PNG_MAX_SIDE || u64::from(w) * u64::from(h) > PNG_MAX_PIXELS {
        return None;
    }
    let mut buf = vec![0; reader.output_buffer_size()?];
    let info = reader.next_frame(&mut buf).ok()?;
    let (w, h) = (info.width, info.height);
    let data = &buf[..info.buffer_size()];
    let rgba: Vec<u8> = match info.color_type {
        png::ColorType::Rgba => data.to_vec(),
        png::ColorType::GrayscaleAlpha => data.as_chunks::<2>().0.iter().flat_map(|&[g, a]| [g, g, g, a]).collect(),
        png::ColorType::Rgb => data.as_chunks::<3>().0.iter().flat_map(|&[r, g, b]| [r, g, b, 255]).collect(),
        png::ColorType::Grayscale => data.iter().flat_map(|&g| [g, g, g, 255]).collect(),
        png::ColorType::Indexed => return None,
    };
    if rgba.len() != (w as usize) * (h as usize) * 4 {
        return None;
    }
    Some(SharedPixelBuffer::<Rgba8Pixel>::clone_from_slice(&rgba, w, h))
}

/// Shrink `buf` to fit in `edge`×`edge` (aspect kept) with Lanczos3; smaller
/// images come back untouched, so small pixel art stays exact.
///
/// The OpenGL renderer samples images bilinearly with no mipmaps, so a big
/// image drawn small aliases and blurs. Shrink to the drawn size in physical
/// pixels ([`crate::theme::phys`]) and it is drawn 1:1. Filtering runs on
/// premultiplied alpha so transparent edges don't pick up a dark fringe.
pub fn fit(buf: SharedPixelBuffer<Rgba8Pixel>, edge: u32) -> SharedPixelBuffer<Rgba8Pixel> {
    let (w, h) = (buf.width(), buf.height());
    if edge == 0 || w.max(h) <= edge {
        return buf;
    }
    let scale = f64::from(edge) / f64::from(w.max(h));
    let nw = ((f64::from(w) * scale).round() as u32).clamp(1, edge);
    let nh = ((f64::from(h) * scale).round() as u32).clamp(1, edge);
    let mut px = buf.as_bytes().to_vec();
    for p in px.as_chunks_mut::<4>().0 {
        let a = u16::from(p[3]);
        for c in &mut p[..3] {
            *c = ((u16::from(*c) * a + 127) / 255) as u8;
        }
    }
    let Some(img) = image::RgbaImage::from_raw(w, h, px) else { return buf };
    let mut out = image::imageops::resize(&img, nw, nh, image::imageops::FilterType::Lanczos3);
    for p in out.pixels_mut() {
        let a = u16::from(p[3]);
        if a > 0 && a < 255 {
            for c in &mut p.0[..3] {
                *c = ((u16::from(*c) * 255 + a / 2) / a).min(255) as u8;
            }
        }
    }
    SharedPixelBuffer::<Rgba8Pixel>::clone_from_slice(out.as_raw(), nw, nh)
}

/// Pixel buffer -> Image (UI thread).
pub fn to_image(buf: SharedPixelBuffer<Rgba8Pixel>) -> Image {
    Image::from_rgba8(buf)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn js_parity() {
        assert_eq!(format_bytes(1536.0), "1.5 KB");
        assert_eq!(format_bytes(512.0), "512 B");
        assert_eq!(format_bytes(250.0 * 1024.0 * 1024.0), "250 MB");
        assert_eq!(mem_label(3072.0), "3 GB");
        assert_eq!(mem_label(1536.0), "1.5 GB");
        assert_eq!(mem_label(512.0), "512 MB");
        assert_eq!(initial("steve"), "S");
        assert_eq!(initial(""), "?");
        assert_eq!(name_hue("x", 400), 40);
        // JS: let h=0; for (c of 'Steve') h=((h<<5)-h+c.charCodeAt(0))|0; Math.abs(h%360)
        assert_eq!(name_hue("Steve", -1), 99);
    }

    fn crc32(data: &[u8]) -> u32 {
        let mut c = 0xffff_ffffu32;
        for &b in data {
            c ^= u32::from(b);
            for _ in 0..8 {
                c = if c & 1 != 0 { 0xedb8_8320 ^ (c >> 1) } else { c >> 1 };
            }
        }
        !c
    }

    /// Header-only PNG: IHDR declaring `w`×`h` RGBA, an empty zlib IDAT, IEND.
    fn png_header_only(w: u32, h: u32) -> Vec<u8> {
        let mut out = b"\x89PNG\r\n\x1a\n".to_vec();
        let mut chunk = |kind: &[u8; 4], data: &[u8]| {
            out.extend_from_slice(&(data.len() as u32).to_be_bytes());
            let mut body = kind.to_vec();
            body.extend_from_slice(data);
            out.extend_from_slice(&body);
            out.extend_from_slice(&crc32(&body).to_be_bytes());
        };
        let mut ihdr = w.to_be_bytes().to_vec();
        ihdr.extend_from_slice(&h.to_be_bytes());
        ihdr.extend_from_slice(&[8, 6, 0, 0, 0]);
        chunk(b"IHDR", &ihdr);
        chunk(b"IDAT", &[0x78, 0x9c, 0x03, 0x00, 0x00, 0x00, 0x00, 0x01]);
        chunk(b"IEND", &[]);
        out
    }

    /// A 65-byte file declaring 100000×100000 used to request a 40 GB buffer
    /// and abort the launcher (a pack's icon.png is decoded on every start).
    #[test]
    fn huge_declared_png_is_refused_before_allocating() {
        assert!(decode_png(&png_header_only(100_000, 100_000)).is_none());
        assert!(decode_png(&png_header_only(16_384, 16_384)).is_none());
        assert!(decode_png(&png_header_only(8192, 8192)).is_none(), "over the pixel budget");
    }

    /// A round logo has transparent black corners; filtering straight alpha
    /// would mix that black into the white edge (dark halo on the glass).
    #[test]
    fn fit_shrinks_without_dark_fringe() {
        let (w, h) = (256u32, 128u32);
        let mut px = Vec::with_capacity((w * h * 4) as usize);
        for y in 0..h {
            for x in 0..w {
                let inside = (x as i32 - 128).pow(2) + (y as i32 - 64).pow(2) < 60 * 60;
                px.extend_from_slice(if inside { &[255, 255, 255, 255] } else { &[0, 0, 0, 0] });
            }
        }
        let out = fit(SharedPixelBuffer::<Rgba8Pixel>::clone_from_slice(&px, w, h), 43);
        assert_eq!((out.width(), out.height()), (43, 22));
        for p in out.as_slice() {
            if p.a >= 32 {
                assert!(p.r >= 240 && p.g >= 240 && p.b >= 240, "dark fringe: {p:?}");
            }
        }
        let small = SharedPixelBuffer::<Rgba8Pixel>::new(16, 16);
        assert_eq!(fit(small, 43).width(), 16, "smaller images stay exact");
    }
}
