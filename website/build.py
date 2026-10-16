#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 Brandon Cary
# SPDX-License-Identifier: GPL-3.0-or-later
"""Builds the static website into website/public/.

    python3 website/build.py [--site https://your.domain/] [--artifact OUTDIR]

Pages are written from src/*.html (each starts with a JSON front-matter comment) inside one
shared header and footer, with canonical URLs, Open Graph tags, a sitemap and robots.txt.
--artifact also writes a copy laid out for publishing as a claude.ai artifact (the home page
without its own <html>/<head> wrapper).
"""
import argparse
import datetime as dt
import json
import pathlib
import re
import shutil

HERE = pathlib.Path(__file__).resolve().parent
SRC = HERE / "src"
OUT = HERE / "public"
DEFAULT_SITE = "https://bcary1981.github.io/opensurvey-collector/"
UPDATED = "2026-10-15"
FONTS = (
    "https://fonts.googleapis.com/css2?family=Barlow:wght@400;500;600&"
    "family=IBM+Plex+Mono:wght@400;500;600&family=Saira:wght@600;650;700;800&display=swap"
)

HEADER = """<a class="skip" href="#main">Skip to content</a>
<header class="site-header">
  <div class="wrap">
    <a class="logo" href="./" aria-label="OpenSurvey Collector home">
      <img class="on-light" src="assets/logo-light.png" alt="OpenSurvey" width="206" height="22">
      <img class="on-dark" src="assets/logo-dark.png" alt="OpenSurvey" width="206" height="22">
    </a>
    <nav class="site-nav" aria-label="Main">
      <a class="opt" href="./#features">Features</a>
      <a class="opt" href="./#receivers">Receivers</a>
      <a class="opt" href="./#compare">Compare</a>
      <a class="opt" href="./#faq">FAQ</a>
      <a class="btn small" href="./#get">Get the app</a>
    </nav>
  </div>
</header>"""

FOOTER = """<footer class="site-footer">
  <div class="wrap">
    <div>
      <a class="logo" href="./" aria-label="OpenSurvey Collector home">
        <img class="on-light" src="assets/logo-light.png" alt="OpenSurvey" width="206" height="22" loading="lazy">
        <img class="on-dark" src="assets/logo-dark.png" alt="OpenSurvey" width="206" height="22" loading="lazy">
      </a>
      <p style="margin-top:12px;max-width:42ch">OpenSurvey Collector is a free, open-source GNSS RTK data collector for Android, built for land surveying, GIS field data collection and pipeline as-builts.</p>
    </div>
    <div>
      <h3>Product</h3>
      <ul>
        <li><a href="./#features">Features</a></li>
        <li><a href="./#receivers">Supported receivers</a></li>
        <li><a href="./#pipe-ledger">Pipe Ledger</a></li>
        <li><a href="./#get">Download</a></li>
        <li><a data-source href="https://github.com/bcary1981/opensurvey-collector" rel="noopener">Source code</a></li>
      </ul>
    </div>
    <div>
      <h3>Legal</h3>
      <ul>
        <li><a href="terms.html">Terms of Use</a></li>
        <li><a href="privacy.html">Privacy Policy</a></li>
        <li><a href="licenses.html">Licenses</a></li>
        <li><a href="trademarks.html">Trademarks &amp; attributions</a></li>
      </ul>
    </div>
    <div class="legal">
      <p>&copy; <span id="year">2026</span> Brandon Cary. The app is licensed under GPL-3.0-or-later; its survey libraries under Apache-2.0.</p>
      <p>Trimble, Leica, Topcon, Sokkia, Emlid and other names are trademarks of their respective owners, used only to describe compatibility. OpenSurvey is not affiliated with or endorsed by them.</p>
    </div>
  </div>
</footer>"""


def faq_jsonld(body):
    """FAQPage structured data from the page's own <details> questions, so the two never differ."""
    items = []
    for q, a in re.findall(r"<summary>(.*?)</summary>\s*<div class=\"a\">(.*?)</div>", body, re.S):
        text = re.sub(r"\s+", " ", re.sub(r"<[^>]+>", " ", a)).strip()
        items.append({"@type": "Question", "name": q.strip(), "acceptedAnswer": {"@type": "Answer", "text": text}})
    return {"@context": "https://schema.org", "@type": "FAQPage", "mainEntity": items}


def head(meta, site, path):
    url = site + ("" if path == "index.html" else path)
    title = meta["title"]
    desc = meta["description"]
    ld = "".join(
        f'\n<script type="application/ld+json">{json.dumps(x, ensure_ascii=False)}</script>'
        for x in meta.get("jsonld", [])
    ).replace("{{SITE}}", site)
    robots = meta.get("robots", "index, follow, max-image-preview:large")
    # The 404 page is served at whatever path was missing, so its links resolve from the site root.
    base = f'<base href="{site}">\n' if path == "404.html" else ""
    return f"""{base}<title>{title}</title>
<meta name="description" content="{desc}">
<meta name="robots" content="{robots}">
<link rel="canonical" href="{url}">
<meta name="theme-color" content="#14202b">
<meta name="claude:viewport-fit-sides" content="cover">
<meta property="og:type" content="{meta.get('og_type', 'website')}">
<meta property="og:site_name" content="OpenSurvey Collector">
<meta property="og:title" content="{meta.get('og_title', title)}">
<meta property="og:description" content="{desc}">
<meta property="og:url" content="{url}">
<meta property="og:image" content="{site}assets/og-image.png">
<meta property="og:image:width" content="1200">
<meta property="og:image:height" content="630">
<meta property="og:image:alt" content="OpenSurvey: free, open-source GNSS RTK data collector">
<meta name="twitter:card" content="summary_large_image">
<link rel="icon" href="assets/favicon.svg" type="image/svg+xml">
<link rel="preconnect" href="https://fonts.googleapis.com">
<link rel="preconnect" href="https://fonts.gstatic.com" crossorigin>
<link rel="stylesheet" href="{FONTS}">
<link rel="stylesheet" href="site.css">{ld}"""


CONTACT = '<a href="https://github.com/bcary1981/opensurvey-collector/issues" rel="noopener">open an issue on the project\'s GitHub page</a>'


def page(meta, body, site, path, wrapped=True):
    body = body.replace("{{CONTACT}}", CONTACT)
    inner = f"{head(meta, site, path)}\n{HEADER}\n<main id=\"main\">\n{body.strip()}\n</main>\n{FOOTER}\n<script src=\"site.js\" defer></script>\n"
    if not wrapped:
        return inner
    h, rest = inner.split(HEADER, 1)
    return (
        '<!doctype html>\n<html lang="en">\n<head>\n<meta charset="utf-8">\n'
        '<meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">\n'
        f"{h.strip()}\n</head>\n<body>\n{HEADER}{rest}</body>\n</html>\n"
    )


def read(src):
    text = src.read_text(encoding="utf-8")
    m = re.match(r"\s*<!--\s*(\{.*?\})\s*-->\s*", text, re.S)
    if not m:
        raise SystemExit(f"{src.name}: missing front matter")
    return json.loads(m.group(1)), text[m.end():]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--site", default=DEFAULT_SITE)
    ap.add_argument("--artifact")
    ap.add_argument("--contact", default="bcary1981@gmail.com", help="email address for legal and privacy contact")
    a = ap.parse_args()
    site = a.site if a.site.endswith("/") else a.site + "/"
    global CONTACT
    if a.contact:
        CONTACT = f'email <a href="mailto:{a.contact}">{a.contact}</a>'

    if OUT.exists():
        shutil.rmtree(OUT)
    (OUT / "assets").mkdir(parents=True)
    for f in (HERE / "assets").iterdir():
        shutil.copy(f, OUT / "assets" / f.name)
    shutil.copy(HERE / "site.css", OUT / "site.css")
    shutil.copy(HERE / "site.js", OUT / "site.js")

    pages = sorted(SRC.glob("*.html"), key=lambda p: (p.name != "index.html", p.name))
    built = []
    for src in pages:
        meta, body = read(src)
        if meta.get("faq"):
            meta.setdefault("jsonld", []).append(faq_jsonld(body))
        (OUT / src.name).write_text(page(meta, body, site, src.name), encoding="utf-8")
        built.append((src.name, meta))

    urls = "".join(
        f"  <url><loc>{site}{'' if n == 'index.html' else n}</loc><lastmod>{UPDATED}</lastmod>"
        f"<priority>{'1.0' if n == 'index.html' else '0.3'}</priority></url>\n"
        for n, m in built
        if "noindex" not in m.get("robots", "")
    )
    (OUT / "sitemap.xml").write_text(
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        '<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">\n' + urls + "</urlset>\n",
        encoding="utf-8",
    )
    (OUT / "robots.txt").write_text(f"User-agent: *\nAllow: /\n\nSitemap: {site}sitemap.xml\n", encoding="utf-8")

    if a.artifact:
        art = pathlib.Path(a.artifact)
        if art.exists():
            shutil.rmtree(art)
        shutil.copytree(OUT, art)
        meta, body = read(SRC / "index.html")
        if meta.get("faq"):
            meta.setdefault("jsonld", []).append(faq_jsonld(body))
        meta["title"] = "OpenSurvey Collector"  # the artifact gallery shows the page's name, not its search title
        (art / "index.html").write_text(page(meta, body, site, "index.html", wrapped=False), encoding="utf-8")
    print(f"Built {len(built)} pages into {OUT} for {site} ({dt.date.today()})")


if __name__ == "__main__":
    main()
