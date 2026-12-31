(function () {
  "use strict";

  const I18N = window.__I18N__ || {};
  function t(key, vars) {
    let s = I18N[key] || key;
    if (vars) {
      for (const k of Object.keys(vars)) {
        s = s.replace(new RegExp("\\{" + k + "\\}", "g"), String(vars[k]));
      }
    }
    return s;
  }

  let pollTimer = null;
  let activeCid = null;
  let pollInFlight = false;
  let authGen = 0;

 function initSky() {
    const canvas = document.getElementById("skyCanvas");
    if (!canvas) return;
    const ctx = canvas.getContext("2d");
    if (!ctx) return;

    let w = 0, h = 0;
    function resize() {
      w = canvas.width = window.innerWidth;
      h = canvas.height = window.innerHeight;
    }
    resize();
    window.addEventListener("resize", resize);

    const stars = Array.from({ length: 220 }, () => ({
      x: Math.random(),
      y: Math.random(),
      r: Math.random() * 1.6 + 0.4,
      alpha: Math.random() * 0.6 + 0.3,
      speed: Math.random() * 0.02 + 0.008,
      phase: Math.random() * Math.PI * 2
    }));

    const meteors = [];
    let meteorTimer = 0;

    const clouds = Array.from({ length: 10 }, (_, i) => ({
      x: (i / 10) * (window.innerWidth || 1200) + Math.random() * 120,
      y: Math.random() * 0.65 + 0.06,
      scale: Math.random() * 0.7 + 0.6,
      speed: Math.random() * 0.25 + 0.12,
      alpha: Math.random() * 0.28 + 0.42
    }));

    function drawCloud(x, y, s, a) {
      ctx.save();
      ctx.translate(x, y);
      ctx.scale(s, s);
      ctx.fillStyle = "rgba(255, 255, 255, " + a + ")";
      ctx.beginPath();
      ctx.arc(0, 0, 28, 0, Math.PI * 2);
      ctx.arc(26, -10, 34, 0, Math.PI * 2);
      ctx.arc(60, -4, 30, 0, Math.PI * 2);
      ctx.arc(84, 6, 22, 0, Math.PI * 2);
      ctx.arc(-24, 8, 22, 0, Math.PI * 2);
      ctx.fill();
      ctx.restore();
    }

    function frame() {
      ctx.clearRect(0, 0, w, h);
      const isDark = document.documentElement.getAttribute("data-theme") === "dark" ||
        document.body.classList.contains("dark");

      if (isDark) {
        for (const s of stars) {
          s.phase += s.speed;
          const a = Math.max(0.1, Math.min(1, s.alpha + Math.sin(s.phase) * 0.35));
          ctx.fillStyle = "rgba(255, 255, 255, " + a.toFixed(3) + ")";
          ctx.beginPath();
          ctx.arc(s.x * w, s.y * h, s.r, 0, Math.PI * 2);
          ctx.fill();
        }

        meteorTimer++;
        if (meteorTimer > 140 && Math.random() < 0.03) {
          meteorTimer = 0;
          meteors.push({
            x: Math.random() * w * 0.8,
            y: Math.random() * h * 0.35,
            vx: 8 + Math.random() * 5,
            vy: 4 + Math.random() * 3,
            len: 70 + Math.random() * 50,
            life: 1
          });
        }

        for (let i = meteors.length - 1; i >= 0; i--) {
          const m = meteors[i];
          const grad = ctx.createLinearGradient(m.x, m.y, m.x - m.vx * (m.len / 10), m.y - m.vy * (m.len / 10));
          grad.addColorStop(0, "rgba(255, 255, 255, " + m.life.toFixed(3) + ")");
          grad.addColorStop(1, "rgba(255, 255, 255, 0)");
          ctx.strokeStyle = grad;
          ctx.lineWidth = 2;
          ctx.beginPath();
          ctx.moveTo(m.x, m.y);
          ctx.lineTo(m.x - m.vx * (m.len / 10), m.y - m.vy * (m.len / 10));
          ctx.stroke();
          m.x += m.vx;
          m.y += m.vy;
          m.life -= 0.025;
          if (m.life <= 0) meteors.splice(i, 1);
        }
      } else {
        for (const c of clouds) {
          c.x += c.speed;
          if (c.x - 120 > w) c.x = -140;
          drawCloud(c.x, c.y * h, c.scale, c.alpha);
        }
      }

      scheduleNext();
    }

    const reduceMq = window.matchMedia ? window.matchMedia("(prefers-reduced-motion: reduce)") : null;
    let timerId = 0;
    let rafId = 0;
    function scheduleNext() {
      if (document.hidden || (reduceMq && reduceMq.matches)) return;
      timerId = setTimeout(() => {
        timerId = 0;
        if (!document.hidden) rafId = requestAnimationFrame(frame);
      }, 42);
    }
    document.addEventListener("visibilitychange", () => {
      if (document.hidden) {
        if (timerId) { clearTimeout(timerId); timerId = 0; }
        if (rafId) { cancelAnimationFrame(rafId); rafId = 0; }
      } else if (!timerId && !rafId && !(reduceMq && reduceMq.matches)) {
        rafId = requestAnimationFrame(frame);
      }
    });

    rafId = requestAnimationFrame(frame);
 }

  function setStatus(msg, isError) {
    const box = document.getElementById("status-area");
    box.style.display = msg ? "block" : "none";
    box.className = "status-box" + (isError ? " error" : "");
    box.textContent = msg || "";
  }

  function stopPolling() {
    authGen++;
    pollInFlight = false;
    if (pollTimer) {
      clearInterval(pollTimer);
      pollTimer = null;
    }
  }

  async function startAuth(mode) {
    stopPolling();
    const myGen = authGen;
    const codeEl = document.getElementById("code-display");
    codeEl.style.display = "none";
    setStatus(mode === "biometric" ? t("web_bio_waiting") : "...", false);

    try {
      const doStartFetch = () => fetch("/auth/start", {
        method: "POST",
        headers: { "Content-Type": "application/json", "X-AirShare-Req": "1" },
        body: JSON.stringify({ mode, action: "login" })
      });
      let r;
      try {
        r = await doStartFetch();
      } catch (_) {
        await new Promise((res) => setTimeout(res, 350));
        r = await doStartFetch();
      }
      if (myGen !== authGen) return;
      const data = await r.json().catch(() => null);
      if (myGen !== authGen) return;
      if (!r.ok) {
        const msg = (r.status === 429 && data && data.retry_after)
          ? t("web_rate_limit", { sec: data.retry_after })
          : ((data && data.error) || ("HTTP " + r.status));
        setStatus(msg, true);
        return;
      }
      if (!data || !data.cid) {
        setStatus("Error", true);
        return;
      }
      activeCid = data.cid;
      const myCid = activeCid;
      const effectiveMode = data.mode || mode;
      if (data.target) {
            codeEl.textContent = data.target;
            codeEl.style.display = "block";
        }
    if (effectiveMode === "pairs" && data.target) {
      setStatus(t("web_pairs_waiting", { code: data.target }), false);
    } else {
      const hint = t("web_bio_code_hint");
      setStatus(t("web_bio_waiting") + (data.target && hint && hint !== "web_bio_code_hint" ? " " + hint : ""), false);
    }

      pollTimer = setInterval(async () => {
        if (!activeCid || myGen !== authGen || pollInFlight) return;
        pollInFlight = true;
        try {
          const sr = await fetch("/auth/status?cid=" + encodeURIComponent(myCid));
          const sd = await sr.json().catch(() => null);
          if (myGen !== authGen || activeCid !== myCid) return;
          if (sr.status === 403) {
            stopPolling();
            codeEl.style.display = "none";
            setStatus((sd && sd.error) || t("web_dev_blocked"), true);
            return;
          }
          if (!sd) return;
          if (sd.status === "approved") {
            stopPolling();
            const cr = await fetch("/auth/claim", {
              method: "POST",
              headers: { "Content-Type": "application/json", "X-AirShare-Req": "1" },
              body: JSON.stringify({ cid: myCid })
            });
            if (cr.ok) {
              window.location.href = "/";
            } else {
              const cd = await cr.json().catch(() => null);
              setStatus((cd && cd.error) || "Session claim failed", true);
            }
          } else if (sd.status === "denied") {
            stopPolling();
            codeEl.style.display = "none";
            setStatus(t("web_dev_blocked"), true);
          } else if (sd.status === "cancelled" || sd.status === "expired" || sd.status === "missing") {
            stopPolling();
            codeEl.style.display = "none";
            setStatus(t("web_cancelled_retry"), false);
          }
        } catch (_) {} finally {
          if (myGen === authGen) pollInFlight = false;
        }
      }, 950);
    } catch (_) {
      if (myGen === authGen) setStatus("Network error", true);
    }
  }

  const SHA256_K = new Uint32Array([
    0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
    0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
    0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
    0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
    0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
    0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
    0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
    0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2
  ]);

  function sha256Hex(str) {
    const bytes = new TextEncoder().encode(str);
    const bitLen = bytes.length * 8;
    const paddedLen = ((bytes.length + 9 + 63) & ~63);
    const buf = new Uint8Array(paddedLen);
    buf.set(bytes);
    buf[bytes.length] = 0x80;
    const hi = Math.floor(bitLen / 0x100000000) >>> 0;
    const lo = bitLen >>> 0;
    buf[paddedLen - 8] = (hi >>> 24) & 0xff; buf[paddedLen - 7] = (hi >>> 16) & 0xff;
    buf[paddedLen - 6] = (hi >>> 8) & 0xff;  buf[paddedLen - 5] = hi & 0xff;
    buf[paddedLen - 4] = (lo >>> 24) & 0xff; buf[paddedLen - 3] = (lo >>> 16) & 0xff;
    buf[paddedLen - 2] = (lo >>> 8) & 0xff;  buf[paddedLen - 1] = lo & 0xff;
    let h0 = 0x6a09e667, h1 = 0xbb67ae85, h2 = 0x3c6ef372, h3 = 0xa54ff53a;
    let h4 = 0x510e527f, h5 = 0x9b05688c, h6 = 0x1f83d9ab, h7 = 0x5be0cd19;
    const w = new Uint32Array(64);
    for (let off = 0; off < paddedLen; off += 64) {
      for (let i = 0; i < 16; i++) {
        const j = off + i * 4;
        w[i] = ((buf[j] << 24) | (buf[j + 1] << 16) | (buf[j + 2] << 8) | buf[j + 3]) >>> 0;
      }
      for (let i = 16; i < 64; i++) {
        const s0 = ((w[i - 15] >>> 7) | (w[i - 15] << 25)) ^ ((w[i - 15] >>> 18) | (w[i - 15] << 14)) ^ (w[i - 15] >>> 3);
        const s1 = ((w[i - 2] >>> 17) | (w[i - 2] << 15)) ^ ((w[i - 2] >>> 19) | (w[i - 2] << 13)) ^ (w[i - 2] >>> 10);
        w[i] = (w[i - 16] + s0 + w[i - 7] + s1) >>> 0;
      }
      let a = h0, b = h1, c = h2, d = h3, e = h4, f = h5, g = h6, h = h7;
      for (let i = 0; i < 64; i++) {
        const S1 = ((e >>> 6) | (e << 26)) ^ ((e >>> 11) | (e << 21)) ^ ((e >>> 25) | (e << 7));
        const ch = (e & f) ^ (~e & g);
        const t1 = (h + S1 + ch + SHA256_K[i] + w[i]) >>> 0;
        const S0 = ((a >>> 2) | (a << 30)) ^ ((a >>> 13) | (a << 19)) ^ ((a >>> 22) | (a << 10));
        const maj = (a & b) ^ (a & c) ^ (b & c);
        const t2 = (S0 + maj) >>> 0;
        h = g; g = f; f = e; e = (d + t1) >>> 0;
        d = c; c = b; b = a; a = (t1 + t2) >>> 0;
      }
      h0 = (h0 + a) >>> 0; h1 = (h1 + b) >>> 0; h2 = (h2 + c) >>> 0; h3 = (h3 + d) >>> 0;
      h4 = (h4 + e) >>> 0; h5 = (h5 + f) >>> 0; h6 = (h6 + g) >>> 0; h7 = (h7 + h) >>> 0;
    }
    return [h0, h1, h2, h3, h4, h5, h6, h7].map(x => x.toString(16).padStart(8, "0")).join("");
  }

  async function submitPin(ev) {
    ev.preventDefault();
    stopPolling();
    const pin = document.getElementById("pin-input").value.trim();
    if (!pin) return;
    try {
      let nr;
      try {
        nr = await fetch("/auth/nonce", { cache: "no-store" });
      } catch (_) {
        await new Promise((res) => setTimeout(res, 350));
        nr = await fetch("/auth/nonce", { cache: "no-store" });
      }
      const nd = await nr.json().catch(() => null);
      if (!nr.ok || !nd || !nd.nonce) {
        setStatus((nd && nd.error) || ("HTTP " + nr.status), true);
        return;
      }
      const proof = sha256Hex(nd.nonce + ":" + pin);
      const r = await fetch("/login", {
        method: "POST",
        headers: { "Content-Type": "application/json", "X-AirShare-Req": "1" },
        body: JSON.stringify({ nonce: nd.nonce, proof, action: "login" })
      });
      const d = await r.json().catch(() => null);
      if (r.ok && d && d.ok) {
        window.location.href = "/";
      } else {
        setStatus((d && d.error) || t("pin_hint"), true);
      }
    } catch (_) {
      setStatus("Network error", true);
    }
  }

  document.addEventListener("DOMContentLoaded", () => {
    let savedTheme = window.__INIT_THEME__ || "dark"; try { savedTheme = localStorage.getItem("airshare_theme") || savedTheme; } catch (_) {}
    document.body.classList.remove("dark", "light"); document.body.classList.add(savedTheme);
    document.documentElement.setAttribute("data-theme", savedTheme);

    document.getElementById("login-sub").textContent = t("web_auth_prompt_sub");
    document.getElementById("btn-connect-bio").textContent = "👆 " + t("web_login_use_bio");
    document.getElementById("btn-connect-pairs").textContent = "🔢 " + t("web_login_use_pairs");
    document.getElementById("pin-summary").textContent = "🔑 " + t("web_login_use_pin");
    document.getElementById("btn-pin-submit").textContent = t("web_login_connect");
    const themeToggle = document.getElementById("themeToggle");
    if (themeToggle) {
      themeToggle.checked = savedTheme === "dark";
      document.body.classList.remove("dark", "light");
      document.body.classList.add(savedTheme);
      themeToggle.addEventListener("change", () => {
        const cur = themeToggle.checked ? "dark" : "light";
        document.documentElement.setAttribute("data-theme", cur);
        document.body.classList.remove("dark", "light");
        document.body.classList.add(cur);
        try { localStorage.setItem("airshare_theme", cur); } catch (_) {}
        document.cookie = "airshare_theme=" + cur + "; path=/; max-age=31536000";
      });
    }

    const LANGS = [
      { code: "en", label: "English", svg: '<svg width="18" height="12" viewBox="0 0 18 12"><rect width="18" height="12" fill="#012169"/><path d="M0,0 L18,12 M18,0 L0,12" stroke="#fff" stroke-width="2.2"/><path d="M0,0 L18,12 M18,0 L0,12" stroke="#C8102E" stroke-width="1.2"/><path d="M9,0 V12 M0,6 H18" stroke="#fff" stroke-width="3.6"/><path d="M9,0 V12 M0,6 H18" stroke="#C8102E" stroke-width="2"/></svg>' },
      { code: "ru", label: "Русский", svg: '<svg width="18" height="12" viewBox="0 0 18 12"><rect width="18" height="4" y="0" fill="#fff"/><rect width="18" height="4" y="4" fill="#0039A6"/><rect width="18" height="4" y="8" fill="#D52B1E"/></svg>' },
      { code: "uk", label: "Українська", svg: '<svg width="18" height="12" viewBox="0 0 18 12"><rect width="18" height="6" y="0" fill="#005BBB"/><rect width="18" height="6" y="6" fill="#FFD500"/></svg>' },
      { code: "es", label: "Español", svg: '<svg width="18" height="12" viewBox="0 0 18 12"><rect width="18" height="3" y="0" fill="#AA151B"/><rect width="18" height="6" y="3" fill="#F1BF00"/><rect width="18" height="3" y="9" fill="#AA151B"/></svg>' },
      { code: "de", label: "Deutsch", svg: '<svg width="18" height="12" viewBox="0 0 18 12"><rect width="18" height="4" y="0" fill="#000"/><rect width="18" height="4" y="4" fill="#DD0000"/><rect width="18" height="4" y="8" fill="#FFCE00"/></svg>' },
      { code: "lt", label: "Lietuvių", svg: '<svg width="18" height="12" viewBox="0 0 18 12"><rect width="18" height="4" y="0" fill="#FDB913"/><rect width="18" height="4" y="4" fill="#006A44"/><rect width="18" height="4" y="8" fill="#C1272D"/></svg>' }
    ];
    const cookieLang = (document.cookie.match(/(?:^|;\s*)airshare_lang=([^;]+)/) || [])[1];
    const rawLang = (window.__INIT_LANG__ && window.__INIT_LANG__ !== "__INIT_LANG__")
      ? window.__INIT_LANG__
      : ((document.documentElement.lang && document.documentElement.lang !== "__INIT_LANG__") ? document.documentElement.lang : (cookieLang || "en"));
    const curLang = String(rawLang).trim().toLowerCase().slice(0, 2);
    const langBtn = document.getElementById("lang-btn");
    const langDropdown = document.getElementById("lang-dropdown");
    if (langBtn && langDropdown) {
      const active = LANGS.find(l => l.code === curLang) || LANGS[0];
      langBtn.innerHTML = active.svg + '<span>' + active.code.toUpperCase() + '</span>';
      langDropdown.innerHTML = "";
      const langHdr = document.createElement("div");
      langHdr.className = "lang-header";
      langHdr.textContent = t("lang_title");
      langDropdown.appendChild(langHdr);
      for (const l of LANGS) {
        const opt = document.createElement("button");
        opt.type = "button";
        opt.className = "lang-option" + (l.code === active.code ? " active" : "");
        opt.setAttribute("data-lang", l.code);
        opt.innerHTML = l.svg + "<span>" + l.label + '</span><span class="lang-radio"></span>';
        langDropdown.appendChild(opt);
      }
      langBtn.addEventListener("click", (e) => {
        e.stopPropagation();
        langDropdown.style.display = langDropdown.style.display === "none" ? "block" : "none";
      });
      langDropdown.querySelectorAll("[data-lang]").forEach(btn => {
        btn.addEventListener("click", () => {
          const code = btn.getAttribute("data-lang");
          document.cookie = "airshare_lang=" + code + "; path=/; SameSite=Lax";
          window.location.href = "/?lang=" + encodeURIComponent(code);
        });
      });
      document.addEventListener("click", () => {
        langDropdown.style.display = "none";
      });
    }
 

    document.getElementById("btn-connect-bio").addEventListener("click", () => startAuth("biometric"));
    document.getElementById("btn-connect-pairs").addEventListener("click", () => startAuth("pairs"));
    document.getElementById("pin-form").addEventListener("submit", submitPin);

    initSky();
  });
})();
