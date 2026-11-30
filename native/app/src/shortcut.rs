//! Desktop shortcuts that start one instance: `espectral-client --launch <name>`.
//!
//! Windows: a `.lnk` on the Desktop, written by PowerShell through the
//! WScript.Shell COM object (no extra dependency). Linux: a `.desktop` entry
//! in the Desktop folder, marked executable and trusted.
//!
//! Instance names are limited to letters, digits, space, `.`, `_` and `-`
//! (`is_valid_instance_name`), so they need no escaping beyond quotes.

use std::path::{Path, PathBuf};

/// Argument that starts an instance: `--launch <instance name>`.
pub const LAUNCH_ARG: &str = "--launch";

/// The instance named by `--launch <name>` in an argv, if any.
pub fn launch_target(args: &[String]) -> Option<String> {
    let at = args.iter().position(|a| a == LAUNCH_ARG)?;
    let name = args.get(at + 1)?.trim();
    espectral_engine::util::is_valid_instance_name(name).then(|| name.to_string())
}

/// The Desktop folder of this user.
fn desktop_dir() -> Option<PathBuf> {
    #[cfg(windows)]
    {
        std::env::var_os("USERPROFILE").map(|h| PathBuf::from(h).join("Desktop"))
    }
    #[cfg(not(windows))]
    {
        // `xdg-user-dir DESKTOP` knows a localized folder ("Escritorio").
        let from_xdg = std::process::Command::new("xdg-user-dir")
            .arg("DESKTOP")
            .output()
            .ok()
            .filter(|o| o.status.success())
            .map(|o| PathBuf::from(String::from_utf8_lossy(&o.stdout).trim().to_string()))
            .filter(|p| p.is_absolute() && p.is_dir());
        let home = std::env::var_os("HOME").map(PathBuf::from);
        // xdg-user-dir answers $HOME itself when no Desktop folder is configured.
        from_xdg.filter(|p| Some(p) != home.as_ref()).or_else(|| home.map(|h| h.join("Desktop")).filter(|p| p.is_dir()))
    }
}

/// The `.desktop` entry text (Linux).
#[cfg_attr(windows, allow(dead_code))]
fn desktop_entry(exe: &Path, instance: &str, icon: Option<&Path>) -> String {
    let icon = icon.map(|p| p.to_string_lossy().into_owned()).unwrap_or_else(|| "espectral-client".to_string());
    // Exec quoting (Desktop Entry spec): double quotes, with `"`, `` ` ``, `$` and `\` escaped.
    let quote = |s: &str| {
        let mut out = String::from("\"");
        for c in s.chars() {
            if matches!(c, '"' | '`' | '$' | '\\') {
                out.push('\\');
            }
            out.push(c);
        }
        out.push('"');
        out.replace('%', "%%")
    };
    format!(
        "[Desktop Entry]\nType=Application\nName={instance}\nComment=Minecraft · Espectral Client\nExec={} {LAUNCH_ARG} {}\nIcon={icon}\nTerminal=false\nCategories=Game;\n",
        quote(&exe.to_string_lossy()),
        quote(instance),
    )
}

/// The PowerShell script that writes the `.lnk` (Windows). Paths go in
/// single-quoted strings, where only `'` needs doubling.
#[cfg_attr(not(windows), allow(dead_code))]
fn lnk_script(exe: &Path, instance: &str, lnk: &Path) -> String {
    let q = |s: &str| format!("'{}'", s.replace('\'', "''"));
    // Split at the last separator by hand: the script is the same text on any host.
    let exe_text = exe.to_string_lossy();
    let dir = exe_text.rfind(['\\', '/']).map(|i| exe_text[..i].to_string()).unwrap_or_default();
    format!(
        "$s = (New-Object -ComObject WScript.Shell).CreateShortcut({}); $s.TargetPath = {}; $s.Arguments = {}; $s.WorkingDirectory = {}; $s.IconLocation = {}; $s.Description = 'Minecraft - Espectral Client'; $s.Save()",
        q(&lnk.to_string_lossy()),
        q(&exe.to_string_lossy()),
        q(&format!("{LAUNCH_ARG} \"{instance}\"")),
        q(&dir),
        q(&format!("{},0", exe.to_string_lossy())),
    )
}

/// Create (or replace) the Desktop shortcut of `instance`. `icon` is the
/// instance's own picture when it has one (Linux; Windows shortcuts take an
/// `.ico`, so they show the launcher's icon). Returns the file written.
pub fn create(instance: &str, icon: Option<&Path>) -> Result<PathBuf, String> {
    if !espectral_engine::util::is_valid_instance_name(instance) {
        return Err("invalid instance name".into());
    }
    let exe = std::env::current_exe().map_err(|e| format!("launcher path unknown: {e}"))?;
    let desktop = desktop_dir().ok_or("no Desktop folder found")?;
    #[cfg(windows)]
    {
        let _ = icon;
        let lnk = desktop.join(format!("{instance}.lnk"));
        use std::os::windows::process::CommandExt;
        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        let status = std::process::Command::new("powershell")
            .args(["-NoProfile", "-NonInteractive", "-Command", &lnk_script(&exe, instance, &lnk)])
            .stdin(std::process::Stdio::null())
            .stdout(std::process::Stdio::null())
            .stderr(std::process::Stdio::null())
            .creation_flags(CREATE_NO_WINDOW)
            .status()
            .map_err(|e| format!("powershell: {e}"))?;
        if !status.success() || !lnk.is_file() {
            return Err("the shortcut could not be written".into());
        }
        Ok(lnk)
    }
    #[cfg(not(windows))]
    {
        use std::os::unix::fs::PermissionsExt;
        let file = desktop.join(format!("{instance}.desktop"));
        std::fs::write(&file, desktop_entry(&exe, instance, icon)).map_err(|e| e.to_string())?;
        let _ = std::fs::set_permissions(&file, std::fs::Permissions::from_mode(0o755));
        // GNOME only runs desktop files it trusts; other desktops ignore this.
        let _ = std::process::Command::new("gio")
            .args(["set"])
            .arg(&file)
            .args(["metadata::trusted", "true"])
            .stdout(std::process::Stdio::null())
            .stderr(std::process::Stdio::null())
            .status();
        Ok(file)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn args(a: &[&str]) -> Vec<String> {
        a.iter().map(|s| s.to_string()).collect()
    }

    #[test]
    fn launch_target_takes_a_valid_name_only() {
        assert_eq!(launch_target(&args(&["--launch", "My Pack 1.0"])), Some("My Pack 1.0".into()));
        assert_eq!(launch_target(&args(&["x.mrpack", "--launch", "a"])), Some("a".into()));
        assert_eq!(launch_target(&args(&["--launch"])), None);
        assert_eq!(launch_target(&args(&["--launch", "../etc"])), None);
        assert_eq!(launch_target(&args(&["--launch", "a\"; rm -rf"])), None);
        assert_eq!(launch_target(&args(&["launch", "a"])), None);
    }

    #[test]
    fn desktop_entry_quotes_the_exec_line() {
        let e = desktop_entry(Path::new("/opt/Espectral Client/espectral-client"), "My Pack", None);
        assert!(e.contains("Exec=\"/opt/Espectral Client/espectral-client\" --launch \"My Pack\"\n"), "{e}");
        assert!(
            e.contains("Name=My Pack\n") && e.contains("Icon=espectral-client\n") && e.contains("Type=Application\n")
        );
        let e = desktop_entry(Path::new("/o/100%/a$b"), "x", Some(Path::new("/d/icon.png")));
        assert!(e.contains("Exec=\"/o/100%%/a\\$b\" --launch \"x\"\n"), "{e}");
        assert!(e.contains("Icon=/d/icon.png\n"));
    }

    #[test]
    fn lnk_script_single_quotes_every_path() {
        let s = lnk_script(
            Path::new(r"C:\Users\O'Neil\app\espectral-client.exe"),
            "My Pack",
            Path::new(r"C:\Users\O'Neil\Desktop\My Pack.lnk"),
        );
        assert!(s.contains(r"CreateShortcut('C:\Users\O''Neil\Desktop\My Pack.lnk')"), "{s}");
        assert!(s.contains(r"$s.TargetPath = 'C:\Users\O''Neil\app\espectral-client.exe'"));
        assert!(s.contains("$s.Arguments = '--launch \"My Pack\"'"));
        assert!(s.contains(r"$s.WorkingDirectory = 'C:\Users\O''Neil\app'"));
    }
}
