# Gloam Core (Rust)

Shared Rust core for Gloam — *The quiet browser. Built for architecture.*
**Developed by Ayush Gupta** · © 2026 Ayush Gupta

Workspace root: [`../Cargo.toml`](../Cargo.toml) (build from the `gloam/` directory).

## Crates

| Crate | Purpose | Status |
|---|---|---|
| [`crates/gloam-recipes`](crates/gloam-recipes) | Automation recipe engine: schema, capability model, dry-run simulator, explain log, TOML + CLI. v1.0 schema + v1.1 trigger/action set (clipboard, watch-folder, leak-failover, update-policy, etc.) | ✅ built, 8 tests passing |
| [`crates/gloam-feed`](crates/gloam-feed) | Public Release Feed: signed update manifests (Ed25519), asset/component verification (size + SHA-256 + signature), local deterministic staged rollout, anti-downgrade, revocation, channel matching | ✅ built, 10 tests passing |
| [`crates/gloam-filter`](crates/gloam-filter) | Ad/tracker filter engine wrapping real `adblock-rust` with the bundled Gloam Base list (ABP syntax) | ✅ built, 10 tests passing |
| [`crates/gloam-url`](crates/gloam-url) | URL/omnibox resolution, tracking-parameter cleaner, architecture bangs | ✅ built, tests passing |
| [`../apps/windows/shell`](../apps/windows/shell) | Windows browser shell (Rust Win32 + WebView2): tabs, omnibox, ad blocking, privacy, themes, Settings, history/session, GitHub update check | ✅ built (v1.1), installer `GloamSetup-1.1.0.exe` |

## Build & test

```powershell
cd gloam
cargo build --offline        # or online once deps are fetched
cargo test  --offline
```

## Recipe CLI

```powershell
# Validate recipe files (single recipe or [[recipes]] pack)
cargo run -p gloam-recipes -- validate core/recipes/examples/*.toml

# Dry-run a recipe against a simulated event (explain log)
cargo run -p gloam-recipes -- simulate core/recipes/examples/clipboard-clean-url.toml --context '{\"event\":{\"kind\":\"clipboard_paste\",\"clipboard\":\"url\"}}'
```

Example contexts:

```json
{"event":{"kind":"navigate","host":"online.bank.example","url":"https://online.bank.example/login"},"network":"wifi"}
{"event":{"kind":"schedule"},"day":"fri","minute_of_day":1380}
{"event":{"kind":"battery","percent":15}}
{"event":{"kind":"leak_test_failed","profile":"japan"}}
```

## Recipe format (TOML)

```toml
id = "public-wifi-strict"
name = "Public Wi-Fi strict mode"
priority = 10
capabilities = ["site_settings_write", "notifications"]   # must cover everything the recipe does

[[triggers]]
kind = "network_change"
network = "wifi"

[[actions]]
kind = "set_shields"
level = "maximum"
```

Capabilities are enforced: a recipe that uses `rollback_location` without `location_control` fails validation (the engine caught this in our own examples — it works).

## Next core crates (planned)

- `gloam-net` — DNS router (DoH/DoT), local proxy, kill switch, leak checks
- `gloam-location` — WireGuard/SOCKS profiles, spoof-script generation
- `gloam-store` / `gloam-vault` — SQLite + encrypted vault (DPAPI / Android Keystore)
- `gloam-ffi` — UniFFI bindings for the Android shell
- `gloam-engine` — engine adapter trait (WebView → Chromium) per spec §2
