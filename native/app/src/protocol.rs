//! Best-effort per-user `espectral://` URI scheme registration on Windows.
//!
//! The NSIS installer registers `HKCU\Software\Classes\espectral` on install,
//! and calling [`ensure_uri_scheme_registered`] on startup ensures even
//! portable runs or moved installs handle `espectral://install-pack/<slug>`
//! links cleanly without requiring admin privileges.

#[cfg(windows)]
pub fn ensure_uri_scheme_registered() {
    if let Err(e) = register_hkcu() {
        tracing::debug!("could not register espectral:// URI scheme: {e}");
    }
}

#[cfg(not(windows))]
pub fn ensure_uri_scheme_registered() {}

#[cfg(windows)]
fn register_hkcu() -> std::io::Result<()> {
    use std::ffi::OsStr;
    use std::os::windows::ffi::OsStrExt;
    use windows_sys::Win32::System::Registry::{
        RegCloseKey, RegCreateKeyExW, RegSetValueExW, HKEY, HKEY_CURRENT_USER, KEY_WRITE, REG_OPTION_NON_VOLATILE,
        REG_SZ,
    };

    fn wide(s: &str) -> Vec<u16> {
        OsStr::new(s).encode_wide().chain(std::iter::once(0)).collect()
    }

    fn set_sz(subkey: &str, value_name: &str, data: &str) -> std::io::Result<()> {
        let sub_w = wide(subkey);
        let name_w = wide(value_name);
        let data_w = wide(data);
        let mut hkey: HKEY = std::ptr::null_mut();
        // SAFETY: all pointers are valid null-terminated UTF-16 buffers.
        let rc = unsafe {
            RegCreateKeyExW(
                HKEY_CURRENT_USER,
                sub_w.as_ptr(),
                0,
                std::ptr::null(),
                REG_OPTION_NON_VOLATILE,
                KEY_WRITE,
                std::ptr::null(),
                &mut hkey,
                std::ptr::null_mut(),
            )
        };
        if rc != 0 {
            return Err(std::io::Error::from_raw_os_error(rc as i32));
        }
        let byte_len = (data_w.len() * std::mem::size_of::<u16>()) as u32;
        let rc2 = unsafe {
            RegSetValueExW(
                hkey,
                if value_name.is_empty() { std::ptr::null() } else { name_w.as_ptr() },
                0,
                REG_SZ,
                data_w.as_ptr() as *const u8,
                byte_len,
            )
        };
        unsafe { RegCloseKey(hkey) };
        if rc2 != 0 {
            return Err(std::io::Error::from_raw_os_error(rc2 as i32));
        }
        Ok(())
    }

    let exe = std::env::current_exe()?;
    let exe_str = exe.to_string_lossy();
    let icon = format!("\"{exe_str}\",0");
    let cmd = format!("\"{exe_str}\" \"%1\"");

    set_sz("Software\\Classes\\espectral", "", "URL:Espectral Client")?;
    set_sz("Software\\Classes\\espectral", "URL Protocol", "")?;
    set_sz("Software\\Classes\\espectral\\DefaultIcon", "", &icon)?;
    set_sz("Software\\Classes\\espectral\\shell", "", "open")?;
    set_sz("Software\\Classes\\espectral\\shell\\open\\command", "", &cmd)?;
    Ok(())
}
