"""Render the Play Store graphics from src/*.html with headless Chrome.

Usage: python render.py            (everything)
       python render.py screens    (only the phone screenshots)

Drop real screenshots into shots/<id>.png (e.g. shots/01-chats.png) and re-run;
slides without one show a placeholder field.
"""
import os
import subprocess
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
SRC = HERE / "src"
OUT = HERE / "out"

CHROME_CANDIDATES = [
    r"C:\Program Files\Google\Chrome\Application\chrome.exe",
    r"C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe",
]

SLIDES = [
    "01-chats", "02-thread", "03-groups", "04-calls",
    "05-games", "06-media", "07-search", "08-style",
]


def chrome() -> str:
    for c in CHROME_CANDIDATES:
        if os.path.exists(c):
            return c
    sys.exit("Chrome or Edge not found")


def render(page: str, query: str, size: tuple[int, int], out: Path) -> None:
    out.parent.mkdir(parents=True, exist_ok=True)
    url = (SRC / page).as_uri() + (f"?{query}" if query else "")
    subprocess.run(
        [
            chrome(),
            "--headless=new",
            "--disable-gpu",
            "--hide-scrollbars",
            "--allow-file-access-from-files",
            "--force-device-scale-factor=1",
            "--virtual-time-budget=3000",
            f"--user-data-dir={HERE / '.chrome-profile'}",
            f"--window-size={size[0]},{size[1]}",
            f"--screenshot={out}",
            url,
        ],
        check=True,
        capture_output=True,
    )
    print("wrote", out.relative_to(HERE))


def main() -> None:
    only = sys.argv[1] if len(sys.argv) > 1 else "all"
    if only in ("all", "icon"):
        render("icon.html", "", (512, 512), OUT / "icon-512.png")
    if only in ("all", "feature"):
        render("feature.html", "", (1024, 500), OUT / "feature-graphic.png")
    if only in ("all", "screens"):
        for sid in SLIDES:
            render("screenshot.html", f"id={sid}", (1080, 1920), OUT / "screenshots" / f"{sid}.png")


if __name__ == "__main__":
    main()
