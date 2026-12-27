"""Render the Play Store graphics from src/*.html with headless Chrome.

Usage: python render.py            (everything)
       python render.py screens    (only the phone screenshots)
       python render.py readme     (the README's images, into ../docs/readme; needs Pillow)

Drop real screenshots into shots/<id>.png (e.g. shots/01-chats.png) and re-run;
slides without one show a placeholder field.
"""
import os
import subprocess
import sys
import tempfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
SRC = HERE / "src"
OUT = HERE / "out"
README_OUT = HERE.parent / "docs" / "readme"

CHROME_CANDIDATES = [
    r"C:\Program Files\Google\Chrome\Application\chrome.exe",
    r"C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe",
]

SLIDES = [
    "01-chats", "02-thread", "03-groups", "04-calls",
    "06-media", "07-search", "08-style",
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
            "--default-background-color=00000000",
            "--virtual-time-budget=3000",
            f"--user-data-dir={HERE / '.chrome-profile'}",
            f"--window-size={size[0]},{size[1]}",
            f"--screenshot={out}",
            url,
        ],
        check=True,
        capture_output=True,
    )
    print("wrote", out)


def render_readme() -> None:
    """The logo, download button, framed phones and the animated tour."""
    from PIL import Image

    render("readme.html", "kind=logo", (900, 220), README_OUT / "logo.png")
    render("readme.html", "kind=download", (640, 160), README_OUT / "download.png")

    slides = []
    with tempfile.TemporaryDirectory() as tmp:
        for sid in SLIDES:
            png = Path(tmp) / f"{sid}.png"
            render("readme.html", f"kind=phone&id={sid}", (540, 1052), png)
            Image.open(png).save(README_OUT / f"{sid}.webp", quality=88, method=6)
            render("readme.html", f"kind=tour&id={sid}", (1280, 720), png)
            slides.append(Image.open(png).convert("RGBA").resize((1024, 576), Image.LANCZOS))

    # Hold each slide, then crossfade into the next; the last fades back into the first.
    steps = 6
    frames, durations = [], []
    for i, slide in enumerate(slides):
        after = slides[(i + 1) % len(slides)]
        frames.append(slide)
        durations.append(2400)
        for step in range(1, steps):
            frames.append(Image.blend(slide, after, step / steps))
            durations.append(50)
    tour = README_OUT / "tour.webp"
    frames[0].save(
        tour, save_all=True, append_images=frames[1:], duration=durations, loop=0, quality=80, method=2,
    )
    print("wrote", tour.relative_to(HERE.parent))


def main() -> None:
    only = sys.argv[1] if len(sys.argv) > 1 else "all"
    if only in ("all", "icon"):
        render("icon.html", "", (512, 512), OUT / "icon-512.png")
    if only in ("all", "feature"):
        render("feature.html", "", (1024, 500), OUT / "feature-graphic.png")
    if only in ("all", "screens"):
        for sid in SLIDES:
            render("screenshot.html", f"id={sid}", (1080, 1920), OUT / "screenshots" / f"{sid}.png")
    if only in ("all", "readme"):
        render_readme()


if __name__ == "__main__":
    main()
