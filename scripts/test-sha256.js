const fs = require("fs");
const path = require("path");
const vm = require("vm");
const crypto = require("crypto");

const appJsPath = path.join(__dirname, "..", "app", "src", "main", "assets", "web", "app.js");
const src = fs.readFileSync(appJsPath, "utf8");
const start = src.indexOf("class Sha256 {");
const fnStart = src.indexOf("async function sha256File(", start);
if (start === -1 || fnStart === -1) throw new Error("Sha256 or sha256File not found in app.js");
let depth = 0, end = -1, inBody = false;
for (let i = fnStart; i < src.length; i++) {
  if (src[i] === "{") { depth++; inBody = true; }
  else if (src[i] === "}") { depth--; if (inBody && depth === 0) { end = i + 1; break; } }
}
if (end === -1) throw new Error("End of sha256File not found");

const sandbox = { Uint8Array, Uint32Array, Promise, setTimeout, Math, module: { exports: {} } };
vm.runInNewContext(src.slice(start, end) + "\nmodule.exports = { Sha256, sha256File };", sandbox);
const { Sha256, sha256File } = sandbox.module.exports;
const sha256Bytes = (bytes) => new Sha256().update(bytes).digestHex();

function assertEq(label, actual, expected) {
  if (actual !== expected) throw new Error(`${label}: expected ${expected}, got ${actual}`);
}

function makeMockFile(buf) {
  return {
    size: buf.length,
    slice(a, b) {
      const sub = buf.subarray(a, b);
      return { async arrayBuffer() { return sub.buffer.slice(sub.byteOffset, sub.byteOffset + sub.byteLength); } };
    }
  };
}

(async () => {
  assertEq("empty", sha256Bytes(new Uint8Array(0)), "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
  assertEq("abc", sha256Bytes(Buffer.from("abc")), "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");

  for (const len of [55, 56, 57, 63, 64, 65, 119, 120, 128, 1000]) {
    const buf = crypto.randomBytes(len);
    const exp = crypto.createHash("sha256").update(buf).digest("hex");
    assertEq(`bytes-${len}`, sha256Bytes(buf), exp);
    const h = new Sha256();
    for (let i = 0; i < buf.length; i += 7) h.update(buf.subarray(i, Math.min(buf.length, i + 7)));
    assertEq(`stream7-${len}`, h.digestHex(), exp);
  }

  const big = crypto.randomBytes(9 * 1024 * 1024 + 123);
  const expBig = crypto.createHash("sha256").update(big).digest("hex");
  let lastPct = 0;
  const actBig = await sha256File(makeMockFile(big), (p) => { lastPct = p; });
  assertEq("file-9mb-chunks", actBig, expBig);
  if (lastPct !== 1) throw new Error("Expected final progress 1, got " + lastPct);

  console.log("All streaming SHA-256 tests passed!");
})().catch((err) => { console.error(err); process.exit(1); });
