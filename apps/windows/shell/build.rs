//! Build script for the Gloam Windows browser shell:
//! compiles `resources/gloam.rc` (icon + version metadata) with the Windows
//! SDK `rc.exe` and links it into `Gloam.exe`.
//!
//! Developed by Ayush Gupta · © 2026 Ayush Gupta

use std::path::{Path, PathBuf};
use std::process::Command;

fn find_rc() -> Option<PathBuf> {
    if let Ok(rc) = std::env::var("RC_EXE") {
        let p = PathBuf::from(rc);
        if p.exists() {
            return Some(p);
        }
    }
    // Newest Windows Kits 10 SDK under Program Files (x86).
    let kits = Path::new(r"C:\Program Files (x86)\Windows Kits\10\bin");
    if let Ok(entries) = std::fs::read_dir(kits) {
        let mut versions: Vec<PathBuf> = entries
            .filter_map(|e| e.ok().map(|e| e.path()))
            .filter(|p| p.join("x64").join("rc.exe").exists())
            .collect();
        versions.sort();
        if let Some(v) = versions.pop() {
            return Some(v.join("x64").join("rc.exe"));
        }
    }
    // Fall back to a plain PATH lookup.
    Command::new("rc.exe")
        .arg("/?")
        .output()
        .ok()
        .map(|_| PathBuf::from("rc.exe"))
}

fn main() {
    println!("cargo:rerun-if-changed=resources/gloam.rc");
    println!("cargo:rerun-if-changed=resources/gloam.ico");
    println!("cargo:rerun-if-env-changed=RC_EXE");

    let manifest_dir = PathBuf::from(std::env::var("CARGO_MANIFEST_DIR").unwrap());
    let rc_file = manifest_dir.join("resources").join("gloam.rc");
    let ico_file = manifest_dir.join("resources").join("gloam.ico");
    if !rc_file.exists() || !ico_file.exists() {
        println!("cargo:warning=resources missing; building Gloam without icon/version metadata");
        return;
    }

    let Some(rc) = find_rc() else {
        println!("cargo:warning=rc.exe not found; building Gloam without icon/version metadata");
        return;
    };

    let out_dir = PathBuf::from(std::env::var("OUT_DIR").unwrap());
    let res_file = out_dir.join("gloam.res");
    let status = Command::new(&rc)
        .arg("/nologo")
        .arg("/fo")
        .arg(&res_file)
        .arg(&rc_file)
        .current_dir(manifest_dir.join("resources"))
        .status();
    match status {
        Ok(s) if s.success() => {
            println!("cargo:rustc-link-arg={}", res_file.display());
        }
        Ok(s) => println!("cargo:warning=rc.exe failed ({s}); building without icon/version metadata"),
        Err(e) => println!("cargo:warning=could not run rc.exe ({e}); building without icon/version metadata"),
    }
}
