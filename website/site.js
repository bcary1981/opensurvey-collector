// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

// ---- Site settings: change these when the site goes live ----------------------------------
const SITE = {
  // Where sign-ups are sent. "signup.php" is the handler in website/server/ for PHP hosting
  // (GoDaddy and other cPanel hosts). Alternatives: the Google Apps Script web app URL from
  // website/forms/README.md, any service that accepts a form POST, or "" on Netlify.
  formEndpoint: "signup.php",
  // Where the Android build is downloaded from after sign-up: the APK of the latest release.
  downloadUrl: "https://github.com/bcary1981/opensurvey-collector/releases/latest/download/OpenSurvey-Collector.apk",
  sourceUrl: "https://github.com/bcary1981/opensurvey-collector",
};
// ---------------------------------------------------------------------------------------------

(function () {
  // Contour lines behind the hero: a smooth synthetic terrain traced with marching squares.
  const canvas = document.querySelector(".hero canvas");
  if (canvas && canvas.getContext) {
    const hills = [
      [0.78, 0.62, 0.24, 1.0], [0.62, 0.18, 0.18, 0.55], [0.95, 0.15, 0.2, 0.6],
      [0.35, 0.95, 0.3, 0.7], [0.12, 0.3, 0.22, -0.45], [0.5, 0.55, 0.12, -0.35],
    ];
    const height = (x, y) => {
      let h = 0.25 * Math.sin(x * 3.1 + y * 1.7) * 0.4;
      for (const [cx, cy, r, a] of hills) {
        const d2 = (x - cx) ** 2 + (y - cy) ** 2;
        h += a * Math.exp(-d2 / (2 * r * r));
      }
      return h;
    };
    const draw = () => {
      const rect = canvas.getBoundingClientRect();
      if (!rect.width || !rect.height) return;
      const dpr = Math.min(window.devicePixelRatio || 1, 2);
      canvas.width = Math.round(rect.width * dpr);
      canvas.height = Math.round(rect.height * dpr);
      const ctx = canvas.getContext("2d");
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
      const css = getComputedStyle(document.documentElement);
      const minor = css.getPropertyValue("--contour").trim() || "rgba(11,95,197,.13)";
      const major = css.getPropertyValue("--contour-index").trim() || "rgba(11,95,197,.24)";
      const W = rect.width, H = rect.height, step = 9;
      const nx = Math.ceil(W / step) + 1, ny = Math.ceil(H / step) + 1;
      const scale = Math.max(W, H);
      const g = new Float32Array(nx * ny);
      for (let j = 0; j < ny; j++) for (let i = 0; i < nx; i++) g[j * nx + i] = height((i * step) / scale, (j * step) / scale);
      const levels = 34;
      for (let k = 1; k < levels; k++) {
        const v = -0.5 + (k / levels) * 1.6;
        ctx.beginPath();
        for (let j = 0; j < ny - 1; j++) {
          for (let i = 0; i < nx - 1; i++) {
            const a = g[j * nx + i], b = g[j * nx + i + 1], c = g[(j + 1) * nx + i + 1], d = g[(j + 1) * nx + i];
            const x = i * step, y = j * step;
            const pts = [];
            if ((a < v) !== (b < v)) pts.push([x + ((v - a) / (b - a)) * step, y]);
            if ((b < v) !== (c < v)) pts.push([x + step, y + ((v - b) / (c - b)) * step]);
            if ((d < v) !== (c < v)) pts.push([x + ((v - d) / (c - d)) * step, y + step]);
            if ((a < v) !== (d < v)) pts.push([x, y + ((v - a) / (d - a)) * step]);
            if (pts.length >= 2) { ctx.moveTo(pts[0][0], pts[0][1]); ctx.lineTo(pts[1][0], pts[1][1]); }
            if (pts.length === 4) { ctx.moveTo(pts[2][0], pts[2][1]); ctx.lineTo(pts[3][0], pts[3][1]); }
          }
        }
        const index = k % 5 === 0;
        ctx.strokeStyle = index ? major : minor;
        ctx.lineWidth = index ? 1.4 : 0.9;
        ctx.stroke();
      }
    };
    draw();
    let t;
    window.addEventListener("resize", () => { clearTimeout(t); t = setTimeout(draw, 150); });
    try { matchMedia("(prefers-color-scheme: dark)").addEventListener("change", draw); } catch (_) {}
    new MutationObserver(draw).observe(document.documentElement, { attributes: true, attributeFilter: ["data-theme"] });
  }

  // Lead form: validate, send, then show the download.
  const form = document.getElementById("lead-form");
  if (form) {
    const done = document.getElementById("lead-done");
    const err = document.getElementById("lead-error");
    const note = document.getElementById("lead-note");
    document.querySelectorAll("[data-download]").forEach((a) => (a.href = SITE.downloadUrl));
    document.querySelectorAll("[data-source]").forEach((a) => (a.href = SITE.sourceUrl));

    form.addEventListener("submit", async (e) => {
      e.preventDefault();
      err.hidden = true;
      if (!form.checkValidity()) {
        form.reportValidity();
        return;
      }
      const data = new FormData(form);
      if (data.get("company_website")) return; // honeypot: bots fill hidden fields
      data.set("submitted_at", new Date().toISOString());
      data.set("page", location.href.split("#")[0]);
      const button = form.querySelector("button[type=submit]");
      button.disabled = true;
      button.textContent = "Sending…";
      let saved = false;
      try {
        const body = new URLSearchParams(data).toString();
        const url = SITE.formEndpoint || "/";
        if (url.startsWith("https://script.google.com/")) {
          // Apps Script answers through a redirect the browser won't let the page read;
          // a request that goes out without a network error has reached the sheet.
          await fetch(url, { method: "POST", mode: "no-cors", headers: { "Content-Type": "application/x-www-form-urlencoded" }, body });
          saved = true;
        } else {
          const res = await fetch(url, {
            method: "POST",
            headers: { "Content-Type": "application/x-www-form-urlencoded", Accept: "application/json" },
            body,
          });
          saved = res.ok;
        }
      } catch (_) {
        saved = false;
      }
      button.disabled = false;
      button.textContent = "Get the download";
      // Never hold the download hostage to the mailing list: show it either way.
      form.hidden = true;
      done.hidden = false;
      note.hidden = saved;
      done.querySelector("h2, .ok")?.focus?.();
    });
  }

  const y = document.getElementById("year");
  if (y) y.textContent = String(new Date().getFullYear());
})();
