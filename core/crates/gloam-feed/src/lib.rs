//! Gloam Public Release Feed — host-neutral, signed update manifests.
//!
//! The browser never phones home. It pulls a signed manifest, verifies it with an
//! embedded Ed25519 public key, verifies each asset (size + SHA-256 + signature),
//! and decides via a *local* deterministic rollout bucket computed from a random
//! per-install salt — no device identifiers, no telemetry.
//!
//! Developed by Ayush Gupta · © 2026 Ayush Gupta

use base64::Engine as _;
use ed25519_dalek::{Signature, Signer, SigningKey, VerifyingKey};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use thiserror::Error;

pub const MANIFEST_SCHEMA_VERSION: u32 = 1;
pub const MAX_ROLLOUT: u8 = 100;

// ---------------------------------------------------------------------------
// Feed types
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Channel {
    Stable,
    Beta,
    Canary,
}

impl Channel {
    pub fn as_str(self) -> &'static str {
        match self {
            Channel::Stable => "stable",
            Channel::Beta => "beta",
            Channel::Canary => "canary",
        }
    }
}

impl std::fmt::Display for Channel {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str(self.as_str())
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Os {
    Windows,
    Android,
    Any,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Arch {
    X64,
    Arm64,
    Armv7,
    Any,
}

impl Arch {
    pub fn as_str(self) -> &'static str {
        match self {
            Arch::X64 => "x64",
            Arch::Arm64 => "arm64",
            Arch::Armv7 => "armv7",
            Arch::Any => "any",
        }
    }
}

/// A downloadable update artifact. `sha256` and `signature` are hex / base64
/// respectively; `signature` is an Ed25519 signature over the raw asset bytes.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Asset {
    pub os: Os,
    pub arch: Arch,
    pub url: String,
    pub size: u64,
    pub sha256: String,
    pub signature: String,
}

/// A downloadable component (filter lists, scriptlets, YouTube fixes, recipes,
/// location rules) — updated independently of app releases.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Component {
    pub id: String,
    pub version: String,
    pub url: String,
    pub size: u64,
    pub sha256: String,
    pub signature: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Manifest {
    pub schema_version: u32,
    pub channel: Channel,
    pub version: String,
    pub min_supported_version: String,
    pub sequence: u64,
    pub published_at: String,
    #[serde(default)]
    pub rollout_percent: u8,
    #[serde(default)]
    pub mandatory: bool,
    #[serde(default)]
    pub revoked_versions: Vec<String>,
    #[serde(default)]
    pub assets: Vec<Asset>,
    #[serde(default)]
    pub components: Vec<Component>,
    #[serde(default)]
    pub notes: String,
}

/// Manifest + its Ed25519 signature (base64, standard alphabet), signed over the
/// canonical compact JSON encoding of the manifest.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct SignedManifest {
    pub manifest: Manifest,
    pub signature: String,
}

impl SignedManifest {
    /// Canonical bytes used for signing: compact JSON of the manifest.
    pub fn canonical_bytes(manifest: &Manifest) -> Result<Vec<u8>, FeedError> {
        serde_json::to_vec(manifest).map_err(|e| FeedError::Encoding(e.to_string()))
    }

    /// Sign a manifest. Used by CI / release tooling (the app never does this).
    pub fn sign(manifest: &Manifest, signing_key: &FeedSigningKey) -> Result<Self, FeedError> {
        let bytes = Self::canonical_bytes(manifest)?;
        let sig = signing_key.0.sign(&bytes);
        Ok(Self {
            manifest: manifest.clone(),
            signature: BASE64.encode(sig.to_bytes()),
        })
    }

    /// Verify the manifest signature. Returns the manifest if valid.
    pub fn verify(&self, public_key: &FeedPublicKey) -> Result<&Manifest, FeedError> {
        let bytes = Self::canonical_bytes(&self.manifest)?;
        let sig_bytes = BASE64
            .decode(self.signature.as_bytes())
            .map_err(|_| FeedError::BadSignatureEncoding)?;
        let sig_arr: [u8; 64] =
            sig_bytes.try_into().map_err(|_| FeedError::BadSignatureEncoding)?;
        let sig = Signature::from_bytes(&sig_arr);
        let vk = public_key.0;
        vk.verify_strict(&bytes, &sig)
            .map_err(|_| FeedError::SignatureMismatch)?;
        if self.manifest.schema_version != MANIFEST_SCHEMA_VERSION {
            return Err(FeedError::UnsupportedSchema(self.manifest.schema_version));
        }
        if self.manifest.rollout_percent > MAX_ROLLOUT {
            return Err(FeedError::InvalidRollout(self.manifest.rollout_percent));
        }
        Ok(&self.manifest)
    }

    pub fn from_json_str(s: &str) -> Result<Self, FeedError> {
        serde_json::from_str(s).map_err(|e| FeedError::Encoding(e.to_string()))
    }

    pub fn to_json_string(&self) -> Result<String, FeedError> {
        serde_json::to_string_pretty(self).map_err(|e| FeedError::Encoding(e.to_string()))
    }
}

// ---------------------------------------------------------------------------
// Keys & hashes
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct FeedPublicKey(VerifyingKey);

impl FeedPublicKey {
    pub fn from_base64(s: &str) -> Result<Self, FeedError> {
        let bytes = BASE64.decode(s).map_err(|_| FeedError::BadKeyEncoding)?;
        let arr: [u8; 32] = bytes.try_into().map_err(|_| FeedError::BadKeyEncoding)?;
        Ok(Self(VerifyingKey::from_bytes(&arr).map_err(|_| FeedError::BadKeyEncoding)?))
    }

    pub fn as_bytes(&self) -> [u8; 32] {
        self.0.to_bytes()
    }

    pub fn to_base64(&self) -> String {
        BASE64.encode(self.0.to_bytes())
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct FeedSigningKey(SigningKey);

impl FeedSigningKey {
    pub fn from_seed(seed: &[u8; 32]) -> Self {
        Self(SigningKey::from_bytes(seed))
    }

    pub fn public_key(&self) -> FeedPublicKey {
        FeedPublicKey(self.0.verifying_key())
    }

    pub fn sign_bytes(&self, bytes: &[u8]) -> Vec<u8> {
        self.0.sign(bytes).to_bytes().to_vec()
    }
}

/// SHA-256 hex (lowercase) of arbitrary bytes.
pub fn sha256_hex(bytes: &[u8]) -> String {
    let mut hasher = Sha256::new();
    hasher.update(bytes);
    let digest = hasher.finalize();
    let mut out = String::with_capacity(digest.len() * 2);
    for b in digest {
        out.push_str(&format!("{b:02x}"));
    }
    out
}

/// Verify a single asset against raw bytes: size, SHA-256, Ed25519 signature.
pub fn verify_asset(asset: &Asset, bytes: &[u8], key: &FeedPublicKey) -> Result<(), FeedError> {
    if bytes.len() as u64 != asset.size {
        return Err(FeedError::SizeMismatch {
            expected: asset.size,
            actual: bytes.len() as u64,
        });
    }
    let digest = sha256_hex(bytes);
    if !digest.eq_ignore_ascii_case(&asset.sha256) {
        return Err(FeedError::DigestMismatch);
    }
    verify_signed_bytes(bytes, &asset.signature, key)?;
    Ok(())
}

/// Verify a component bundle against raw bytes.
pub fn verify_component(component: &Component, bytes: &[u8], key: &FeedPublicKey) -> Result<(), FeedError> {
    if bytes.len() as u64 != component.size {
        return Err(FeedError::SizeMismatch {
            expected: component.size,
            actual: bytes.len() as u64,
        });
    }
    let digest = sha256_hex(bytes);
    if !digest.eq_ignore_ascii_case(&component.sha256) {
        return Err(FeedError::DigestMismatch);
    }
    verify_signed_bytes(bytes, &component.signature, key)?;
    Ok(())
}

fn verify_signed_bytes(bytes: &[u8], signature_b64: &str, key: &FeedPublicKey) -> Result<(), FeedError> {
    let sig_bytes = BASE64
        .decode(signature_b64.as_bytes())
        .map_err(|_| FeedError::BadSignatureEncoding)?;
    let sig_arr: [u8; 64] =
        sig_bytes.try_into().map_err(|_| FeedError::BadSignatureEncoding)?;
    let sig = Signature::from_bytes(&sig_arr);
    key.0
        .verify_strict(bytes, &sig)
        .map_err(|_| FeedError::SignatureMismatch)
}

// ---------------------------------------------------------------------------
// Versions
// ---------------------------------------------------------------------------

/// Simple `major.minor.patch` version (build metadata / pre-release ignored for
/// ordering; monotonic `sequence` is the authoritative ordering key).
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord)]
pub struct Version {
    pub major: u64,
    pub minor: u64,
    pub patch: u64,
}

impl std::fmt::Display for Version {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "{}.{}.{}", self.major, self.minor, self.patch)
    }
}

impl std::str::FromStr for Version {
    type Err = FeedError;
    fn from_str(s: &str) -> Result<Self, Self::Err> {
        let core = s.split(['+', '-']).next().unwrap_or(s);
        let mut parts = core.split('.');
        let next = |p: Option<&str>| -> Result<u64, FeedError> {
            p.ok_or_else(|| FeedError::BadVersion(s.to_string()))?
                .parse::<u64>()
                .map_err(|_| FeedError::BadVersion(s.to_string()))
        };
        Ok(Version {
            major: next(parts.next())?,
            minor: next(parts.next()).unwrap_or(0),
            patch: next(parts.next()).unwrap_or(0),
        })
    }
}

// ---------------------------------------------------------------------------
// Install state, rollout, and update decisions
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct InstallState {
    pub current_version: Version,
    pub current_sequence: u64,
    pub channel: Channel,
    /// Random per-install salt (generated once, stored locally). Used only for
    /// deterministic staged rollout — never transmitted.
    pub install_salt: [u8; 32],
}

/// Local deterministic rollout bucket in `0..=99`.
pub fn rollout_bucket(salt: &[u8; 32], channel: Channel, version: &str) -> u8 {
    let mut hasher = Sha256::new();
    hasher.update(salt);
    hasher.update(channel.as_str().as_bytes());
    hasher.update(version.as_bytes());
    let digest = hasher.finalize();
    (digest[0] as u32 % 100) as u8
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum UpdateDecision {
    /// Install this manifest.
    Update { manifest: SignedManifest, reason: UpdateReason },
    /// Already up to date; nothing to do.
    UpToDate,
    /// A newer version exists but this install is not in the rollout window yet.
    OnHold { bucket: u8, rollout_percent: u8 },
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum UpdateReason {
    NewVersion,
    Mandatory,
    BelowMinimum,
    ComponentOnly,
}

/// Decide whether a manifest applies to this install. Pure & local: no network,
/// no identifiers, deterministic given (manifest, install state).
pub fn evaluate(signed: &SignedManifest, state: &InstallState, key: &FeedPublicKey) -> Result<UpdateDecision, FeedError> {
    // 1. Verify signature first — never trust unsigned content.
    let manifest = signed.verify(key)?;

    // 2. Channel must match the install's channel (switching is a user action).
    if manifest.channel != state.channel {
        return Err(FeedError::ChannelMismatch {
            install: state.channel,
            manifest: manifest.channel,
        });
    }

    // 3. Never downgrade.
    if manifest.sequence <= state.current_sequence {
        return Ok(UpdateDecision::UpToDate);
    }

    // 4. Reject revoked versions outright.
    if manifest.revoked_versions.iter().any(|v| v == &manifest.version) {
        return Err(FeedError::RevokedVersion(manifest.version.clone()));
    }

    // 5. Current version must satisfy the manifest's minimum (else this is mandatory).
    let current = state.current_version;
    let min = manifest.min_supported_version.parse::<Version>()?;
    let below_min = current < min;
    if manifest.revoked_versions.iter().any(|v| {
        v.parse::<Version>()
            .map(|rv| current == rv)
            .unwrap_or(false)
    }) {
        return Err(FeedError::RevokedVersion(format!("{current}")));
    }

    // 6. Rollout window (local bucket) — mandatory / below-min bypass it.
    let bucket = rollout_bucket(&state.install_salt, manifest.channel, &manifest.version);
    let in_rollout = bucket < manifest.rollout_percent;
    let forced = manifest.mandatory || below_min;

    let reason = if below_min {
        UpdateReason::BelowMinimum
    } else if manifest.mandatory {
        UpdateReason::Mandatory
    } else {
        UpdateReason::NewVersion
    };

    if !in_rollout && !forced {
        return Ok(UpdateDecision::OnHold {
            bucket,
            rollout_percent: manifest.rollout_percent,
        });
    }

    Ok(UpdateDecision::Update {
        manifest: signed.clone(),
        reason,
    })
}

/// Choose the asset for this platform from a manifest.
pub fn select_asset<'a>(manifest: &'a Manifest, os: Os, arch: Arch) -> Result<&'a Asset, FeedError> {
    manifest
        .assets
        .iter()
        .find(|a| (a.os == os || a.os == Os::Any) && (a.arch == arch || a.arch == Arch::Any))
        .ok_or(FeedError::NoAsset { os, arch })
}

// ---------------------------------------------------------------------------
// Errors
// ---------------------------------------------------------------------------

#[derive(Debug, Error, PartialEq)]
pub enum FeedError {
    #[error("failed to encode/decode JSON: {0}")]
    Encoding(String),
    #[error("manifest signature is not valid base64")]
    BadSignatureEncoding,
    #[error("feed public key is invalid")]
    BadKeyEncoding,
    #[error("manifest signature did not verify")]
    SignatureMismatch,
    #[error("unsupported manifest schema version: {0}")]
    UnsupportedSchema(u32),
    #[error("rollout_percent must be 0..={MAX_ROLLOUT}, got {0}")]
    InvalidRollout(u8),
    #[error("channel mismatch: install is {install}, manifest is {manifest}")]
    ChannelMismatch { install: Channel, manifest: Channel },
    #[error("version {0} is revoked")]
    RevokedVersion(String),
    #[error("invalid version string: {0}")]
    BadVersion(String),
    #[error("asset size mismatch: expected {expected}, got {actual}")]
    SizeMismatch { expected: u64, actual: u64 },
    #[error("asset SHA-256 does not match manifest")]
    DigestMismatch,
    #[error("no asset for {os:?}/{arch:?}")]
    NoAsset { os: Os, arch: Arch },
}

use base64::engine::general_purpose::STANDARD as BASE64;

// ---------------------------------------------------------------------------
// Tests
// ---------------------------------------------------------------------------

#[cfg(test)]
mod tests {
    use super::*;

    const SEED: [u8; 32] = [7u8; 32];

    fn keypair() -> (FeedSigningKey, FeedPublicKey) {
        let sk = FeedSigningKey::from_seed(&SEED);
        let pk = sk.public_key();
        (sk, pk)
    }

    fn asset_for(manifest: &Manifest, os: Os, arch: Arch, bytes: &[u8], key: &FeedSigningKey) -> Asset {
        let sig = key.sign_bytes(bytes);
        Asset {
            os,
            arch,
            url: format!("https://feed.example/stable/gloam-{}-{}.zip", manifest.version, arch.as_str()),
            size: bytes.len() as u64,
            sha256: sha256_hex(bytes),
            signature: BASE64.encode(sig),
        }
    }

    fn sample_manifest(key: &FeedSigningKey, version: &str, seq: u64, rollout: u8) -> Manifest {
        let bytes = b"gloam windows installer placeholder".to_vec();
        let asset = asset_for(&Manifest {
            schema_version: MANIFEST_SCHEMA_VERSION,
            channel: Channel::Stable,
            version: version.to_string(),
            min_supported_version: "0.0.0".into(),
            sequence: seq,
            published_at: "2026-12-24T00:00:00Z".into(),
            rollout_percent: rollout,
            mandatory: false,
            revoked_versions: vec![],
            assets: vec![],
            components: vec![],
            notes: String::new(),
        }, Os::Windows, Arch::X64, &bytes, key);
        Manifest {
            schema_version: MANIFEST_SCHEMA_VERSION,
            channel: Channel::Stable,
            version: version.to_string(),
            min_supported_version: "0.0.0".into(),
            sequence: seq,
            published_at: "2026-12-24T00:00:00Z".into(),
            rollout_percent: rollout,
            mandatory: false,
            revoked_versions: vec![],
            assets: vec![asset],
            components: vec![],
            notes: String::new(),
        }
    }

    fn state(version: &str, seq: u64) -> InstallState {
        InstallState {
            current_version: version.parse().unwrap(),
            current_sequence: seq,
            channel: Channel::Stable,
            install_salt: [3u8; 32],
        }
    }

    #[test]
    fn signs_and_verifies() {
        let (sk, pk) = keypair();
        let m = sample_manifest(&sk, "1.0.0", 10, 100);
        let signed = SignedManifest::sign(&m, &sk).unwrap();
        assert!(signed.verify(&pk).is_ok());
        // Tamper detection
        let mut tampered = signed.clone();
        tampered.manifest.version = "1.0.1".into();
        assert_eq!(tampered.verify(&pk).unwrap_err(), FeedError::SignatureMismatch);
    }

    #[test]
    fn wrong_key_fails() {
        let (sk, _) = keypair();
        let other = FeedSigningKey::from_seed(&[9u8; 32]);
        let m = sample_manifest(&sk, "1.0.0", 10, 100);
        let signed = SignedManifest::sign(&m, &sk).unwrap();
        assert_eq!(signed.verify(&other.public_key()).unwrap_err(), FeedError::SignatureMismatch);
    }

    #[test]
    fn update_requires_higher_sequence() {
        let (sk, pk) = keypair();
        let m = sample_manifest(&sk, "1.0.0", 10, 100);
        let signed = SignedManifest::sign(&m, &sk).unwrap();
        // Already current
        let d = evaluate(&signed, &state("0.9.0", 10), &pk).unwrap();
        assert_eq!(d, UpdateDecision::UpToDate);
        // Older sequence
        let d = evaluate(&signed, &state("0.9.0", 11), &pk).unwrap();
        assert_eq!(d, UpdateDecision::UpToDate);
        // Newer
        let d = evaluate(&signed, &state("0.9.0", 9), &pk).unwrap();
        assert!(matches!(d, UpdateDecision::Update { .. }));
    }

    #[test]
    fn rollout_is_local_and_deterministic() {
        let (sk, pk) = keypair();
        let m = sample_manifest(&sk, "1.0.0", 10, 50);
        let signed = SignedManifest::sign(&m, &sk).unwrap();
        let mut on_hold = 0;
        let mut updated = 0;
        for i in 0..200u8 {
            let st = InstallState {
                current_version: "0.9.0".parse().unwrap(),
                current_sequence: 9,
                channel: Channel::Stable,
                install_salt: [i; 32],
            };
            match evaluate(&signed, &st, &pk).unwrap() {
                UpdateDecision::OnHold { .. } => on_hold += 1,
                UpdateDecision::Update { .. } => updated += 1,
                _ => panic!("unexpected"),
            }
        }
        // With 50% rollout, roughly half should be on hold (not exact, but both occur).
        assert!(on_hold > 0 && updated > 0);
        // Deterministic for same salt
        let st = state("0.9.0", 9);
        let b1 = rollout_bucket(&st.install_salt, Channel::Stable, "1.0.0");
        let b2 = rollout_bucket(&st.install_salt, Channel::Stable, "1.0.0");
        assert_eq!(b1, b2);
    }

    #[test]
    fn mandatory_and_below_min_bypass_rollout() {
        let (sk, pk) = keypair();
        let mut m = sample_manifest(&sk, "1.0.0", 10, 0);
        m.mandatory = true;
        let signed = SignedManifest::sign(&m, &sk).unwrap();
        // rollout 0 + mandatory -> update
        match evaluate(&signed, &state("0.9.0", 9), &pk).unwrap() {
            UpdateDecision::Update { reason, .. } => assert_eq!(reason, UpdateReason::Mandatory),
            _ => panic!("expected update"),
        }
        // below min -> update with BelowMinimum
        let mut m2 = sample_manifest(&sk, "2.0.0", 20, 0);
        m2.min_supported_version = "2.0.0".into();
        let signed2 = SignedManifest::sign(&m2, &sk).unwrap();
        match evaluate(&signed2, &state("1.5.0", 19), &pk).unwrap() {
            UpdateDecision::Update { reason, .. } => assert_eq!(reason, UpdateReason::BelowMinimum),
            _ => panic!("expected update"),
        }
    }

    #[test]
    fn revoked_version_rejected() {
        let (sk, pk) = keypair();
        let mut m = sample_manifest(&sk, "1.0.0", 10, 100);
        m.revoked_versions = vec!["1.0.0".into()];
        let signed = SignedManifest::sign(&m, &sk).unwrap();
        assert_eq!(
            evaluate(&signed, &state("0.9.0", 9), &pk).unwrap_err(),
            FeedError::RevokedVersion("1.0.0".into())
        );
    }

    #[test]
    fn channel_mismatch_rejected() {
        let (sk, pk) = keypair();
        let mut m = sample_manifest(&sk, "1.0.0", 10, 100);
        m.channel = Channel::Canary;
        let signed = SignedManifest::sign(&m, &sk).unwrap();
        let err = evaluate(&signed, &state("0.9.0", 9), &pk).unwrap_err();
        assert!(matches!(err, FeedError::ChannelMismatch { .. }));
    }

    #[test]
    fn asset_bytes_verified() {
        let (sk, pk) = keypair();
        let m = sample_manifest(&sk, "1.0.0", 10, 100);
        let asset = m.assets.first().unwrap().clone();
        let bytes = b"gloam windows installer placeholder".to_vec();
        verify_asset(&asset, &bytes, &pk).unwrap();
        // Wrong bytes
        assert_eq!(verify_asset(&asset, b"tampered", &pk).unwrap_err(), FeedError::SizeMismatch { expected: asset.size, actual: 8 });
        // Wrong signature (same bytes, different key)
        let other = FeedSigningKey::from_seed(&[9u8; 32]);
        assert_eq!(verify_asset(&asset, &bytes, &other.public_key()).unwrap_err(), FeedError::SignatureMismatch);
    }

    #[test]
    fn version_ordering() {
        assert!("1.0.0".parse::<Version>().unwrap() < "1.0.1".parse::<Version>().unwrap());
        assert!("1.9.0".parse::<Version>().unwrap() < "2.0.0".parse::<Version>().unwrap());
        assert!("1.2.3+build".parse::<Version>().unwrap() == "1.2.3".parse::<Version>().unwrap());
        assert!("1.2".parse::<Version>().unwrap() == "1.2.0".parse::<Version>().unwrap());
    }

    #[test]
    fn select_asset_platform() {
        let (sk, _) = keypair();
        let m = sample_manifest(&sk, "1.0.0", 10, 100);
        let a = select_asset(&m, Os::Windows, Arch::X64).unwrap();
        assert_eq!(a.os, Os::Windows);
        assert!(select_asset(&m, Os::Android, Arch::Arm64).is_err());
    }
}
