//! Screenshots of an instance (`<game dir>/screenshots`): listing for the
//! launcher's gallery and deleting single files.
//!
//! The game writes `YYYY-MM-DD_HH.MM.SS.png`; anything a player or a mod drops
//! there as PNG/JPEG is listed too. Decoding and thumbnails are the UI's job.

use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};

use crate::engine::Engine;
use crate::error::{EngineError, EngineResult};

/// One file in an instance's screenshots folder.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Screenshot {
    /// File name inside the screenshots folder.
    pub file: String,
    /// Absolute path.
    pub path: String,
    pub size: u64,
    /// Last modification, epoch milliseconds (0 when unknown).
    pub modified_ms: i64,
}

/// `<effective game dir>/screenshots`.
pub fn screenshots_dir(engine: &Engine, instance: &str) -> PathBuf {
    crate::instances::effective_game_dir_by_name(engine, instance).join("screenshots")
}

fn is_image_name(name: &str) -> bool {
    let l = name.to_ascii_lowercase();
    l.ends_with(".png") || l.ends_with(".jpg") || l.ends_with(".jpeg")
}

/// A bare image file name: no directory part, no `..`, an image extension.
fn is_safe_screenshot_name(name: &str) -> bool {
    !name.is_empty()
        && is_image_name(name)
        && !name.contains(['/', '\\', ':'])
        && Path::new(name).file_name().and_then(|n| n.to_str()) == Some(name)
}

fn list_dir(dir: &Path) -> Vec<Screenshot> {
    let Ok(rd) = std::fs::read_dir(dir) else { return vec![] };
    let mut out: Vec<Screenshot> = rd
        .filter_map(|e| e.ok())
        .filter_map(|e| {
            let file = e.file_name().to_string_lossy().into_owned();
            let meta = e.metadata().ok()?;
            if !meta.is_file() || !is_image_name(&file) {
                return None;
            }
            let modified_ms = meta
                .modified()
                .ok()
                .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
                .map(|d| d.as_millis() as i64)
                .unwrap_or(0);
            Some(Screenshot { path: e.path().to_string_lossy().into_owned(), file, size: meta.len(), modified_ms })
        })
        .collect();
    // Newest first; the name breaks ties so the order is stable.
    out.sort_by(|a, b| b.modified_ms.cmp(&a.modified_ms).then_with(|| b.file.cmp(&a.file)));
    out
}

/// Every screenshot of the instance, newest first. A missing folder is an
/// empty list; an unknown instance is 404.
pub async fn list_screenshots(engine: &Engine, instance: &str) -> EngineResult<Vec<Screenshot>> {
    crate::instances::get_instance(engine, instance).await?;
    let dir = screenshots_dir(engine, instance);
    Ok(tokio::task::spawn_blocking(move || list_dir(&dir)).await.unwrap_or_default())
}

/// Delete one screenshot by file name.
pub async fn delete_screenshot(engine: &Engine, instance: &str, file: &str) -> EngineResult<()> {
    crate::instances::get_instance(engine, instance).await?;
    if !is_safe_screenshot_name(file) {
        return Err(EngineError::bad_request("INVALID_SCREENSHOT", "not a screenshot file name"));
    }
    let path = screenshots_dir(engine, instance).join(file);
    if !path.is_file() {
        return Err(EngineError::not_found("NOT_FOUND", format!("screenshot '{file}' not found")));
    }
    std::fs::remove_file(&path)?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::test_support::temp_engine;

    fn make_instance(e: &Engine, name: &str) -> PathBuf {
        let dir = e.paths().instance_dir(name);
        std::fs::create_dir_all(&dir).unwrap();
        std::fs::write(
            e.paths().instance_json(name),
            serde_json::json!({ "name": name, "version": "1.21.1", "loader": "vanilla" }).to_string(),
        )
        .unwrap();
        dir
    }

    #[tokio::test]
    async fn lists_images_newest_first_and_ignores_the_rest() {
        let (_d, e) = temp_engine();
        let dir = make_instance(&e, "shots").join("screenshots");
        assert!(list_screenshots(&e, "shots").await.unwrap().is_empty(), "no folder yet");
        std::fs::create_dir_all(dir.join("sub.png")).unwrap();
        std::fs::write(dir.join("notes.txt"), "x").unwrap();
        for (i, name) in ["2026-01-01_10.00.00.png", "b.JPG", "2026-01-02_10.00.00.png"].iter().enumerate() {
            let p = dir.join(name);
            std::fs::write(&p, vec![0u8; i + 1]).unwrap();
            let t = std::time::UNIX_EPOCH + std::time::Duration::from_secs(1_700_000_000 + i as u64 * 60);
            std::fs::File::options().write(true).open(&p).unwrap().set_modified(t).unwrap();
        }
        let list = list_screenshots(&e, "shots").await.unwrap();
        let names: Vec<&str> = list.iter().map(|s| s.file.as_str()).collect();
        assert_eq!(names, ["2026-01-02_10.00.00.png", "b.JPG", "2026-01-01_10.00.00.png"]);
        assert_eq!(list[0].size, 3);
        assert_eq!(list[0].modified_ms, 1_700_000_120_000);
        assert!(Path::new(&list[0].path).is_file());
        assert_eq!(list_screenshots(&e, "ghost").await.unwrap_err().envelope().status, 404);
    }

    #[tokio::test]
    async fn delete_removes_one_file_and_rejects_paths() {
        let (_d, e) = temp_engine();
        let inst = make_instance(&e, "shots");
        let dir = inst.join("screenshots");
        std::fs::create_dir_all(&dir).unwrap();
        std::fs::write(dir.join("a.png"), "a").unwrap();
        std::fs::write(inst.join("options.png"), "keep").unwrap();
        for bad in ["../options.png", "..\\options.png", "sub/a.png", "a.txt", "", "C:a.png", "/etc/x.png"] {
            let err = delete_screenshot(&e, "shots", bad).await.unwrap_err().envelope();
            assert_eq!((err.status, err.code.as_str()), (400, "INVALID_SCREENSHOT"), "{bad}");
        }
        assert!(inst.join("options.png").is_file());
        assert_eq!(delete_screenshot(&e, "shots", "missing.png").await.unwrap_err().envelope().status, 404);
        delete_screenshot(&e, "shots", "a.png").await.unwrap();
        assert!(!dir.join("a.png").exists());
    }
}
