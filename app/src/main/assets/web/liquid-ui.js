/* AirShare PC — Local Apple Tactile Buttons & Liquid Glass Scrubbing Nav (100% offline, zero CDN) */
(function () {
  "use strict";
  const reducedMotion = window.matchMedia && window.matchMedia("(prefers-reduced-motion: reduce)").matches;

  function makeSpring(initial) {
    return { at: initial, to: initial, v: 0 };
  }
  function stepSpring(s, dtScale) {
    const k = 0.16 * dtScale;
    const d = 0.34 * dtScale;
    s.v += (s.to - s.at) * k - s.v * d;
    s.at += s.v;
    return Math.abs(s.to - s.at) > 0.001 || Math.abs(s.v) > 0.001;
  }

  function bindAppleButton(btn) {
    if (btn._appleBound) return;
    btn._appleBound = true;
    btn.classList.add("apple-tactile");

    const press = makeSpring(0);
    const sx = makeSpring(0);
    const sy = makeSpring(0);
    let activeId = null;
    let startX = 0;
    let startY = 0;
    let rafId = 0;
    let lastTs = 0;

    function render(ts) {
      rafId = 0;
      const dt = lastTs ? Math.min(32, ts - lastTs) / 16.67 : 1;
      lastTs = ts;
      const m1 = stepSpring(press, dt);
      const m2 = stepSpring(sx, dt);
      const m3 = stepSpring(sy, dt);

      const width = btn.offsetWidth || 120;
      const grow = 1 + (press.at * 14) / Math.max(width, 90);
      const far = Math.abs(sx.at) - Math.abs(sy.at);
      const stretch = 1 + (far * 0.9) / Math.max(width, 90);
      const safeStretch = Math.max(0.94, Math.min(1.07, stretch));

      if (!reducedMotion) {
        btn.style.transform =
          "translate3d(" + sx.at.toFixed(2) + "px, " + sy.at.toFixed(2) + "px, 0) " +
          "scale(" + (grow * safeStretch).toFixed(4) + ", " + (grow / safeStretch).toFixed(4) + ")";
      }
      btn.style.setProperty("--light", (Math.max(0, press.at) * 0.26).toFixed(3));

      if (m1 || m2 || m3) {
        btn.classList.add("is-animating");
        rafId = requestAnimationFrame(render);
      } else {
        btn.classList.remove("is-animating");
        lastTs = 0;
        if (activeId === null && press.to === 0) {
          btn.style.transform = "";
        }
      }
    }

    function kick() {
      if (!rafId) {
        btn.classList.add("is-animating");
        lastTs = 0;
        rafId = requestAnimationFrame(render);
      }
    }

    function updateLight(e) {
      const r = btn.getBoundingClientRect();
      btn.style.setProperty("--x", (e.clientX - r.left).toFixed(1) + "px");
      btn.style.setProperty("--y", (e.clientY - r.top).toFixed(1) + "px");
    }

    btn.addEventListener("pointerdown", function (e) {
      if (e.button !== 0 && e.pointerType === "mouse") return;
      activeId = e.pointerId;
      startX = e.clientX;
      startY = e.clientY;
      updateLight(e);
      press.to = 1;
      sx.to = 0;
      sy.to = 0;
      kick();
    });

    btn.addEventListener("pointermove", function (e) {
      if (activeId !== e.pointerId) return;
      updateLight(e);
      const dx = e.clientX - startX;
      const dy = e.clientY - startY;
      sx.to = 8 * Math.tanh(dx / 90);
      sy.to = 6 * Math.tanh(dy / 90);
      kick();
    });

    function release(e) {
      if (activeId !== e.pointerId) return;
      activeId = null;
      press.to = 0;
      sx.to = 0;
      sy.to = 0;
      kick();
    }

    btn.addEventListener("pointerup", release);
    btn.addEventListener("pointercancel", release);
    btn.addEventListener("pointerleave", function (e) {
      if (e.pointerType === "mouse" && activeId === e.pointerId) release(e);
    });
  }

  function initAppleButtons(root) {
    (root || document).querySelectorAll(".btn-upload-hero, .mini-pill, .btn-primary").forEach(bindAppleButton);
  }
  function watchDynamicButtons() {
    if (!document.body || document.body._appleWatchBound) return;
    document.body._appleWatchBound = true;
    const obs = new MutationObserver(function (records) {
      for (let i = 0; i < records.length; i++) {
        const added = records[i].addedNodes;
        for (let j = 0; j < added.length; j++) {
          const n = added[j];
          if (n && n.nodeType === 1) {
            if (n.matches && n.matches(".btn-upload-hero, .mini-pill, .btn-primary")) bindAppleButton(n);
            if (n.querySelectorAll) initAppleButtons(n);
          }
        }
      }
    });
    obs.observe(document.body, { childList: true, subtree: true });
  }

  function initLiquidTabs() {
    const nav = document.querySelector(".nav-tabs");
    if (!nav || nav._liquidBound) return;
    nav._liquidBound = true;
    nav.classList.add("liquid-nav");

    const pill = document.createElement("div");
    pill.className = "nav-glass-pill";
    nav.insertBefore(pill, nav.firstChild);

    const posX = makeSpring(0);
    const posW = makeSpring(80);
    const scaleS = makeSpring(1);
    let dragging = false;
    let activePointerId = null;
    let dragStartX = 0;
    let movedEnough = false;
    let hoveredBtn = null;
    let lastVel = 0;
    let lastClientX = 0;
    let rafId = 0;
    let lastTs = 0;

    function visibleButtons() {
      return Array.from(nav.querySelectorAll(".tab-btn")).filter(function (b) {
        return b.style.display !== "none" && b.offsetWidth > 0;
      });
    }

    function activeButton() {
      const btns = visibleButtons();
      return btns.find(function (b) { return b.classList.contains("active"); }) || btns[0] || null;
    }

    function buttonAtClientX(clientX) {
      const btns = visibleButtons();
      if (!btns.length) return null;
      let best = btns[0];
      let bestDist = Infinity;
      for (let i = 0; i < btns.length; i++) {
        const r = btns[i].getBoundingClientRect();
        if (clientX >= r.left && clientX <= r.right) return btns[i];
        const cx = r.left + r.width / 2;
        const dist = Math.abs(clientX - cx);
        if (dist < bestDist) {
          bestDist = dist;
          best = btns[i];
        }
      }
      return best;
    }

    function render(ts) {
      rafId = 0;
      const dt = lastTs ? Math.min(32, ts - lastTs) / 16.67 : 1;
      lastTs = ts;

      let moving = false;
      if (dragging) {
        moving = stepSpring(posW, dt) || moving;
        moving = stepSpring(scaleS, dt) || moving;
      } else {
        moving = stepSpring(posX, dt) || moving;
        moving = stepSpring(posW, dt) || moving;
        moving = stepSpring(scaleS, dt) || moving;
      }

      const stretch = dragging ? (1 + Math.min(Math.abs(lastVel), 36) * 0.0028) : 1;
      const nextW = Math.max(24, posW.at).toFixed(1) + "px";
      const nextT =
        "translate3d(" + posX.at.toFixed(2) + "px, 0, 0) " +
        "scale(" + (scaleS.at * stretch).toFixed(4) + ", " + (scaleS.at / stretch).toFixed(4) + ")";
      if (pill._lastW !== nextW) {
        pill._lastW = nextW;
        pill.style.width = nextW;
      }
      if (pill._lastT !== nextT) {
        pill._lastT = nextT;
        pill.style.transform = nextT;
      }

      if (moving || dragging) {
        pill.classList.add("is-animating");
        rafId = requestAnimationFrame(render);
      } else {
        pill.classList.remove("is-animating");
        lastTs = 0;
      }
    }

    function kick() {
      if (!rafId) {
        lastTs = 0;
        rafId = requestAnimationFrame(render);
      }
    }

    function syncToActive(immediate) {
      if (dragging) return;
      const btn = activeButton();
      if (!btn) {
        pill.style.opacity = "0";
        return;
      }
      pill.style.opacity = "1";
      const navRect = nav.getBoundingClientRect();
      const btnRect = btn.getBoundingClientRect();
      const targetX = btnRect.left - navRect.left;
      const targetW = btnRect.width;
      posX.to = targetX;
      posW.to = targetW;
      scaleS.to = 1;
      if (immediate || reducedMotion) {
        posX.at = targetX;
        posX.v = 0;
        posW.at = targetW;
        posW.v = 0;
        scaleS.at = 1;
        scaleS.v = 0;
      }
      kick();
    }

    function setHoverPreview(btn) {
      hoveredBtn = btn;
      nav.querySelectorAll(".tab-btn").forEach(function (b) {
        b.classList.toggle("glass-hover", b === btn);
      });
    }

    nav.addEventListener("pointerdown", function (e) {
      if (e.button !== 0 && e.pointerType === "mouse") return;
      const btns = visibleButtons();
      if (!btns.length) return;
      activePointerId = e.pointerId;
      dragStartX = e.clientX;
      lastClientX = e.clientX;
      lastVel = 0;
      movedEnough = false;
      dragging = true;
      pill.classList.add("is-dragging");
      if (nav.setPointerCapture) {
        try { nav.setPointerCapture(e.pointerId); } catch (_) { /* ignore */ }
      }
      const target = buttonAtClientX(e.clientX);
      if (target) {
        setHoverPreview(target);
        const navRect = nav.getBoundingClientRect();
        const btnRect = target.getBoundingClientRect();
        posW.to = btnRect.width;
        posX.at = Math.max(0, Math.min(navRect.width - btnRect.width, e.clientX - navRect.left - btnRect.width / 2));
        posX.to = posX.at;
        scaleS.to = 1.07;
        pill.style.setProperty("--lx", (e.clientX - navRect.left - posX.at).toFixed(1) + "px");
        kick();
      }
    });

    nav.addEventListener("pointermove", function (e) {
      if (!dragging || activePointerId !== e.pointerId) return;
      const btns = visibleButtons();
      if (!btns.length) return;
      if (Math.abs(e.clientX - dragStartX) > 6) movedEnough = true;
      lastVel = e.clientX - lastClientX;
      lastClientX = e.clientX;

      const navRect = nav.getBoundingClientRect();
      const firstRect = btns[0].getBoundingClientRect();
      const lastRect = btns[btns.length - 1].getBoundingClientRect();
      const minX = firstRect.left - navRect.left;
      const maxX = lastRect.right - navRect.left - posW.at;

      const target = buttonAtClientX(e.clientX);
      if (target && target !== hoveredBtn) {
        setHoverPreview(target);
        posW.to = target.getBoundingClientRect().width;
      }

      const rawX = e.clientX - navRect.left - posW.at * 0.5;
      if (rawX < minX) {
        posX.at = minX + 12 * Math.tanh((rawX - minX) / 50);
      } else if (rawX > maxX) {
        posX.at = maxX + 12 * Math.tanh((rawX - maxX) / 50);
      } else {
        posX.at = rawX;
      }
      posX.to = posX.at;
      pill.style.setProperty("--lx", (e.clientX - navRect.left - posX.at).toFixed(1) + "px");
      kick();
    });

    function finishDrag(e, cancelled) {
      if (!dragging || activePointerId !== e.pointerId) return;
      dragging = false;
      activePointerId = null;
      lastVel = 0;
      pill.classList.remove("is-dragging");
      if (nav.releasePointerCapture) {
        try { nav.releasePointerCapture(e.pointerId); } catch (_) { /* ignore */ }
      }
      const chosen = !cancelled ? (buttonAtClientX(e.clientX) || hoveredBtn) : null;
      setHoverPreview(null);
      if (chosen && (!chosen.classList.contains("active") || movedEnough)) {
        chosen.click();
      }
      syncToActive(false);
    }

    nav.addEventListener("pointerup", function (e) { finishDrag(e, false); });
    nav.addEventListener("pointercancel", function (e) { finishDrag(e, true); });

    const obs = new MutationObserver(function (records) {
      let tabChanged = false;
      for (let i = 0; i < records.length; i++) {
        const tgt = records[i].target;
        if (tgt !== pill && tgt !== nav && tgt.classList && tgt.classList.contains("tab-btn")) {
          tabChanged = true;
          break;
        }
      }
      if (!tabChanged) return;
      requestAnimationFrame(function () { syncToActive(false); });
    });
    obs.observe(nav, { subtree: true, attributes: true, attributeFilter: ["class", "style"] });
    window.addEventListener("resize", function () { syncToActive(true); });

    requestAnimationFrame(function () { syncToActive(true); });
    setTimeout(function () { syncToActive(true); }, 250);
  }


  function injectLiquidGlassFilter() {
    if (reducedMotion || document.getElementById("airshare-liquid-glass")) return;
    try {
      const size = 128;
      const canvas = document.createElement("canvas");
      canvas.width = size;
      canvas.height = size;
      const ctx = canvas.getContext("2d");
      if (!ctx) return;
      const img = ctx.createImageData(size, size);
      const data = img.data;
      const ior = 1.5;
      for (let y = 0; y < size; y++) {
        for (let x = 0; x < size; x++) {
          const nx = (x / (size - 1)) * 2 - 1;
          const ny = (y / (size - 1)) * 2 - 1;
          // Rounded-pill bevel SDF approximation
          const ax = Math.max(0, Math.abs(nx) - 0.35) / 0.65;
          const ay = Math.abs(ny);
          const r = Math.min(1, Math.hypot(ax, ay));
          let dx = 0;
          let dy = 0;
          if (r > 0.45 && r < 1.0) {
            const t = (r - 0.45) / 0.55;
            // Snell-like edge refraction curvature
            const sinTheta = Math.min(0.95, t * t * 0.85);
            const bend = (sinTheta / ior) * (1 - 0.25 * t);
            const len = Math.hypot(nx, ny) || 1;
            dx = -(nx / len) * bend;
            dy = -(ny / len) * bend;
          }
          const idx = (y * size + x) * 4;
          data[idx] = Math.max(0, Math.min(255, Math.round(128 + dx * 127)));
          data[idx + 1] = Math.max(0, Math.min(255, Math.round(128 + dy * 127)));
          data[idx + 2] = 128;
          data[idx + 3] = 255;
        }
      }
      ctx.putImageData(img, 0, 0);
      const mapUrl = canvas.toDataURL("image/png");

      const svgNS = "http://www.w3.org/2000/svg";
      const svg = document.createElementNS(svgNS, "svg");
      svg.setAttribute("aria-hidden", "true");
      svg.style.cssText = "position:absolute;width:0;height:0;overflow:hidden;pointer-events:none;";
      const defs = document.createElementNS(svgNS, "defs");
      const filter = document.createElementNS(svgNS, "filter");
      filter.setAttribute("id", "airshare-liquid-glass");
      filter.setAttribute("x", "-10%");
      filter.setAttribute("y", "-10%");
      filter.setAttribute("width", "120%");
      filter.setAttribute("height", "120%");
      filter.setAttribute("color-interpolation-filters", "sRGB");

      const feImg = document.createElementNS(svgNS, "feImage");
      feImg.setAttribute("href", mapUrl);
      feImg.setAttribute("preserveAspectRatio", "none");
      feImg.setAttribute("result", "dispMap");

      const feDisp = document.createElementNS(svgNS, "feDisplacementMap");
      feDisp.setAttribute("in", "SourceGraphic");
      feDisp.setAttribute("in2", "dispMap");
      feDisp.setAttribute("scale", "14");
      feDisp.setAttribute("xChannelSelector", "R");
      feDisp.setAttribute("yChannelSelector", "G");
      feDisp.setAttribute("result", "refracted");

      const feBlur = document.createElementNS(svgNS, "feGaussianBlur");
      feBlur.setAttribute("in", "refracted");
      feBlur.setAttribute("stdDeviation", "0.6");

      filter.appendChild(feImg);
      filter.appendChild(feDisp);
      filter.appendChild(feBlur);
      defs.appendChild(filter);
      svg.appendChild(defs);
      document.body.appendChild(svg);

      // Chromium/Blink supports SVG filter inside backdrop-filter; Safari/Firefox fall back to blur
      const isChromium = /Chrome|Chromium|Edg|OPR/i.test(navigator.userAgent || "") && !/Firefox/i.test(navigator.userAgent || "");
      if (isChromium && window.CSS && CSS.supports && CSS.supports("backdrop-filter", "url(#airshare-liquid-glass)")) {
        document.documentElement.classList.add("has-svg-refraction");
      }
    } catch (_) {
      /* graceful fallback to standard CSS blur */
    }
  }

  function bindLiquidSwitch(wrap) {
    if (!wrap || wrap._liquidSwitchBound) return;
    const input = wrap.querySelector('input[type="checkbox"]');
    const slider = wrap.querySelector(".ios-slider");
    if (!input || !slider) return;
    wrap._liquidSwitchBound = true;
    if (reducedMotion) return;

    wrap.classList.add("is-liquid");
    const thumb = document.createElement("span");
    thumb.className = "ios-thumb";
    const lens = document.createElement("span");
    lens.className = "ios-thumb-lens";
    const fill = document.createElement("span");
    fill.className = "ios-thumb-fill";
    const rim = document.createElement("span");
    rim.className = "ios-thumb-rim";
    thumb.appendChild(lens);
    thumb.appendChild(fill);
    thumb.appendChild(rim);
    slider.appendChild(thumb);

    const TRAVEL = 16; // 46px track - 6px pad - 24px thumb
    const xSpring = makeSpring(input.checked ? TRAVEL : 0);
    const pressSpring = makeSpring(0);
    const glassSpring = makeSpring(0);
    const stretchSpring = makeSpring(0);

    let rafId = 0;
    let lastTs = 0;
    let activeId = null;
    let startClientX = 0;
    let startPosX = 0;
    let lastClientX = 0;
    let lastMoveTs = 0;
    let dragVel = 0;
    let dragging = false;
    let moved = false;
    let userInteracted = false;
    let suppressClickUntil = 0;

    function syncVisualOn(isOn) {
      wrap.classList.toggle("is-on", !!isOn);
    }
    syncVisualOn(input.checked);

    function applyFrame() {
      const grow = 1 + 0.44 * pressSpring.at;
      const e = Math.max(-0.12, Math.min(0.26, stretchSpring.at));
      const sx = grow * (1 + e);
      const sy = grow / (1 + e);
      thumb.style.transform =
        "translate3d(" + xSpring.at.toFixed(2) + "px, 0, 0) scale(" + sx.toFixed(4) + ", " + sy.toFixed(4) + ")";
      const g = Math.max(0, Math.min(1, glassSpring.at));
      fill.style.opacity = (1 - g * 0.90).toFixed(3);
      lens.style.opacity = (g * 0.88).toFixed(3);
      rim.style.opacity = g.toFixed(3);
    }

    function stepSwitchSpring(s, stiffness, damping, dtSec) {
      const force = (s.to - s.at) * stiffness;
      s.vel += force * dtSec;
      s.vel *= Math.exp(-damping * dtSec);
      s.at += s.vel * dtSec;
      if (Math.abs(s.to - s.at) < 0.003 && Math.abs(s.vel) < 0.01) {
        s.at = s.to;
        s.vel = 0;
        return false;
      }
      return true;
    }

    function tick(ts) {
      rafId = 0;
      const dtSec = lastTs ? Math.min(0.033, Math.max(0.004, (ts - lastTs) / 1000)) : 0.016;
      lastTs = ts;
      let moving = false;
      if (!dragging) {
        moving = stepSwitchSpring(xSpring, 380, 22, dtSec) || moving;
      }
      moving = stepSwitchSpring(pressSpring, 420, 24, dtSec) || moving;
      moving = stepSwitchSpring(glassSpring, 360, 24, dtSec) || moving;
      moving = stepSwitchSpring(stretchSpring, 320, 20, dtSec) || moving;
      applyFrame();
      if (moving || dragging) {
        rafId = requestAnimationFrame(tick);
      } else {
        lastTs = 0;
      }
    }

    function wake() {
      if (!rafId) rafId = requestAnimationFrame(tick);
    }

    function rubberBand(raw) {
      if (raw < 0) return -6 * Math.tanh(-raw / 14);
      if (raw > TRAVEL) return TRAVEL + 6 * Math.tanh((raw - TRAVEL) / 14);
      return raw;
    }

    wrap.addEventListener("click", function (e) {
      if (performance.now() < suppressClickUntil) {
        e.preventDefault();
        e.stopPropagation();
      }
    }, true);

    wrap.addEventListener("pointerdown", function (e) {
      if (e.button && e.button !== 0) return;
      activeId = e.pointerId;
      dragging = true;
      moved = false;
      userInteracted = true;
      startClientX = e.clientX;
      lastClientX = e.clientX;
      lastMoveTs = performance.now();
      startPosX = xSpring.at;
      dragVel = 0;
      xSpring.vel = 0;
      pressSpring.to = 1;
      glassSpring.to = 1;
      stretchSpring.to = 0.06;
      try { wrap.setPointerCapture(e.pointerId); } catch (_) {}
      wake();
    });

    wrap.addEventListener("pointermove", function (e) {
      if (!dragging || e.pointerId !== activeId) return;
      const now = performance.now();
      const dt = Math.max(4, now - lastMoveTs);
      const dxTotal = e.clientX - startClientX;
      const dxStep = e.clientX - lastClientX;
      if (Math.abs(dxTotal) > 4) moved = true;
      dragVel = (dxStep / dt) * 1000; // px/s
      lastClientX = e.clientX;
      lastMoveTs = now;

      const nextX = rubberBand(startPosX + dxTotal);
      xSpring.at = nextX;
      xSpring.to = nextX;
      syncVisualOn(nextX >= TRAVEL * 0.5);

      const speedStretch = Math.min(0.24, Math.abs(dragVel) * 0.00055);
      const edgeStretch = (startPosX + dxTotal < 0 || startPosX + dxTotal > TRAVEL) ? 0.12 : 0;
      stretchSpring.to = Math.min(0.25, 0.04 + speedStretch + edgeStretch);
      wake();
    });

    function finishPointer(e, cancelled) {
      if (!dragging || (e && e.pointerId !== activeId)) return;
      const pid = activeId;
      dragging = false;
      activeId = null;
      if (pid != null) {
        try { wrap.releasePointerCapture(pid); } catch (_) {}
      }
      suppressClickUntil = performance.now() + 360;
      let nextChecked = input.checked;
      if (!cancelled) {
        if (moved) {
          const projected = xSpring.at + dragVel * 0.045;
          nextChecked = projected >= TRAVEL * 0.5;
        } else {
          nextChecked = !input.checked;
        }
      }
      xSpring.vel = Math.max(-420, Math.min(420, dragVel * 0.6));
      xSpring.to = nextChecked ? TRAVEL : 0;
      pressSpring.to = 0;
      glassSpring.to = 0;
      stretchSpring.to = 0;
      syncVisualOn(nextChecked);
      if (input.checked !== nextChecked) {
        input.checked = nextChecked;
        input.dispatchEvent(new Event("change", { bubbles: true }));
      }
      wake();
    }

    wrap.addEventListener("pointerup", function (e) { finishPointer(e, false); });
    wrap.addEventListener("pointercancel", function (e) { finishPointer(e, true); });
    wrap.addEventListener("lostpointercapture", function (e) { finishPointer(e, true); });

    input.addEventListener("change", function () {
      if (dragging) return;
      xSpring.to = input.checked ? TRAVEL : 0;
      syncVisualOn(input.checked);
      wake();
    });

    function syncInitial() {
      if (!dragging && !userInteracted) {
        xSpring.at = input.checked ? TRAVEL : 0;
        xSpring.to = xSpring.at;
        syncVisualOn(input.checked);
        applyFrame();
      }
    }
    requestAnimationFrame(syncInitial);
    setTimeout(syncInitial, 60);
    applyFrame();
  }

  function initLiquidSwitches(root) {
    (root || document).querySelectorAll(".ios-switch").forEach(bindLiquidSwitch);
  }

  function boot() {
    injectLiquidGlassFilter();
    initAppleButtons();
    watchDynamicButtons();
    initLiquidTabs();
    initLiquidSwitches();
  }

  if (document.readyState === "loading") {
    document.addEventListener("DOMContentLoaded", boot);
  } else {
    boot();
  }
})();
