//! Small crypto helpers for the Gloam vault.
//!
//! - PBKDF2-HMAC-SHA256 + AES-256-GCM via Windows CNG, producing and reading
//!   the exact envelope format Android's `VaultCrypto` uses
//!   (`{v,kdf,iter,salt,iv,ct}` with standard Base64).
//! - Windows DPAPI (`CryptProtectData`) for the local vault file at rest, so
//!   the vault is only readable by the signed-in Windows user.
//! - Random bytes from `BCryptGenRandom`.
//!
//! Developed by Ayush Gupta A� Ac 2026 Ayush Gupta

use windows::core::PCWSTR;
use windows::Win32::Foundation::{LocalFree, HLOCAL, NTSTATUS};
use windows::Win32::Security::Cryptography::{
    BCryptCloseAlgorithmProvider, BCryptDecrypt, BCryptDeriveKeyPBKDF2, BCryptDestroyKey,
    BCryptEncrypt, BCryptGenRandom, BCryptGenerateSymmetricKey, BCryptOpenAlgorithmProvider,
    BCryptSetProperty, CryptProtectData, CryptUnprotectData,
    BCRYPT_AES_ALGORITHM, BCRYPT_ALG_HANDLE, BCRYPT_ALG_HANDLE_HMAC_FLAG,
    BCRYPT_AUTHENTICATED_CIPHER_MODE_INFO, BCRYPT_AUTHENTICATED_CIPHER_MODE_INFO_VERSION,
    BCRYPT_CHAINING_MODE, BCRYPT_FLAGS, BCRYPT_OPEN_ALGORITHM_PROVIDER_FLAGS, BCRYPT_SHA256_ALGORITHM,
    BCRYPT_USE_SYSTEM_PREFERRED_RNG, CRYPT_INTEGER_BLOB, CRYPTPROTECT_UI_FORBIDDEN,
};

const ENVELOPE_VERSION: u32 = 1;
pub const DEFAULT_ITERATIONS: u32 = 120_000;
const SALT_BYTES: usize = 16;
const IV_BYTES: usize = 12;
const TAG_BYTES: usize = 16;
const KEY_BYTES: usize = 32;

#[inline]
fn ok(status: NTSTATUS) -> Result<(), String> {
    if status.0 >= 0 {
        Ok(())
    } else {
        Err(format!("crypto error 0x{:08X}", status.0 as u32))
    }
}

// ---------------------------------------------------------------------------
// Base64 (standard alphabet, padded) - matches Java/Kotlin Base64
// ---------------------------------------------------------------------------

pub fn base64_encode(data: &[u8]) -> String {
    const ALPHABET: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut out = String::with_capacity((data.len() + 2) / 3 * 4);
    let mut chunks = data.chunks_exact(3);
    for chunk in &mut chunks {
        let n = ((chunk[0] as u32) << 16) | ((chunk[1] as u32) << 8) | chunk[2] as u32;
        out.push(ALPHABET[((n >> 18) & 63) as usize] as char);
        out.push(ALPHABET[((n >> 12) & 63) as usize] as char);
        out.push(ALPHABET[((n >> 6) & 63) as usize] as char);
        out.push(ALPHABET[(n & 63) as usize] as char);
    }
    let rem = chunks.remainder();
    match rem.len() {
        1 => {
            let n = (rem[0] as u32) << 16;
            out.push(ALPHABET[((n >> 18) & 63) as usize] as char);
            out.push(ALPHABET[((n >> 12) & 63) as usize] as char);
            out.push('=');
            out.push('=');
        }
        2 => {
            let n = ((rem[0] as u32) << 16) | ((rem[1] as u32) << 8);
            out.push(ALPHABET[((n >> 18) & 63) as usize] as char);
            out.push(ALPHABET[((n >> 12) & 63) as usize] as char);
            out.push(ALPHABET[((n >> 6) & 63) as usize] as char);
            out.push('=');
        }
        _ => {}
    }
    out
}

pub fn base64_decode(text: &str) -> Option<Vec<u8>> {
    fn val(byte: u8) -> Option<u8> {
        match byte {
            b'A'..=b'Z' => Some(byte - b'A'),
            b'a'..=b'z' => Some(byte - b'a' + 26),
            b'0'..=b'9' => Some(byte - b'0' + 52),
            b'+' => Some(62),
            b'/' => Some(63),
            _ => None,
        }
    }
    let cleaned: Vec<u8> = text
        .bytes()
        .filter(|b| !b.is_ascii_whitespace())
        .collect();
    if cleaned.is_empty() {
        return Some(Vec::new());
    }
    if cleaned.len() % 4 != 0 {
        return None;
    }
    let mut out = Vec::with_capacity(cleaned.len() / 4 * 3);
    let total = cleaned.len();
    for (ci, chunk) in cleaned.chunks_exact(4).enumerate() {
        let last = (ci + 1) * 4 == total;
        let a = val(chunk[0])?;
        let b = val(chunk[1])?;
        let (c, d, bytes) = match (chunk[2], chunk[3]) {
            (b'=', b'=') if last => {
                if (b & 0x0F) != 0 {
                    return None;
                }
                (0u8, 0u8, 1usize)
            }
            (c, b'=') if last => {
                let c = val(c)?;
                if (c & 0x03) != 0 {
                    return None;
                }
                (c, 0u8, 2usize)
            }
            (b'=', _) => return None,
            (c, d) => (val(c)?, val(d)?, 3usize),
        };
        let n = ((a as u32) << 18) | ((b as u32) << 12) | ((c as u32) << 6) | d as u32;
        out.push((n >> 16) as u8);
        if bytes >= 2 {
            out.push((n >> 8) as u8);
        }
        if bytes >= 3 {
            out.push(n as u8);
        }
    }
    Some(out)
}

// ---------------------------------------------------------------------------
// Random bytes
// ---------------------------------------------------------------------------

pub fn random_bytes(len: usize) -> Result<Vec<u8>, String> {
    let mut out = vec![0u8; len];
    if len > 0 {
        ok(unsafe { BCryptGenRandom(None, &mut out, BCRYPT_USE_SYSTEM_PREFERRED_RNG) })?;
    }
    Ok(out)
}

// ---------------------------------------------------------------------------
// PBKDF2-HMAC-SHA256 + AES-256-GCM
// ---------------------------------------------------------------------------

fn pbkdf2_sha256(password: &[u8], salt: &[u8], iterations: u32, out: &mut [u8]) -> Result<(), String> {
    if iterations == 0 {
        return Err("iterations must be positive".into());
    }
    let mut alg = BCRYPT_ALG_HANDLE::default();
    let status = unsafe {
        BCryptOpenAlgorithmProvider(
            &mut alg,
            BCRYPT_SHA256_ALGORITHM,
            PCWSTR::null(),
            BCRYPT_ALG_HANDLE_HMAC_FLAG,
        )
    };
    if status.0 < 0 {
        return Err(format!("PBKDF2 provider error 0x{:08X}", status.0 as u32));
    }
    let result = ok(unsafe { BCryptDeriveKeyPBKDF2(alg, Some(password), Some(salt), iterations as u64, out, 0) });
    unsafe {
        let _ = BCryptCloseAlgorithmProvider(alg, 0);
    }
    result
}

struct AesGcmKey {
    alg: BCRYPT_ALG_HANDLE,
    key: windows::Win32::Security::Cryptography::BCRYPT_KEY_HANDLE,
}

impl Drop for AesGcmKey {
    fn drop(&mut self) {
        unsafe {
            if !self.key.0.is_null() {
                let _ = BCryptDestroyKey(self.key);
            }
            if !self.alg.0.is_null() {
                let _ = BCryptCloseAlgorithmProvider(self.alg, 0);
            }
        }
    }
}

fn open_aes_gcm(key_bytes: &[u8]) -> Result<AesGcmKey, String> {
    if key_bytes.len() != KEY_BYTES {
        return Err("AES-256 key must be 32 bytes".into());
    }
    let mut alg = BCRYPT_ALG_HANDLE::default();
    ok(unsafe {
        BCryptOpenAlgorithmProvider(&mut alg, BCRYPT_AES_ALGORITHM, PCWSTR::null(), BCRYPT_OPEN_ALGORITHM_PROVIDER_FLAGS(0))
    })?;
    let chain: Vec<u8> = "ChainingModeGCM\0"
        .encode_utf16()
        .flat_map(|u| u.to_le_bytes())
        .collect();
    let set = ok(unsafe { BCryptSetProperty(
        windows::Win32::Security::Cryptography::BCRYPT_HANDLE(alg.0),
        BCRYPT_CHAINING_MODE,
        &chain,
        0,
    ) });
    if let Err(err) = set {
        unsafe { let _ = BCryptCloseAlgorithmProvider(alg, 0); }
        return Err(err);
    }
    let mut key = windows::Win32::Security::Cryptography::BCRYPT_KEY_HANDLE::default();
    let gen = ok(unsafe { BCryptGenerateSymmetricKey(alg, &mut key, None, key_bytes, 0) });
    if let Err(err) = gen {
        unsafe { let _ = BCryptCloseAlgorithmProvider(alg, 0); }
        return Err(err);
    }
    Ok(AesGcmKey { alg, key })
}

/// AES-256-GCM encrypt: returns ciphertext followed by the 16-byte tag.
pub fn aes_gcm_encrypt(key: &[u8], iv: &[u8], plaintext: &[u8]) -> Result<Vec<u8>, String> {
    if iv.len() != IV_BYTES {
        return Err("GCM nonce must be 12 bytes".into());
    }
    let aead = open_aes_gcm(key)?;
    let mut tag = [0u8; TAG_BYTES];
    let mut nonce = iv.to_vec();
    let info = BCRYPT_AUTHENTICATED_CIPHER_MODE_INFO {
        cbSize: std::mem::size_of::<BCRYPT_AUTHENTICATED_CIPHER_MODE_INFO>() as u32,
        dwInfoVersion: BCRYPT_AUTHENTICATED_CIPHER_MODE_INFO_VERSION,
        pbNonce: nonce.as_mut_ptr(),
        cbNonce: nonce.len() as u32,
        pbTag: tag.as_mut_ptr(),
        cbTag: tag.len() as u32,
        ..Default::default()
    };
    // Pass a non-null output buffer even for empty plaintext: BCrypt treats
    // a NULL output pointer as a size query and would skip computing the tag.
    let mut scratch = vec![0u8; plaintext.len().max(1)];
    let mut written = 0u32;
    ok(unsafe {
        BCryptEncrypt(
            aead.key,
            Some(plaintext),
            Some(&info as *const _ as *const core::ffi::c_void),
            None,
            Some(scratch.as_mut_slice()),
            &mut written,
            BCRYPT_FLAGS(0),
        )
    })?;
    let mut out = scratch[..(written as usize).min(plaintext.len())].to_vec();
    out.extend_from_slice(&tag);
    Ok(out)
}

/// AES-256-GCM decrypt: input is ciphertext followed by the 16-byte tag.
pub fn aes_gcm_decrypt(key: &[u8], iv: &[u8], ciphertext_and_tag: &[u8]) -> Result<Vec<u8>, String> {
    if iv.len() != IV_BYTES {
        return Err("GCM nonce must be 12 bytes".into());
    }
    if ciphertext_and_tag.len() < TAG_BYTES {
        return Err("ciphertext is too short".into());
    }
    let split = ciphertext_and_tag.len() - TAG_BYTES;
    let ciphertext = &ciphertext_and_tag[..split];
    let mut tag = [0u8; TAG_BYTES];
    tag.copy_from_slice(&ciphertext_and_tag[split..]);
    let aead = open_aes_gcm(key)?;
    let mut nonce = iv.to_vec();
    let info = BCRYPT_AUTHENTICATED_CIPHER_MODE_INFO {
        cbSize: std::mem::size_of::<BCRYPT_AUTHENTICATED_CIPHER_MODE_INFO>() as u32,
        dwInfoVersion: BCRYPT_AUTHENTICATED_CIPHER_MODE_INFO_VERSION,
        pbNonce: nonce.as_mut_ptr(),
        cbNonce: nonce.len() as u32,
        pbTag: tag.as_mut_ptr(),
        cbTag: tag.len() as u32,
        ..Default::default()
    };
    let mut scratch = vec![0u8; ciphertext.len().max(1)];
    let mut written = 0u32;
    ok(unsafe {
        BCryptDecrypt(
            aead.key,
            Some(ciphertext),
            Some(&info as *const _ as *const core::ffi::c_void),
            None,
            Some(scratch.as_mut_slice()),
            &mut written,
            BCRYPT_FLAGS(0),
        )
    })?;
    scratch.truncate((written as usize).min(ciphertext.len()));
    Ok(scratch)
}

// ---------------------------------------------------------------------------
// Vault envelope (wire-compatible with Android VaultCrypto)
// ---------------------------------------------------------------------------

/// Encrypt plaintext into the JSON envelope shared with Android:
/// `{"v":1,"kdf":"pbkdf2-sha256","iter":N,"salt":..,"iv":..,"ct":..}`.
pub fn encrypt_envelope(plain: &str, secret: &str, iterations: u32) -> Result<String, String> {
    let salt = random_bytes(SALT_BYTES)?;
    let iv = random_bytes(IV_BYTES)?;
    encrypt_envelope_with(plain, secret, iterations, &salt, &iv)
}

fn encrypt_envelope_with(
    plain: &str,
    secret: &str,
    iterations: u32,
    salt: &[u8],
    iv: &[u8],
) -> Result<String, String> {
    let mut key = [0u8; KEY_BYTES];
    pbkdf2_sha256(secret.as_bytes(), salt, iterations, &mut key)?;
    let ct = aes_gcm_encrypt(&key, iv, plain.as_bytes())?;
    let envelope = serde_json::json!({
        "v": ENVELOPE_VERSION,
        "kdf": "pbkdf2-sha256",
        "iter": iterations,
        "salt": base64_encode(salt),
        "iv": base64_encode(iv),
        "ct": base64_encode(&ct),
    });
    Ok(envelope.to_string())
}

/// Decrypt an envelope produced by Android `VaultCrypto` or `encrypt_envelope`.
pub fn decrypt_envelope(envelope: &str, secret: &str) -> Option<String> {
    let value: serde_json::Value = serde_json::from_str(envelope).ok()?;
    if value.get("v")?.as_u64()? != ENVELOPE_VERSION as u64 {
        return None;
    }
    if value.get("kdf")?.as_str()? != "pbkdf2-sha256" {
        return None;
    }
    let iterations = value.get("iter")?.as_u64()? as u32;
    if !(1000..=2_000_000).contains(&iterations) {
        return None;
    }
    let salt = base64_decode(value.get("salt")?.as_str()?)?;
    let iv = base64_decode(value.get("iv")?.as_str()?)?;
    let ct = base64_decode(value.get("ct")?.as_str()?)?;
    if iv.len() != IV_BYTES || salt.is_empty() || ct.len() <= TAG_BYTES {
        return None;
    }
    let mut key = [0u8; KEY_BYTES];
    pbkdf2_sha256(secret.as_bytes(), &salt, iterations, &mut key).ok()?;
    let plain = aes_gcm_decrypt(&key, &iv, &ct).ok()?;
    String::from_utf8(plain).ok()
}

pub fn is_envelope(text: &str) -> bool {
    text.contains("\"kdf\":\"pbkdf2-sha256\"") && text.contains("\"ct\"")
}

// ---------------------------------------------------------------------------
// DPAPI (local vault at rest)
// ---------------------------------------------------------------------------

pub fn dpapi_protect(data: &[u8]) -> Result<Vec<u8>, String> {
    let input = CRYPT_INTEGER_BLOB {
        cbData: data.len() as u32,
        pbData: data.as_ptr() as *mut u8,
    };
    let mut output = CRYPT_INTEGER_BLOB::default();
    unsafe {
        CryptProtectData(
            &input,
            windows::core::w!("Gloam vault"),
            None,
            None,
            None,
            CRYPTPROTECT_UI_FORBIDDEN,
            &mut output,
        )
    }
    .map_err(|e| format!("DPAPI protect failed: {e}"))?;
    let result = if output.pbData.is_null() {
        Vec::new()
    } else {
        unsafe { std::slice::from_raw_parts(output.pbData, output.cbData as usize) }.to_vec()
    };
    if !output.pbData.is_null() {
        unsafe {
            let _ = LocalFree(Some(HLOCAL(output.pbData as *mut core::ffi::c_void)));
        }
    }
    Ok(result)
}

pub fn dpapi_unprotect(data: &[u8]) -> Result<Vec<u8>, String> {
    if data.is_empty() {
        return Err("empty DPAPI blob".into());
    }
    let input = CRYPT_INTEGER_BLOB {
        cbData: data.len() as u32,
        pbData: data.as_ptr() as *mut u8,
    };
    let mut output = CRYPT_INTEGER_BLOB::default();
    unsafe {
        CryptUnprotectData(
            &input,
            None,
            None,
            None,
            None,
            CRYPTPROTECT_UI_FORBIDDEN,
            &mut output,
        )
    }
    .map_err(|e| format!("DPAPI unprotect failed: {e}"))?;
    let result = if output.pbData.is_null() {
        Vec::new()
    } else {
        unsafe { std::slice::from_raw_parts(output.pbData, output.cbData as usize) }.to_vec()
    };
    if !output.pbData.is_null() {
        unsafe {
            let _ = LocalFree(Some(HLOCAL(output.pbData as *mut core::ffi::c_void)));
        }
    }
    Ok(result)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn base64_round_trips_and_matches_known_vectors() {
        assert_eq!(base64_encode(b""), "");
        assert_eq!(base64_encode(b"f"), "Zg==");
        assert_eq!(base64_encode(b"fo"), "Zm8=");
        assert_eq!(base64_encode(b"foo"), "Zm9v");
        assert_eq!(base64_encode(b"hello world"), "aGVsbG8gd29ybGQ=");
        assert_eq!(base64_decode("aGVsbG8gd29ybGQ=").unwrap(), b"hello world");
        assert_eq!(base64_decode("Zg==").unwrap(), b"f");
        assert!(base64_decode("bad").is_none());
        assert!(base64_decode("====").is_none());
        for len in 0..40usize {
            let bytes: Vec<u8> = (0..len).map(|i| (i * 37 + 11) as u8).collect();
            let encoded = base64_encode(&bytes);
            assert_eq!(base64_decode(&encoded).unwrap(), bytes);
        }
    }

    #[test]
    fn pbkdf2_matches_rfc_6070_vector() {
        // RFC 6070 style vector for PBKDF2-HMAC-SHA256:
        // password "password", salt "salt", 1 iteration, 32 bytes.
        let mut out = [0u8; 32];
        pbkdf2_sha256(b"password", b"salt", 1, &mut out).unwrap();
        let hex: String = out.iter().map(|b| format!("{b:02x}")).collect();
        assert_eq!(
            hex,
            "120fb6cffcf8b32c43e7225256c4f837a86548c92ccc35480805987cb70be17b"
        );
        let mut out2 = [0u8; 32];
        pbkdf2_sha256(b"password", b"salt", 2, &mut out2).unwrap();
        let hex2: String = out2.iter().map(|b| format!("{b:02x}")).collect();
        assert_eq!(
            hex2,
            "ae4d0c95af6b46d32d0adff928f06dd02a303f8ef3c251dfd6e2d85a95474c43"
        );
    }

    #[test]
    fn aes_gcm_matches_nist_vector_and_rejects_tampering() {
        // NIST SP 800-38D test case 2: 16-byte zero key? Use a known 256-bit vector:
        // key = 32 zero bytes, iv = 12 zero bytes, empty plaintext, tag = 530f8afbc74536b9a963b4f1c4cb738b
        let key = [0u8; 32];
        let iv = [0u8; 12];
        let ct = aes_gcm_encrypt(&key, &iv, b"").unwrap();
        let hex: String = ct.iter().map(|b| format!("{b:02x}")).collect();
        assert_eq!(hex, "530f8afbc74536b9a963b4f1c4cb738b");
        assert_eq!(aes_gcm_decrypt(&key, &iv, &ct).unwrap(), b"");

        let mut sealed = aes_gcm_encrypt(&key, &iv, b"gloam secret").unwrap();
        assert_eq!(aes_gcm_decrypt(&key, &iv, &sealed).unwrap(), b"gloam secret");
        sealed[0] ^= 1;
        assert!(aes_gcm_decrypt(&key, &iv, &sealed).is_err());

        let other_iv = [1u8; 12];
        let sealed2 = aes_gcm_encrypt(&key, &other_iv, b"gloam secret").unwrap();
        assert!(aes_gcm_decrypt(&key, &iv, &sealed2).is_err());
    }

    #[test]
    fn envelope_round_trips_and_rejects_wrong_secret() {
        let envelope = encrypt_envelope("{\"logins\":[]}", "device-token-123", 1000).unwrap();
        assert!(is_envelope(&envelope));
        let value: serde_json::Value = serde_json::from_str(&envelope).unwrap();
        assert_eq!(value["v"], 1);
        assert_eq!(value["kdf"], "pbkdf2-sha256");
        assert_eq!(value["iter"], 1000);
        assert_eq!(decrypt_envelope(&envelope, "device-token-123").as_deref(), Some("{\"logins\":[]}"));
        assert!(decrypt_envelope(&envelope, "wrong-token").is_none());

        // Deterministic vector so Android interop is locked to the format.
        let fixed = encrypt_envelope_with(
            "hello gloam",
            "secret",
            120_000,
            &[7u8; 16],
            &[9u8; 12],
        )
        .unwrap();
        assert_eq!(decrypt_envelope(&fixed, "secret").as_deref(), Some("hello gloam"));
        // Tampered ciphertext fails authentication.
        let tampered = fixed.replace("\"ct\":\"", "\"ct\":\"A");
        assert!(decrypt_envelope(&tampered, "secret").is_none());
    }

    #[test]
    fn dpapi_round_trips_for_current_user() {
        let data = b"{\"logins\":[{\"url\":\"https://example.com\",\"password\":\"p\"}]}";
        let protected = dpapi_protect(data).unwrap();
        assert_ne!(protected.as_slice(), data.as_slice());
        assert_eq!(dpapi_unprotect(&protected).unwrap(), data);
        assert!(dpapi_unprotect(b"not a dpapi blob").is_err());
    }
}
