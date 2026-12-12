//! The release pin covers both the transport bytes and the executable. Offsets
//! are specific to this release. Recheck them and both hashes on every bump.
use std::io::{self, Write};
use std::path::{Path, PathBuf};
use std::time::Duration;

use sha2::{Digest, Sha256};

use crate::{Engine, EngineError, EngineResult};

const VERSION: &str = "0.1.27";

pub(super) fn executable(engine: &Engine) -> PathBuf {
    engine.paths().runtimes_dir().join(format!("mako-{VERSION}")).join(if cfg!(windows) {
        "mako-client.exe"
    } else {
        "mako-client"
    })
}

struct Release {
    asset: &'static str,
    range: Option<&'static str>,
    bytes: usize,
    download_sha256: &'static str,
    binary_sha256: &'static str,
}

#[cfg(target_os = "linux")]
const RELEASE: Release = Release {
    asset: "linux-x86_64.AppImage",
    // Only usr/lib/Mako Launcher/mako-client from the SquashFS image.
    range: Some("bytes=6336765-18758339"),
    bytes: 12_421_575,
    download_sha256: "b3034a54a099b65384dd83c6af70eef0b1200796ceb9aa61547b46a82173e5c4",
    binary_sha256: "1443206c3f9ef0968413b25f48e64fb6d09bc56e0407358d534aaae94c8c4716",
};

#[cfg(windows)]
const RELEASE: Release = Release {
    asset: "windows-x64-setup.exe",
    range: None,
    bytes: 14_381_218,
    download_sha256: "83f667ef831d384c4554098b876f530ff876b64b21e9c020bc6f05a4a2cdebd9",
    binary_sha256: "d875021feeb17e52fdacea3d628302152077be5ff0e218b9b6b06bdab53b10c5",
};

#[cfg(target_os = "linux")]
fn extract(data: &[u8], out: &mut impl Write) -> io::Result<()> {
    // SquashFS stores each 128 KiB block as one Zstd frame, except for
    // 20 contiguous incompressible blocks stored verbatim in this file.
    fn frames(mut data: &[u8], out: &mut impl Write) -> io::Result<()> {
        while !data.is_empty() {
            let mut frame = ruzstd::decoding::StreamingDecoder::new(&mut data).map_err(io::Error::other)?;
            io::copy(&mut frame, out)?;
        }
        Ok(())
    }
    let (first, rest) = data.split_at(766_643);
    let (raw, last) = rest.split_at(20 * 131_072);
    frames(first, out)?;
    out.write_all(raw)?;
    frames(last, out)
}

#[cfg(windows)]
fn extract(data: &[u8], out: &mut impl Write) -> io::Result<()> {
    use std::io::Read;
    // The NSIS installer is a single solid LZMA stream. Skip the stub,
    // headers and launcher. mako-client.exe is the final file.
    const PREFIX: u64 = 12_932_159;
    const SIZE: u64 = 26_636_261;
    let mut stream =
        lzma_rust2::LzmaReader::new_with_props(&data[75_297..], PREFIX + SIZE, 0x5d, 8 * 1024 * 1024, None)?;
    io::copy(&mut stream.by_ref().take(PREFIX), &mut io::sink())?;
    io::copy(&mut stream, out)?;
    Ok(())
}

fn install(data: &[u8], path: &Path) -> EngineResult<()> {
    if data.len() != RELEASE.bytes || hex::encode(Sha256::digest(data)) != RELEASE.download_sha256 {
        return Err(EngineError::other("Mako download SHA-256 mismatch"));
    }
    let dir = path.parent().expect("runtime directory");
    std::fs::create_dir_all(dir)?;
    let mut tmp = tempfile::NamedTempFile::new_in(dir)?;
    extract(data, &mut tmp)?;
    let mut file = tmp.reopen()?;
    let mut hash = Sha256::new();
    io::copy(&mut file, &mut hash)?;
    if hex::encode(hash.finalize()) != RELEASE.binary_sha256 {
        return Err(EngineError::other("Mako executable SHA-256 mismatch"));
    }
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        tmp.as_file().set_permissions(std::fs::Permissions::from_mode(0o755))?;
    }
    tmp.persist(path).map_err(|e| e.error)?;
    Ok(())
}

pub(super) async fn ensure(engine: &Engine, progress: &(dyn Fn(&str) + Sync)) -> EngineResult<()> {
    static LOCK: tokio::sync::Mutex<()> = tokio::sync::Mutex::const_new(());
    let _guard = LOCK.lock().await;
    let path = executable(engine);
    if crate::ffmpeg::sha256_file(&path).await.is_ok_and(|hash| hash == RELEASE.binary_sha256) {
        return Ok(());
    }
    progress(&format!("[espectral] Downloading Mako Native {VERSION}…"));
    let url = format!(
        "https://github.com/makoclient/makoclient/releases/download/v{VERSION}/MakoClient-{VERSION}-{}",
        RELEASE.asset
    );
    let mut request = engine.http().client().get(url).timeout(Duration::from_secs(300));
    if let Some(range) = RELEASE.range {
        request = request.header(reqwest::header::RANGE, range);
    }
    let error = |e: reqwest::Error| EngineError::other(format!("Mako download failed: {}", e.without_url()));
    let mut response = request.send().await.map_err(error)?.error_for_status().map_err(error)?;
    if RELEASE.range.is_some() && response.status() != reqwest::StatusCode::PARTIAL_CONTENT {
        return Err(EngineError::other("Mako download requires HTTP range support"));
    }
    let mut data = Vec::with_capacity(RELEASE.bytes);
    while let Some(chunk) = response.chunk().await.map_err(error)? {
        if data.len() + chunk.len() > RELEASE.bytes {
            return Err(EngineError::other("Mako download exceeded expected size"));
        }
        data.extend_from_slice(&chunk);
    }
    tokio::task::spawn_blocking(move || install(&data, &path)).await.map_err(|e| EngineError::other(e.to_string()))?
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn corrupt_download_cannot_replace_installed_runtime() {
        let (_dir, engine) = crate::test_support::temp_engine();
        let path = executable(&engine);
        std::fs::create_dir_all(path.parent().unwrap()).unwrap();
        std::fs::write(&path, b"previous").unwrap();
        assert!(install(&vec![0; RELEASE.bytes], &path).is_err());
        assert_eq!(std::fs::read(path).unwrap(), b"previous");
    }
}
