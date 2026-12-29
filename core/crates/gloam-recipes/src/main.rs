//! CLI for Gloam automation recipes.
//! Usage:
//!   gloam-recipes validate <file.toml>...
//!   gloam-recipes simulate <file.toml> --context '<json RuntimeContext>'
//!
//! Developed by Ayush Gupta

use gloam_recipes::{Engine, RuntimeContext};
use std::process::ExitCode;

fn usage() -> ExitCode {
    eprintln!(
        "gloam-recipes — Gloam automation recipe validator & dry-run simulator\n\
         \n\
         USAGE:\n\
         \x20 gloam-recipes validate <file.toml>...\n\
         \x20 gloam-recipes simulate <file.toml> --context '<json>'\n\
         \n\
         Example context:\n\
         \x20 '{{\"event\":{{\"kind\":\"navigate\",\"host\":\"online.bank.example\"}},\"network\":\"wifi\"}}'\n"
    );
    ExitCode::from(2)
}

fn main() -> ExitCode {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let Some(cmd) = args.first() else {
        return usage();
    };
    match cmd.as_str() {
        "validate" => {
            if args.len() < 2 {
                return usage();
            }
            let mut failed = false;
            for path in &args[1..] {
                match std::fs::read_to_string(path) {
                    Ok(src) => match Engine::from_toml_str(&src) {
                        Ok(engine) => {
                            for r in engine.recipes() {
                                println!(
                                    "OK {} — {} ({} trigger(s), {} action(s))",
                                    r.id,
                                    r.name,
                                    r.triggers.len(),
                                    r.actions.len()
                                );
                            }
                        }
                        Err(e) => {
                            eprintln!("INVALID {path}: {e}");
                            failed = true;
                        }
                    },
                    Err(e) => {
                        eprintln!("ERROR reading {path}: {e}");
                        failed = true;
                    }
                }
            }
            if failed {
                ExitCode::FAILURE
            } else {
                ExitCode::SUCCESS
            }
        }
        "simulate" => {
            if args.len() < 4 || args[2] != "--context" {
                return usage();
            }
            let path = &args[1];
            let src = match std::fs::read_to_string(path) {
                Ok(s) => s,
                Err(e) => {
                    eprintln!("ERROR reading {path}: {e}");
                    return ExitCode::FAILURE;
                }
            };
            let engine = match Engine::from_toml_str(&src) {
                Ok(e) => e,
                Err(e) => {
                    eprintln!("INVALID {path}: {e}");
                    return ExitCode::FAILURE;
                }
            };
            let ctx: RuntimeContext = match serde_json::from_str(&args[3]) {
                Ok(c) => c,
                Err(e) => {
                    eprintln!("ERROR parsing --context JSON: {e}");
                    return ExitCode::FAILURE;
                }
            };
            for result in engine.simulate(&ctx) {
                print!("{}", result.explain());
            }
            ExitCode::SUCCESS
        }
        _ => usage(),
    }
}
