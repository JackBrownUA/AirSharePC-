const fs = require("fs"), path = require("path"), vm = require("vm");
const src = fs.readFileSync(path.join(__dirname, "..", "app", "src", "main", "assets", "web", "app.js"), "utf8");

function stub(name) {
  const f = function () { return stub(name + "()"); };
  return new Proxy(f, {
    get(_, p) {
      if (p === Symbol.toPrimitive) return () => "";
      if (p === "then") return undefined;
      if (p === "classList") return { add() {}, remove() {}, toggle() {}, contains() { return false; } };
      if (p === "style" || p === "dataset") return {};
      if (p === "length") return 0;
      if (p === "value") return "";
      return stub(name + "." + String(p));
    },
    set() { return true; }, apply() { return stub(name + "()"); }, construct() { return stub("new " + name); },
  });
}

let onReady = null; const fetched = [];
const document = {
  addEventListener: (ev, cb) => { if (ev === "DOMContentLoaded") onReady = cb; },
  getElementById: (id) => stub("#" + id), querySelectorAll: () => [], querySelector: () => stub("q"),
  createElement: () => stub("el"), createDocumentFragment: () => stub("frag"),
  body: stub("body"), documentElement: stub("html"), hidden: false, cookie: "airshare_lang=en",
};
const win = { innerWidth: 1200, innerHeight: 800, location: { href: "/", pathname: "/", search: "" },
  addEventListener() {}, matchMedia: () => ({ matches: false, addEventListener() {} }),
  __INIT_I18N__: {}, __INIT_LANG__: "en", __INIT_THEME__: "dark", __I18N__: {} };
const fetchStub = (u) => { fetched.push(String(u)); return Promise.resolve({ ok: true, status: 200, json: async () => ({ items: [] }), headers: { get() { return null; } } }); };
const store = { getItem() { return null; }, setItem() {} };
const sandbox = { document, window: win, localStorage: store, sessionStorage: store, history: { replaceState() {}, pushState() {} },
  console, setTimeout: () => 0, clearTimeout: () => {}, setInterval: () => 0, clearInterval: () => 0, requestAnimationFrame: () => 0,
  fetch: fetchStub, navigator: { userAgent: "smoke", language: "en" }, location: win.location, getComputedStyle: () => ({}),
  matchMedia: win.matchMedia, AbortController, URL, URLSearchParams, Uint8Array, Uint32Array, Math, JSON, Date, Promise, Map, Set, Error,
  XMLHttpRequest: function () {}, Image: function () {}, performance: { now: () => 0 }, Intl };
win.document = document; win.localStorage = store; win.fetch = fetchStub;
vm.createContext(sandbox);
vm.runInContext(src, sandbox, { filename: "app.js" });

if (!onReady) { console.error("FAIL: DOMContentLoaded handler not registered"); process.exit(1); }
try { onReady(); } catch (e) { console.error("FAIL: init handler threw ->", e.name + ": " + e.message); process.exit(1); }
if (!fetched.some((u) => u.startsWith("/api/list") && u.includes("sort=date") && u.includes("order=desc"))) { console.error("FAIL: /api/list did not default to sort=date&order=desc, got:", fetched); process.exit(1); }
if (src.includes("/api/role") || src.includes("upgrade_trusted")) { console.error("FAIL: legacy role-change code still present in app.js"); process.exit(1); }
console.log("OK: web UI init reached /api/list with sort=date&order=desc");
