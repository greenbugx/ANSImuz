use std::{
    env,
    path::{Path, PathBuf},
};

fn has_data(path: &Path) -> bool {
    path.join("backend").is_dir() && path.join("assets").is_dir()
}

pub fn data_dir() -> PathBuf {
    // allow explicit override
    if let Ok(path) = env::var("ANSIMUZ_DATA_DIR") {
        return PathBuf::from(path);
    }
    // Development: running from the project directory.
    if let Ok(cwd) = env::current_dir()
        && has_data(&cwd)
    {
        return cwd;
    }

    // Development: running the compiled binary from target/debug
    // or target/release, even when launched outside the project.
    if let Ok(exe) = env::current_exe() {
        for ancestor in exe.ancestors().skip(1) {
            if has_data(ancestor) {
                return ancestor.to_path_buf();
            }
        }
    }

    // compile-time configured default
    if let Some(path) = option_env!("ANSIMUZ_DATA_DIR") {
        let p = PathBuf::from(path);
        if has_data(&p) {
            return p;
        }
    }

    // installed application
    let installed = PathBuf::from("/usr/share/ansimuz");
    if has_data(&installed) {
        return installed;
    }
    env::current_dir().unwrap_or_else(|_| PathBuf::from("."))
}

pub fn backend_dir() -> PathBuf {
    data_dir().join("backend")
}

pub fn assets_dir() -> PathBuf {
    data_dir().join("assets")
}

pub fn frames_dir() -> PathBuf {
    data_dir().join("assets/frames")
}

pub fn runtime_dir() -> PathBuf {
    data_dir().join("runtime")
}

pub fn vendor_dir() -> PathBuf {
    data_dir().join("vendor")
}

pub fn site_packages_dir() -> PathBuf {
    data_dir().join("Lib").join("site-packages")
}

pub fn user_data_dir() -> PathBuf {
    if let Ok(path) = env::var("ANSIMUZ_USER_DATA_DIR") {
        return PathBuf::from(path);
    }

    #[cfg(windows)]
    {
        if let Ok(local_app_data) = env::var("LOCALAPPDATA") {
            return PathBuf::from(local_app_data).join("ansimuz");
        }
        if let Ok(app_data) = env::var("APPDATA") {
            return PathBuf::from(app_data).join("ansimuz");
        }
    }

    if let Ok(xdg_data) = env::var("XDG_DATA_HOME") {
        return PathBuf::from(xdg_data).join("ansimuz");
    }

    env::var("HOME")
        .map(|h| {
            PathBuf::from(h)
                .join(".local")
                .join("share")
                .join("ansimuz")
        })
        .unwrap_or_else(|_| env::temp_dir().join("ansimuz"))
}

pub fn overlay_base_dir() -> PathBuf {
    user_data_dir().join("ytdlp-overlay")
}

fn is_self_test_mode() -> bool {
    env::args_os()
        .nth(1)
        .is_some_and(|arg| arg.as_os_str() == std::ffi::OsStr::new("--self-test"))
}

fn read_version_file(path: &Path) -> Option<String> {
    let content = std::fs::read_to_string(path).ok()?;
    for line in content.lines() {
        let Some(rest) = line.trim().strip_prefix("__version__") else {
            continue;
        };
        let Some(rest) = rest.trim_start().strip_prefix('=') else {
            continue;
        };
        let rest = rest.trim();
        let quote = rest.chars().next()?;
        if quote != '\'' && quote != '"' {
            continue;
        }
        let value = rest[1..].split(quote).next()?.trim();
        if !value.is_empty() {
            return Some(value.to_string());
        }
    }
    None
}

fn push_venv_version_paths(paths: &mut Vec<PathBuf>, venv: &Path) {
    paths.push(
        venv.join("Lib")
            .join("site-packages")
            .join("yt_dlp")
            .join("version.py"),
    );
    if let Ok(entries) = std::fs::read_dir(venv.join("lib")) {
        for entry in entries.flatten() {
            if entry.file_name().to_string_lossy().starts_with("python") {
                paths.push(
                    entry
                        .path()
                        .join("site-packages")
                        .join("yt_dlp")
                        .join("version.py"),
                );
            }
        }
    }
}

fn bundled_ytdlp_version() -> Option<String> {
    let mut paths = vec![
        vendor_dir().join("yt_dlp").join("version.py"),
        site_packages_dir().join("yt_dlp").join("version.py"),
    ];
    let local_venv = data_dir().join(".venv");
    if local_venv.is_dir() {
        push_venv_version_paths(&mut paths, &local_venv);
    }
    paths.iter().find_map(|path| read_version_file(path))
}

fn parse_version(version: &str) -> Vec<u64> {
    version
        .trim()
        .split('.')
        .map(|part| {
            let digits: String = part.chars().filter(|c| c.is_ascii_digit()).collect();
            digits.parse().unwrap_or(0)
        })
        .collect()
}

fn looks_like_version(value: &str) -> bool {
    !value.is_empty()
        && value.chars().all(|c| c.is_ascii_digit() || c == '.')
        && value.chars().any(|c| c.is_ascii_digit())
}

fn overlay_version(base: &Path, pointer: &Path) -> Option<String> {
    let raw = std::fs::read_to_string(pointer).ok()?;
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return None;
    }
    let candidate = PathBuf::from(trimmed);
    let resolved = if candidate.is_absolute() {
        candidate
    } else {
        base.join(candidate)
    };
    if let Some(version) = read_version_file(&resolved.join("yt_dlp").join("version.py")) {
        return Some(version);
    }
    looks_like_version(trimmed).then(|| trimmed.to_string())
}

fn prune_stale_overlay(base: &Path) {
    let Some(bundled) = bundled_ytdlp_version() else {
        return;
    };
    let current = base.join("current");
    let Some(overlay) = overlay_version(base, &current) else {
        return;
    };
    if parse_version(&bundled) >= parse_version(&overlay) {
        let _ = std::fs::remove_file(&current);
        let _ = std::fs::remove_file(base.join("pending"));
    }
}

pub fn active_overlay_dir() -> Option<PathBuf> {
    if is_self_test_mode()
        && let Ok(test_dir) = env::var("ANSIMUZ_OVERLAY_TEST_DIR")
    {
        let candidate = PathBuf::from(test_dir);
        if candidate.is_dir() {
            return Some(candidate);
        }
    }
    let base = overlay_base_dir();
    prune_stale_overlay(&base);
    let pointer = base.join("current");
    let raw = std::fs::read_to_string(pointer).ok()?;
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return None;
    }
    let candidate = PathBuf::from(trimmed);
    let resolved = if candidate.is_absolute() {
        candidate
    } else {
        base.join(candidate)
    };
    resolved.is_dir().then_some(resolved)
}

pub fn rollback_overlay_dir() -> Option<String> {
    let base = overlay_base_dir();
    let current = base.join("current");
    let pending = base.join("pending");
    let _ = std::fs::remove_file(pending);

    let prev_raw = std::fs::read_to_string(base.join("previous")).ok();
    if let Some(prev) = prev_raw.as_deref().map(str::trim)
        && !prev.is_empty()
        && prev != "__bundled__"
        && base.join(prev).is_dir()
    {
        let tmp = base.join(".current.tmp");
        if std::fs::write(&tmp, prev).is_ok() && std::fs::rename(&tmp, &current).is_ok() {
            return Some(prev.to_string());
        }
    }

    let _ = std::fs::remove_file(current);
    Some("bundled".to_string())
}

pub fn bundled_python_home_for(dir: &Path) -> Option<PathBuf> {
    if !dir.join("Lib").join("site-packages").is_dir() {
        return None;
    }
    let entries = std::fs::read_dir(dir).ok()?;
    for entry in entries.flatten() {
        let name = entry.file_name();
        let name = name.to_string_lossy();
        let is_stdlib_zip = name.starts_with("python") && name.ends_with(".zip");
        let is_pth = name.starts_with("python") && name.ends_with("._pth");
        if (is_stdlib_zip || is_pth) && entry.path().is_file() {
            return Some(dir.to_path_buf());
        }
    }
    None
}

// Must run before any PyO3 Python::attach call so auto-initialize picks up the bundled interpreter
pub fn configure_python_home() {
    if env::var_os("PYTHONHOME").is_some() {
        return;
    }
    if let Some(home) = bundled_python_home_for(&data_dir()) {
        unsafe {
            env::set_var("PYTHONHOME", home);
        }
    }
}
#[cfg(test)]
pub static ENV_LOCK: std::sync::Mutex<()> = std::sync::Mutex::new(());

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_data_dir_resolution() {
        let _guard = ENV_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let dir = data_dir();
        assert!(dir.exists() || dir == std::path::Path::new("/usr/share/ansimuz"));
    }

    #[test]
    fn test_data_dir_override() {
        let _guard = ENV_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        unsafe {
            std::env::set_var("ANSIMUZ_DATA_DIR", "/tmp/ansimuz-custom-data");
        }
        let dir = data_dir();
        assert_eq!(dir, PathBuf::from("/tmp/ansimuz-custom-data"));
        assert_eq!(
            backend_dir(),
            PathBuf::from("/tmp/ansimuz-custom-data/backend")
        );
        assert_eq!(
            assets_dir(),
            PathBuf::from("/tmp/ansimuz-custom-data/assets")
        );
        assert_eq!(
            frames_dir(),
            PathBuf::from("/tmp/ansimuz-custom-data/assets/frames")
        );
        assert_eq!(
            runtime_dir(),
            PathBuf::from("/tmp/ansimuz-custom-data/runtime")
        );
        assert_eq!(
            vendor_dir(),
            PathBuf::from("/tmp/ansimuz-custom-data/vendor")
        );
        assert_eq!(
            site_packages_dir(),
            PathBuf::from("/tmp/ansimuz-custom-data/Lib/site-packages")
        );
        unsafe {
            std::env::remove_var("ANSIMUZ_DATA_DIR");
        }
    }

    #[test]
    fn test_stale_overlay_pointers_removed_when_bundled_is_newer_or_equal() {
        let _guard = ENV_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let base =
            std::env::temp_dir().join(format!("ansimuz-stale-overlay-test-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&base);
        let data = base.join("data");
        let user_data = base.join("user_data");
        let overlay_base = user_data.join("ytdlp-overlay");
        let overlay = overlay_base.join("2026.11.23");

        std::fs::create_dir_all(overlay.join("yt_dlp")).unwrap();
        std::fs::create_dir_all(data.join("vendor").join("yt_dlp")).unwrap();
        std::fs::write(
            data.join("vendor").join("yt_dlp").join("version.py"),
            "__version__ = '2026.12.01'\n",
        )
        .unwrap();
        std::fs::write(
            overlay.join("yt_dlp").join("version.py"),
            "__version__ = '2026.11.23'\n",
        )
        .unwrap();
        std::fs::write(overlay_base.join("current"), "2026.11.23\n").unwrap();
        std::fs::write(overlay_base.join("pending"), "2026.11.23\n").unwrap();

        unsafe {
            std::env::set_var("ANSIMUZ_DATA_DIR", &data);
            std::env::set_var("ANSIMUZ_USER_DATA_DIR", &user_data);
            std::env::remove_var("ANSIMUZ_OVERLAY_TEST_DIR");
        }

        assert!(active_overlay_dir().is_none());
        assert!(!overlay_base.join("current").exists());
        assert!(!overlay_base.join("pending").exists());

        unsafe {
            std::env::remove_var("ANSIMUZ_DATA_DIR");
            std::env::remove_var("ANSIMUZ_USER_DATA_DIR");
        }
        let _ = std::fs::remove_dir_all(&base);
    }

    #[test]
    fn test_overlay_test_dir_env_ignored_outside_self_test() {
        let _guard = ENV_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let base =
            std::env::temp_dir().join(format!("ansimuz-overlay-env-test-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&base);
        let dir = base.join("overlay");
        let data = base.join("data");
        let user_data = base.join("user_data");
        std::fs::create_dir_all(&dir).unwrap();
        std::fs::create_dir_all(&data).unwrap();
        std::fs::create_dir_all(&user_data).unwrap();

        unsafe {
            std::env::set_var("ANSIMUZ_DATA_DIR", &data);
            std::env::set_var("ANSIMUZ_USER_DATA_DIR", &user_data);
            std::env::set_var("ANSIMUZ_OVERLAY_TEST_DIR", &dir);
        }
        assert!(active_overlay_dir().is_none());
        unsafe {
            std::env::remove_var("ANSIMUZ_DATA_DIR");
            std::env::remove_var("ANSIMUZ_USER_DATA_DIR");
            std::env::remove_var("ANSIMUZ_OVERLAY_TEST_DIR");
        }
        let _ = std::fs::remove_dir_all(&base);
    }

    #[test]
    fn test_bundled_python_home_detection() {
        let dir = std::env::temp_dir().join("ansimuz-test-pyhome");
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        assert_eq!(bundled_python_home_for(&dir), None);

        std::fs::create_dir_all(dir.join("Lib").join("site-packages")).unwrap();
        assert_eq!(bundled_python_home_for(&dir), None);

        std::fs::write(dir.join("python314.zip"), b"zip").unwrap();
        assert_eq!(bundled_python_home_for(&dir), Some(dir.clone()));

        let _ = std::fs::remove_dir_all(&dir);
    }
}
