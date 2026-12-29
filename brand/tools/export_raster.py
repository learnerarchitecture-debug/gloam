"""Export Gloam raster brand assets (PNG sizes + Windows .ico) from the icon master.

The 1024px master is rendered from `logo/gloam-icon.svg` with Edge headless:

    msedge --headless=new --disable-gpu --hide-scrollbars ^
      --default-background-color=00000000 --force-device-scale-factor=2 ^
      --window-size=512,512 --screenshot=logo/exports/gloam-icon-1024.png ^
      file:///.../logo/gloam-icon.svg

Then run:

    python brand/tools/export_raster.py

Developed by Ayush Gupta · © 2026 Ayush Gupta
"""

from __future__ import annotations

from pathlib import Path

from PIL import Image

ROOT = Path(__file__).resolve().parents[1]
EXPORTS = ROOT / "logo" / "exports"
MASTER = EXPORTS / "gloam-icon-1024.png"

PNG_SIZES = (16, 20, 24, 32, 40, 48, 64, 128, 256, 512)
ICO_SIZES = (
    (16, 16),
    (20, 20),
    (24, 24),
    (32, 32),
    (40, 40),
    (48, 48),
    (64, 64),
    (128, 128),
    (256, 256),
)


def main() -> None:
    if not MASTER.exists():
        raise SystemExit(
            f"Missing master {MASTER}. Render gloam-icon.svg at 1024px first (see module docstring)."
        )
    master = Image.open(MASTER).convert("RGBA")
    if master.size != (1024, 1024):
        raise SystemExit(f"Master must be 1024x1024, got {master.size}")

    for size in PNG_SIZES:
        out = EXPORTS / f"gloam-icon-{size}.png"
        master.resize((size, size), Image.LANCZOS).save(out, optimize=True)
        print(f"wrote {out.name}")

    ico = EXPORTS / "gloam.ico"
    master.resize((256, 256), Image.LANCZOS).save(ico, format="ICO", sizes=list(ICO_SIZES))
    with Image.open(ico) as check:
        sizes = sorted(check.info.get("sizes", []))
    print(f"wrote {ico.name} ({len(sizes)} sizes: {sizes})")


if __name__ == "__main__":
    main()
