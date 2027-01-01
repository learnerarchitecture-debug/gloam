# Gloam Windows code signing

**Gloam — The quiet browser. Built for architecture.**
**Developed by Ayush Gupta** · © 2026 Ayush Gupta

`Gloam.exe`, `GloamSetup-1.4.2.exe` and the generated uninstaller are signed
with the **Gloam Code Signing** certificate.

| Field | Value |
|---|---|
| Subject | `CN=Gloam Code Signing, O=Ayush Gupta, C=IN` |
| Thumbprint (SHA-1) | `142CE0B601B147BE22404E4A30DA667C424270B7` |
| Validity | 29 Dec 2026 – 29 Dec 2029 (3 years) |
| Key | RSA 3072-bit, SHA-256 signatures (`signtool /fd SHA256`) |
| Type | **Self-signed** code-signing certificate (not a public CA) |
| Public certificate | [`gloam-codesign.cer`](gloam-codesign.cer) (DER) |

The private key is kept only in the local `Cert:\CurrentUser\My` store on the
build machine and in a password-protected PFX backup under
`%LOCALAPPDATA%\GloamSigning\` (never committed to this repository).

## What this means

- **On this PC** the certificate is imported into `CurrentUser\Root` and
  `CurrentUser\TrustedPublisher`, so `Get-AuthenticodeSignature` and
  `signtool verify /pa` report `Valid`.
- **On another PC**, the signature validates only after the public `.cer` is
  imported into the user's trusted stores. Without that, Windows reports an
  untrusted root and SmartScreen may warn.
- **SmartScreen reputation** is not granted by a self-signed certificate.
  Microsoft SmartScreen only builds reputation for certificates from a
  recognised public CA (ideally EV). Expect "Unknown publisher" warnings on
  other PCs until a CA-issued certificate is provided. The app and installer
  report this honestly.

## Trust the certificate on another PC (optional)

```powershell
# Current user only, no admin required:
certutil -user -addstore Root apps\windows\signing\gloam-codesign.cer
certutil -user -addstore TrustedPublisher apps\windows\signing\gloam-codesign.cer
Get-AuthenticodeSignature .\GloamSetup-1.4.2.exe
```

## Using a CA-issued certificate instead

Pass a certificate (with private key) installed in `Cert:\CurrentUser\My` by
thumbprint; the build script signs `Gloam.exe`, Setup and the uninstaller with
it and leaves the script unchanged:

```powershell
.\apps\windows\build-installer.ps1 -CertThumbprint <THUMBPRINT>
```

Or set `GLOAM_SIGN_THUMBPRINT` in the environment. Pass `-SkipSign` for a
plain unsigned build.

## How the build signs

`apps/windows/build-installer.ps1`:

1. Finds `signtool.exe` (Windows SDK) and a code-signing certificate in
   `Cert:\CurrentUser\My` matching the Gloam subject (or `-CertThumbprint`).
   If none exists it creates a self-signed code-signing certificate valid for
   3 years and exports the public `.cer` and a password-protected `.pfx`
   backup to `%LOCALAPPDATA%\GloamSigning\`.
2. Signs `target\release\Gloam.exe` with SHA-256.
3. Defines Inno Setup's `gloam` Sign Tool on the ISCC command line
   (`-sgloam=...`) and passes `/DSignToolName=gloam`, so Inno Setup signs both
   `GloamSetup-1.4.2.exe` and `unins000.exe`.
4. Prints the Authenticode status of the executable and installer.
