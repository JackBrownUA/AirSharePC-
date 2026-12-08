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

  const state = {
    tab: "files",
    relDir: "",
    page: 1,
    totalPages: 1,
    trusted: false,
    showHidden: false,
    activeFolder: "downloads",
    activePrefix: "",
    selected: new Set(),
    galleryAlbum: "",
    galleryOffset: 0,
    galleryHasMore: false,
    galleryGroups: [],
    galleryAlbums: [],
    parallaxEnabled: localStorage.getItem("airshare_parallax") !== "0",
    previewEnabled: localStorage.getItem("airshare_preview") === "1",
    wideView: localStorage.getItem("airshare_wide") === "1",
    pendingDeletePaths: [],
    pendingDeleteBase: "",
    pickerMode: "move",
    pickerPaths: [],
    pickerDest: "",
    accessTargetKey: null,
    accessPoll: null, galleryExpanded: false, pendingDeleteAction: "delete", clipboard: null, fetchCtrl: null, cinemaList: [], cinemaIdx: -1
  };

  function toast(msg) {
    const el = document.getElementById("toast");
    el.textContent = msg;
    el.classList.add("show");
    clearTimeout(el._t);
    el._t = setTimeout(() => el.classList.remove("show"), 2600);
  }

let skeletonTimer = null;

function beginFetch() {
  if (state.fetchCtrl) state.fetchCtrl.abort();
  state.fetchCtrl = new AbortController();
  return state.fetchCtrl.signal;
}

function scheduleSkeleton(mode) {
  cancelSkeleton();
  skeletonTimer = setTimeout(() => {
    const area = document.getElementById("content-area");
    if (!area) return;
    if (mode === "gallery") {
      area.innerHTML = '<div class="sk-grid">' + '<div class="sk-card"></div>'.repeat(12) + '</div>';
    } else {
      area.innerHTML = '<div class="sk-list">' + '<div class="sk-row"></div>'.repeat(8) + '</div>';
    }
  }, 110);
}

function cancelSkeleton() {
  if (skeletonTimer) {
    clearTimeout(skeletonTimer);
    skeletonTimer = null;
  }
}

function setClipboard(mode, paths) {
  if (!paths || !paths.length) return;
  state.clipboard = { mode, paths };
  updateClipboardUi();
}

function clearClipboard() {
  state.clipboard = null;
  updateClipboardUi();
}

function toRootRel(rel) {
  const p = state.activePrefix || "";
  const r = String(rel || "").replace(/^\/+|\/+$/g, "");
  return p ? (r ? p + "/" + r : p) : r;
}

function selectionToRoot(paths) {
  return state.tab === "gallery" ? paths : paths.map(toRootRel);
}

function pasteTarget() {
  if (state.tab === "files") return { ok: true, dir: toRootRel(state.relDir) };
  if (state.tab === "gallery" && state.galleryAlbum) {
    const alb = (state.galleryAlbums || []).find(a => a.name === state.galleryAlbum);
    if (alb && alb.dir) return { ok: true, dir: alb.dir };
  }
  return { ok: false, dir: "" };
}
  
function updateClipboardUi() {
  const btnPaste = document.getElementById("btn-paste");
  const btnCancel = document.getElementById("btn-cancel-clip");
  const show = !!(state.trusted && state.clipboard && (state.tab === "files" || state.tab === "gallery"));
  const target = pasteTarget();
  if (btnPaste) {
    btnPaste.style.display = show ? "inline-flex" : "none";
    if (show) {
      const clip = state.clipboard;
      btnPaste.textContent = "📥 " + t(clip.mode === "copy" ? "web_copy_here" : "web_move_here") + " (" + clip.paths.length + ")";
      btnPaste.disabled = !target.ok;
      btnPaste.title = target.ok ? "" : t("web_pick_album");
    }
  }
  if (btnCancel) {
    btnCancel.style.display = show ? "inline-flex" : "none";
  }
}

async function pasteClipboardHere() {
  const clip = state.clipboard;
  if (!clip) return;
  const target = pasteTarget();
  if (!target.ok) {
    toast(t("web_pick_album"));
    return;
  }
  const res = await apiOp(clip.mode, { paths: clip.paths, dest_dir: target.dir, base: "root" });
  const reload = async () => {
    if (state.tab === "gallery") await loadGallery(true);
    else await loadFiles();
  };
  if (res && Array.isArray(res.failed) && res.failed.length > 0) {
    const okN = Array.isArray(res.done) ? res.done.length : 0;
    toast(t("web_op_partial", { ok: okN, failed: res.failed.length }));
    if (okN > 0) {
      const left = res.failed.map(f => f && f.path).filter(Boolean);
      if (left.length > 0) setClipboard(clip.mode, left); else clearClipboard();
      await reload();
    }
  } else if (res && res.ok !== false) {
    toast(t(clip.mode === "copy" ? "web_copied" : "web_moved"));
    clearClipboard();
    await reload();
  }
}
  function withRetry(url, n) { return url + (url.indexOf("?") === -1 ? "?" : "&") + "r=" + n; }
  
  function esc(str) {
    return String(str || "").replace(/[&<>"']/g, (c) => ({
      "&": "&amp;", "<": "&lt;", ">": "&gt;", "\"": "&quot;", "'": "&#39;"
    }[c]));
  }

  function encPath(rel) {
    return String(rel || "").split("/").map(encodeURIComponent).join("/");
  }

  function fileIconSvg(name, isDir, kind) {
    if (isDir) {
      return `<svg viewBox="0 0 40 40" width="36" height="36" fill="none">
        <path d="M4 11a4 4 0 0 1 4-4h8l3 4h13a4 4 0 0 1 4 4v15a4 4 0 0 1-4 4H8a4 4 0 0 1-4-4V11z" fill="rgba(59,130,246,0.18)" stroke="#3b82f6" stroke-width="2"/>
      </svg>`;
    }
    const ext = (name.includes(".") ? name.split(".").pop() : "").toLowerCase();
    let label = ext ? ext.slice(0, 4).toUpperCase() : "FILE";
    let color = "#64748b";

    if (ext === "pdf") { color = "#ef4444"; label = "PDF"; }
    else if (["doc", "docx", "rtf", "odt"].includes(ext)) { color = "#2563eb"; label = ext === "doc" ? "DOC" : "DOCX"; }
    else if (["xls", "xlsx", "csv", "ods"].includes(ext)) { color = "#16a34a"; label = ext.toUpperCase(); }
    else if (["ppt", "pptx", "odp"].includes(ext)) { color = "#ea580c"; label = "PPT"; }
    else if (["fb2", "epub", "mobi", "djvu"].includes(ext)) { color = "#a855f7"; label = ext.toUpperCase(); }
    else if (["apk", "xapk", "aab"].includes(ext)) { color = "#22c55e"; label = ext.toUpperCase(); }
    else if (["exe", "msi", "iso", "dmg"].includes(ext)) { color = "#0284c7"; label = ext.toUpperCase(); }
    else if (["torrent", "db", "sqlite"].includes(ext)) { color = "#0d9488"; label = ext === "torrent" ? "TOR" : "DB"; }
    else if (kind === "img" || ["jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "svg"].includes(ext)) { color = "#ec4899"; label = "IMG"; }
    else if (kind === "vid" || ["mp4", "mkv", "mov", "webm", "avi", "m4v"].includes(ext)) { color = "#8b5cf6"; label = "VID"; }
    else if (kind === "aud" || ["mp3", "wav", "flac", "ogg", "m4a", "aac"].includes(ext)) { color = "#f59e0b"; label = "AUD"; }
    else if (["zip", "rar", "7z", "tar", "gz"].includes(ext)) { color = "#d97706"; label = ext.toUpperCase(); }
    else if (["py", "kt", "java", "js", "ts", "html", "css", "json", "xml", "md", "txt", "sh", "c", "cpp"].includes(ext)) { color = "#06b6d4"; label = ext.toUpperCase(); }

    return `<svg viewBox="0 0 40 40" width="36" height="36" fill="none">
      <path d="M9 5h15l8 8v21a2 2 0 0 1-2 2H9a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2z" fill="${color}22" stroke="${color}" stroke-width="1.8"/>
      <path d="M24 5v8h8" stroke="${color}" stroke-width="1.8"/>
      <rect x="6" y="21" width="28" height="12" rx="4" fill="${color}"/>
      <text x="20" y="29.5" text-anchor="middle" fill="#fff" font-size="8.2" font-weight="800" font-family="system-ui,sans-serif">${esc(label)}</text>
    </svg>`;
  }

  class Sha256 {
    constructor() {
      this.K = Sha256.K;
      this.h0 = 0x6a09e667; this.h1 = 0xbb67ae85; this.h2 = 0x3c6ef372; this.h3 = 0xa54ff53a;
      this.h4 = 0x510e527f; this.h5 = 0x9b05688c; this.h6 = 0x1f83d9ab; this.h7 = 0x5be0cd19;
      this.buf = new Uint8Array(64);
      this.bufLen = 0;
      this.totalBytes = 0;
      this.w = new Uint32Array(64);
    }
    _compress(block, offset) {
      const w = this.w, K = this.K;
      for (let i = 0; i < 16; i++) {
        const j = offset + i * 4;
        w[i] = ((block[j] << 24) | (block[j + 1] << 16) | (block[j + 2] << 8) | block[j + 3]) >>> 0;
      }
      for (let i = 16; i < 64; i++) {
        const w15 = w[i - 15], w2 = w[i - 2];
        const s0 = ((w15 >>> 7) | (w15 << 25)) ^ ((w15 >>> 18) | (w15 << 14)) ^ (w15 >>> 3);
        const s1 = ((w2 >>> 17) | (w2 << 15)) ^ ((w2 >>> 19) | (w2 << 13)) ^ (w2 >>> 10);
        w[i] = (w[i - 16] + s0 + w[i - 7] + s1) >>> 0;
      }
      let a = this.h0, b = this.h1, c = this.h2, d = this.h3;
      let e = this.h4, f = this.h5, g = this.h6, h = this.h7;
      for (let i = 0; i < 64; i++) {
        const S1 = ((e >>> 6) | (e << 26)) ^ ((e >>> 11) | (e << 21)) ^ ((e >>> 25) | (e << 7));
        const ch = (e & f) ^ (~e & g);
        const t1 = (h + S1 + ch + K[i] + w[i]) >>> 0;
        const S0 = ((a >>> 2) | (a << 30)) ^ ((a >>> 13) | (a << 19)) ^ ((a >>> 22) | (a << 10));
        const maj = (a & b) ^ (a & c) ^ (b & c);
        const t2 = (S0 + maj) >>> 0;
        h = g; g = f; f = e; e = (d + t1) >>> 0;
        d = c; c = b; b = a; a = (t1 + t2) >>> 0;
      }
      this.h0 = (this.h0 + a) >>> 0; this.h1 = (this.h1 + b) >>> 0;
      this.h2 = (this.h2 + c) >>> 0; this.h3 = (this.h3 + d) >>> 0;
      this.h4 = (this.h4 + e) >>> 0; this.h5 = (this.h5 + f) >>> 0;
      this.h6 = (this.h6 + g) >>> 0; this.h7 = (this.h7 + h) >>> 0;
    }
    update(bytes) {
      let off = 0;
      const len = bytes.length;
      this.totalBytes += len;
      if (this.bufLen > 0) {
        const need = 64 - this.bufLen;
        if (len < need) {
          this.buf.set(bytes, this.bufLen);
          this.bufLen += len;
          return this;
        }
        this.buf.set(bytes.subarray(0, need), this.bufLen);
        this._compress(this.buf, 0);
        this.bufLen = 0;
        off = need;
      }
      while (off + 64 <= len) {
        this._compress(bytes, off);
        off += 64;
      }
      if (off < len) {
        this.buf.set(bytes.subarray(off), 0);
        this.bufLen = len - off;
      }
      return this;
    }
    digestHex() {
      const bitLen = this.totalBytes * 8;
      const hi = Math.floor(bitLen / 0x100000000) >>> 0;
      const lo = bitLen >>> 0;
      this.buf[this.bufLen++] = 0x80;
      if (this.bufLen > 56) {
        this.buf.fill(0, this.bufLen, 64);
        this._compress(this.buf, 0);
        this.bufLen = 0;
      }
      this.buf.fill(0, this.bufLen, 56);
      this.buf[56] = (hi >>> 24) & 0xff; this.buf[57] = (hi >>> 16) & 0xff;
      this.buf[58] = (hi >>> 8) & 0xff;  this.buf[59] = hi & 0xff;
      this.buf[60] = (lo >>> 24) & 0xff; this.buf[61] = (lo >>> 16) & 0xff;
      this.buf[62] = (lo >>> 8) & 0xff;  this.buf[63] = lo & 0xff;
      this._compress(this.buf, 0);
      return [this.h0, this.h1, this.h2, this.h3, this.h4, this.h5, this.h6, this.h7]
        .map(x => x.toString(16).padStart(8, "0"))
        .join("");
    }
  }
  Sha256.K = new Uint32Array([
    0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
    0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
    0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
    0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
    0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
    0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
    0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
    0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2
  ]);
  function sha256Bytes(bytes) {
    return new Sha256().update(bytes).digestHex();
  }
  async function sha256File(file, onProgress) {
    const CHUNK = 8 * 1024 * 1024;
    const hasher = new Sha256();
    const total = file.size || 0;
    if (total === 0) {
      if (onProgress) onProgress(1);
      return hasher.digestHex();
    }
    let offset = 0;
    while (offset < total) {
      const end = Math.min(total, offset + CHUNK);
      const ab = await file.slice(offset, end).arrayBuffer();
      hasher.update(new Uint8Array(ab));
      offset = end;
      if (onProgress) onProgress(offset / total);
      if (offset < total) await new Promise((r) => setTimeout(r, 0));
    }
    return hasher.digestHex();
  }

  
  function updateSelectionUi() {
    const n = state.selected.size;
    const btnZip = document.getElementById("btn-download-zip");
    const btnMove = document.getElementById("btn-bulk-move");
    const btnCopy = document.getElementById("btn-bulk-copy");
    const btnDel = document.getElementById("btn-bulk-delete");
  const btnHide = document.getElementById("btn-bulk-hide");

    btnZip.style.display = (n > 0 && state.tab !== "trash") ? "inline-flex" : "none";
    btnZip.textContent = `⬇ ${t("web_download_zip")} (${n})`;

    const canEdit = state.trusted && state.tab !== "trash";
    btnMove.style.display = (n > 0 && canEdit) ? "inline-flex" : "none";
    btnMove.textContent = `📦 ${t("web_move_btn")} (${n})`;
    btnCopy.style.display = (n > 0 && canEdit) ? "inline-flex" : "none";
    btnCopy.textContent = `📋 ${t("web_copy_btn")} (${n})`;
    btnDel.style.display = (n > 0 && state.trusted) ? "inline-flex" : "none";
    btnDel.textContent = `🗑 ${t("web_delete_btn")} (${n})`;
if (btnHide) {
  btnHide.style.display = (n > 0 && canEdit) ? "inline-flex" : "none";
  btnHide.textContent = `👁 ${t("web_ctx_hide")} (${n})`;
} const btnToggleSel = document.getElementById("btn-toggle-sel"); if (btnToggleSel) btnToggleSel.textContent = n > 0 ? t("web_clear_sel") : t("web_invert_sel");
  }

  function folderTitleByKey(key) {
    const map = {
      downloads: t("folder_dl_title"),
      camera: t("folder_cam_title"),
      documents: t("folder_doc_title"),
      all: t("folder_all_title")
    };
    return map[key] || key;
  }

  function applyRoleUi() {
    const badge = document.getElementById("role-badge");
    badge.className = "badge " + (state.trusted ? "badge-trusted" : "badge-guest");
    badge.textContent = state.trusted ? t("web_trusted_badge") : t("web_guest_badge");
    document.getElementById("active-folder-label").textContent = "📁 " + folderTitleByKey(state.activeFolder);

    document.getElementById("tab-trash").style.display = state.trusted ? "inline-block" : "none";
    document.getElementById("btn-hidden").style.display = (state.trusted && (state.tab === "files" || state.tab === "gallery")) ? "inline-flex" : "none";
    document.getElementById("btn-hidden").classList.toggle("active", state.showHidden);
    document.getElementById("btn-upload").style.display = (state.trusted && state.tab === "files") ? "inline-flex" : "none";
    document.getElementById("btn-mkdir").style.display = (state.trusted && state.tab === "files") ? "inline-flex" : "none";
    document.getElementById("dropzone").style.display = (state.trusted && state.tab === "files") ? "block" : "none";
  updateClipboardUi();
    document.getElementById("btn-empty-trash").style.display = (state.trusted && state.tab === "trash") ? "inline-flex" : "none"; const selToolbar = document.getElementById("select-toolbar"); if (selToolbar) selToolbar.style.display = (state.tab === "gallery" || state.tab === "trash") ? "none" : "flex";
   const sortSel = document.getElementById("sort-select"); if (sortSel) sortSel.style.display = state.tab === "files" ? "" : "none";
  }

  async function apiOp(op, body) {
    const r = await fetch("/api/op?op=" + encodeURIComponent(op), {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(body || {})
    });
    if (r.status === 401) { window.location.href = "/"; return null; }
    return r.json();
  }

  let _lastItems = []; let _lastOpts = null;
  function renderFileRows(items, opts) {
    _lastItems = items || []; _lastOpts = opts || null;
    const area = document.getElementById("content-area");
    if (!items || !items.length) {
      area.innerHTML = `<div class="empty-state">${esc(t("web_no_files"))}</div>`;
      return;
    }
    const list = document.createElement("div");
    list.className = "file-list";

    for (const item of items) {
      const row = document.createElement("div");
      row.className = "file-row" + (state.selected.has(item.rel_path) ? " selected" : "");
      const isDir = !!item.is_dir;

      const cb = document.createElement("input");
      cb.type = "checkbox";
      cb.className = "file-cb";
      cb.checked = state.selected.has(item.rel_path);
      cb.addEventListener("change", () => {
        if (cb.checked) state.selected.add(item.rel_path);
        else state.selected.delete(item.rel_path);
        row.classList.toggle("selected", cb.checked);
        updateSelectionUi();
      });

      let icon;
      if (state.previewEnabled && !isDir && ["img", "image", "vid", "video"].includes(item.kind)) {
            icon = document.createElement("img");
        icon.className = "file-thumb";
        icon.loading = "lazy"; icon.decoding = "async";
        icon.alt = item.name || "";
        icon.src = "/file/" + encPath(item.rel_path) + "?thumb=1";
       const thumbUrl = icon.src; let thumbRetries = 0; icon.onerror = () => { if (thumbRetries < 2) { thumbRetries++; setTimeout(() => { icon.src = withRetry(thumbUrl, thumbRetries); }, thumbRetries * 1000); } else { const fb = document.createElement("div"); fb.className = "file-icon"; fb.innerHTML = fileIconSvg(item.name, isDir, item.kind); icon.replaceWith(fb); } };
      } else {
        icon = document.createElement("div");
      icon.className = "file-icon";
      icon.innerHTML = fileIconSvg(item.name, isDir, item.kind);
      }
      
      const main = document.createElement("div"); const dirOnly = item.rel_path && item.rel_path.includes("/") ? item.rel_path.slice(0, item.rel_path.lastIndexOf("/")) : "";
      main.className = "file-main";
      main.innerHTML = `<div class="file-name">${esc(item.name)}</div>
        <div class="file-sub">${isDir ? "" : esc(item.size_str || "")}${opts && opts.showPath && dirOnly ? (isDir ? "" : " \u2022 ") + esc(dirOnly) : ""}</div>`;
      main.addEventListener("click", () => {
        if (isDir) {
          navigateToDir(item.rel_path, true);
        } else if (["img", "image", "vid", "video", "aud", "audio"].includes(item.kind)) {
          const mediaList = items.filter(it => !it.is_dir && ["img", "image", "vid", "video", "aud", "audio"].includes(it.kind)).map(it => ({ title: it.name, previewUrl: "/file/" + encPath(it.rel_path) + "?preview=1", dlUrl: "/file/" + encPath(it.rel_path), kind: it.kind, rel_path: it.rel_path })); const idx = mediaList.findIndex(m => m.rel_path === item.rel_path); openCinemaList(mediaList, idx >= 0 ? idx : 0);
        } else {
          window.location.href = "/file/" + encPath(item.rel_path);
        }
      });

      const actions = document.createElement("div");
      actions.className = "file-actions";

          const dlBtn = document.createElement("a");
    dlBtn.className = "download-btn";
    if (isDir) {
      dlBtn.href = "/zip?dir=" + encodeURIComponent(item.rel_path);
      dlBtn.title = "ZIP";
    } else {
      dlBtn.href = "/file/" + encPath(item.rel_path) + "?download=1";
      dlBtn.setAttribute("download", item.name);
      dlBtn.title = t("web_ctx_download") || "Download";
    }
    dlBtn.innerHTML = `<svg viewBox="0 0 24 24"><path d="M12 4v11m0 0l-4.5-4.5M12 15l4.5-4.5M5 19h14"/></svg>`;
    dlBtn.addEventListener("click", (e) => e.stopPropagation());
    actions.appendChild(dlBtn);
    row.addEventListener("contextmenu", (ev) => { ev.preventDefault(); openCtxMenu(ev, item); });

      row.append(cb, icon, main, actions);
      list.appendChild(row);
    }
    area.innerHTML = "";
    area.appendChild(list);
  }

  async function loadFiles() {
    state.selected.clear();
    document.getElementById("cb-select-all").checked = false;
    updateSelectionUi();

  const signal = beginFetch();
  scheduleSkeleton("files");
  let data;
  try {
    const sortVal = localStorage.getItem("airshare_sort") || "date_desc";
    const [sKey, sOrder] = sortVal.split("_");
    const r = await fetch(`/api/list?dir=${encodeURIComponent(state.relDir)}&page=${state.page}&sort=${encodeURIComponent(sKey || "date")}&order=${encodeURIComponent(sOrder || "desc")}`, { signal });
    cancelSkeleton();
    if (r.status === 401) { window.location.href = "/"; return; }
    data = await r.json();
  } catch (err) {
    cancelSkeleton();
    if (err && err.name === "AbortError") return;
    throw err;
  }
    state.trusted = !!data.trusted;
    state.showHidden = !!data.show_hidden;
    state.activeFolder = data.active_folder || "downloads";
  state.activePrefix = data.active_prefix || "";
    state.totalPages = data.total_pages || 1;
    applyRoleUi();
    const upBtn = document.getElementById("btn-up-dir");
    if (upBtn) upBtn.style.display = (state.tab === "files" && state.relDir ? "inline-flex" : "none");
    
    const favEl = document.getElementById("favorites-strip");
    if (data.favorites && data.favorites.length && !state.relDir) {
      favEl.style.display = "flex";
      favEl.innerHTML = "";
      for (const f of data.favorites) {
        const chip = document.createElement("button");
        chip.className = "fav-chip";
        chip.type = "button";
        chip.textContent = "★ " + f;
        chip.addEventListener("click", () => {
          navigateToDir(f, true);
        });
        favEl.appendChild(chip);
      }
    } else {
      favEl.style.display = "none";
    }

    const bc = document.getElementById("breadcrumbs");
    bc.style.display = "flex";
    bc.innerHTML = "";
    const rootCrumb = document.createElement("span");
    rootCrumb.className = "crumb";
    rootCrumb.textContent = "🏠 " + folderTitleByKey(state.activeFolder);
    rootCrumb.addEventListener("click", () => { navigateToDir("", true); });
    bc.appendChild(rootCrumb);
    if (state.relDir) {
      let acc = "";
      for (const part of state.relDir.split("/").filter(Boolean)) {
        const sep = document.createElement("span");
        sep.textContent = "›";
        bc.appendChild(sep);
        acc = acc ? acc + "/" + part : part;
        const target = acc;
        const c = document.createElement("span");
        c.className = "crumb";
        c.textContent = part;
        c.addEventListener("click", () => { navigateToDir(target, true); });
        bc.appendChild(c);
      }
    }

    renderFileRows(data.items || [], { showPath: false });
    renderPager(); const ic = document.getElementById("items-count"); if (ic) ic.textContent = t("web_total_items", { count: data.total_items ?? (data.items ? data.items.length : 0) });
  }

  function navigateToDir(dir, push) { state.tab = "files"; state.relDir = String(dir || "").replace(/^\/+|\/+$/g, ""); state.page = 1; syncTabButtons(); if (push) history.pushState({ tab: "files", dir: state.relDir }, "", "#dir=" + encodeURIComponent(state.relDir)); loadFiles(); } window.addEventListener("popstate", (e) => { const st = e.state; if (st && st.tab === "files") { navigateToDir(st.dir || "", false); } else { const h = window.location.hash || ""; navigateToDir(h.startsWith("#dir=") ? decodeURIComponent(h.slice(5)) : "", false); } });
    function renderPager() {
      const pager = document.getElementById("pager");
    if (state.tab !== "files" || state.totalPages <= 1) {
      pager.style.display = "none";
      return;
    }
    pager.style.display = "flex";
    pager.innerHTML = "";
    const prev = document.createElement("button");
    prev.className = "btn";
    prev.textContent = "←";
    prev.disabled = state.page <= 1;
    prev.addEventListener("click", () => { state.page--; loadFiles(); });

    const info = document.createElement("span");
    info.style.fontSize = "13px";
    info.style.color = "var(--muted)";
    info.textContent = `${state.page} / ${state.totalPages}`;

    const next = document.createElement("button");
    next.className = "btn";
    next.textContent = "→";
    next.disabled = state.page >= state.totalPages;
    next.addEventListener("click", () => { state.page++; loadFiles(); });

    pager.append(prev, info, next);
  }

  async function loadGallery(reset) {
    if (reset) {
      state.galleryOffset = 0;
      state.galleryGroups = [];
    }
    state.selected.clear();
    updateSelectionUi();
    applyRoleUi();
    document.getElementById("breadcrumbs").style.display = "none";
    document.getElementById("favorites-strip").style.display = "none";
    document.getElementById("pager").style.display = "none";

  const url = `/api/gallery?album=${encodeURIComponent(state.galleryAlbum)}&offset=${state.galleryOffset}&limit=240`;
  const signal = beginFetch();
  if (reset) scheduleSkeleton("gallery");
  let data;
  try {
    const r = await fetch(url, { signal });
    cancelSkeleton();
    if (r.status === 401) { window.location.href = "/"; return; }
    data = await r.json();
  } catch (err) {
    cancelSkeleton();
    if (err && err.name === "AbortError") return;
    throw err;
  }
    state.galleryAlbums = data.albums || [];
    state.galleryHasMore = !!data.has_more;
    state.galleryOffset += 240;

    for (const g of (data.groups || [])) {
      const existing = state.galleryGroups.find(x => x.date === g.date);
      if (existing) existing.items.push(...g.items);
      else state.galleryGroups.push({ date: g.date, items: [...g.items] });
    }
    renderGallery(data.all_total || 0); updateClipboardUi(); const ic = document.getElementById("items-count"); if (ic) ic.textContent = t("web_total_items", { count: data.all_total || 0 });
  }

  function renderGallery(allTotal) {
    const area = document.getElementById("content-area");
    area.innerHTML = "";

    const albumBar = document.createElement("div");
    albumBar.className = "album-bar";

    const allPill = document.createElement("button");
    allPill.className = "album-pill" + (state.galleryAlbum === "" ? " active" : "");
    allPill.type = "button";
    allPill.textContent = `${t("web_all_albums")} (${allTotal})`;
    allPill.addEventListener("click", () => { state.galleryAlbum = ""; loadGallery(true); });
    albumBar.appendChild(allPill);
    const visAlbums = state.galleryAlbums.filter(alb => !alb.hidden || state.showHidden);
    const maxVisible = state.galleryExpanded ? visAlbums.length : 3;
    for (const alb of visAlbums.slice(0, maxVisible)) {
      const p = document.createElement("button");
      p.className = "album-pill" + (state.galleryAlbum === alb.name ? " active" : "") + (alb.hidden ? " album-hidden" : "");
      p.type = "button";
      p.innerHTML = `<span>${esc(alb.name)} (${alb.count})</span>`;
      p.addEventListener("click", () => { state.galleryAlbum = alb.name; loadGallery(true); });

      if (state.trusted) {
        const hx = document.createElement("span");
        hx.className = "album-hide-x";
        hx.title = alb.hidden ? t("web_unhide_album") : t("web_hide_album");
        hx.textContent = alb.hidden ? "👁" : "✕";
        hx.addEventListener("click", async (ev) => {
          ev.stopPropagation();
          await apiOp("toggle_album", { album: alb.name });
          if (state.galleryAlbum === alb.name) state.galleryAlbum = "";
          loadGallery(true);
        });
        p.appendChild(hx);
      }
      albumBar.appendChild(p);
    }
    if (visAlbums.length > 3) {
      const moreBtn = document.createElement("button");
      moreBtn.className = "album-pill album-more-btn";
      moreBtn.type = "button";
      moreBtn.textContent = state.galleryExpanded ? "\u25b2" : "\u2022\u2022\u2022";
      moreBtn.addEventListener("click", () => { state.galleryExpanded = !state.galleryExpanded; renderGallery(allTotal); });
      albumBar.appendChild(moreBtn);
    }
    area.appendChild(albumBar);
    if (!state.galleryGroups.length) {
      const empty = document.createElement("div");
      empty.className = "empty-state";
      empty.textContent = t("web_no_media");
      area.appendChild(empty);
      return;
    }

    for (const group of state.galleryGroups) {
      const h = document.createElement("div");
      h.className = "gallery-date-head";
      h.textContent = group.date;
      area.appendChild(h);

      const grid = document.createElement("div");
      grid.className = "gallery-grid";
      for (const item of group.items) {
        const card = document.createElement("div");
        card.className = "media-card" + (state.selected.has(item.rel_path) ? " selected" : "");
        const thumbUrl = `/media/thumb/${encPath(item.rel_path)}`;
        const rawUrl = `/media/raw/${encPath(item.rel_path)}`;
        card.innerHTML = `<img loading="lazy" decoding="async" draggable="false" src="${thumbUrl}" alt="${esc(item.name)}">
          ${(item.kind === "vid" || item.kind === "video") ? '<div class="video-badge">▶</div>' : ""}
          <div class="media-meta">${esc(item.name)}</div>`; const cb = document.createElement("input"); cb.type = "checkbox"; cb.className = "file-cb media-cb"; cb.checked = state.selected.has(item.rel_path); cb.addEventListener("click", (ev) => ev.stopPropagation()); cb.addEventListener("change", () => { if (cb.checked) state.selected.add(item.rel_path); else state.selected.delete(item.rel_path); card.classList.toggle("selected", cb.checked); updateSelectionUi(); }); card.prepend(cb);
         const gImg = card.querySelector("img"); if (gImg) { let gRetries = 0; gImg.onerror = () => { if (gRetries < 2) { gRetries++; setTimeout(() => { gImg.src = withRetry(thumbUrl, gRetries); }, gRetries === 1 ? 1000 : 2000); } else { const fb = document.createElement("div"); fb.className = "file-icon"; fb.innerHTML = fileIconSvg(item.name, false, item.kind); gImg.replaceWith(fb); } }; }
        card.addEventListener("click", () => { const list = state.galleryGroups.flatMap(g => g.items.map(it => { const r = "/media/raw/" + encPath(it.rel_path); return { title: it.name, previewUrl: r + "?preview=1", dlUrl: r, kind: it.kind, rel_path: it.rel_path }; })); const idx = list.findIndex(m => m.rel_path === item.rel_path); openCinemaList(list, idx >= 0 ? idx : 0); });
        card.addEventListener("contextmenu", (ev) => openCtxMenu(ev, item, { mode: "gallery" })); grid.appendChild(card);
      }
      area.appendChild(grid);
    }

    if (state.galleryHasMore) {
      const wrap = document.createElement("div");
      wrap.className = "load-more-wrap";
      const btn = document.createElement("button");
      btn.className = "btn btn-primary";
      btn.type = "button";
      btn.textContent = t("web_load_more");
      btn.addEventListener("click", () => loadGallery(false));
      wrap.appendChild(btn);
      area.appendChild(wrap);
    }
  }

  async function loadRecent() {
    state.selected.clear();
    updateSelectionUi();
    applyRoleUi();
    document.getElementById("breadcrumbs").style.display = "none";
    document.getElementById("favorites-strip").style.display = "none";
    document.getElementById("pager").style.display = "none";

  const signal = beginFetch();
  scheduleSkeleton("recent");
  let data;
  try {
    const r = await fetch("/api/recent", { signal });
    cancelSkeleton();
    if (r.status === 401) { window.location.href = "/"; return; }
    data = await r.json();
  } catch (err) {
    cancelSkeleton();
    if (err && err.name === "AbortError") return;
    throw err;
  }
    const resList = data.items || data.results || []; renderFileRows(resList, { showPath: true }); const ic = document.getElementById("items-count"); if (ic) ic.textContent = t("web_total_items", { count: resList.length });
  }

  async function loadTrash() {
    state.selected.clear();
    updateSelectionUi();
    applyRoleUi();
    document.getElementById("breadcrumbs").style.display = "none";
    document.getElementById("favorites-strip").style.display = "none";
    document.getElementById("pager").style.display = "none";

  const signal = beginFetch();
  scheduleSkeleton("trash");
  let data;
  try {
    const r = await fetch("/api/trash", { signal });
    cancelSkeleton();
    if (r.status === 401) { window.location.href = "/"; return; }
    data = await r.json();
  } catch (err) {
    cancelSkeleton();
    if (err && err.name === "AbortError") return;
    throw err;
  }
    const area = document.getElementById("content-area");
    const items = data.items || []; const ic = document.getElementById("items-count"); if (ic) ic.textContent = t("web_total_items", { count: items.length });
    const et = document.getElementById("btn-empty-trash"); if (et) et.style.display = (state.trusted && items.length > 0) ? "inline-flex" : "none";
    if (!items.length) {
      area.innerHTML = `<div class="empty-state">${esc(t("web_trash_empty"))}</div>`;
      return;
    }

    const hint = document.createElement("div");
    hint.className = "status-box";
    hint.textContent = t("web_open_trash_hint");

    const list = document.createElement("div");
    list.className = "file-list";

    for (const item of items) {
      const row = document.createElement("div");
      row.className = "file-row"; row.addEventListener("contextmenu", (ev) => { ev.preventDefault(); openCtxMenu(ev, item, { mode: "trash" }); });
      const icon = document.createElement("div");
      icon.className = "file-icon";
      icon.innerHTML = fileIconSvg(item.name, item.is_dir, "");
      const main = document.createElement("div");
      main.className = "file-main";
      main.innerHTML = `<div class="file-name">${esc(item.name)}</div>
        <div class="file-sub">${esc(item.size_str)} • ${esc(item.orig_rel)}</div>`;

      const actions = document.createElement("div");
      actions.className = "file-actions";

      const bRest = document.createElement("button");
      bRest.className = "btn";
      bRest.type = "button";
      bRest.textContent = "↩";
      bRest.addEventListener("click", async () => {
        await apiOp("restore", { ids: [item.id] });
        toast(t("web_restored"));
        loadTrash();
      });

      const bPurge = document.createElement("button");
      bPurge.className = "btn btn-danger";
      bPurge.type = "button";
      bPurge.textContent = "✕";
      bPurge.addEventListener("click", async () => {
        await apiOp("purge", { ids: [item.id] });
        toast(t("web_purged"));
        loadTrash();
      });

      actions.append(bRest, bPurge);
      row.append(icon, main, actions);
      list.appendChild(row);
    }

    area.innerHTML = "";
    area.append(hint, list);
  }

  let searchDebounce = null;
  async function runSearch(q, page = 1) {
    if (!q) { reloadCurrentTab(); return; }
    state.selected.clear();
    updateSelectionUi();
    document.getElementById("breadcrumbs").style.display = "none";
    document.getElementById("favorites-strip").style.display = "none";
    const pager = document.getElementById("pager");
  if (pager) pager.style.display = "none";
  const signal = beginFetch();
  scheduleSkeleton("search");
  let data;
  try {
    const r = await fetch("/api/search?q=" + encodeURIComponent(q) + "&page=" + page + "&limit=150", { signal });
    cancelSkeleton();
    if (r.status === 401) { window.location.href = "/"; return; }
    data = await r.json();
  } catch (err) {
    cancelSkeleton();
    if (err && err.name === "AbortError") return;
    throw err;
  }
    const resList = data.results || [];
  renderFileRows(resList, { showPath: true });
  const total = data.total ?? resList.length;
  const curPage = data.page || page;
  const totalPages = data.total_pages || 1;
  const ic = document.getElementById("items-count");
  if (ic) ic.textContent = t("web_total_items", { count: total });
  if (pager && totalPages > 1) {
    pager.style.display = "flex";
    pager.innerHTML = "";
    const prev = document.createElement("button");
    prev.className = "btn";
    prev.textContent = "←";
    prev.disabled = curPage <= 1;
    prev.addEventListener("click", () => runSearch(q, curPage - 1));
    const info = document.createElement("span");
    info.style.fontSize = "13px";
    info.style.color = "var(--muted)";
    info.textContent = `${curPage} / ${totalPages}`;
    const next = document.createElement("button");
    next.className = "btn";
    next.textContent = "→";
    next.disabled = curPage >= totalPages;
    next.addEventListener("click", () => runSearch(q, curPage + 1));
    pager.append(prev, info, next);
  }
  }

  async function uploadFiles(fileList) {
    if (!state.trusted || !fileList || !fileList.length) return;
    const prog = document.getElementById("upload-progress");
    const statusTxt = document.getElementById("upload-status-text");
    const fill = document.getElementById("upload-fill");
    prog.style.display = "block";
    let ok = 0;
    let failed = 0;

    try {
      for (let i = 0; i < fileList.length; i++) {
        const f = fileList[i];
        try {
          statusTxt.textContent = `${f.name} (${i + 1}/${fileList.length})...`;
          fill.style.width = "2%";
          const sha = await sha256File(f, (pct) => {
            const p = Math.round(pct * 100);
            fill.style.width = Math.max(2, Math.round(pct * 20)) + "%";
            const lbl = t("web_hashing", { pct: p });
            const hashText = lbl && lbl !== "web_hashing" ? lbl : `SHA-256 ${p}%`;
            statusTxt.textContent = `${f.name} (${i + 1}/${fileList.length}) • ${hashText}`;
          });

          statusTxt.textContent = `${f.name} (${i + 1}/${fileList.length})`;
          const verified = await new Promise((resolve, reject) => {
            const xhr = new XMLHttpRequest();
            xhr.open("POST", `/upload?dir=${encodeURIComponent(state.relDir)}&name=${encodeURIComponent(f.name)}`);
            if (sha) xhr.setRequestHeader("X-AirShare-SHA256", sha);
            xhr.upload.onprogress = (ev) => {
              if (ev.lengthComputable && ev.total > 0) {
                fill.style.width = (20 + Math.round((ev.loaded / ev.total) * 80)) + "%";
              }
            };
            xhr.onload = () => {
              if (xhr.status >= 200 && xhr.status < 300) {
                resolve(xhr.getResponseHeader("X-Verified-SHA256") || "");
              } else {
                reject(new Error(xhr.responseText || ("HTTP " + xhr.status)));
              }
            };
            xhr.onerror = () => reject(new Error("Upload failed"));
            xhr.send(f);
          });

          if (verified && sha && verified.toLowerCase() !== sha.toLowerCase()) {
            throw new Error("SHA-256 mismatch: " + f.name);
          }
          ok++;
        } catch (err) {
          failed++;
          console.warn("upload failed", f && f.name, err);
          toast(`${f.name}: ${(err && err.message) || t("web_upload_err") || "Upload error"}`);
        }
      }
    } finally {
      prog.style.display = "none";
      fill.style.width = "0%";
    }

    if (failed > 0) {
      const partial = t("web_upload_partial", { ok, failed });
      toast(partial && partial !== "web_upload_partial" ? partial : `Uploaded: ${ok}, failed: ${failed}`);
    } else if (ok > 0) {
      toast(t("uploaded", { file: ok + " file(s)" }));
    }
    loadFiles();
  }

  let inputModalCb = null;

  function openInputModal(title, initialVal, onSubmit) {
    inputModalCb = onSubmit;
    document.getElementById("inp-modal-title").textContent = title;
    const field = document.getElementById("inp-modal-field");
    field.value = initialVal || "";
    const cancelBtn = document.getElementById("inp-modal-cancel");
    if (cancelBtn) cancelBtn.textContent = t("web_del_no"); const okBtn = document.getElementById("inp-modal-ok"); if (okBtn) okBtn.textContent = "OK";
    document.getElementById("modal-input").classList.add("open");
    setTimeout(() => { field.focus(); field.select(); }, 50);
  }

  function closeInputModal() {
    document.getElementById("modal-input").classList.remove("open");
    inputModalCb = null;
  }

  function openEmptyTrashModal() {
    state.pendingDeleteAction = "empty_trash";
    document.getElementById("del-modal-title").textContent = t("web_empty_trash");
    document.getElementById("del-modal-hint").textContent = t("web_empty_trash_confirm");
    document.getElementById("del-cancel").textContent = t("web_del_no");
    document.getElementById("del-confirm").textContent = t("web_del_yes");
    document.getElementById("modal-delete").classList.add("open");
  }

  function openDeleteModal(paths, base) {
    state.pendingDeleteAction = "delete";
    state.pendingDeletePaths = paths;
  state.pendingDeleteBase = base || "";
    const title = paths.length === 1
      ? t("web_del_title_one")
      : t("web_del_title_many", { n: paths.length });
    document.getElementById("del-modal-title").textContent = title;
    document.getElementById("del-modal-hint").textContent = t("web_del_hint");
    document.getElementById("del-cancel").textContent = t("web_del_no");
    document.getElementById("del-confirm").textContent = t("web_del_yes");
    document.getElementById("modal-delete").classList.add("open");
  }

  async function openFolderPicker(mode, paths) {
    state.pickerMode = mode;
    state.pickerPaths = paths;
    state.pickerDest = "";
    document.getElementById("picker-title").textContent = t("web_choose_folder");
    document.getElementById("picker-cancel").textContent = t("web_del_no");
    document.getElementById("picker-confirm").textContent = mode === "copy" ? t("web_copy_here") : t("web_move_here");

    const listEl = document.getElementById("picker-list");
    listEl.innerHTML = "...";
    document.getElementById("modal-folder-picker").classList.add("open");

    const r = await fetch("/api/folders");
    const data = await r.json();
    listEl.innerHTML = "";
    for (const f of (data.folders || [])) {
      const btn = document.createElement("button");
      btn.type = "button";
      btn.className = "folder-opt" + (f.rel === state.pickerDest ? " selected" : "");
      btn.textContent = "📁 " + f.label;
      btn.addEventListener("click", () => {
        state.pickerDest = f.rel;
        listEl.querySelectorAll(".folder-opt").forEach(x => x.classList.remove("selected"));
        btn.classList.add("selected");
      });
      listEl.appendChild(btn);
    }
  }

 
 let _ambilightEnabled = true;
let _ambilightRaf = 0;
let _cinemaMediaEl = null;

function formatCinemaTime(sec) {
  if (!isFinite(sec) || sec < 0) return "0:00";
  const m = Math.floor(sec / 60);
  const s = Math.floor(sec % 60);
  return m + ":" + (s < 10 ? "0" : "") + s;
}

function stopCinemaMedia() {
  if (_ambilightRaf) { cancelAnimationFrame(_ambilightRaf); _ambilightRaf = 0; }
  if (_cinemaMediaEl) {
    try { _cinemaMediaEl.pause(); _cinemaMediaEl.removeAttribute("src"); _cinemaMediaEl.load(); } catch (_) {}
    _cinemaMediaEl = null;
  }
  const body = document.getElementById("cinema-body");
  if (body) {
    body.querySelectorAll("video,audio").forEach((m) => {
      try { m.pause(); m.removeAttribute("src"); m.load(); } catch (_) {}
    });
    body.innerHTML = "";
  }
  const modal = document.getElementById("modal-cinema");
  if (modal) modal.classList.remove("open");
  if (document.fullscreenElement) {
    try { document.exitFullscreen(); } catch (_) {}
  }
}

function openCinemaList(list, idx) { state.cinemaList = Array.isArray(list) ? list : []; state.cinemaIdx = idx >= 0 && idx < state.cinemaList.length ? idx : 0; const entry = state.cinemaList[state.cinemaIdx]; if (!entry) return; if (entry.previewUrl) openCinema(entry.title, entry.previewUrl, entry.dlUrl, entry.kind); else openCinema(entry); } function stepCinema(delta) { if (!state.cinemaList || state.cinemaList.length < 2) return; const n = state.cinemaList.length; state.cinemaIdx = ((state.cinemaIdx || 0) + delta + n) % n; const entry = state.cinemaList[state.cinemaIdx]; if (entry.previewUrl) openCinema(entry.title, entry.previewUrl, entry.dlUrl, entry.kind); else openCinema(entry); } function openCinema(title, previewUrl, dlUrl, kind) {
  if (typeof title === "object" && title !== null) {
    const item = title;
    title = item.name || "";
    previewUrl = "/file/" + encPath(item.rel_path);
    dlUrl = previewUrl + "?download=1";
    kind = item.kind || "other";
  }
  stopCinemaMedia();
  const modal = document.getElementById("modal-cinema");
  const body = document.getElementById("cinema-body");
  const titleEl = document.getElementById("cinema-title");
  const dlEl = document.getElementById("cinema-dl");
  const ambCanvas = document.getElementById("ambilightCanvas");
  const ambBtn = document.getElementById("cinema-ambient-btn");
  const controls = document.getElementById("cinema-controls");
  const playBtn = document.getElementById("c-play");
  const seekEl = document.getElementById("c-seek");
  const timeEl = document.getElementById("c-time");
  const speedBtn = document.getElementById("c-speed");
  const fsBtn = document.getElementById("c-fs");
  const closeBtn = document.getElementById("cinema-close"); const prevBtn = document.getElementById("cinema-prev"); const nextBtn = document.getElementById("cinema-next"); const showNav = !!(state.cinemaList && state.cinemaList.length > 1); if (prevBtn) prevBtn.style.display = showNav ? "flex" : "none"; if (nextBtn) nextBtn.style.display = showNav ? "flex" : "none";

  if (titleEl) titleEl.textContent = title || "";
  if (dlEl) { const u = dlUrl || "#"; dlEl.href = (u !== "#" && !u.includes("download=1")) ? (u + (u.includes("?") ? "&" : "?") + "download=1") : u; dlEl.setAttribute("download", title || ""); }
  if (closeBtn) closeBtn.onclick = stopCinemaMedia;

  if (ambCanvas) {
    ambCanvas.width = 64;
    ambCanvas.height = 36;
    ambCanvas.classList.toggle("amb-off", !_ambilightEnabled);
  }
  if (ambBtn) {
    ambBtn.classList.toggle("active", _ambilightEnabled);
    ambBtn.onclick = () => {
      _ambilightEnabled = !_ambilightEnabled;
      ambBtn.classList.toggle("active", _ambilightEnabled);
      if (ambCanvas) {
        ambCanvas.classList.toggle("amb-off", !_ambilightEnabled);
        if (!_ambilightEnabled) ambCanvas.getContext("2d").clearRect(0, 0, 64, 36); else if (_cinemaMediaEl) { try { ambCanvas.getContext("2d").drawImage(_cinemaMediaEl, 0, 0, 64, 36); } catch (_) {} }
      }
    };
  }

  if (kind === "img" || kind === "image") {
    if (controls) controls.style.display = "none";
    const img = document.createElement("img");
    img.className = "cinema-media";
    img.src = previewUrl;
    img.onload = () => {
      if (_ambilightEnabled && ambCanvas) {
        try { ambCanvas.getContext("2d").drawImage(img, 0, 0, 64, 36); } catch (_) {}
      }
    };
    body.appendChild(img);
  } else if (kind === "vid" || kind === "video" || kind === "aud" || kind === "audio") {
    const isVid = kind === "vid" || kind === "video";
    const m = document.createElement(isVid ? "video" : "audio");
    m.className = "cinema-media";
    m.autoplay = true;
    if (isVid) m.playsInline = true;
    m.controls = true;
      if (controls) controls.style.display = "none";
    m.id = "mainVideo"; m.preload = "auto"; m.addEventListener("error", () => {
        const vErr = t("web_video_error") || "Video codec/stream error - try Download";
        toast(vErr);
        body.innerHTML = `<div class="cinema-error-box"><p>${esc(vErr)}</p><a class="btn primary" href="${esc(dlUrl)}" download>${esc(t("web_ctx_download") || "Download")}</a></div>`;
        }); m.src = previewUrl;
    _cinemaMediaEl = m;
    body.appendChild(m); m.play().catch(() => {}); if (isVid) { const pipBtn = document.getElementById("c-pip"); if (pipBtn) { pipBtn.style.display = document.pictureInPictureEnabled ? "" : "none"; pipBtn.onclick = async () => { if (m.readyState < 1) { toast("Video is loading..."); return; } try { if (document.pictureInPictureElement) await document.exitPictureInPicture(); else if (m.requestPictureInPicture) await m.requestPictureInPicture(); } catch (e) { toast("PiP error: " + (e && e.message ? e.message : e)); } }; } const miniBtn = document.getElementById("c-mini"); const cardEl = document.getElementById("cinema-card"); if (miniBtn && cardEl) { cardEl.classList.remove("mini-mode"); miniBtn.onclick = () => cardEl.classList.toggle("mini-mode"); } const resBox = document.getElementById("cinema-resume"); const resTxt = document.getElementById("c-resume-text"); const resBtn = document.getElementById("c-resume-btn"); const posKey = "airshare_pos_" + title; if (resBox) resBox.style.display = "none"; let savedPos = 0; try { savedPos = parseFloat(localStorage.getItem(posKey) || "0"); } catch (_) {} if (savedPos > 5 && resBox && resTxt && resBtn) { const mm = Math.floor(savedPos / 60), ss = String(Math.floor(savedPos % 60)).padStart(2, "0"); resTxt.textContent = mm + ":" + ss; resBox.style.display = "flex"; resBtn.onclick = () => { m.currentTime = savedPos; resBox.style.display = "none"; }; } m.addEventListener("timeupdate", () => { if (m.currentTime > 5) try { localStorage.setItem(posKey, String(Math.floor(m.currentTime))); } catch (_) {} }); }

    if (controls) {
      controls.style.display = "none";
      const speeds = [1, 1.25, 1.5, 2, 0.5];
      let sIdx = 0;
      if (speedBtn) {
        speedBtn.textContent = "1x";
        speedBtn.onclick = () => {
          sIdx = (sIdx + 1) % speeds.length;
          m.playbackRate = speeds[sIdx];
          speedBtn.textContent = speeds[sIdx] + "x";
        };
      }
      if (playBtn) {
        playBtn.textContent = "⏸";
        playBtn.onclick = () => { if (m.paused) m.play(); else m.pause(); };
      }
      if (seekEl) {
        seekEl.value = 0;
        seekEl.oninput = () => {
          const seekMax = Number(seekEl.max) || 1000; if (m.duration) m.currentTime = (Number(seekEl.value) / seekMax) * m.duration;
        };
      }
      if (timeEl) timeEl.textContent = "0:00 / 0:00";
      if (fsBtn) {
        fsBtn.onclick = () => {
          if (document.fullscreenElement) document.exitFullscreen();
          else (modal.querySelector(".cinema-stage") || modal).requestFullscreen().catch(() => {});
        };
      }
      m.addEventListener("timeupdate", () => {
        const seekMax = (seekEl && Number(seekEl.max)) || 1000; if (seekEl && m.duration) seekEl.value = String((m.currentTime / m.duration) * seekMax);
        if (timeEl) timeEl.textContent = formatCinemaTime(m.currentTime) + " / " + formatCinemaTime(m.duration);
      });
      m.addEventListener("pause", () => { if (playBtn) playBtn.textContent = "▶"; });
    }
    let lastDraw = 0;
    const drawAmb = (now) => {
      if (_cinemaMediaEl !== m) return;
      if (!m.paused && !m.ended) {
        if (isVid && _ambilightEnabled && ambCanvas && now - lastDraw >= 250) {
          lastDraw = now;
          try { ambCanvas.getContext("2d").drawImage(m, 0, 0, 64, 36); } catch (_) {}
        }
        _ambilightRaf = requestAnimationFrame(drawAmb);
      }
    };
    m.addEventListener("play", () => {
      if (playBtn) playBtn.textContent = "⏸";
      if (isVid) _ambilightRaf = requestAnimationFrame(drawAmb);
    });
      const drawAmbNow = () => { if (isVid && _ambilightEnabled && ambCanvas) { try { ambCanvas.getContext("2d").drawImage(m, 0, 0, 64, 36); } catch (_) {} } };
      m.addEventListener("loadeddata", drawAmbNow);
      m.addEventListener("seeked", drawAmbNow);
  }
  if (modal) modal.classList.add("open");
}

function hideCtxMenu() {
  const m = document.getElementById("ctxMenu");
  if (m) m.style.display = "none";
}

function openCtxMenu(ev, item, opts = {}) {
  if (ev && ev.preventDefault) { ev.preventDefault(); ev.stopPropagation(); }
  const m = document.getElementById("ctxMenu");
  if (!m) return;
  const isDir = item.kind === "dir" || item.is_dir;
  const canEdit = !!(state.trusted && state.tab !== "trash");
  const canFav = !!(state.trusted && isDir);
  m.innerHTML = "";
  const addItem = (label, fn, danger = false) => {
    const btn = document.createElement("button");
    btn.className = "ctx-item" + (danger ? " danger" : "");
    btn.textContent = label;
    btn.onclick = (e) => { e.stopPropagation(); hideCtxMenu(); fn(); };
    m.appendChild(btn);
  };
  const addSep = () => { const d = document.createElement("div"); d.className = "ctx-sep"; m.appendChild(d); };
  if (opts && opts.mode === "trash") { addItem("↩ " + t("web_trash_restore"), async () => { await apiOp("restore", { ids: [item.id] }); toast(t("web_restored")); loadTrash(); }); addItem("🗑 " + t("web_trash_purge"), async () => { await apiOp("purge", { ids: [item.id] }); toast(t("web_purged")); loadTrash(); }, true); } else if (opts && opts.mode === "gallery") { addItem("👁 " + t("web_ctx_open"), () => { const list = state.galleryGroups.flatMap(g => g.items.map(it => { const r = "/media/raw/" + encPath(it.rel_path); return { title: it.name, previewUrl: r + "?preview=1", dlUrl: r, kind: it.kind, rel_path: it.rel_path }; })); const idx = list.findIndex(m => m.rel_path === item.rel_path); if (idx >= 0) openCinemaList(list, idx); else { const r = "/media/raw/" + encPath(item.rel_path); openCinema(item.name, r + "?preview=1", r, item.kind); } }); const targets = (state.selected.size > 0 && state.selected.has(item.rel_path)) ? Array.from(state.selected) : [item.rel_path]; if (targets.length > 1) { addItem("⬇ " + t("web_download_zip") + " (" + targets.length + ")", () => { const qs = targets.map(p => "p=" + encodeURIComponent(p)).join("&"); window.location.href = "/download_selected?" + qs; }); } else { addItem("⬇ " + t("web_ctx_download"), () => { window.location.href = "/media/raw/" + encPath(item.rel_path) + "?download=1"; }); } if (state.trusted) { addSep(); if (state.clipboard && state.galleryAlbum) { const clip = state.clipboard; addItem("📥 " + t(clip.mode === "copy" ? "web_copy_here" : "web_move_here") + " (" + clip.paths.length + ")", () => pasteClipboardHere()); addSep(); } addItem("📁 " + (t("web_ctx_move") || "Move"), () => setClipboard("move", targets)); addItem("📋 " + (t("web_ctx_copy") || "Copy"), () => setClipboard("copy", targets)); addSep(); addItem("🗑️ " + (t("web_ctx_trash") || "Delete"), () => openDeleteModal(targets),"root"); } } else {
    if (state.trusted && state.tab === "files" && state.clipboard) {
    const clip = state.clipboard;
    addItem("📥 " + t(clip.mode === "copy" ? "web_copy_here" : "web_move_here") + " (" + clip.paths.length + ")", () => pasteClipboardHere());
    addSep();
  }
  if (isDir) {
    addItem("📂 " + (t("web_ctx_open") || "Open"), () => navigateToDir(item.rel_path, true));
    addItem("⬇ ZIP", () => { window.location.href = "/zip?dir=" + encodeURIComponent(item.rel_path); });
  } else {
    addItem("👁 " + (t("web_ctx_open") || "Open"), () => {
      const k = item.kind || "other";
      if (k === "img" || k === "image" || k === "vid" || k === "video" || k === "aud" || k === "audio") openCinema(item);
      else window.open("/file/" + encPath(item.rel_path), "_blank");
    });
    addItem("⬇ " + (t("web_ctx_download") || "Download"), () => {
      const a = document.createElement("a");
      a.href = "/file/" + encPath(item.rel_path) + "?download=1";
      a.setAttribute("download", item.name);
      document.body.appendChild(a); a.click(); a.remove();
    });
    addItem("🔐 SHA-256", () => showSha(item.rel_path));
  }
  if (canFav) {
    addItem((item.is_fav ? "★ " : "☆ ") + (t("web_ctx_fav") || "Favorite"), async () => {
      await apiOp("fav", { rel_path: item.rel_path });
      reloadCurrentTab();
    });
  }
  if (canEdit) {
    addSep();
    addItem("✏ " + (t("web_ctx_rename") || "Rename"), async () => {
      openInputModal(t("web_rename_prompt") || "New name:", item.name, async (nw) => {
      if (!nw || nw === item.name) return;
      const res = await apiOp("rename", { path: item.rel_path, new_name: nw });
      if (res && res.ok) reloadCurrentTab();
      else toast((res && res.msg) || "Error");
        });
    });
    addItem("📁 " + (t("web_ctx_move") || "Move"), () => setClipboard("move", [toRootRel(item.rel_path])));
    addItem("📋 " + (t("web_ctx_copy") || "Copy"), () => setClipboard("copy", [toRootRel(item.rel_path])));
    addItem("👁 " + (t("web_ctx_hide") || "Hide"), async () => {
      await apiOp("hide", { rel_path: item.rel_path });
      reloadCurrentTab();
    });
    addSep();
    addItem("🗑 " + (t("web_ctx_trash") || "Delete"), () => openDeleteModal([item.rel_path]), true);
  }}
  m.style.display = "block";
  const mw = m.offsetWidth || 190, mh = m.offsetHeight || 220;
  const x = Math.min(ev.clientX, window.innerWidth - mw - 8);
  const y = Math.min(ev.clientY, window.innerHeight - mh - 8);
  m.style.left = Math.max(8, x) + "px";
  m.style.top = Math.max(8, y) + "px";
}
document.addEventListener("click", hideCtxMenu);
document.addEventListener("contextmenu", (e) => { if (e.target && e.target.closest && e.target.closest(".media-card, .file-row")) e.preventDefault(); }, true);
  document.addEventListener("keydown", (e) => { if (e.key === "Escape") hideCtxMenu(); });

  function initSkyCanvas() {
    const c = document.getElementById("skyCanvas");
    if (!c) return;
    const ctx = c.getContext("2d");
    if (!ctx) return;
    let w = 0, h = 0, mx = 0, my = 0;
    let lightGrad = null;
    const resize = () => {
      w = c.width = Math.max(window.innerWidth, 1);
      h = c.height = Math.max(window.innerHeight, 1);
      lightGrad = null;
    };
    resize();
    window.addEventListener("resize", resize);
    window.addEventListener("mousemove", e => {
      if (!state.parallaxEnabled) return;
      mx = (e.clientX / Math.max(1, w) - 0.5) * 40;
      my = (e.clientY / Math.max(1, h) - 0.5) * 40;
    });
    window.addEventListener("deviceorientation", e => {
      if (!state.parallaxEnabled || e.gamma == null || e.beta == null) return;
      mx = Math.max(-30, Math.min(30, e.gamma)) * 1.2;
      my = Math.max(-30, Math.min(30, e.beta - 45)) * 1.2;
    });

    const starColors = ["255,255,255", "200,225,255", "255,235,205", "180,210,255", "255,215,240"];
    const ALPHA_STEPS = 8, STAR_N = 260, BUCKETS = starColors.length * ALPHA_STEPS;
    const fillStyles = [];
    for (let ci = 0; ci < starColors.length; ci++) {
      for (let ai = 0; ai < ALPHA_STEPS; ai++) fillStyles.push(`rgba(${starColors[ci]}, ${(0.25 + 0.75 * (ai + 0.5) / ALPHA_STEPS).toFixed(3)})`);
    }
    const stars = Array.from({ length: STAR_N }, () => ({
      x: Math.random(), y: Math.random(), r: Math.random() * 1.7 + 0.4, a: Math.random() * Math.PI * 2,
      s: Math.random() * 0.025 + 0.008, d: Math.random() * 0.8 + 0.2, ci: Math.floor(Math.random() * starColors.length),
    }));
    const bucketOf = new Uint8Array(STAR_N), px = new Float32Array(STAR_N), py = new Float32Array(STAR_N);
    const bucketCount = new Uint16Array(BUCKETS), bucketStart = new Uint16Array(BUCKETS + 1), order = new Uint16Array(STAR_N);

    const meteors = [];
    const spawnMeteor = () => {
      meteors.push({ x: Math.random() * w * 0.8 + w * 0.1, y: Math.random() * h * 0.35, vx: -(Math.random() * 6 + 7), vy: Math.random() * 3 + 3, len: Math.random() * 70 + 60, alpha: 1 });
    };

    const clouds = Array.from({ length: 11 }, () => ({ x: Math.random(), y: Math.random() * 0.55 + 0.05, sc: Math.random() * 0.7 + 0.6, sp: Math.random() * 0.00018 + 0.00008, d: Math.random() * 0.5 + 0.25 }));
    const SPR_W = 128, SPR_H = 72, SPR_OX = 62, SPR_OY = 36;
    let sprite = null;
    const getSprite = () => {
      if (sprite) return sprite;
      sprite = document.createElement("canvas");
      sprite.width = SPR_W; sprite.height = SPR_H;
      const sctx = sprite.getContext("2d");
      if (sctx) {
        sctx.fillStyle = "rgba(255, 255, 255, 0.72)";
        sctx.beginPath();
        sctx.arc(SPR_OX, SPR_OY, 28, 0, Math.PI * 2);
        sctx.arc(SPR_OX + 26, SPR_OY - 8, 22, 0, Math.PI * 2);
        sctx.arc(SPR_OX - 26, SPR_OY - 4, 20, 0, Math.PI * 2);
        sctx.arc(SPR_OX + 46, SPR_OY + 4, 16, 0, Math.PI * 2);
        sctx.arc(SPR_OX - 44, SPR_OY + 6, 15, 0, Math.PI * 2);
        sctx.fill();
      }
      return sprite;
    };

    const draw = (dt) => {
      ctx.clearRect(0, 0, w, h);
      const isLight = document.documentElement.getAttribute("data-theme") === "light";
      if (isLight) {
        if (!lightGrad) { lightGrad = ctx.createLinearGradient(0, 0, 0, h); lightGrad.addColorStop(0, "#cfe4ff"); lightGrad.addColorStop(1, "#f2f7ff"); }
        ctx.fillStyle = lightGrad;
        ctx.fillRect(0, 0, w, h);
        const spr = getSprite();
        for (const cl of clouds) {
          cl.x = (cl.x + cl.sp * dt) % 1.25;
          const cx = (cl.x - 0.12) * w - mx * cl.d;
          const cy = cl.y * h - my * cl.d;
          ctx.drawImage(spr, cx - SPR_OX * cl.sc, cy - SPR_OY * cl.sc, SPR_W * cl.sc, SPR_H * cl.sc);
        }
        return;
      }
      bucketCount.fill(0);
      for (let i = 0; i < STAR_N; i++) {
        const st = stars[i];
        st.a += st.s * dt;
        const alpha = 0.25 + 0.75 * (0.5 + 0.5 * Math.sin(st.a));
        const ai = Math.min(ALPHA_STEPS - 1, ((alpha - 0.25) / 0.75 * ALPHA_STEPS) | 0);
        const b = st.ci * ALPHA_STEPS + ai;
        bucketOf[i] = b; bucketCount[b]++;
        px[i] = ((st.x * w - mx * st.d) % w + w) % w;
        py[i] = ((st.y * h - my * st.d) % h + h) % h;
      }
      bucketStart[0] = 0;
      for (let b = 0; b < BUCKETS; b++) bucketStart[b + 1] = bucketStart[b] + bucketCount[b];
      const fillPos = bucketStart.slice(0, BUCKETS);
      for (let i = 0; i < STAR_N; i++) order[fillPos[bucketOf[i]]++] = i;
      for (let b = 0; b < BUCKETS; b++) {
        if (!bucketCount[b]) continue;
        ctx.fillStyle = fillStyles[b];
        ctx.beginPath();
        for (let k = bucketStart[b]; k < bucketStart[b + 1]; k++) {
          const i = order[k], r = stars[i].r;
          ctx.moveTo(px[i] + r, py[i]);
          ctx.arc(px[i], py[i], r, 0, Math.PI * 2);
        }
        ctx.fill();
      }
      if (Math.random() < 0.008 * dt && meteors.length < 3) spawnMeteor();
      for (let i = meteors.length - 1; i >= 0; i--) {
        const mt = meteors[i];
        const tx = mt.x - mt.vx * (mt.len / 10);
        const ty = mt.y - mt.vy * (mt.len / 10);
        const grad = ctx.createLinearGradient(mt.x, mt.y, tx, ty);
        grad.addColorStop(0, `rgba(255,255,255,${mt.alpha.toFixed(3)})`);
        grad.addColorStop(1, "rgba(180,220,255,0)");
        ctx.strokeStyle = grad;
        ctx.lineWidth = 2;
        ctx.beginPath();
        ctx.moveTo(mt.x, mt.y);
        ctx.lineTo(tx, ty);
        ctx.stroke();
        mt.x += mt.vx * dt;
        mt.y += mt.vy * dt;
        mt.alpha -= 0.015 * dt;
        if (mt.alpha <= 0) meteors.splice(i, 1);
      }
    };

    let last = 0, scrolling = false, scrollTimer = 0;
    window.addEventListener("scroll", () => {
      scrolling = true;
      clearTimeout(scrollTimer);
      scrollTimer = setTimeout(() => { scrolling = false; }, 140);
    }, { passive: true, capture: true });
    const reduceMq = window.matchMedia ? window.matchMedia("(prefers-reduced-motion: reduce)") : null;
    const frame = (now) => {
      if (reduceMq && reduceMq.matches) { draw(0); return; }
      if (document.hidden) { setTimeout(() => requestAnimationFrame(frame), 500); return; }
      if (scrolling || document.body.classList.contains("animating-view") || document.getElementById("modal-cinema")?.classList.contains("open")) {
        setTimeout(() => requestAnimationFrame(frame), 120);
        return;
      }
      const minGap = state.parallaxEnabled ? 33 : 80;
      if (last && now - last < minGap) { requestAnimationFrame(frame); return; }
      const dt = last ? Math.min((now - last) / 16.667, 4) : 1;
      last = now;
      draw(dt);
      requestAnimationFrame(frame);
    };
    requestAnimationFrame(frame);
  }

  async function showSha(relPath) {
    document.getElementById("sha-title").textContent = t("web_sha_title");
    document.getElementById("sha-file").textContent = relPath;
    document.getElementById("sha-value").textContent = "...";
    document.getElementById("sha-close").textContent = t("close");
    document.getElementById("modal-sha").classList.add("open");
    const r = await fetch("/api/hash?path=" + encodeURIComponent(relPath));
    const d = await r.json();
    document.getElementById("sha-value").textContent = d.sha256 || d.error || "Error";
  }

  function syncTabButtons() {
    document.querySelectorAll(".tab-btn").forEach(b => {
      b.classList.toggle("active", b.dataset.tab === state.tab);
    }); const upBtn = document.getElementById("btn-up-dir"); if (upBtn && state.tab !== "files") upBtn.style.display = "none";
  }

  function reloadCurrentTab() {
    if (state.tab === "files") loadFiles();
    else if (state.tab === "gallery") loadGallery(true);
    else if (state.tab === "recent") loadRecent();
    else if (state.tab === "trash") loadTrash();
  }

  document.addEventListener("DOMContentLoaded", () => {
    const savedTheme = localStorage.getItem("airshare_theme") || window.__INIT_THEME__ || "dark";
    document.documentElement.setAttribute("data-theme", savedTheme);
  document.body.classList.remove("dark", "light"); document.body.classList.add(savedTheme); try { initSkyCanvas(); } catch (e) { console.error(e); }
    document.body.classList.toggle("wide-view", state.wideView); history.replaceState({ tab: "files", dir: "" }, "", window.location.pathname + window.location.search);

 const setTxt = (id, val) => { const el = document.getElementById(id); if (el) el.textContent = val; };
    setTxt("btn-logout", "🚪 " + (t("web_logout") || "Logout"));
    document.getElementById("btn-logout")?.addEventListener("click", async () => { 
      try  {
        await fetch("/logout", { method: "POST" });  
    } catch (err) { 
        console.warn("logout failed", err); 
      }
      window.location.href = "/";
      });  
setTxt("btn-wide", "⊞ " + t("web_view_toggle"));
document.getElementById("btn-wide")?.classList.toggle("active", state.wideView);
setTxt("lbl-parallax", "✨ " + t("web_parallax"));
setTxt("tab-files", "📁 " + t("web_tab_files"));
setTxt("tab-gallery", "🖼 " + t("web_tab_gallery"));
setTxt("tab-recent", "🕒 " + t("web_tab_recent"));
setTxt("tab-trash", "🗑 " + t("web_tab_trash"));
const searchEl = document.getElementById("search-input");
if (searchEl) searchEl.placeholder = t("web_search_placeholder");
setTxt("lbl-select-all", t("web_select_all"));
setTxt("btn-upload", "⬆ " + t("web_upload_btn"));
setTxt("btn-mkdir", "+ " + t("web_new_folder"));
setTxt("btn-hidden", "👁 " + t("web_hidden_btn"));
setTxt("btn-empty-trash", "🧹 " + t("web_empty_trash"));
setTxt("dropzone", "⬆ " + t("web_drop_hint"));
setTxt("cinema-ambient-btn", t("web_ambilight"));
setTxt("c-pip", t("web_pip"));
setTxt("c-mini", t("web_mini"));
    setTxt("lbl-preview", t("web_preview"));
    setTxt("btn-up-dir", "↑ " + t("web_up_dir"));
    setTxt("btn-toggle-sel", t("web_invert_sel"));
     
    const langFlags = {
    en: `<svg viewBox="0 0 24 16" width="20" height="14"><rect width="24" height="16" fill="#012169"/><path d="M0,0 L24,16 M24,0 L0,16" stroke="#fff" stroke-width="3"/><path d="M0,0 L24,16 M24,0 L0,16" stroke="#C8102E" stroke-width="1.5"/><path d="M12,0 V16 M0,8 H24" stroke="#fff" stroke-width="5"/><path d="M12,0 V16 M0,8 H24" stroke="#C8102E" stroke-width="3"/></svg>`,
    ru: `<svg viewBox="0 0 24 16" width="20" height="14"><rect width="24" height="5.33" fill="#fff"/><rect y="5.33" width="24" height="5.33" fill="#0039A6"/><rect y="10.67" width="24" height="5.33" fill="#D52B1E"/></svg>`,
    uk: `<svg viewBox="0 0 24 16" width="20" height="14"><rect width="24" height="8" fill="#005BBB"/><rect y="8" width="24" height="8" fill="#FFD500"/></svg>`,
    es: `<svg viewBox="0 0 24 16" width="20" height="14"><rect width="24" height="4" fill="#AA151B"/><rect y="4" width="24" height="8" fill="#F1BF00"/><rect y="12" width="24" height="4" fill="#AA151B"/></svg>`,
    de: `<svg viewBox="0 0 24 16" width="20" height="14"><rect width="24" height="5.33" fill="#000"/><rect y="5.33" width="24" height="5.33" fill="#DD0000"/><rect y="10.67" width="24" height="5.33" fill="#FFCE00"/></svg>`,
    lt: `<svg viewBox="0 0 24 16" width="20" height="14"><rect width="24" height="5.33" fill="#FDB913"/><rect y="5.33" width="24" height="5.33" fill="#006A44"/><rect y="10.67" width="24" height="5.33" fill="#C1272D"/></svg>`
  };
 const cookieLang = (document.cookie.match(/(?:^|;\s*)airshare_lang=([^;]+)/) || [])[1];
const rawLang = (window.__INIT_LANG__ && window.__INIT_LANG__ !== "__INIT_LANG__") ? window.__INIT_LANG__ : (document.documentElement.lang || cookieLang || "en"); const curLang = String(rawLang).trim().toLowerCase().slice(0, 2);
  const langBtn = document.getElementById("lang-btn");
  const langDrop = document.getElementById("lang-dropdown");
  if (langBtn && langDrop) {
     langBtn.innerHTML = (langFlags[curLang] || langFlags.en) + " " + curLang.toUpperCase() + " ▾";
    langDrop.innerHTML = `<div class="lang-header">ЯЗЫК / LANGUAGE</div>`;
    const langNames = { en: "English", es: "Español", de: "Deutsch", lt: "Lietuvių", ru: "Русский", uk: "Українська" };
    for (const code of ["en", "es", "de", "lt", "ru", "uk"]) {
      const svg = langFlags[code];
      const opt = document.createElement("button");
      opt.type = "button";
      opt.className = "lang-opt" + (code === curLang ? " active" : "");
      opt.innerHTML = svg + ` <span>${langNames[code]}</span><span class="lang-radio"></span>`;
      opt.onclick = (e) => {
        e.stopPropagation();
        document.cookie = "airshare_lang=" + code + "; path=/; max-age=31536000";
        window.location.href = "/?lang=" + encodeURIComponent(code);
      };
      langDrop.appendChild(opt);
    }
     langBtn.addEventListener("click", (ev) => {
  ev.stopPropagation();
  langDrop.style.display = langDrop.style.display === "flex" ? "none" : "flex";
});
document.addEventListener("click", () => { langDrop.style.display = "none"; });
  }

 const tToggle = document.getElementById("themeToggle");
if (tToggle) {
  tToggle.checked = document.documentElement.getAttribute("data-theme") !== "light";
  tToggle.addEventListener("change", () => {
    const cur = tToggle.checked ? "dark" : "light";
    document.documentElement.setAttribute("data-theme", cur);
    document.body.classList.remove("dark", "light");
    document.body.classList.add(cur);
    localStorage.setItem("airshare_theme", cur); document.cookie = "airshare_theme=" + cur + "; path=/; max-age=31536000";
  });
}

    document.getElementById("btn-wide").addEventListener("click", () => { document.body.classList.add("animating-view");
      const vh = window.innerHeight || 900;
      const rows = Array.from(document.querySelectorAll(".file-row")).filter(r => {
        const b = r.getBoundingClientRect();
        return b.bottom >= -60 && b.top <= vh + 60;
      });
      const firstRects = rows.map(r => r.getBoundingClientRect());
      state.wideView = !state.wideView;
      document.body.classList.toggle("wide-view", state.wideView);
      document.getElementById("btn-wide").classList.toggle("active", state.wideView);
      localStorage.setItem("airshare_wide", state.wideView ? "1" : "0");
      const moved = [];
      rows.forEach((r, i) => {
        const f = firstRects[i];
        const l = r.getBoundingClientRect();
        const dx = f.left - l.left;
        const dy = f.top - l.top;
        const sx = l.width > 0 ? f.width / l.width : 1;
        const sy = l.height > 0 ? f.height / l.height : 1;
        if (Math.abs(dx) > 0.5 || Math.abs(dy) > 0.5 || Math.abs(sx - 1) > 0.01) {
          r.classList.add("flip-anim");
          r.style.transition = "none";
          r.style.transform = `translate3d(${dx}px, ${dy}px, 0)`;
          moved.push(r);
        }
      });
      if (moved.length) {
void document.body.offsetWidth;
        requestAnimationFrame(() => requestAnimationFrame(() => {
          moved.forEach((r, idx) => {
            r.style.transition = "transform 420ms cubic-bezier(0.22, 1, 0.36, 1)";
r.style.transitionDelay = Math.min(idx, 12) * 12 + "ms";
            r.style.transform = "translate3d(0, 0, 0)";
          });
          setTimeout(() => {
            moved.forEach(r => {
              r.classList.remove("flip-anim");
              r.style.transition = "";
r.style.transitionDelay = "";
              r.style.transform = "";
            }); document.body.classList.remove("animating-view");
          }, 580);
        }));
      } else { document.body.classList.remove("animating-view"); }
    });

 const pToggle = document.getElementById("parallaxToggle");
if (pToggle) {
  pToggle.checked = !!state.parallaxEnabled;
  pToggle.addEventListener("change", () => {
    state.parallaxEnabled = !!pToggle.checked;
    localStorage.setItem("airshare_parallax", state.parallaxEnabled ? "1" : "0");
  });
}  
    const prevToggle = document.getElementById("previewToggle");
        if (prevToggle) {
          prevToggle.checked = !!state.previewEnabled;
          prevToggle.addEventListener("change", () => { state.previewEnabled = !!prevToggle.checked; localStorage.setItem("airshare_preview", state.previewEnabled ? "1" : "0"); if ((state.tab === "files" || state.tab === "recent") && _lastItems && _lastItems.length) renderFileRows(_lastItems, _lastOpts); }); }
        const upBtn = document.getElementById("btn-up-dir"); if (upBtn) upBtn.addEventListener("click", () => { const parts = (state.relDir || "").split("/").filter(Boolean); parts.pop(); navigateToDir(parts.join("/"), true); });
    const toggleSelBtn = document.getElementById("btn-toggle-sel"); if (toggleSelBtn) toggleSelBtn.addEventListener("click", () => { if (state.selected.size > 0) { document.querySelectorAll("#content-area .file-cb").forEach(cb => { cb.checked = false; cb.dispatchEvent(new Event("change")); }); const sa = document.getElementById("cb-select-all"); if (sa) sa.checked = false; } else { document.querySelectorAll("#content-area .file-cb").forEach(cb => { cb.checked = !cb.checked; cb.dispatchEvent(new Event("change")); }); } });

    document.querySelectorAll(".tab-btn").forEach(btn => {
      btn.addEventListener("click", () => {
        state.tab = btn.dataset.tab;
        document.getElementById("search-input").value = "";
        syncTabButtons();
        reloadCurrentTab();
      });
    });

    document.getElementById("search-input").addEventListener("input", (e) => {
      clearTimeout(searchDebounce);
      const q = e.target.value.trim();
      searchDebounce = setTimeout(() => runSearch(q), 260);
    });

    document.getElementById("cb-select-all").addEventListener("change", (e) => {
      const checked = e.target.checked;
      document.querySelectorAll("#content-area .file-cb").forEach((cb) => {
        if (cb.checked !== checked) {
          cb.checked = checked;
          cb.dispatchEvent(new Event("change"));
        }
      });
    });

    document.getElementById("btn-hidden").addEventListener("click", async () => {
      const res = await apiOp("toggle_hidden", {});
      if (res && res.ok) {
        state.showHidden = !!res.show_hidden;
        reloadCurrentTab();
      }
    });

    document.getElementById("btn-mkdir").addEventListener("click", async () => {
      openInputModal(t("web_mkdir_prompt"), "", async (name) => {
      if (!name) return;
      const res = await apiOp("mkdir", { dir: state.relDir, name });
      if (res && res.ok) loadFiles();
      else toast((res && res.msg) || "Error");
      });
    });

    document.getElementById("btn-upload").addEventListener("click", () => document.getElementById("file-input").click());
    document.getElementById("file-input").addEventListener("change", (e) => {
      uploadFiles(e.target.files);
      e.target.value = "";
    });

    const dz = document.getElementById("dropzone");
    dz.addEventListener("click", () => document.getElementById("file-input").click());
    dz.addEventListener("dragover", (e) => { e.preventDefault(); dz.classList.add("dragover"); });
    dz.addEventListener("dragleave", () => dz.classList.remove("dragover"));
    dz.addEventListener("drop", (e) => {
      e.preventDefault();
      dz.classList.remove("dragover");
      uploadFiles(e.dataTransfer.files);
    });
  const hdz = document.getElementById("header-dropzone");
if (hdz) {
  ["dragenter", "dragover"].forEach(ev => hdz.addEventListener(ev, (e) => { e.preventDefault(); hdz.classList.add("drag-over"); }));
  ["dragleave", "drop"].forEach(ev => hdz.addEventListener(ev, (e) => { e.preventDefault(); hdz.classList.remove("drag-over"); }));
  hdz.addEventListener("drop", (e) => { if (state.trusted && e.dataTransfer?.files?.length) uploadFiles(e.dataTransfer.files); });
}
    
    document.getElementById("btn-download-zip").addEventListener("click", () => {
      const qs = Array.from(state.selected).map(p => "p=" + encodeURIComponent(p)).join("&");
      if (qs) window.location.href = "/download_selected?" + qs;
    });

    document.getElementById("btn-bulk-move").addEventListener("click", () => setClipboard("move", Array.from(state.selected)));
    document.getElementById("btn-bulk-copy").addEventListener("click", () => setClipboard("copy", Array.from(state.selected)));
    document.getElementById("btn-bulk-delete").addEventListener("click", () => openDeleteModal(Array.from(state.selected)));
  document.getElementById("btn-paste")?.addEventListener("click", () => pasteClipboardHere());
  document.getElementById("btn-cancel-clip")?.addEventListener("click", () => clearClipboard());

    document.getElementById("btn-empty-trash").addEventListener("click", async () => {
      openEmptyTrashModal();
    });

    document.getElementById("del-cancel").addEventListener("click", () => document.getElementById("modal-delete").classList.remove("open"));
    document.getElementById("inp-modal-cancel")?.addEventListener("click", closeInputModal);
    document.getElementById("inp-modal-form")?.addEventListener("submit", async (e) => {
      e.preventDefault();
      const val = document.getElementById("inp-modal-field").value.trim();
      const cb = inputModalCb;
      closeInputModal();
      if (cb) await cb(val);
    });

    document.getElementById("del-confirm").addEventListener("click", async () => {
      document.getElementById("modal-delete").classList.remove("open");
      if (state.pendingDeleteAction === "empty_trash") { await apiOp("empty_trash", {}); toast(t("web_purged")); loadTrash(); return; }
      const res = await apiOp("delete", { paths: state.pendingDeletePaths });
      if (res && res.ok) {
        toast(t("web_deleted"));
        reloadCurrentTab();
      }
    });

    document.getElementById("picker-cancel").addEventListener("click", () => document.getElementById("modal-folder-picker").classList.remove("open"));
    document.getElementById("picker-confirm").addEventListener("click", async () => {
      document.getElementById("modal-folder-picker").classList.remove("open");
      const res = await apiOp(state.pickerMode, { paths: state.pickerPaths, dest_dir: state.pickerDest });
      if (res && res.ok) {
        toast(state.pickerMode === "copy" ? t("web_copied") : t("web_moved"));
        reloadCurrentTab();
      }
    });

    
    document.getElementById("cinema-close").addEventListener("click", () => {
      stopCinemaMedia();
      document.getElementById("modal-cinema").classList.remove("open");
    });
    document.getElementById("cinema-prev")?.addEventListener("click", () => stepCinema(-1)); document.getElementById("cinema-next")?.addEventListener("click", () => stepCinema(1)); document.getElementById("sha-close").addEventListener("click", () => {
      document.getElementById("modal-sha").classList.remove("open");
    });
  const btnBulkHide = document.getElementById("btn-bulk-hide");
  if (btnBulkHide) {
    btnBulkHide.addEventListener("click", async () => {
      const items = Array.from(state.selected);
      if (!items.length) return;
      for (const p of items) await apiOp("hide", { rel_path: p });
      state.selected.clear();
      reloadCurrentTab();
    });
  }

  const roleBadge = document.getElementById("role-badge");
  if (roleBadge) {
    roleBadge.style.cursor = "pointer";
    roleBadge.addEventListener("click", async () => {
      if (state.trusted) {
        const r = await fetch("/api/role", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ trusted: false })
        });
        if (r.ok) {
          state.trusted = false;
          if (typeof applyRoleUi === "function") applyRoleUi();
          reloadCurrentTab();
        }
      } else {
        const r = await fetch("/auth/start", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ mode: "biometric", action: "upgrade_trusted", folder_key: state.activeFolder || "" })
        });
        if (!r.ok) return;
        const d = await r.json();
        const reqId = d.cid || d.request_id || d.id;
        if (!reqId) return;
       if (d.target)  toast((t("web_wait_phone") || "Confirm on phone") + " • " + d.target); else toast(t("web_bio_waiting") || "Waiting for host approval...");
        if (state.upgradePoll) { clearInterval(state.upgradePoll); state.upgradePoll = null; } const poll = setInterval(async () => {
          try {
            const sr = await fetch("/auth/status?cid=" + encodeURIComponent(reqId));
            if (!sr.ok) { clearInterval(poll); state.upgradePoll = null; return; }
            const sd = await sr.json();
            if (sd.status === "approved") {
              clearInterval(poll); state.upgradePoll = null;
              const cr = await fetch("/auth/claim", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ cid: reqId }) }); if (cr.ok) window.location.href = "/"; else toast("Session claim failed");
            } else if (sd.status === "denied" || sd.status === "expired" || sd.status === "cancelled") {
              clearInterval(poll); state.upgradePoll = null;
              toast(sd.status);
            }
          } catch (_) { clearInterval(poll); state.upgradePoll = null; }
        }, 1000); state.upgradePoll = poll;
      }
    });
  }

  setInterval(async () => {
    if (document.hidden) return;
    try {
      const r = await fetch("/api/status");
      if (r.status === 401 || r.status === 403) {
        window.location.href = "/";
        return;
      }
      if (!r.ok) return;
      const d = await r.json();
      let changed = false;
      if (typeof d.trusted === "boolean" && d.trusted !== state.trusted) {
        state.trusted = d.trusted;
        changed = true;
      }
      if (d.active_folder !== undefined && d.active_folder !== state.activeFolder) {
        state.activeFolder = d.active_folder;
      state.relDir = "";
      state.page = 1;
      state.galleryAlbum = "";
      clearClipboard();
      history.replaceState({ tab: state.tab, dir: "" }, "", window.location.pathname + window.location.search);
        changed = true;
      }
      if (changed) {
        if (typeof applyRoleUi === "function") applyRoleUi();
        reloadCurrentTab();
      }
    } catch (_) {}
  }, 2500);

  
    loadFiles();
  });
  let osdTimer = null; function showPlayerOsd(msg) { const el = document.getElementById("cinema-osd"); if (!el) return; el.textContent = msg; el.classList.add("show"); clearTimeout(osdTimer); osdTimer = setTimeout(() => el.classList.remove("show"), 850); } document.addEventListener("keydown", (e) => { const m = document.getElementById("modal-cinema"); if (!m || !m.classList.contains("open")) return; if (e.key === "Escape") { m.classList.remove("open"); stopCinemaMedia(); return; } const v = document.getElementById("mainVideo"); if (!v || v.style.display === "none") { if (e.key === "ArrowLeft") { e.preventDefault(); stepCinema(-1); } else if (e.key === "ArrowRight") { e.preventDefault(); stepCinema(1); } return; } if (e.key === " " || e.key === "k") { e.preventDefault(); if (v.paused) { v.play(); showPlayerOsd("▶"); } else { v.pause(); showPlayerOsd("⏸"); } } else if (e.key === "ArrowLeft" || e.key === "j") { e.preventDefault(); v.currentTime = Math.max(0, v.currentTime - 5); showPlayerOsd("-5s"); } else if (e.key === "ArrowRight" || e.key === "l") { e.preventDefault(); v.currentTime = Math.min(v.duration || v.currentTime + 5, v.currentTime + 5); showPlayerOsd("+5s"); } else if (e.key === "ArrowUp") { e.preventDefault(); v.volume = Math.min(1, Math.round((v.volume + 0.1) * 10) / 10); showPlayerOsd(Math.round(v.volume * 100) + "%"); } else if (e.key === "ArrowDown") { e.preventDefault(); v.volume = Math.max(0, Math.round((v.volume - 0.1) * 10) / 10); showPlayerOsd(Math.round(v.volume * 100) + "%"); } else if (e.key === "m") { v.muted = !v.muted; showPlayerOsd(v.muted ? "Muted" : "Unmuted"); } else if (e.key === "f") { if (document.fullscreenElement) document.exitFullscreen(); else v.requestFullscreen?.(); } });
    function initMarqueeSelect() { const box = document.getElementById("marqueeBox"); if (!box) return; let dragging = false, sx = 0, sy = 0; document.addEventListener("mousedown", (e) => { if (window.innerWidth <= 760 || e.button !== 0) return; if (e.target.closest("button,a,input,select,textarea,label,.modal,header,.tabs,.topbar,.nav-tabs")) return; e.preventDefault(); dragging = true; sx = e.clientX; sy = e.clientY; }); document.addEventListener("mousemove", (e) => { if (!dragging) return; const dx = e.clientX - sx, dy = e.clientY - sy; if (Math.hypot(dx, dy) <= 8 && box.style.display !== "block") return; const l = Math.min(sx, e.clientX), t = Math.min(sy, e.clientY), w = Math.abs(dx), h = Math.abs(dy); box.style.display = "block"; box.style.left = l + "px"; box.style.top = t + "px"; box.style.width = w + "px"; box.style.height = h + "px"; document.querySelectorAll("#content-area .file-row .file-cb, #content-area .media-card .file-cb").forEach((cb) => { const row = cb.closest(".file-row, .media-card"); if (!row) return; const r = row.getBoundingClientRect(); const hit = !(r.right < l || r.left > l + w || r.bottom < t || r.top > t + h); if (cb.checked !== hit) { cb.checked = hit; cb.dispatchEvent(new Event("change")); } }); }); document.addEventListener("mouseup", () => { if (!dragging) return; dragging = false; box.style.display = "none"; }); } initMarqueeSelect();
})();
