#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::path::PathBuf;
#[allow(unused_imports)]
use tao::dpi::LogicalPosition;
use tao::{
    dpi::LogicalSize,
    event::{Event, StartCause, WindowEvent},
    event_loop::{ControlFlow, EventLoopBuilder, EventLoopProxy},
    window::{Window, WindowBuilder},
};
use wry::{dpi, NewWindowResponse, Rect, WebContext, WebView, WebViewBuilder};
#[cfg(windows)]
use wry::WebViewBuilderExtWindows;

const SIDEBAR_W: f64 = 240.0;
const HOME_URL: &str = "https://muse.ai";
const APP_VERSION: &str = env!("CARGO_PKG_VERSION");
const COLORS: [&str; 8] = [
    "#4f7cff", "#e05d8f", "#2fbf71", "#f39c3c", "#9b5de5", "#00b8c4", "#ef476f", "#7f9c2e",
];

/// Script yang disuntikkan ke tiap webview akun muse.ai.
///
/// Tugasnya hanya membaca identitas akun yang sedang login (nama/email yang
/// ditampilkan halaman / dikembalikan endpoint profil) dan status login,
/// lalu melaporkannya ke aplikasi lewat IPC. Script ini tidak membaca
/// password, token, atau isi percakapan.
const DETECTION_JS: &str = r##"
(function () {
  if (window.__museMultiInstalled) return;
  window.__museMultiInstalled = true;
  var ACCOUNT_ID = "__ACCOUNT_ID__";
  window.__checkProxy = function () {
    var done = function (ip, ok) {
      try { window.ipc.postMessage(JSON.stringify({ type: "proxy_result", id: ACCOUNT_ID, ip: ip || "", ok: !!ok })); } catch (e) {}
    };
    fetch("https://api.ipify.org?format=json", { cache: "no-store" })
      .then(function (r) { return r.json(); })
      .then(function (j) { done(j && j.ip, !!(j && j.ip)); })
      .catch(function () {
        fetch("https://api64.ipify.org?format=json", { cache: "no-store" })
          .then(function (r) { return r.json(); })
          .then(function (j) { done(j && j.ip, !!(j && j.ip)); })
          .catch(function () { done("", false); });
      });
  };
  var lastSent = "";
  var lastFetch = 0;
  var foundIdentity = false;
  var debugLines = [];
  var extraDebug = [];
  var GENERIC = ["muse", "log in", "login", "sign in", "sign up", "settings",
    "pengaturan", "new chat", "chat baru", "profile", "profil", "account",
    "akun", "home", "beranda", "search", "cari", "help", "bantuan"];

  function cleanName(v) {
    if (typeof v !== "string") return "";
    v = v.trim().replace(/\s+/g, " ");
    if (v.length < 2 || v.length > 60) return "";
    if (v.indexOf("@") >= 0 || v.indexOf("http") === 0) return "";
    if (!/[A-Za-zÀ-ÿ]/.test(v)) return "";
    if (GENERIC.indexOf(v.toLowerCase()) >= 0) return "";
    // Tolak ID/nama sesi: UUID, hex panjang, token tanpa spasi berdigit.
    if (/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(v)) return "";
    if (/^[0-9a-f-]{20,}$/i.test(v)) return "";
    if (!/\s/.test(v) && v.length > 24 && /[0-9]/.test(v)) return "";
    if (/session|chat|conversation|thread/i.test(v) && /[0-9]/.test(v)) return "";
    return v;
  }
  function cleanEmail(v) {
    if (typeof v !== "string") return "";
    var m = v.match(/[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}/);
    if (!m) return "";
    var email = m[0].toLowerCase();
    if (email.split("@")[0].length < 2) return "";
    return email;
  }
  function nameFromEmail(email) {
    var local = email.split("@")[0].replace(/[0-9]+$/, "");
    var parts = local.split(/[._-]+/).filter(function (p) { return p.length > 1; });
    if (!parts.length) return "";
    return parts.map(function (p) {
      return p.charAt(0).toUpperCase() + p.slice(1);
    }).join(" ");
  }
  function normKey(k) { return String(k).toLowerCase().replace(/[_-]/g, ""); }

  // Cari pasangan nama/email di dalam objek JSON.
  // Nama tanpa email hanya diterima bila allowUnpaired (endpoint profil).
  var SKIP_KEYS = /^(session|sessions|chat|chats|conversation|conversations|thread|threads|assistant|agent|workspace|project|vm|device|channel|message|messages|history)$/i;
  function deepFind(obj, depth, out, allowUnpaired, path) {
    if (!obj || typeof obj !== "object" || depth > 5) return;
    path = path || "";
    if (Array.isArray(obj)) {
      for (var i = 0; i < Math.min(obj.length, 20); i++) {
        deepFind(obj[i], depth + 1, out, allowUnpaired, path);
      }
      return;
    }
    var directName = "", directEmail = "", first = "", last = "", nameRank = 0;
    for (var k in obj) {
      if (!Object.prototype.hasOwnProperty.call(obj, k)) continue;
      var nk = normKey(k), v = obj[k];
      if (nk === "email" || nk === "emailaddress" || nk === "mail") {
        directEmail = directEmail || cleanEmail(v);
      } else if (nk === "displayname" || nk === "fullname" || nk === "name" || nk === "username") {
        var rank = nk === "username" ? 1 : (nk === "name" ? 2 : 3);
        var cand = cleanName(v);
        if (cand && rank > nameRank) { directName = cand; nameRank = rank; }
      } else if (nk === "firstname" || nk === "givenname") {
        first = cleanName(v);
      } else if (nk === "lastname" || nk === "familyname") {
        last = cleanName(v);
      }
    }
    if (!directName && first) directName = cleanName(first + " " + last);
    if (directEmail && !out.email) out.email = directEmail;
    var identityPath = /user|profile|account|viewer|owner|member|subscription|workspace|\/me(\/|$)/i.test(path)
      || (path === "" && !!directEmail);
    if (directName && !out.name && (directEmail || (allowUnpaired && identityPath))) {
      out.name = directName;
    }
    for (var k2 in obj) {
      if (!Object.prototype.hasOwnProperty.call(obj, k2)) continue;
      if (SKIP_KEYS.test(k2)) continue;
      var v2 = obj[k2];
      if (v2 && typeof v2 === "object") {
        deepFind(v2, depth + 1, out, allowUnpaired, path + "/" + k2);
      }
    }
  }


  // Identitas & usage dari respons API yang dimuat halaman Muse sendiri.
  // Hanya field username/nama/email/plan/usage yang diambil; token dan isi
  // percakapan tidak pernah dibaca atau dikirim ke aplikasi.
  var netIdentity = { name: "", email: "", username: "" };
  var netUsage = { plan: "", used: -1, reset: "", extra: "" };
  var netLog = [];
  function logNet(line) {
    if (netLog.indexOf(line) < 0 && netLog.length < 60) netLog.push(line);
  }
  function keyPaths(obj, depth, prefix, acc) {
    if (!obj || typeof obj !== "object" || depth > 2 || acc.length > 40) return acc;
    if (Array.isArray(obj)) {
      if (obj.length) keyPaths(obj[0], depth + 1, prefix + "[]", acc);
      return acc;
    }
    for (var k in obj) {
      if (!Object.prototype.hasOwnProperty.call(obj, k)) continue;
      var path = prefix ? prefix + "." + k : k;
      acc.push(path);
      if (obj[k] && typeof obj[k] === "object") keyPaths(obj[k], depth + 1, path, acc);
    }
    return acc;
  }

  function planLabel(v) {
    if (typeof v !== "string") return "";
    var s = v.trim();
    if (/HATCH_FREE|FREE/i.test(s)) return "Free";
    if (/TIER_1|POWER/i.test(s)) return "Power";
    if (/TIER_2|MAXIMUM|MAX/i.test(s)) return "Maximum";
    if (/^(free|power|maximum|pro|plus)$/i.test(s)) {
      return s.charAt(0).toUpperCase() + s.slice(1).toLowerCase();
    }
    return "";
  }
  function toNum(v) {
    if (typeof v === "number" && isFinite(v)) return v;
    if (typeof v === "string" && /^\s*-?\d+(\.\d+)?\s*%?\s*$/.test(v)) return parseFloat(v);
    return NaN;
  }
  var USED_KEYS = { used: 1, usage: 1, usedtokens: 1, tokensused: 1, usedcredits: 1, creditsused: 1,
    consumed: 1, requestsused: 1, allowanceused: 1, usedcount: 1, spent: 1 };
  var LIMIT_KEYS = { limit: 1, total: 1, quota: 1, allowance: 1, max: 1, maximum: 1, cap: 1,
    included: 1, granted: 1, allowancetotal: 1, tokenlimit: 1, monthlylimit: 1, weeklylimit: 1,
    tokenslimit: 1, creditslimit: 1, resettotal: 1 };
  var REMAIN_KEYS = { remaining: 1, left: 1, remainingtokens: 1, tokensremaining: 1,
    remainingcredits: 1, creditsremaining: 1, allowanceremaining: 1, balance: 1 };
  var RESET_KEYS = { resetsat: 1, resetat: 1, allowanceresetsat: 1, weeklyresetsat: 1,
    resettime: 1, nextresetat: 1, periodend: 1, renewaldate: 1, resetson: 1 };
  function deepUsage(obj, depth, path) {
    path = path || "";
    if (!obj || typeof obj !== "object" || depth > 6) return;
    if (Array.isArray(obj)) {
      for (var i = 0; i < Math.min(obj.length, 20); i++) deepUsage(obj[i], depth + 1, path);
      return;
    }
    var usagePath = /usage|subscription|allowance|quota|billing|plan|account|user|workspace|credit|token|limit|me(\/|$)/i.test(path);
    var objUsed = NaN, objLimit = NaN, objRemain = NaN, objPct = NaN;
    for (var k in obj) {
      if (!Object.prototype.hasOwnProperty.call(obj, k)) continue;
      var nk = normKey(k), v = obj[k];
      if ((nk === "percentused" || nk === "usagepercent" || nk === "usedpercent" ||
           nk === "weeklypercentused" || nk === "allowancepercentused" ||
           nk === "percentusage" || nk === "weeklyusagepercent") && !isNaN(toNum(v))) {
        var p1 = toNum(v);
        if (p1 >= 0 && p1 <= 100) objPct = p1;
      } else if ((nk === "percentremaining" || nk === "remainingpercent" ||
                  nk === "percentleft" || nk === "weeklypercentremaining") && !isNaN(toNum(v))) {
        var p2 = toNum(v);
        if (p2 >= 0 && p2 <= 100) objPct = 100 - p2;
      } else if (nk === "tier" || nk === "plan" || nk === "subscriptiontier" ||
                 nk === "producttier" || nk === "plantier") {
        var pl = planLabel(v);
        if (pl) netUsage.plan = pl;
      } else if (RESET_KEYS[nk]) {
        if (typeof v === "string" && v.length < 60) netUsage.reset = v;
        else if (typeof v === "number" && v > 1000000000) {
          netUsage.reset = new Date(v * (v < 10000000000 ? 1000 : 1)).toISOString();
        }
      } else if (nk === "topuplabel" || nk === "additionaltokenslabel" ||
                 nk === "extratokenslabel") {
        if (typeof v === "string" && v.trim() && v.length < 80) {
          netUsage.extra = /^token tambahan/i.test(v.trim()) ? v.trim() : "Token tambahan: " + v.trim();
        }
      } else if (nk === "additionaltokens" || nk === "extratokens" ||
                 nk === "bonustokens" || nk === "topuptokens" ||
                 nk === "additionaltokenbalance" || nk === "extratokenbalance") {
        if ((typeof v === "number" && isFinite(v)) ||
            (typeof v === "string" && /^\s*[\d.,]+\s*[BMKbmk]?(\s*tokens?)?\s*$/.test(v))) {
          netUsage.extra = "Token tambahan: " + String(v).trim().slice(0, 40);
        }
      } else if (nk === "subscription" && typeof v === "string") {
        var pl2 = planLabel(v);
        if (pl2) netUsage.plan = pl2;
      }
      if (USED_KEYS[nk] && !isNaN(toNum(v))) objUsed = toNum(v);
      if (LIMIT_KEYS[nk] && !isNaN(toNum(v))) objLimit = toNum(v);
      if (REMAIN_KEYS[nk] && !isNaN(toNum(v))) objRemain = toNum(v);
      if (v && typeof v === "object" && !/^(chat|chats|message|messages|history|conversation|conversations)$/i.test(k)) {
        deepUsage(v, depth + 1, path + "/" + k);
      }
    }
    if (!isNaN(objPct)) {
      netUsage.used = objPct;
    } else if (usagePath && objLimit > 0 && objUsed >= 0 && objUsed <= objLimit * 1.5) {
      netUsage.used = Math.max(0, Math.min(100, (objUsed / objLimit) * 100));
    } else if (usagePath && objLimit > 0 && objRemain >= 0 && objRemain <= objLimit) {
      netUsage.used = Math.max(0, Math.min(100, 100 - (objRemain / objLimit) * 100));
    }
  }
  var identityUrls = [], usageUrls = [], lastProbe = 0, lastCandidateProbe = 0, probedCandidates = false;
  var PROBE_CANDIDATES = [
    "/api/me", "/api/user", "/api/profile", "/api/account", "/api/usage",
    "/api/user/usage", "/api/me/usage", "/api/subscription",
    "/api/hatch/me", "/api/hatch/user", "/api/hatch/usage",
    "/api/hatch/subscription", "/api/hatch/allowance"
  ];
  function rememberEndpoint(list, url) {
    if (!url) return;
    try {
      var u = new URL(url, location.href);
      if (u.hostname !== location.hostname) return;
      var clean = u.pathname;
      if (list.indexOf(clean) < 0 && list.length < 8) list.push(clean);
    } catch (e) {}
  }
  function scanPayload(json, source, fullUrl) {
    try {
      var beforeId = JSON.stringify(netIdentity);
      var beforeUsage = JSON.stringify(netUsage);
      var out = { name: "", email: "" };
      deepFind(json, 0, out, true);
      // username eksplisit dari objek user/profile/account/viewer
      (function findUsername(o, depth, path) {
        if (!o || typeof o !== "object" || depth > 5 || netIdentity.username) return;
        if (Array.isArray(o)) {
          o.slice(0, 20).forEach(function (x) { findUsername(x, depth + 1, path); });
          return;
        }
        for (var k in o) {
          if (!Object.prototype.hasOwnProperty.call(o, k)) continue;
          if (SKIP_KEYS.test(k)) continue;
          var nk = normKey(k), v = o[k];
          if ((nk === "username" || nk === "handle" || nk === "screenname") &&
              typeof v === "string" && cleanName(v) &&
              /user|profile|account|viewer|owner|member|\/me(\/|$)/i.test(path + "/" + k)) {
            netIdentity.username = v.trim();
          }
          if (v && typeof v === "object") findUsername(v, depth + 1, path + "/" + k);
        }
      })(json, 0, "");
      if (out.email) netIdentity.email = out.email;
      if (out.name && !netIdentity.name) netIdentity.name = out.name;
      deepUsage(json, 0, "");
      var idChanged = JSON.stringify(netIdentity) !== beforeId;
      var usageChanged = JSON.stringify(netUsage) !== beforeUsage;
      if (idChanged) rememberEndpoint(identityUrls, fullUrl);
      if (usageChanged) rememberEndpoint(usageUrls, fullUrl);
      if (idChanged || usageChanged) {
        debugLines.push("net:" + source + ":user=" + (netIdentity.username || netIdentity.email || netIdentity.name ? 1 : 0) +
          ",usage=" + (netUsage.used >= 0 ? 1 : 0));
        scan(false);
      }
    } catch (e) {}
  }
  // Payload RSC/HTML kadang berisi JSON ter-escape (\"email\":\"...\") yang
  // tidak tertangkap parser JSON biasa. Ambil hanya field identitas/usage.
  function scanTextPayload(txt, source) {
    try {
      if (!txt || txt.length > 800000) return;
      if (txt.indexOf("@") < 0 && txt.indexOf("ercent") < 0 && txt.indexOf("llowance") < 0) return;
      var before = JSON.stringify(netIdentity) + JSON.stringify(netUsage);
      var em = txt.match(/[A-Za-z0-9._%+-]{2,}@[A-Za-z0-9.-]+\.[A-Za-z]{2,}/);
      if (em) {
        var ce = cleanEmail(em[0]);
        if (ce && !/sentry|example|wixpress|schema\.org/i.test(ce)) netIdentity.email = ce;
      }
      var nm = txt.match(/\\?"(?:display_?name|full_?name|name|username)\\?"\s*:\s*\\?"([^"\\]{2,60})\\?"/i);
      if (nm) {
        var cn = cleanName(nm[1]);
        var idx = txt.toLowerCase().indexOf(nm[0].slice(-20).toLowerCase());
        if (cn && /user|profile|account|viewer|owner|member/i.test(txt.slice(Math.max(0, (txt.indexOf(nm[0])) - 160), txt.indexOf(nm[0])))) {
          if (!netIdentity.name) netIdentity.name = cn;
        }
      }
      var pm = txt.match(/\\?"(?:percent_?used|usage_?percent|used_?percent|weekly_?percent_?used|allowance_?percent_?used|percent_?remaining|remaining_?percent)\\?"\s*:\s*(\d{1,3}(?:\.\d+)?)/i);
      if (pm) {
        var pv = parseFloat(pm[1]);
        if (/remaining/i.test(pm[0]) || /sisa/i.test(pm[0])) pv = 100 - pv;
        if (pv >= 0 && pv <= 100) netUsage.used = pv;
      }
      if (JSON.stringify(netIdentity) + JSON.stringify(netUsage) !== before) {
        debugLines.push("text:" + source + ":user=" + (netIdentity.name || netIdentity.email ? 1 : 0) +
          ",usage=" + (netUsage.used >= 0 ? 1 : 0));
        scan(false);
      }
    } catch (e) {}
  }
  function probeEndpoint(url, source) {
    return fetch(url, { credentials: "include", cache: "no-store",
      headers: { "Accept": "application/json" } })
      .then(function (r) {
        if (!r.ok) return;
        var ct = r.headers.get("content-type") || "";
        if (ct.indexOf("json") < 0) return;
        return r.text().then(function (t) {
          if (t && t.length < 500000) {
            try { scanPayload(JSON.parse(t), source, url); } catch (e) {}
          }
        });
      }).catch(function () {});
  }
  function refreshIdentityAndUsage() {
    var urls = identityUrls.concat(usageUrls).slice(0, 6);
    if (urls.length) {
      urls.forEach(function (u) { probeEndpoint(u, "refresh"); });
      return;
    }
    var now = Date.now();
    if (!probedCandidates || now - lastCandidateProbe > 300000) {
      probedCandidates = true;
      lastCandidateProbe = now;
      PROBE_CANDIDATES.forEach(function (u) { probeEndpoint(u, "probe"); });
    }
  }
  try {
    var origFetch = window.fetch;
    if (origFetch) {
      window.fetch = function () {
        var url = "";
        try { url = String((arguments[0] && arguments[0].url) || arguments[0] || ""); } catch (e) {}
        return origFetch.apply(this, arguments).then(function (res) {
          try {
            var ct = res.headers.get("content-type") || "";
            if (ct.indexOf("json") >= 0) {
              res.clone().text().then(function (txt) {
                if (txt && txt.length < 800000) {
                  try {
                    var json = JSON.parse(txt);
                    logNet("net:" + url.split("?")[0].slice(-70) + ":" + res.status +
                      ":keys=" + keyPaths(json, 0, "", []).slice(0, 25).join(","));
                    scanPayload(json, url.split("?")[0].slice(-60), url);
                  } catch (e) { scanTextPayload(txt, url.split("?")[0].slice(-60)); }
                }
              }).catch(function () {});
            } else if (/text\/(html|x-component|plain)|application\/x-(ndjson|component)/i.test(ct)) {
              res.clone().text().then(function (txt) {
                scanTextPayload(txt, url.split("?")[0].slice(-60));
              }).catch(function () {});
            }
          } catch (e) {}
          return res;
        });
      };
    }
    var origOpen = XMLHttpRequest.prototype.open;
    var origSend = XMLHttpRequest.prototype.send;
    XMLHttpRequest.prototype.open = function (method, url) {
      this.__museMultiUrl = String(url || "");
      return origOpen.apply(this, arguments);
    };
    XMLHttpRequest.prototype.send = function () {
      this.addEventListener("load", function () {
        try {
          var txt = this.responseText || "";
          if (txt && txt.length < 800000) {
            var trimmed = txt.trim();
            if (trimmed.charAt(0) === "{" || trimmed.charAt(0) === "[") {
              try {
                var json = JSON.parse(txt);
                logNet("xhr:" + (this.__museMultiUrl || "").split("?")[0].slice(-70) +
                  ":keys=" + keyPaths(json, 0, "", []).slice(0, 25).join(","));
                scanPayload(json, (this.__museMultiUrl || "").split("?")[0].slice(-60), this.__museMultiUrl || "");
              } catch (e2) { scanTextPayload(txt, (this.__museMultiUrl || "").split("?")[0].slice(-60)); }
            } else {
              scanTextPayload(txt, (this.__museMultiUrl || "").split("?")[0].slice(-60));
            }
          }
        } catch (e) {}
      });
      return origSend.apply(this, arguments);
    };
  } catch (e) {}

  // Usage dari teks halaman (Settings -> Usage) sebagai cadangan.
  function scanDomUsage(out) {
    try {
      var text = (document.body && document.body.innerText || "").slice(0, 60000);
      var m = text.match(/(\d{1,3}(?:[.,]\d+)?)\s*%\s*(used|terpakai|digunakan)/i);
      if (m) out.used = parseFloat(m[1].replace(",", "."));
      if (out.used < 0) {
        m = text.match(/(\d{1,3}(?:[.,]\d+)?)\s*%\s*(remaining|left|tersisa|sisa)/i);
        if (m) out.used = 100 - parseFloat(m[1].replace(",", "."));
      }
      m = text.match(/additional tokens[\s\S]{0,30}?([\d][\d.,]*\s*[BMKbmk]?(?:\s*tokens?)?)/i) ||
          text.match(/token tambahan[\s\S]{0,30}?([\d][\d.,]*\s*[BMKbmk]?(?:\s*tokens?)?)/i);
      if (m && !out.extra && m[1]) out.extra = "Token tambahan: " + m[1].trim().slice(0, 40);
      if (!out.extra) {
        m = text.match(/[\d.,]+\s*[BMK]?\s*tokens?\s*(left|remaining|tersisa)/i);
        if (m) out.extra = "Token tambahan: " + m[0].trim().slice(0, 40);
      }
      m = text.match(/(resets?|reset|diperbarui)[^\n]{0,50}/i);
      if (m && !out.reset && /\d/.test(m[0])) out.reset = m[0].trim().slice(0, 80);
    } catch (e) {}
  }

  function scanStorage(out) {
    [window.localStorage, window.sessionStorage].forEach(function (store) {
      if (!store) return;
      try {
        for (var i = 0; i < store.length; i++) {
          var key = store.key(i) || "";
          if (!/user|profile|account|auth|viewer/i.test(key)) continue;
          if (/token|password|secret|credential|refresh/i.test(key)) continue;
          var raw = store.getItem(key);
          if (!raw || raw.length > 200000) continue;
          try {
            deepFind(JSON.parse(raw), 0, out, false);
            debugLines.push("storage:" + key.slice(0, 60) +
              ":email=" + (out.email ? 1 : 0) + ",name=" + (out.name ? 1 : 0));
          } catch (e) {}
          if (out.email && out.name) return;
        }
      } catch (e) {}
    });
  }

  function titleNameCandidate(raw) {
    if (typeof raw !== "string") return "";
    var v = raw.trim().replace(/\s+/g, " ");
    if (v.length < 2 || v.length > 40) return "";
    if (!/^[A-Za-zÀ-ÿ][A-Za-zÀ-ÿ'’ .\-]*(?:\s+[A-Za-zÀ-ÿ][A-Za-zÀ-ÿ'’ .\-]*){0,2}$/.test(v)) return "";
    if (/^(share|close|copy|menu|settings|log ?out|logout|help|info|cancel|save|back|open|more|edit|delete|remove|add|search|chat|home|profile|account|notifications?|download|upload|refresh|reload|invite|upgrade|billing|usage|general|additional tokens|new chat|log in|login|sign in|sign up|pengaturan|akun|profil|beranda|bantuan)$/i.test(v)) return "";
    if (GENERIC.indexOf(v.toLowerCase()) >= 0) return "";
    return v;
  }

  // Kandidat nama dari atribut title (mis. nama profil di sidebar/header).
  // Disimpan terpisah agar tidak menimpa nama dari JSON/state atau email.
  function scanTitleAttrs(out) {
    try {
      var els = document.querySelectorAll("[title]");
      var best = "", bestScore = 0;
      for (var i = 0; i < els.length && i < 400; i++) {
        var el = els[i];
        if (!el || !el.getAttribute) continue;
        if (el.isConnected === false) continue;
        if (el.offsetParent === null && el.tagName !== "BODY") continue;
        var cand = titleNameCandidate(el.getAttribute("title"));
        if (!cand) continue;
        var score = 1;
        try {
          if (el.closest && el.closest(
            "[class*='avatar' i], [data-testid*='account' i], [data-testid*='user' i], " +
            "[data-testid*='profile' i], [class*='account' i], [class*='profile' i], " +
            "[class*='user' i], header, nav, [role='menu'], [class*='sidebar' i]")) score = 2;
        } catch (e) {}
        if (score > bestScore) { best = cand; bestScore = score; }
      }
      if (best) out.titleName = best;
    } catch (e) {}
  }

  function scanDom(out) {
    try {
      scanTitleAttrs(out);
      var areas = document.querySelectorAll(
        "[role='dialog'], [class*='settings' i], [data-testid*='settings' i]");
      var texts = [document.title || ""];
      areas.forEach(function (el) {
        if (el.innerText) texts.push(el.innerText.slice(0, 2000));
        var label = el.getAttribute && (el.getAttribute("aria-label") || el.getAttribute("title"));
        if (label) texts.push(label);
      });
      document.querySelectorAll("img[alt]").forEach(function (img) {
        texts.push(img.getAttribute("alt") || "");
      });
      for (var i = 0; i < texts.length; i++) {
        var email = cleanEmail(texts[i]);
        if (email) {
          if (!out.email) out.email = email;
          // Nama akun biasanya tepat di atas/bawah email di profil/settings.
          if (!out.name) {
            var lines = texts[i].split("\n").map(function (s) { return s.trim(); })
              .filter(Boolean);
            for (var j = 0; j < lines.length; j++) {
              if (lines[j].indexOf(email) >= 0) {
                var cand = cleanName(lines[j - 1] || "") || cleanName(lines[j + 1] || "");
                if (cand) out.name = cand;
                break;
              }
            }
          }
          break;
        }
      }
    } catch (e) {}
  }

  function scanScripts(out) {
    try {
      var scripts = document.querySelectorAll("script");
      for (var i = 0; i < scripts.length; i++) {
        var text = scripts[i].textContent || "";
        if (text.length < 20 || text.indexOf("@") < 0) continue;
        var m = text.match(/[A-Za-z0-9._%+-]{2,}@[A-Za-z0-9.-]+\.[A-Za-z]{2,}/g);
        if (!m) continue;
        for (var j = 0; j < m.length; j++) {
          var email = cleanEmail(m[j]);
          if (!email || /example|sentry|wixpress|schema\.org/i.test(email)) continue;
          var idx = text.indexOf(m[j]);
          var win = text.slice(Math.max(0, idx - 800), idx + 800);
          if (!out.email) out.email = email;
          if (!out.name) {
            var nm = win.match(/\\?"(?:display_?name|full_?name|name|username)\\?"\s*:\s*\\?"([^"\\]{2,60})\\?"/i);
            var cand = nm ? cleanName(nm[1]) : "";
            if (cand) out.name = cand;
          }
          extraDebug.push("script:email=1,name=" + (out.name ? 1 : 0));
          return;
        }
      }
    } catch (e) {}
  }

  function fetchProfile(out) { return Promise.resolve(); }

  function detectStatus(hasIdentity) {
    try {
      var path = (location.pathname || "").toLowerCase();
      var password = document.querySelector("input[type='password']");
      var buttons = Array.prototype.slice.call(
        document.querySelectorAll("button, a")).slice(0, 80);
      var loginButton = buttons.some(function (b) {
        var t = (b.innerText || "").trim().toLowerCase();
        return /^(log in|login|sign in|masuk|continue with google|lanjutkan dengan google|continue with apple)$/.test(t);
      });
      var composer = document.querySelector(
        "textarea, [contenteditable='true'], [role='textbox']");
      if (hasIdentity) return "login";
      if (/login|signin|sign-in|auth/.test(path) || password || loginButton) {
        return composer && !password && !/login|signin|auth/.test(path)
          ? "login" : "perlu_login";
      }
      if (composer) return "login";
    } catch (e) {}
    return "memeriksa";
  }


  var settingsAttempts = 0;
  var settingsDiagSent = false;
  var extraProbeDone = false;
  function reportSettingsDiag(phase) {
    if (settingsDiagSent) return;
    try {
      var areas = document.querySelectorAll("[role='dialog'], [class*='settings' i], [data-testid*='settings' i]");
      if (!areas.length) return;
      var allow = /^(general|usage|umum|penggunaan|additional tokens|token tambahan|billing|subscription|profile|account|appearance|notifications|privacy|security|data controls|connected accounts|language|about|pengaturan|profil|akun|tagihan|langganan)$/i;
      var titles = [];
      var area = areas[0];
      var nodes = area.querySelectorAll ? area.querySelectorAll(
        "h1,h2,h3,h4,[role='heading'],button,[role='tab'],[role='menuitem'],summary") : [];
      for (var i = 0; i < nodes.length && i < 200; i++) {
        var t = String(nodes[i].innerText || nodes[i].textContent || "").trim().replace(/\s+/g, " ");
        if (t && t.length <= 40 && allow.test(t) && titles.indexOf(t) < 0) titles.push(t);
      }
      var bodyText = String(area.innerText || "").slice(0, 40000);
      settingsDiagSent = true;
      window.ipc.postMessage(JSON.stringify({ type: "settings_diag", id: ACCOUNT_ID,
        phase: phase || "", titles: titles.slice(0, 20),
        extra_section: /additional tokens|token tambahan/i.test(bodyText),
        elements: nodes.length,
        scroll_height: area.scrollHeight || 0, client_height: area.clientHeight || 0 }));
    } catch (e) {}
  }
  function scrollSettingsToSections() {
    try {
      var areas = document.querySelectorAll("[role='dialog'], [class*='settings' i], [data-testid*='settings' i]");
      for (var i = 0; i < areas.length; i++) {
        var a = areas[i];
        if (a.scrollHeight > a.clientHeight) a.scrollTop = a.scrollHeight;
      }
      var els = document.querySelectorAll("h1,h2,h3,h4,[role='heading'],button,[role='tab'],summary");
      for (var j = 0; j < els.length && j < 600; j++) {
        var t = String(els[j].innerText || "").trim();
        if (/^additional tokens$|^token tambahan$/i.test(t) && els[j].scrollIntoView) {
          els[j].scrollIntoView({ block: "center" });
          break;
        }
      }
      try { window.dispatchEvent(new Event("scroll")); } catch (e) {}
    } catch (e) {}
  }
  function findClickable(pattern) {
    var els = document.querySelectorAll("button, [role='button'], a");
    for (var i = 0; i < els.length; i++) {
      var el = els[i];
      var label = (el.getAttribute("aria-label") || "") + " " +
                  (el.getAttribute("title") || "") + " " +
                  (el.innerText || "").trim().slice(0, 60);
      if (pattern.test(label)) return el;
    }
    return null;
  }
  function buttonLabels() {
    var out = [];
    document.querySelectorAll("button, [role='button']").forEach(function (el) {
      var label = ((el.getAttribute("aria-label") || el.getAttribute("title") ||
        (el.innerText || "").trim().slice(0, 40)) || "").trim();
      if (label && /setting|menu|profile|account|usage|general|upgrade|subscription|pengaturan|akun|profil|umum/i.test(label)
          && out.indexOf(label) < 0) out.push(label);
    });
    return out.slice(0, 30);
  }
  function tryOpenSettings() {
    if (settingsAttempts >= 8) return;
    // Jangan buka Settings saat kartu approval tampil atau auto-approve aktif,
    // supaya klik otomatis tidak bertabrakan dengan panel Settings.
    if (AA_ENABLED && document.querySelector(
          '[data-hatch-approval-primary-action="true"], [role="menuitem"]')) return;
    if (netUsage.used >= 0 && (netIdentity.name || netIdentity.username)) {
      if (netUsage.extra || extraProbeDone) return;
    }
    if (detectStatus(!!(netIdentity.email || netIdentity.username)) !== "login") return;
    if (netUsage.used >= 0 && !netUsage.extra) extraProbeDone = true;
    settingsAttempts++;
    extraDebug.push("buttons=" + buttonLabels().join("~"));
    var btn = findClickable(/settings|pengaturan/i) ||
              findClickable(/^(menu|profile|account|profil|akun)$/i);
    if (!btn) {
      extraDebug.push("settings-button:not-found#" + settingsAttempts);
      scan(false); return;
    }
    extraDebug.push("settings-button:clicked#" + settingsAttempts);
    btn.click();
    setTimeout(function () {
      var general = findClickable(/general|usage|umum|penggunaan/i);
      if (general) general.click();
      setTimeout(function () {
        // Section seperti "Additional tokens" bisa lazy-load saat di-scroll;
        // gulir dulu dan beri waktu render sebelum memindai/menutup panel.
        scrollSettingsToSections();
        setTimeout(function () {
          scrollSettingsToSections();
          setTimeout(function () {
            reportSettingsDiag("after-scroll");
            scan(true);
            // Tutup lagi panel Settings yang kita buka.
            var close = findClickable(/^(close|tutup|done|selesai)$/i);
            if (close) close.click();
            else document.dispatchEvent(new KeyboardEvent("keydown",
              { key: "Escape", bubbles: true }));
            setTimeout(function () { scan(false); }, 600);
          }, 900);
        }, 700);
      }, 1200);
    }, 1000);
  }

  function scan(force) {
    if (!/(^|\.)muse\.ai$/.test(location.hostname)) return;
    var out = { name: "", email: "" };
    debugLines = netLog.slice().concat(extraDebug);
    try {
      var keys = [];
      for (var i = 0; i < localStorage.length; i++) keys.push(localStorage.key(i));
      debugLines.push("storage-keys=" + keys.join(",").slice(0, 500));
    } catch (e) {}
    scanStorage(out);
    scanDom(out);
    if (!out.email || !out.name) scanScripts(out);
    debugLines.push("dom:email=" + (out.email ? 1 : 0));
    var now = Date.now();
    var fetchDue = force || (now - lastFetch > (foundIdentity ? 60000 : 20000));
    var finish = function () {
      if (netIdentity.email && !out.email) out.email = netIdentity.email;
      if (netIdentity.name && !out.name) out.name = netIdentity.name;
      if (!out.name && netIdentity.username) out.name = netIdentity.username;
      if (!out.name && out.titleName) out.name = out.titleName;
      if (!out.name && out.email) out.name = nameFromEmail(out.email);
      var usage = { plan: netUsage.plan, used: netUsage.used,
                    reset: netUsage.reset, extra: netUsage.extra };
      if (usage.used < 0 || !usage.extra) scanDomUsage(usage);
      out.username = netIdentity.username || "";
      out.plan = usage.plan || "";
      out.usageUsed = usage.used;
      out.usageReset = usage.reset || "";
      out.usageExtra = usage.extra || "";
      var status = detectStatus(!!(out.name || out.email));
      if (out.name || out.email) foundIdentity = true;
      var payload = {
        type: "detected", id: ACCOUNT_ID,
        name: out.name || "", email: out.email || "", status: status,
        username: out.username || "", plan: out.plan || "",
        usage_used: (typeof out.usageUsed === "number" ? out.usageUsed : -1),
        usage_reset: out.usageReset || "", usage_extra: out.usageExtra || "",
        debug: debugLines.join(" | ").slice(0, 3500)
      };
      var sig = JSON.stringify(payload);
      if (sig !== lastSent && window.ipc && window.ipc.postMessage) {
        lastSent = sig;
        window.ipc.postMessage(sig);
      }
    };
    if (fetchDue) {
      lastFetch = now;
      if (now - lastProbe > 60000) {
        lastProbe = now;
        try { refreshIdentityAndUsage(); } catch (e) {}
      }
      fetchProfile(out).then(finish).catch(finish);
    } else {
      finish();
    }
  }

  // ---- Auto-approve (opsional; default mati) ----
  // Selector/alur dari AEGIS (muse_watcher.py): klik hanya aksi allow/share/
  // publish yang aman, tidak pernah deny, dengan guard sensitif + stuck.
  var AA_ENABLED = __AUTO_APPROVE__;
  var aaTimer = null, aaNextAt = 0, aaLastDropdownAt = 0, aaStuck = {}, aaLastEvent = "";
  var aaLastActedAt = 0, aaLastStatus = "", aaPendingCount = 0;
  var AA_APPROVAL_SEL = '[data-testid*="approval" i], [data-hatch-approval], [class*="approval" i], [id*="approval" i]';
  var AA_PRIMARY_SEL = '[data-hatch-approval-primary-action="true"]';
  var AA_SENSITIVE = /\b(purchase|buy|payment|bayar|checkout|credit card|transfer|delete account|hapus akun)\b/i;
  var AA_SOCIAL = /threads|instagram|facebook|tiktok|youtube|post|story|reel|comment|reply/i;
  var AA_DENY = /^(deny|decline|reject|tolak|batalkan|no\b)/i;
  var AA_ALLOW_RE = /^(allow|approve|share|publish|post|confirm|izinkan|setujui)(\s|$|\()/i;
  var AA_EXACT = { "allow": 1, "allow once": 1, "always allow": 1, "post": 1,
    "post to story": 1, "share post": 1, "share reel": 1, "publish": 1 };
  function aaVisible(el) {
    if (!el || el.disabled || el.isConnected === false) return false;
    if (el.getAttribute("aria-disabled") === "true") return false;
    var r = el.getBoundingClientRect();
    return el.offsetParent !== null && r.width > 0 && r.height > 0;
  }
  function aaText(el) {
    return String((el.innerText || el.textContent ||
      el.getAttribute("aria-label") || "")).trim();
  }
  function aaNorm(raw) {
    return String(raw || "").trim().replace(/\s+/g, " ").replace(/\s*\(\d+\)$/, "");
  }
  function aaIsAllow(raw) {
    var rawTrim = String(raw || "").trim();
    if (!rawTrim || rawTrim.length > 40 || rawTrim.indexOf("\n") >= 0) return false;
    if (/detail|hide|show|tampilkan|sembunyikan/i.test(rawTrim)) return false;
    if (/\b(allowed|disetujui|denied|ditolak|expired|completed)\b/i.test(rawTrim)) return false;
    var t = aaNorm(rawTrim);
    if (AA_DENY.test(t)) return false;
    return !!AA_EXACT[t.toLowerCase()] || AA_ALLOW_RE.test(t);
  }
  // Scope approval HARUS container nyata; document.body tidak pernah dipakai.
  function aaApprovalScope(el) {
    if (!el || !el.closest) return null;
    var c = el.closest(AA_APPROVAL_SEL);
    if (!c || c === document.body || c === document.documentElement) return null;
    return c;
  }
  function aaScopeText(c) {
    return ((c && c.innerText) || "").slice(0, 1500);
  }
  function aaResolved(text) {
    var p = (text || "").toLowerCase();
    if (!p) return false;
    var done = /\b(allowed|disetujui|denied|ditolak|expired|completed)\b/i.test(p);
    var pending = /\b(needs approval|pending|menunggu persetujuan)\b/i.test(p);
    return done && !pending;
  }
  function aaSensitive(text) {
    return AA_SENSITIVE.test(text) && !AA_SOCIAL.test(text);
  }
  function aaSelector(el) {
    if (!el) return "";
    var s = el.tagName ? el.tagName.toLowerCase() : "";
    if (el.id) s += "#" + el.id;
    var attrs = ["data-testid", "data-hatch-approval-primary-action", "aria-label", "role", "type"];
    for (var i = 0; i < attrs.length; i++) {
      var v = el.getAttribute && el.getAttribute(attrs[i]);
      if (v) s += "[" + attrs[i] + '="' + String(v).slice(0, 40).replace(/"/g, "'") + '"]';
    }
    var cls = String(el.className || "").trim().split(/\s+/)[0];
    if (cls) s += "." + cls.slice(0, 30);
    return s.slice(0, 160);
  }
  function aaClick(el) {
    if (!el || el.isConnected === false) return false;
    if (document.contains && !document.contains(el)) return false;
    var opts = { bubbles: true, cancelable: true, view: window };
    try { el.dispatchEvent(new PointerEvent("pointerdown", opts)); }
    catch (e) { el.dispatchEvent(new Event("pointerdown", opts)); }
    el.dispatchEvent(new MouseEvent("mousedown", opts));
    try { el.dispatchEvent(new PointerEvent("pointerup", opts)); }
    catch (e) { el.dispatchEvent(new Event("pointerup", opts)); }
    el.dispatchEvent(new MouseEvent("mouseup", opts));
    el.click();
    return true;
  }
  function aaStuckOk(sig) {
    var now = Date.now();
    var arr = (aaStuck[sig] || []).filter(function (t) { return now - t < 120000; });
    if (arr.length >= 5) { aaStuck[sig] = arr; return false; }
    arr.push(now);
    aaStuck[sig] = arr;
    return true;
  }
  function aaReport(kind, label, selector) {
    var line = kind + ":" + String(label || "").slice(0, 60) + ":" + String(selector || "").slice(0, 120);
    if (line === aaLastEvent) return;
    aaLastEvent = line;
    try {
      window.ipc.postMessage(JSON.stringify({ type: "auto_approve_event",
        id: ACCOUNT_ID, event: kind, action: String(label || "").slice(0, 80),
        selector: String(selector || "").slice(0, 160) }));
    } catch (e) {}
  }
  function aaSendStatus(status, count) {
    var key = status + "|" + count;
    if (key === aaLastStatus) return;
    aaLastStatus = key;
    try {
      window.ipc.postMessage(JSON.stringify({ type: "auto_approve_status",
        id: ACCOUNT_ID, status: status, pending_count: count }));
    } catch (e) {}
  }
  function aaIsLogin() {
    try {
      var body = (document.body && document.body.innerText || "").slice(0, 4000);
      if (/Log into Muse/i.test(body)) return true;
      if (document.querySelector("input[type='password']")) return true;
      if (/login|signin|sign-in|auth/.test((location.pathname || "").toLowerCase())) return true;
    } catch (e) {}
    return false;
  }
  function aaSchedule(ms) {
    if (!AA_ENABLED) return;
    if (aaTimer) clearTimeout(aaTimer);
    aaTimer = setTimeout(aaTick, Math.max(100, ms));
  }
  function aaApprovalCards() {
    var nodes = document.querySelectorAll(
      '[data-testid*="approval" i], [data-hatch-approval-primary-action="true"]');
    var found = [];
    for (var i = 0; i < nodes.length; i++) {
      var n = nodes[i];
      if (!n || n.isConnected === false) continue;
      var nr = n.getBoundingClientRect();
      if (!(nr.width > 0 && nr.height > 0)) continue;
      var c = aaApprovalScope(n);
      if (!c && n.matches && n.matches(AA_PRIMARY_SEL)) c = n;
      if (!c) continue;
      if (found.indexOf(c) >= 0) continue;
      var nested = false;
      for (var j = 0; j < found.length; j++) {
        if (found[j].contains && found[j].contains(c)) { nested = true; break; }
      }
      if (!nested) found.push(c);
    }
    var out = [];
    for (var k = 0; k < found.length; k++) {
      var card = found[k];
      var txt = aaScopeText(card);
      if (aaResolved(txt)) continue;
      var btns = card.querySelectorAll
        ? card.querySelectorAll('button, [role="button"], [role="menuitem"]') : [];
      var hasBtn = (card.tagName === "BUTTON" && aaVisible(card));
      for (var b = 0; b < btns.length && !hasBtn; b++) {
        if (aaVisible(btns[b])) hasBtn = true;
      }
      if (hasBtn) out.push(card);
    }
    return out;
  }
  function aaUpdateStatus(cards) {
    var count = cards.length;
    aaPendingCount = count;
    var status = "idle";
    if (!AA_ENABLED) {
      status = "off";
    } else if (count > 0) {
      var blocked = false;
      for (var i = 0; i < cards.length; i++) {
        if (aaSensitive(aaScopeText(cards[i]))) { blocked = true; break; }
      }
      status = blocked ? "blocked" : "pending";
    } else if (aaLastActedAt && Date.now() - aaLastActedAt < 30000) {
      status = "acted";
    }
    aaSendStatus(status, count);
  }
  function aaAct(el, label) {
    if (!AA_ENABLED) return false;
    if (!aaClick(el)) return false;
    aaLastActedAt = Date.now();
    aaReport("acted", label, aaSelector(el));
    aaNextAt = Date.now() + 3500;
    aaSendStatus("acted", aaPendingCount);
    aaSchedule(3500);
    return true;
  }
  function aaTick() {
    aaTimer = null;
    if (!AA_ENABLED) return;
    var now = Date.now();
    if (now < aaNextAt) { aaSchedule(aaNextAt - now); return; }
    var delay = 3000;
    try {
      if (/(^|\.)muse\.ai$/.test(location.hostname)) {
        var cards = aaIsLogin() ? [] : aaApprovalCards();
        aaUpdateStatus(cards);
        if (!aaIsLogin()) {
          // 1. Menu "Always allow" yang sudah terbuka (teks menu eksplisit).
          var menus = document.querySelectorAll('[role="menuitem"]');
          for (var i = 0; i < menus.length; i++) {
            var m = menus[i];
            if (!aaVisible(m)) continue;
            var mt = aaText(m);
            if (mt.toLowerCase().indexOf("always allow") < 0) continue;
            var menuScope = m.closest('[role="menu"]') || m;
            if (menuScope === document.body) menuScope = m;
            var mc = aaScopeText(menuScope);
            if (aaSensitive(mc) || aaResolved(mc)) continue;
            if (!aaStuckOk("menu|" + mt.slice(0, 40))) continue;
            if (aaAct(m, mt)) return;
          }
          // 2. Dropdown opsi allow (aria-label eksplisit; maks 1x per 15 detik).
          var dd = document.querySelectorAll(
            'button[aria-label*="allow options" i], button[aria-label*="More allow" i]');
          for (var j = 0; j < dd.length; j++) {
            var d = dd[j];
            if (!aaVisible(d) || d.getAttribute("aria-expanded") === "true") continue;
            var dScope = aaApprovalScope(d) || d;
            var dc = aaScopeText(dScope) || d.getAttribute("aria-label") || "";
            if (aaSensitive(dc) || aaResolved(dc)) continue;
            if (now - aaLastDropdownAt < 15000) continue;
            if (!aaStuckOk("dd|" + (d.getAttribute("aria-label") || "allow options"))) continue;
            aaLastDropdownAt = now;
            if (aaClick(d)) {
              aaReport("more", "allow options", aaSelector(d));
              aaNextAt = Date.now() + 600;
              aaSchedule(600);
              return;
            }
          }
          // 3. Tombol utama approval (atribut eksplisit data-hatch-approval-*).
          var primary = document.querySelectorAll(AA_PRIMARY_SEL);
          for (var p = 0; p < primary.length; p++) {
            var pel = primary[p];
            if (!aaVisible(pel)) continue;
            var praw = aaText(pel);
            if (!aaIsAllow(praw)) continue;
            var pScope = aaApprovalScope(pel) || pel;
            var pct = aaScopeText(pScope);
            if (aaSensitive(pct) || aaResolved(pct)) continue;
            if (!aaStuckOk("primary|" + aaNorm(praw))) continue;
            if (aaAct(pel, aaNorm(praw))) return;
          }
          // 4. Fallback HANYA tombol di dalam container approval nyata.
          var all = document.querySelectorAll("button");
          for (var b = 0; b < all.length; b++) {
            var el = all[b];
            if (el.matches && el.matches(AA_PRIMARY_SEL)) continue;
            if (!aaVisible(el)) continue;
            var scope = aaApprovalScope(el);
            if (!scope) continue;
            var raw = aaText(el);
            if (!aaIsAllow(raw)) continue;
            var ct = aaScopeText(scope);
            if (aaSensitive(ct) || aaResolved(ct)) continue;
            var firstLine = ct.split("\n").map(function (s) { return s.trim(); })
              .filter(Boolean)[0] || "";
            if (!aaStuckOk(aaNorm(raw) + "|" + firstLine.slice(0, 80))) continue;
            if (aaAct(el, aaNorm(raw))) return;
          }
          // 5. Antrean review di dalam container approval nyata.
          var queue = document.querySelectorAll("button, [role='button']");
          for (var r = 0; r < queue.length; r++) {
            var rb = queue[r];
            if (!aaVisible(rb)) continue;
            var rScope = aaApprovalScope(rb);
            if (!rScope) continue;
            var rt = aaNorm(aaText(rb));
            if (!/^(Review|Revisi|Tinjau)$/i.test(rt) && !/^Allow Senja/i.test(rt)) continue;
            var rc = aaScopeText(rScope);
            if (aaSensitive(rc) || aaResolved(rc)) continue;
            var rline = rc.split("\n")[0] || "";
            if (!aaStuckOk("review|" + rt + "|" + rline.slice(0, 80))) continue;
            if (aaAct(rb, rt)) return;
          }
        }
      } else {
        aaUpdateStatus([]);
      }
    } catch (e) {}
    aaNextAt = Date.now() + delay;
    aaSchedule(delay);
  }
  window.__museSetAutoApprove = function (on) {
    var next = !!on;
    if (next === AA_ENABLED) return;
    AA_ENABLED = next;
    aaNextAt = 0;
    aaLastDropdownAt = 0;
    aaLastActedAt = 0;
    if (aaTimer) { clearTimeout(aaTimer); aaTimer = null; }
    aaReport("state", AA_ENABLED ? "on" : "off", "");
    if (!AA_ENABLED) {
      aaPendingCount = 0;
      aaSendStatus("off", 0);
      return;
    }
    aaLastStatus = "";
    aaSchedule(400);
  };
  if (AA_ENABLED) aaSchedule(1500);

  window.__museMultiScan = function () { lastSent = ""; scan(true); };
  setTimeout(function () { scan(true); }, 1500);
  setTimeout(tryOpenSettings, 6000);
  setInterval(tryOpenSettings, 20000);
  setInterval(function () { scan(false); }, 4000);
})();
"##;

#[derive(Clone, Serialize, Deserialize)]
struct Account {
    id: String,
    name: String,
    color: String,
    #[serde(default)]
    email: String,
    /// "" (belum diketahui) | "login" | "perlu_login" | "memeriksa"
    #[serde(default)]
    status: String,
    /// true bila nama berasal dari deteksi otomatis (boleh diperbarui lagi).
    /// Rename manual mengubahnya jadi false agar tidak ditimpa.
    #[serde(default)]
    auto_name: bool,
    #[serde(default)]
    created_at: u64,
    #[serde(default)]
    last_active_at: u64,
    #[serde(default)]
    last_detected_at: u64,
    #[serde(default)]
    open_count: u64,
    #[serde(default)]
    username: String,
    #[serde(default)]
    plan: String,
    /// Persen allowance mingguan yang sudah terpakai; -1 = belum diketahui.
    #[serde(default = "minus_one")]
    usage_used_percent: f64,
    #[serde(default)]
    usage_reset: String,
    #[serde(default)]
    usage_extra: String,
    #[serde(default)]
    usage_updated_at: u64,
    #[serde(default)]
    proxy_ip: String,
    #[serde(default)]
    proxy_checked_at: u64,
    #[serde(default, skip_serializing)]
    proxy_checking: bool,
    /// Indikator aktivitas auto-approve terakhir pada akun ini.
    #[serde(default)]
    last_auto_approve_at: u64,
    #[serde(default)]
    last_auto_approve_action: String,
    /// Status auto-approve per akun untuk badge kartu dashboard.
    #[serde(default)]
    auto_approve_effective: bool,
    #[serde(default = "default_approval_status")]
    approval_status: String,
    #[serde(default)]
    approval_last_at: u64,
    #[serde(default)]
    approval_last_action: String,
    #[serde(default)]
    approval_pending_count: u64,
}

fn default_approval_status() -> String {
    "off".into()
}

fn minus_one() -> f64 {
    -1.0
}

impl Account {
    fn new(id: String, name: String, color: String) -> Self {
        Account {
            id,
            name,
            color,
            email: String::new(),
            status: String::new(),
            auto_name: false,
            created_at: now_unix(),
            last_active_at: 0,
            last_detected_at: 0,
            open_count: 0,
            username: String::new(),
            plan: String::new(),
            usage_used_percent: -1.0,
            usage_reset: String::new(),
            usage_extra: String::new(),
            usage_updated_at: 0,
            proxy_ip: String::new(),
            proxy_checked_at: 0,
            proxy_checking: false,
            last_auto_approve_at: 0,
            last_auto_approve_action: String::new(),
            auto_approve_effective: false,
            approval_status: "off".into(),
            approval_last_at: 0,
            approval_last_action: String::new(),
            approval_pending_count: 0,
        }
    }
}

#[derive(Serialize, Deserialize)]
struct Store {
    accounts: Vec<Account>,
    active: Option<String>,
    next_id: u64,
    #[serde(default)]
    launch_count: u64,
    #[serde(default)]
    first_launch_at: u64,
    #[serde(default)]
    last_launch_at: u64,
    /// Proxy SSH SOCKS5 diisi manual oleh pengguna dan disimpan lokal.
    #[serde(default)]
    proxy_enabled: bool,
    #[serde(default)]
    proxy_host: String,
    #[serde(default = "default_ssh_port")]
    proxy_ssh_port: u16,
    #[serde(default)]
    proxy_user: String,
    #[serde(default = "default_local_port")]
    proxy_local_port: u16,
    /// Password SSH disimpan hanya di accounts.json lokal (%APPDATA%),
    /// tidak pernah dikirim ke UI/log/jaringan selain sesi SSH.
    #[serde(default)]
    proxy_password: String,
    /// 0 = data lama (sebelum proxy manual); dibersihkan sekali saat load.
    #[serde(default)]
    proxy_config_version: u32,
    #[serde(default)]
    sidebar_collapsed: bool,
    #[serde(default = "default_github_repo")]
    github_repo: String,
    /// Persetujuan otomatis permintaan Muse yang aman (default mati).
    #[serde(default)]
    auto_approve: bool,
}

fn default_github_repo() -> String { "gustitriprayoga/muse-multi-rust".into() }
fn default_ssh_port() -> u16 { 22 }
fn default_local_port() -> u16 { 1081 }

/// Proxy SSH SOCKS5 manual: host/port/user/password diisi pengguna di UI.
/// Tidak ada nilai proxy yang ditanam di aplikasi.
fn hidden_command(program: &str) -> std::process::Command {
    let mut cmd = std::process::Command::new(program);
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        cmd.creation_flags(0x0800_0000); // CREATE_NO_WINDOW
    }
    cmd
}

fn start_proxy(
    dir: &PathBuf,
    store: &Store,
    password: &str,
) -> (Option<std::process::Child>, String, String) {
    let host = store.proxy_host.trim();
    let user = store.proxy_user.trim();
    if host.is_empty() || user.is_empty() {
        return (None,
            "Proxy belum diatur. Isi host, port SSH, user, dan password di Pengaturan Proxy.".into(),
            String::new());
    }
    let local_port = store.proxy_local_port;
    // Kunci cadangan bila password kosong: buat bila belum ada, public key
    // ditampilkan agar pengguna mendaftarkannya manual ke server.
    let key = dir.join("proxy_key");
    if password.is_empty() && !key.exists() {
        let _ = hidden_command("ssh-keygen")
            .args(["-t", "ed25519", "-N", "", "-C", "muse-multi-proxy", "-f"])
            .arg(&key)
            .output();
    }
    let pubkey = std::fs::read_to_string(dir.join("proxy_key.pub"))
        .map(|s| s.trim().to_string())
        .unwrap_or_default();

    let mut cmd = hidden_command("ssh");
    let askpass = dir.join("askpass.bat");
    if !password.is_empty() {
        let _ = std::fs::write(&askpass, "@echo off\r\necho %MUSE_PROXY_PW%\r\n");
        cmd.env("MUSE_PROXY_PW", password)
            .env("SSH_ASKPASS", &askpass)
            .env("SSH_ASKPASS_REQUIRE", "force")
            .env("DISPLAY", "1")
            .args(["-o", "PreferredAuthentications=password",
                   "-o", "PubkeyAuthentication=no",
                   "-o", "NumberOfPasswordPrompts=1"]);
    } else if key.exists() {
        cmd.arg("-i").arg(&key).args(["-o", "IdentitiesOnly=yes",
                                      "-o", "BatchMode=yes"]);
    }
    let child = cmd
        .args([
            "-o", "StrictHostKeyChecking=accept-new",
            "-o", "ExitOnForwardFailure=yes",
            "-o", "ServerAliveInterval=30",
            "-o", "ConnectTimeout=10",
            "-D", &format!("127.0.0.1:{local_port}"),
            "-p", &store.proxy_ssh_port.to_string(),
            &format!("{user}@{host}"),
            "-N",
        ])
        .stdin(std::process::Stdio::null())
        .stdout(std::process::Stdio::null())
        .stderr(std::process::Stdio::null())
        .spawn();
    let result = match child {
        Ok(mut child) => {
            for _ in 0..24 {
                std::thread::sleep(std::time::Duration::from_millis(250));
                if let Ok(Some(_)) = child.try_wait() {
                    let _ = std::fs::remove_file(&askpass);
                    return (None,
                        "Tunnel proxy gagal. Periksa host/port/user/password, atau daftarkan public key app ini ke server.".into(),
                        pubkey);
                }
                if std::net::TcpStream::connect(("127.0.0.1", local_port)).is_ok() {
                    let _ = std::fs::remove_file(&askpass);
                    return (Some(child),
                        format!("Proxy aktif (SOCKS5 127.0.0.1:{local_port} via {host})"),
                        pubkey);
                }
            }
            (Some(child),
                "Tunnel proxy dimulai, menunggu koneksi...".into(), pubkey)
        }
        Err(e) => (None, format!("SSH tidak bisa dijalankan: {e}"), pubkey),
    };
    let _ = std::fs::remove_file(&askpass);
    result
}

enum UserEvent {
    Ipc(String),
    ReloadUi,
    BuildLog(String),
    UpdateCheck(UpdateCheckResult),
}

fn version_newer(latest: &str, current: &str) -> bool {
    let parse = |s: &str| -> Vec<u64> {
        s.trim_start_matches('v').split('.')
            .map(|p| p.trim().parse::<u64>().unwrap_or(0)).collect()
    };
    parse(latest) > parse(current)
}

/// Cek rilis GitHub berkala: kalau ada versi lebih baru, unduh exe-nya ke
/// folder staging; tombol Update menyala sendiri. PC tidak perlu build.
fn spawn_release_checker(repo: String, proxy: EventLoopProxy<UserEvent>) {
    if repo.trim().is_empty() {
        return;
    }
    std::thread::spawn(move || {
        std::thread::sleep(std::time::Duration::from_secs(20));
        loop {
            check_github_release(&repo, &proxy);
            std::thread::sleep(std::time::Duration::from_secs(30 * 60));
        }
    });
}

fn run_hidden(program: &str, args: &[&str]) -> Option<std::process::Output> {
    let mut cmd = std::process::Command::new(program);
    cmd.args(args).stdin(std::process::Stdio::null());
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        cmd.creation_flags(0x0800_0000);
    }
    cmd.output().ok()
}

#[derive(Clone)]
struct UpdateCheckResult {
    ok: bool,
    latest: String,
    newer: bool,
    downloaded: bool,
    message: String,
}

fn update_error(message: impl Into<String>) -> UpdateCheckResult {
    UpdateCheckResult {
        ok: false,
        latest: String::new(),
        newer: false,
        downloaded: false,
        message: message.into(),
    }
}

fn first_line(text: &str) -> String {
    text.lines()
        .map(|l| l.trim())
        .find(|l| !l.is_empty())
        .unwrap_or("")
        .chars()
        .take(180)
        .collect()
}

fn parse_latest_tag(stdout: &[u8]) -> Result<String, String> {
    let json = serde_json::from_slice::<serde_json::Value>(stdout)
        .map_err(|e| format!("respons GitHub bukan JSON valid ({e})"))?;
    let tag = json["tag_name"].as_str().unwrap_or("").trim().to_string();
    if tag.is_empty() {
        let msg = json["message"].as_str().unwrap_or("").trim();
        return Err(if msg.is_empty() {
            "rilis terbaru tidak berisi tag_name".into()
        } else {
            format!("GitHub: {}", first_line(msg))
        });
    }
    Ok(tag)
}

fn gh_error_message(raw: &str) -> String {
    let low = raw.to_lowercase();
    if low.contains("auth login")
        || low.contains("not logged")
        || low.contains("authentication")
        || low.contains("bad credentials")
        || low.contains("401")
    {
        return "Gagal cek update: GitHub CLI belum login. Jalankan: gh auth login".into();
    }
    if low.contains("404") || low.contains("not found") {
        return "Gagal cek update: rilis tidak ditemukan. Repo private butuh gh yang sudah login dan punya akses (gh auth login).".into();
    }
    if raw.trim().is_empty() {
        "Gagal cek update: perintah gh gagal tanpa pesan.".into()
    } else {
        format!("Gagal cek update: {}", first_line(raw))
    }
}

fn run_curl(args: &[&str]) -> Option<std::process::Output> {
    run_hidden("curl.exe", args).or_else(|| run_hidden("curl", args))
}

/// Cek rilis terbaru ke GitHub lalu (bila lebih baru) unduh exe ke staging.
/// Hasil selalu dikembalikan sebagai UpdateCheckResult agar UI bisa menampilkan
/// versi terbaru atau pesan error yang konkret.
fn check_github_release_inner(
    repo: &str,
    current_version: &str,
    progress: &mut dyn FnMut(String),
) -> UpdateCheckResult {
    if repo.trim().is_empty() {
        return update_error("Gagal cek update: repo GitHub belum diatur.");
    }
    let api_path = format!("repos/{repo}/releases/latest");
    let url = format!("https://api.github.com/{api_path}");
    let gh = run_hidden("gh", &["api", &api_path]);
    let mut used_curl = false;
    let out = match gh {
        Some(o) if o.status.success() => o,
        Some(o) => {
            let err = String::from_utf8_lossy(&o.stderr).trim().to_string();
            let err = if err.is_empty() {
                String::from_utf8_lossy(&o.stdout).trim().to_string()
            } else {
                err
            };
            // Fallback curl hanya berguna untuk repo publik.
            match run_curl(&["-s", "-H", "Accept: application/vnd.github+json",
                "-H", "User-Agent: muse-multi-akun", &url])
            {
                Some(c) if c.status.success() => {
                    if parse_latest_tag(&c.stdout).is_ok() {
                        used_curl = true;
                        c
                    } else {
                        return update_error(gh_error_message(&err));
                    }
                }
                _ => return update_error(gh_error_message(&err)),
            }
        }
        None => match run_curl(&["-s", "-H", "Accept: application/vnd.github+json",
            "-H", "User-Agent: muse-multi-akun", &url])
        {
            Some(c) if c.status.success() => {
                if parse_latest_tag(&c.stdout).is_ok() {
                    used_curl = true;
                    c
                } else {
                    return update_error(
                        "Gagal cek update: GitHub CLI (gh) tidak terpasang. Pasang gh lalu jalankan: gh auth login",
                    );
                }
            }
            Some(c) => {
                let err = String::from_utf8_lossy(&c.stderr).trim().to_string();
                return update_error(format!(
                    "Gagal cek update: GitHub CLI (gh) tidak terpasang dan curl gagal ({}). Pasang gh lalu jalankan: gh auth login",
                    first_line(&err)
                ));
            }
            None => {
                return update_error(
                    "Gagal cek update: GitHub CLI (gh) tidak terpasang. Pasang gh lalu jalankan: gh auth login",
                )
            }
        },
    };
    let tag = match parse_latest_tag(&out.stdout) {
        Ok(t) => t,
        Err(e) => {
            let hint = if used_curl {
                " Repo private butuh GitHub CLI yang sudah login (gh auth login)."
            } else {
                ""
            };
            return update_error(format!("Gagal cek update: {e}.{hint}"));
        }
    };
    if !version_newer(&tag, current_version) {
        return UpdateCheckResult {
            ok: true,
            latest: tag.clone(),
            newer: false,
            downloaded: false,
            message: format!(
                "Sudah versi terbaru (v{current_version}). Rilis terbaru: {tag}."
            ),
        };
    }
    let json = match serde_json::from_slice::<serde_json::Value>(&out.stdout) {
        Ok(j) => j,
        Err(e) => return update_error(format!("Gagal membaca data rilis: {e}")),
    };
    let Some(staged_dir) = std::env::current_exe().ok()
        .and_then(|exe| exe.parent().map(|p| p.to_path_buf()))
        .and_then(|release| release.parent().map(|p| p.to_path_buf()))
        .map(|target| target.join("..").join("target-update").join("release"))
    else {
        return update_error("Gagal cek update: lokasi folder update tidak diketahui.");
    };
    let _ = std::fs::create_dir_all(&staged_dir);
    let staged = staged_dir.join("muse-multi-akun.exe");
    progress(format!("Rilis GitHub {tag} ditemukan, mengunduh update..."));
    let staged_str = staged.to_string_lossy().to_string();
    let dir_str = staged_dir.to_string_lossy().to_string();
    let gh_ok = run_hidden("gh", &["release", "download", &tag, "--repo", repo,
        "--pattern", "*.exe", "--dir", &dir_str, "--clobber"])
        .map(|o| o.status.success()).unwrap_or(false);
    let downloaded = if gh_ok {
        true
    } else {
        json["assets"].as_array()
            .and_then(|a| a.iter().find(|x| x["name"].as_str()
                .map(|n| n.ends_with(".exe")).unwrap_or(false)))
            .and_then(|a| a["browser_download_url"].as_str())
            .map(|url| run_curl(&["-sL", "-o", &staged_str, url])
                .map(|o| o.status.success()).unwrap_or(false))
            .unwrap_or(false)
    };
    if downloaded && std::fs::metadata(&staged).map(|m| m.len()).unwrap_or(0) > 500_000 {
        progress(format!("Update {tag} terunduh. Klik Update Tersedia untuk memasang."));
        UpdateCheckResult {
            ok: true,
            latest: tag.clone(),
            newer: true,
            downloaded: true,
            message: format!(
                "Update {tag} tersedia dan siap dipasang. Terpasang: v{current_version}."
            ),
        }
    } else {
        let _ = std::fs::remove_file(&staged);
        UpdateCheckResult {
            ok: true,
            latest: tag.clone(),
            newer: true,
            downloaded: false,
            message: format!(
                "Update {tag} terdeteksi, tetapi unduhan gagal. Pastikan gh sudah login (gh auth login)."
            ),
        }
    }
}

fn check_github_release(repo: &str, proxy: &EventLoopProxy<UserEvent>) {
    let progress_proxy = proxy.clone();
    let mut progress = |line: String| {
        let _ = progress_proxy.send_event(UserEvent::BuildLog(line));
    };
    let result = check_github_release_inner(repo, APP_VERSION, &mut progress);
    let _ = proxy.send_event(UserEvent::UpdateCheck(result));
}

fn spawn_manual_update_check(repo: String, proxy: EventLoopProxy<UserEvent>) {
    std::thread::spawn(move || {
        check_github_release(&repo, &proxy);
    });
}

/// Auto-build watcher: awasi src/main.rs + Cargo.toml di folder project.
/// Begitu berubah, jalankan cargo build ke target-update di background;
/// tombol Update di app akan menyala sendiri saat hasilnya siap.
fn spawn_build_watcher(proxy: EventLoopProxy<UserEvent>) {
    let Some(project) = std::env::current_exe().ok()
        .and_then(|exe| exe.parent().map(|p| p.to_path_buf()))
        .and_then(|release| release.parent().map(|p| p.to_path_buf()))
        .and_then(|target| target.parent().map(|p| p.to_path_buf()))
    else { return };
    if !project.join("Cargo.toml").exists() {
        return;
    }
    std::thread::spawn(move || {
        let stamp = |p: &PathBuf| -> (u64, u64) {
            std::fs::metadata(p)
                .map(|m| (
                    m.modified().ok()
                        .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
                        .map(|d| d.as_secs()).unwrap_or(0),
                    m.len(),
                ))
                .unwrap_or((0, 0))
        };
        let files = [
            project.join("src").join("main.rs"),
            project.join("Cargo.toml"),
        ];
        let mut last: Vec<(u64, u64)> = files.iter().map(|f| stamp(f)).collect();
        loop {
            std::thread::sleep(std::time::Duration::from_secs(2));
            let cur: Vec<(u64, u64)> = files.iter().map(|f| stamp(f)).collect();
            if cur == last {
                continue;
            }
            // Tunggu file stabil (pengiriman selesai) sebelum build.
            std::thread::sleep(std::time::Duration::from_secs(3));
            let stable: Vec<(u64, u64)> = files.iter().map(|f| stamp(f)).collect();
            last = stable;
            let _ = proxy.send_event(UserEvent::BuildLog(
                "Kode berubah, auto-build dimulai...".into()));
            let mut cmd = std::process::Command::new("cargo");
            cmd.args(["build", "--release", "--target-dir", "target-update"])
                .current_dir(&project)
                .stdout(std::process::Stdio::piped())
                .stderr(std::process::Stdio::piped());
            #[cfg(windows)]
            {
                use std::os::windows::process::CommandExt;
                cmd.creation_flags(0x0800_0000); // CREATE_NO_WINDOW
            }
            match cmd.output() {
                Ok(out) if out.status.success() => {
                    let _ = proxy.send_event(UserEvent::BuildLog(
                        "Auto-build BERHASIL. Klik Update Tersedia untuk memasang.".into()));
                }
                Ok(out) => {
                    let err = String::from_utf8_lossy(&out.stderr);
                    let tail: Vec<&str> = err.lines().rev().take(6).collect();
                    let tail: Vec<&str> = tail.into_iter().rev().collect();
                    let _ = proxy.send_event(UserEvent::BuildLog(
                        format!("Auto-build GAGAL: {}", tail.join(" | "))));
                }
                Err(e) => {
                    let _ = proxy.send_event(UserEvent::BuildLog(
                        format!("Auto-build tidak bisa jalan: {e}")));
                }
            }
        }
    });
}

/// UI eksternal (hot-reload): file di %APPDATA%\MuseMultiAkun\ui\ menang
/// atas UI tertanam, jadi tampilan bisa diubah live tanpa cargo build.
fn ui_html(dir: &PathBuf, name: &str, embedded: &str) -> String {
    let path = dir.join("ui").join(name);
    match std::fs::read_to_string(&path) {
        Ok(text) if text.len() > 200 => text,
        _ => embedded.to_string(),
    }
}

fn spawn_ui_watcher(dir: PathBuf, proxy: EventLoopProxy<UserEvent>) {
    std::thread::spawn(move || {
        let mut last: Vec<(u64, u64)> = Vec::new();
        loop {
            std::thread::sleep(std::time::Duration::from_secs(1));
            let mut cur = Vec::new();
            for name in ["sidebar.html", "dashboard.html"] {
                let meta = std::fs::metadata(dir.join("ui").join(name));
                let stamp = meta
                    .as_ref()
                    .map(|m| {
                        (
                            m.modified()
                                .ok()
                                .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
                                .map(|d| d.as_secs())
                                .unwrap_or(0),
                            m.len(),
                        )
                    })
                    .unwrap_or((0, 0));
                cur.push(stamp);
            }
            if !last.is_empty() && cur != last {
                let _ = proxy.send_event(UserEvent::ReloadUi);
            }
            last = cur;
        }
    });
}

fn fmt_time_wib(unix: u64) -> String {
    let t = unix + 7 * 3600;
    format!("{:02}:{:02}:{:02}", (t / 3600) % 24, (t / 60) % 60, t % 60)
}

fn now_unix() -> u64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0)
}

fn data_dir() -> PathBuf {
    if let Ok(appdata) = std::env::var("APPDATA") {
        PathBuf::from(appdata).join("MuseMultiAkun")
    } else {
        std::env::current_dir()
            .unwrap_or_else(|_| PathBuf::from("."))
            .join("MuseMultiAkun")
    }
}

fn load_store(dir: &PathBuf) -> Store {
    let path = dir.join("accounts.json");
    if let Ok(text) = std::fs::read_to_string(&path) {
        if let Ok(mut store) = serde_json::from_str::<Store>(&text) {
            if !store.accounts.is_empty() {
                // Perbaiki nama hasil deteksi lama yang ternyata ID sesi.
                for acc in store.accounts.iter_mut() {
                    if acc.auto_name
                        && acc.email.split('@').next().map(|s| s.len()).unwrap_or(0) < 2
                        && !acc.email.is_empty()
                    {
                        let num: String =
                            acc.id.chars().filter(|c| c.is_ascii_digit()).collect();
                        acc.name = format!("Akun {num}");
                        acc.email = String::new();
                        acc.auto_name = false;
                    }
                    if is_session_like_name(&acc.name) {
                        let num: String =
                            acc.id.chars().filter(|c| c.is_ascii_digit()).collect();
                        acc.name = if num.is_empty() {
                            "Akun".into()
                        } else {
                            format!("Akun {num}")
                        };
                        acc.auto_name = false;
                    }
                }
                let auto_approve = store.auto_approve;
                for acc in store.accounts.iter_mut() {
                    acc.auto_approve_effective = auto_approve;
                    if !auto_approve {
                        acc.approval_status = "off".into();
                        acc.approval_pending_count = 0;
                    } else if acc.approval_status.is_empty() || acc.approval_status == "off" {
                        acc.approval_status = "idle".into();
                    }
                }
                // Versi lama mengisi proxy otomatis saat pertama kali jalan.
                // Bersihkan sekali agar tidak ada yang memakai proxy bawaan;
                // pengguna mengisi ulang secara manual di Pengaturan Proxy.
                if store.proxy_config_version == 0 {
                    store.proxy_host.clear();
                    store.proxy_user.clear();
                    store.proxy_password.clear();
                    store.proxy_ssh_port = default_ssh_port();
                    store.proxy_local_port = default_local_port();
                    store.proxy_enabled = false;
                    store.proxy_config_version = 1;
                }
                if store.proxy_host.trim().is_empty() || store.proxy_user.trim().is_empty() {
                    store.proxy_enabled = false;
                }
                if store.proxy_ssh_port == 0 {
                    store.proxy_ssh_port = default_ssh_port();
                }
                if store.proxy_local_port == 0 {
                    store.proxy_local_port = default_local_port();
                }
                return store;
            }
        }
    }
    Store {
        accounts: vec![Account::new("acc1".into(), "Akun 1".into(), COLORS[0].into())],
        active: Some("acc1".into()),
        next_id: 2,
        launch_count: 0,
        first_launch_at: 0,
        last_launch_at: 0,
        proxy_enabled: false,
        proxy_host: String::new(),
        proxy_ssh_port: default_ssh_port(),
        proxy_user: String::new(),
        proxy_local_port: default_local_port(),
        proxy_password: String::new(),
        proxy_config_version: 1,
        sidebar_collapsed: false,
        github_repo: default_github_repo(),
        auto_approve: false,
    }
}

fn save_store(dir: &PathBuf, store: &Store) {
    let _ = std::fs::create_dir_all(dir);
    if let Ok(text) = serde_json::to_string_pretty(store) {
        let _ = std::fs::write(dir.join("accounts.json"), text);
    }
}

fn is_session_like_name(name: &str) -> bool {
    let name = name.trim();
    // UUID: 8-4-4-4-12 heksadesimal.
    let parts: Vec<&str> = name.split('-').collect();
    if parts.len() == 5
        && [8, 4, 4, 4, 12]
            .iter()
            .zip(&parts)
            .all(|(len, part)| part.len() == *len && part.chars().all(|c| c.is_ascii_hexdigit()))
    {
        return true;
    }
    // Token panjang tanpa spasi yang mengandung digit = ID, bukan nama orang.
    !name.contains(char::is_whitespace)
        && name.len() > 24
        && name.chars().any(|c| c.is_ascii_digit())
}

fn is_placeholder_name(name: &str) -> bool {
    let name = name.trim();
    if name.eq_ignore_ascii_case("akun baru") {
        return true;
    }
    if let Some(rest) = name.strip_prefix("Akun ") {
        return !rest.is_empty() && rest.chars().all(|c| c.is_ascii_digit());
    }
    false
}

const SIDEBAR_W_COLLAPSED: f64 = 64.0;

fn sidebar_bounds(win_w: f64, win_h: f64, sidebar_w: f64) -> Rect {
    Rect {
        position: dpi::LogicalPosition::new(0.0, 0.0).into(),
        size: dpi::LogicalSize::new(sidebar_w.min(win_w), win_h).into(),
    }
}

fn main_bounds(win_w: f64, win_h: f64, sidebar_w: f64) -> Rect {
    Rect {
        position: dpi::LogicalPosition::new(sidebar_w, 0.0).into(),
        size: dpi::LogicalSize::new((win_w - sidebar_w).max(50.0), win_h).into(),
    }
}

/// Lokasi exe hasil rebuild berikutnya yang siap dipasang lewat tombol Update.
fn staged_update() -> Option<PathBuf> {
    let exe = std::env::current_exe().ok()?;
    let exe_dir = exe.parent()?.to_path_buf();
    let candidates = [
        exe_dir.join("update").join("muse-multi-akun.exe"),
        exe_dir
            .join("..")
            .join("..")
            .join("target-update")
            .join("release")
            .join("muse-multi-akun.exe"),
    ];
    for cand in candidates {
        if cand.exists() && files_differ(&exe, &cand) {
            return Some(cand);
        }
    }
    None
}

fn files_differ(a: &PathBuf, b: &PathBuf) -> bool {
    let (Ok(ma), Ok(mb)) = (std::fs::metadata(a), std::fs::metadata(b)) else {
        return false;
    };
    if ma.len() != mb.len() {
        return true;
    }
    match (std::fs::read(a), std::fs::read(b)) {
        (Ok(ba), Ok(bb)) => ba != bb,
        _ => false,
    }
}

fn process_alive(pid: u32) -> bool {
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        let out = std::process::Command::new("tasklist")
            .args(["/FI", &format!("PID eq {pid}"), "/NH"])
            .creation_flags(0x0800_0000) // CREATE_NO_WINDOW
            .output();
        match out {
            Ok(out) => String::from_utf8_lossy(&out.stdout).contains(&pid.to_string()),
            Err(_) => false,
        }
    }
    #[cfg(not(windows))]
    {
        let _ = pid;
        false
    }
}

/// Mode khusus exe hasil rebuild: dipanggil oleh tombol Update di app lama.
/// Menunggu app lama tertutup, menimpa exe lama dengan dirinya sendiri
/// (app yang sama, path yang sama), lalu membuka app lagi.
fn apply_update(target: &str, wait_pid: u32) {
    for _ in 0..600 {
        if !process_alive(wait_pid) {
            break;
        }
        std::thread::sleep(std::time::Duration::from_millis(200));
    }
    std::thread::sleep(std::time::Duration::from_millis(500));
    if let Ok(me) = std::env::current_exe() {
        for _ in 0..30 {
            if std::fs::copy(&me, target).is_ok() {
                break;
            }
            std::thread::sleep(std::time::Duration::from_millis(500));
        }
    }
    // Buka app hasil update dan minta ia menghapus exe staging ini,
    // supaya di PC tetap hanya ada 1 app Muse Multi.
    let staged = std::env::current_exe()
        .map(|p| p.to_string_lossy().to_string())
        .unwrap_or_default();
    let _ = std::process::Command::new(target)
        .arg("--cleanup-staged")
        .arg(staged)
        .spawn();
}

fn logical_size(window: &Window) -> (f64, f64) {
    let size = window.inner_size().to_logical::<f64>(window.scale_factor());
    (size.width, size.height)
}

struct App {
    window: Window,
    sidebar: Option<WebView>,
    dashboard: Option<WebView>,
    /// true = panel utama menampilkan dashboard statistik (tampilan awal).
    show_dashboard: bool,
    proxy: EventLoopProxy<UserEvent>,
    store: Store,
    dir: PathBuf,
    views: HashMap<String, WebView>,
    contexts: HashMap<String, WebContext>,
    last_debug: HashMap<String, String>,
    update_available: bool,
    update_message: String,
    update_latest: String,
    update_checking: bool,
    update_error: String,
    update_checked_at: u64,
    exit_requested: bool,
    proxy_child: Option<std::process::Child>,
    /// true hanya bila tunnel benar-benar hidup; webview memakai proxy
    /// hanya saat ini true, selain itu jalur langsung (tidak menggantung).
    proxy_active: bool,
    proxy_status: String,
    proxy_pubkey: String,
    proxy_password: String,
    proxy_log: Vec<String>,
    /// Penghitung tick event loop untuk memicu scan berkala webview akun.
    scan_tick: u64,
}

impl App {
    fn sidebar_w(&self) -> f64 {
        if self.store.sidebar_collapsed { SIDEBAR_W_COLLAPSED } else { SIDEBAR_W }
    }

    fn log_proxy(&mut self, msg: &str) {
        let now = now_unix();
        let line = format!("[{}] {}", fmt_time_wib(now), msg);
        self.proxy_log.push(line.clone());
        if self.proxy_log.len() > 200 {
            self.proxy_log.remove(0);
        }
        use std::io::Write;
        if let Ok(mut f) = std::fs::OpenOptions::new()
            .create(true).append(true).open(self.dir.join("proxy.log"))
        {
            let _ = writeln!(f, "{line}");
        }
    }

    fn state_json(&self) -> String {
        serde_json::json!({
            "accounts": self.store.accounts,
            "active": self.store.active,
            "mode": if self.show_dashboard { "dashboard" } else { "account" },
            "launch_count": self.store.launch_count,
            "first_launch_at": self.store.first_launch_at,
            "last_launch_at": self.store.last_launch_at,
            "version": APP_VERSION,
            "update_available": self.update_available,
            "update_message": self.update_message,
            "update_latest": self.update_latest,
            "update_checking": self.update_checking,
            "update_error": self.update_error,
            "update_checked_at": self.update_checked_at,
            "proxy_enabled": self.store.proxy_enabled,
            "proxy_status": self.proxy_status,
            "proxy_pubkey": self.proxy_pubkey,
            "proxy_host": self.store.proxy_host,
            "proxy_ssh_port": self.store.proxy_ssh_port,
            "proxy_user": self.store.proxy_user,
            "proxy_local_port": self.store.proxy_local_port,
            "proxy_active": self.proxy_active,
            "proxy_log": self.proxy_log,
            "sidebar_collapsed": self.store.sidebar_collapsed,
            "auto_approve": self.store.auto_approve,
        })
        .to_string()
    }

    /// Deteksi update otomatis: cek berkala apakah exe hasil rebuild
    /// (target-update) sudah siap, tanpa perlu restart app.
    fn refresh_update(&mut self) {
        let available = staged_update().is_some();
        if available != self.update_available {
            self.update_available = available;
            if available {
                self.update_message = "Update baru terdeteksi, klik untuk pasang.".into();
            }
            self.push_state();
        }
    }

    fn push_state(&self) {
        let script = format!("window.render({});", self.state_json());
        if let Some(sidebar) = &self.sidebar {
            let _ = sidebar.evaluate_script(&script);
        }
        if let Some(dashboard) = &self.dashboard {
            let _ = dashboard.evaluate_script(&script);
        }
    }

    fn ipc_handler(&self) -> impl Fn(wry::http::Request<String>) + 'static {
        let proxy = self.proxy.clone();
        move |req: wry::http::Request<String>| {
            let _ = proxy.send_event(UserEvent::Ipc(req.body().clone()));
        }
    }

    fn reload_ui(&mut self) {
        if let Some(sidebar) = &self.sidebar {
            let _ = sidebar.load_html(&ui_html(
                &self.dir, "sidebar.html", include_str!("sidebar.html")));
        }
        if let Some(dashboard) = &self.dashboard {
            let _ = dashboard.load_html(&ui_html(
                &self.dir, "dashboard.html", include_str!("dashboard.html")));
        }
        self.log_proxy("UI dimuat ulang (hot-reload).");
    }

    fn init(&mut self) {
        if self.sidebar.is_some() {
            return;
        }
        self.window.set_visible(true);
        spawn_ui_watcher(self.dir.clone(), self.proxy.clone());
        spawn_build_watcher(self.proxy.clone());
        spawn_release_checker(self.store.github_repo.clone(), self.proxy.clone());
        let (w, h) = logical_size(&self.window);

        let sidebar = WebViewBuilder::new()
            .with_html(ui_html(&self.dir, "sidebar.html", include_str!("sidebar.html")))
            .with_bounds(sidebar_bounds(w, h, self.sidebar_w()))
            .with_ipc_handler(self.ipc_handler())
            .build_as_child(&self.window)
            .expect("gagal membuat webview sidebar");
        self.sidebar = Some(sidebar);

        let dashboard = WebViewBuilder::new()
            .with_html(ui_html(&self.dir, "dashboard.html", include_str!("dashboard.html")))
            .with_bounds(main_bounds(w, h, self.sidebar_w()))
            .with_ipc_handler(self.ipc_handler())
            .build_as_child(&self.window)
            .expect("gagal membuat webview dashboard");
        self.dashboard = Some(dashboard);

        // Muat semua akun di belakang layar agar status login dan nama/email
        // tiap akun langsung terdeteksi untuk dashboard, tanpa harus diklik
        // satu per satu. Sesi tiap akun tetap terpisah per folder.
        let ids: Vec<String> = self.store.accounts.iter().map(|a| a.id.clone()).collect();
        for id in &ids {
            self.ensure_view(id);
        }

        self.show_current();
        self.push_state();
    }

    fn ensure_view(&mut self, id: &str) {
        if self.views.contains_key(id) {
            return;
        }
        let account_dir = self.dir.join("accounts").join(id);
        let _ = std::fs::create_dir_all(&account_dir);
        let mut context = WebContext::new(Some(account_dir));
        let (w, h) = logical_size(&self.window);
        let script = DETECTION_JS
            .replace("__ACCOUNT_ID__", id)
            .replace(
                "__AUTO_APPROVE__",
                if self.store.auto_approve { "true" } else { "false" },
            );
        let mut builder = WebViewBuilder::new_with_web_context(&mut context);
        #[cfg(windows)]
        if self.store.proxy_enabled && self.proxy_active {
            builder = builder.with_additional_browser_args(&format!(
                "--proxy-server=socks5://127.0.0.1:{}", self.store.proxy_local_port
            ));
        }
        let view = builder
            .with_url(HOME_URL)
            .with_bounds(main_bounds(w, h, self.sidebar_w()))
            .with_visible(false)
            .with_initialization_script(&script)
            .with_ipc_handler(self.ipc_handler())
            .with_new_window_req_handler(|_url, _features| NewWindowResponse::Allow)
            .build_as_child(&self.window)
            .expect("gagal membuat webview akun");
        self.contexts.insert(id.to_string(), context);
        self.views.insert(id.to_string(), view);
    }

    fn show_current(&mut self) {
        if !self.show_dashboard {
            if let Some(active) = self.store.active.clone() {
                self.ensure_view(&active);
            }
        }
        let (w, h) = logical_size(&self.window);
        for (id, view) in &self.views {
            let is_visible =
                !self.show_dashboard && Some(id) == self.store.active.as_ref();
            if is_visible {
                let _ = view.set_bounds(main_bounds(w, h, self.sidebar_w()));
            }
            let _ = view.set_visible(is_visible);
        }
        if let Some(dashboard) = &self.dashboard {
            let _ = dashboard.set_bounds(main_bounds(w, h, self.sidebar_w()));
            let _ = dashboard.set_visible(self.show_dashboard);
        }
        if let Some(sidebar) = &self.sidebar {
            let _ = sidebar.set_bounds(sidebar_bounds(w, h, self.sidebar_w()));
            let _ = sidebar.set_visible(true);
        }
    }

    fn switch_to(&mut self, id: &str) {
        if !self.store.accounts.iter().any(|a| a.id == id) {
            return;
        }
        self.store.active = Some(id.to_string());
        self.show_dashboard = false;
        if let Some(acc) = self.store.accounts.iter_mut().find(|a| a.id == id) {
            acc.open_count += 1;
            acc.last_active_at = now_unix();
        }
        save_store(&self.dir, &self.store);
        self.show_current();
        self.push_state();
    }

    fn handle_detected(&mut self, msg: &serde_json::Value) {
        if let (Some(id), Some(debug)) = (msg["id"].as_str(), msg["debug"].as_str()) {
            if self.last_debug.get(id).map(|s| s.as_str()) != Some(debug) {
                self.last_debug.insert(id.to_string(), debug.to_string());
                let line = format!("{} {} {}\n", now_unix(), id, debug);
                use std::io::Write;
                if let Ok(mut f) = std::fs::OpenOptions::new()
                    .create(true)
                    .append(true)
                    .open(self.dir.join("identity-debug.log"))
                {
                    let _ = f.write_all(line.as_bytes());
                }
            }
        }
        let Some(id) = msg["id"].as_str() else { return };
        let name = msg["name"].as_str().unwrap_or("").trim().to_string();
        let email = msg["email"].as_str().unwrap_or("").trim().to_lowercase();
        let status = msg["status"].as_str().unwrap_or("").trim().to_string();
        let username = msg["username"].as_str().unwrap_or("").trim().to_string();
        let plan = msg["plan"].as_str().unwrap_or("").trim().to_string();
        let usage_used = msg["usage_used"].as_f64().unwrap_or(-1.0);
        let usage_reset = msg["usage_reset"].as_str().unwrap_or("").trim().to_string();
        let usage_extra = msg["usage_extra"].as_str().unwrap_or("").trim().to_string();

        let mut changed = false;
        if let Some(acc) = self.store.accounts.iter_mut().find(|a| a.id == id) {
            if !email.is_empty() && acc.email != email {
                acc.email = email;
                changed = true;
            }
            if !status.is_empty() && acc.status != status {
                acc.status = status;
                changed = true;
            }
            // Nama otomatis hanya menimpa nama placeholder ("Akun 1") atau
            // nama hasil deteksi sebelumnya — rename manual Bos tidak ditimpa.
            if !name.is_empty()
                && !is_session_like_name(&name)
                && acc.name != name
                && (acc.auto_name || is_placeholder_name(&acc.name))
            {
                acc.name = name;
                acc.auto_name = true;
                changed = true;
            }
            if !username.is_empty()
                && !is_session_like_name(&username)
                && acc.username != username
            {
                acc.username = username;
                changed = true;
            }
            if !plan.is_empty() && acc.plan != plan {
                acc.plan = plan;
                changed = true;
            }
            if (0.0..=100.0).contains(&usage_used)
                && (acc.usage_used_percent - usage_used).abs() > 0.01
            {
                acc.usage_used_percent = usage_used;
                acc.usage_updated_at = now_unix();
                changed = true;
            }
            if !usage_reset.is_empty() && acc.usage_reset != usage_reset {
                acc.usage_reset = usage_reset;
                changed = true;
            }
            if !usage_extra.is_empty() && acc.usage_extra != usage_extra {
                acc.usage_extra = usage_extra;
                changed = true;
            }
            if changed {
                acc.last_detected_at = now_unix();
            }
        }
        if changed {
            save_store(&self.dir, &self.store);
            self.push_state();
        }
    }

    fn apply_auto_approve(&self) {
        let script = format!(
            "window.__museSetAutoApprove && window.__museSetAutoApprove({});",
            if self.store.auto_approve { "true" } else { "false" }
        );
        for view in self.views.values() {
            let _ = view.evaluate_script(&script);
        }
    }

    fn request_scans(&self) {
        for view in self.views.values() {
            let _ = view.evaluate_script(
                "window.__museMultiScan && window.__museMultiScan();",
            );
        }
    }

    fn handle_update_check(&mut self, res: UpdateCheckResult) {
        self.update_checking = false;
        self.update_checked_at = now_unix();
        if !res.latest.is_empty() {
            self.update_latest = res.latest.clone();
        }
        if res.ok {
            if res.downloaded {
                self.update_available = true;
                self.update_error.clear();
            } else if res.newer {
                self.update_error = res.message.clone();
            } else {
                self.update_error.clear();
            }
        } else {
            self.update_error = res.message.clone();
        }
        self.update_message = res.message.clone();
        self.log_proxy(&format!("Cek update: {}", res.message));
        self.push_state();
    }

    fn handle_ipc(&mut self, body: &str) {
        let Ok(msg) = serde_json::from_str::<serde_json::Value>(body) else {
            return;
        };
        match msg["type"].as_str() {
            Some("ready") => self.push_state(),
            Some("detected") => self.handle_detected(&msg),
            Some("dashboard") => {
                self.show_dashboard = true;
                self.show_current();
                self.push_state();
            }
            Some("switch") => {
                if let Some(id) = msg["id"].as_str() {
                    let id = id.to_string();
                    self.switch_to(&id);
                }
            }
            Some("add") => {
                let id = format!("acc{}", self.store.next_id);
                // Nama sementara; setelah login, nama akun terbaca otomatis.
                let name = msg["name"]
                    .as_str()
                    .map(|n| n.trim().to_string())
                    .filter(|n| !n.is_empty())
                    .unwrap_or_else(|| format!("Akun {}", self.store.next_id));
                self.store.next_id += 1;
                let color = COLORS[self.store.accounts.len() % COLORS.len()].to_string();
                let mut acc = Account::new(id.clone(), name, color);
                acc.open_count = 1;
                acc.last_active_at = now_unix();
                self.store.accounts.push(acc);
                self.store.active = Some(id);
                self.show_dashboard = false;
                save_store(&self.dir, &self.store);
                self.show_current();
                self.push_state();
            }
            Some("rename") => {
                if let (Some(id), Some(name)) = (msg["id"].as_str(), msg["name"].as_str()) {
                    let name = name.trim();
                    if !name.is_empty() {
                        if let Some(acc) =
                            self.store.accounts.iter_mut().find(|a| a.id == id)
                        {
                            acc.name = name.to_string();
                            acc.auto_name = false;
                        }
                        save_store(&self.dir, &self.store);
                        self.push_state();
                    }
                }
            }
            Some("delete") => {
                if let Some(id) = msg["id"].as_str() {
                    if self.store.accounts.len() > 1 {
                        let id = id.to_string();
                        self.views.remove(&id);
                        self.contexts.remove(&id);
                        self.store.accounts.retain(|a| a.id != id);
                        if self.store.active.as_deref() == Some(id.as_str()) {
                            self.store.active =
                                self.store.accounts.first().map(|a| a.id.clone());
                        }
                        save_store(&self.dir, &self.store);
                        // Hapus folder sesi akun; WebView2 mungkin masih
                        // memegang file sesaat, jadi coba beberapa kali.
                        let account_dir = self.dir.join("accounts").join(&id);
                        for _ in 0..5 {
                            if std::fs::remove_dir_all(&account_dir).is_ok()
                                || !account_dir.exists()
                            {
                                break;
                            }
                            std::thread::sleep(std::time::Duration::from_millis(300));
                        }
                        self.show_current();
                        self.push_state();
                    }
                }
            }
            Some("update") | Some("check_update") => {
                match staged_update() {
                    Some(staged) => {
                        // Jalankan exe hasil rebuild dalam mode pasang-update,
                        // lalu app ini menutup dirinya; exe baru menimpa exe
                        // lama di path yang sama dan membuka app lagi.
                        if let Ok(current) = std::env::current_exe() {
                            let spawned = std::process::Command::new(&staged)
                                .arg("--apply-update")
                                .arg(&current)
                                .arg(std::process::id().to_string())
                                .spawn();
                            if spawned.is_ok() {
                                save_store(&self.dir, &self.store);
                                self.exit_requested = true;
                            } else {
                                let msg = "Gagal memulai update.".to_string();
                                self.update_error = msg.clone();
                                self.update_message = msg;
                                self.push_state();
                            }
                        }
                    }
                    None => {
                        // Tidak ada exe staging: picu pengecekan GitHub nyata.
                        if self.update_checking {
                            self.push_state();
                        } else {
                            self.update_checking = true;
                            self.update_error.clear();
                            self.update_message = format!(
                                "Memeriksa update... (terpasang v{APP_VERSION})"
                            );
                            self.log_proxy(&format!(
                                "Cek update manual dimulai (terpasang v{APP_VERSION})."
                            ));
                            self.push_state();
                            if self.store.github_repo.trim().is_empty() {
                                self.handle_update_check(update_error(
                                    "Gagal cek update: repo GitHub belum diatur.",
                                ));
                            } else {
                                spawn_manual_update_check(
                                    self.store.github_repo.clone(),
                                    self.proxy.clone(),
                                );
                            }
                        }
                    }
                }
            }
            Some("check_proxy") | Some("check_proxy_all") => {
                let ids: Vec<String> = if msg["type"].as_str() == Some("check_proxy_all") {
                    self.store.accounts.iter().map(|a| a.id.clone()).collect()
                } else {
                    vec![msg["id"].as_str().unwrap_or("").to_string()]
                };
                for id in &ids {
                    if let Some(acc) = self.store.accounts.iter_mut().find(|a| &a.id == id) {
                        acc.proxy_checking = true;
                    }
                    self.ensure_view(id);
                    if let Some(view) = self.views.get(id) {
                        let _ = view.evaluate_script(
                            "window.__checkProxy && window.__checkProxy();");
                    }
                }
                self.log_proxy(&format!("Cek proxy {} akun...", ids.len()));
                self.push_state();
            }
            Some("proxy_result") => {
                let id = msg["id"].as_str().unwrap_or("").to_string();
                let ip = msg["ip"].as_str().unwrap_or("").trim().to_string();
                let ok = msg["ok"].as_bool().unwrap_or(false);
                let mut label = id.clone();
                if let Some(acc) = self.store.accounts.iter_mut().find(|a| a.id == id) {
                    acc.proxy_checking = false;
                    acc.proxy_checked_at = now_unix();
                    if ok && !ip.is_empty() {
                        acc.proxy_ip = ip.clone();
                    }
                    label = acc.name.clone();
                }
                if ok && !ip.is_empty() {
                    self.log_proxy(&format!("{label}: IP keluar {ip}"));
                } else {
                    self.log_proxy(&format!("{label}: cek proxy GAGAL (tidak ada respons IP)"));
                }
                save_store(&self.dir, &self.store);
                self.push_state();
            }
            Some("sidebar_toggle") => {
                self.store.sidebar_collapsed = !self.store.sidebar_collapsed;
                save_store(&self.dir, &self.store);
                self.on_resize();
                self.show_current();
                self.push_state();
            }
            Some("save_proxy") => {
                self.store.proxy_host =
                    msg["host"].as_str().unwrap_or("").trim().to_string();
                self.store.proxy_user =
                    msg["user"].as_str().unwrap_or("").trim().to_string();
                self.store.proxy_ssh_port =
                    msg["ssh_port"].as_u64().unwrap_or(22).clamp(1, 65535) as u16;
                self.store.proxy_local_port =
                    msg["local_port"].as_u64().unwrap_or(1081).clamp(1, 65535) as u16;
                // Password kosong = pertahankan yang sudah tersimpan lokal.
                let password = msg["password"].as_str().unwrap_or("");
                if !password.is_empty() {
                    self.proxy_password = password.to_string();
                    self.store.proxy_password = password.to_string();
                }
                self.store.proxy_config_version = 1;
                let configured = !self.store.proxy_host.is_empty()
                    && !self.store.proxy_user.is_empty();
                self.store.proxy_enabled = configured;
                save_store(&self.dir, &self.store);
                if let Some(mut child) = self.proxy_child.take() {
                    let _ = child.kill();
                }
                if !configured {
                    self.proxy_active = false;
                    self.proxy_status =
                        "Proxy belum diatur. Isi host, port SSH, user, dan password di Pengaturan Proxy."
                            .into();
                    self.proxy_pubkey = String::new();
                    self.log_proxy("Proxy belum diatur (host/user kosong).");
                    self.update_message =
                        "Proxy belum diatur. Aplikasi tetap berjalan tanpa proxy.".into();
                    self.push_state();
                } else {
                    let (child, status, pubkey) =
                        start_proxy(&self.dir, &self.store, &self.proxy_password.clone());
                    self.proxy_active = child.is_some();
                    self.proxy_child = child;
                    self.proxy_status = status.clone();
                    self.proxy_pubkey = pubkey;
                    self.log_proxy(&format!(
                        "Simpan pengaturan proxy {}@{}:{} (lokal {})",
                        self.store.proxy_user, self.store.proxy_host,
                        self.store.proxy_ssh_port, self.store.proxy_local_port));
                    self.log_proxy(&status);
                    if self.proxy_active {
                        // Muat ulang semua akun agar langsung lewat proxy.
                        self.views.clear();
                        self.contexts.clear();
                        let ids: Vec<String> =
                            self.store.accounts.iter().map(|a| a.id.clone()).collect();
                        for id in &ids {
                            self.ensure_view(id);
                        }
                        self.show_current();
                        self.update_message =
                            "Proxy aktif, semua akun dimuat ulang lewat proxy.".into();
                    } else {
                        self.update_message =
                            "Pengaturan disimpan, tapi tunnel belum aktif. Periksa isiannya.".into();
                    }
                    self.push_state();
                }
            }
            Some("toggle_proxy") => {
                if !self.store.proxy_enabled {
                    let configured = !self.store.proxy_host.trim().is_empty()
                        && !self.store.proxy_user.trim().is_empty();
                    if !configured {
                        self.proxy_active = false;
                        self.proxy_status =
                            "Proxy belum diatur. Isi host, port SSH, user, dan password di Pengaturan Proxy."
                                .into();
                        self.log_proxy("Proxy belum diatur (host/user kosong).");
                        self.update_message =
                            "Proxy belum diatur. Aplikasi tetap berjalan tanpa proxy.".into();
                        self.push_state();
                    } else {
                        self.store.proxy_enabled = true;
                        save_store(&self.dir, &self.store);
                        if self.proxy_child.is_none() {
                            let (child, status, pubkey) = start_proxy(
                                &self.dir, &self.store, &self.proxy_password.clone());
                            self.proxy_active = child.is_some();
                            self.proxy_child = child;
                            self.proxy_status = status.clone();
                            self.proxy_pubkey = pubkey;
                            self.log_proxy(&status);
                        }
                        self.update_message =
                            "Proxy dinyalakan. Tutup & buka lagi app agar semua akun lewat proxy.".into();
                        self.push_state();
                    }
                } else {
                    self.store.proxy_enabled = false;
                    save_store(&self.dir, &self.store);
                    if let Some(mut child) = self.proxy_child.take() {
                        let _ = child.kill();
                    }
                    self.proxy_active = false;
                    self.proxy_status = "Proxy mati (IP langsung).".into();
                    self.log_proxy("Proxy dimatikan manual.");
                    self.update_message =
                        "Proxy dimatikan. Tutup & buka lagi app agar berlaku.".into();
                    self.push_state();
                }
            }
            Some("toggle_auto_approve") | Some("set_auto_approve") => {
                let value = msg["value"]
                    .as_bool()
                    .unwrap_or(!self.store.auto_approve);
                if self.store.auto_approve != value {
                    self.store.auto_approve = value;
                    for acc in self.store.accounts.iter_mut() {
                        acc.auto_approve_effective = value;
                        if !value {
                            acc.approval_status = "off".into();
                            acc.approval_pending_count = 0;
                        } else if acc.approval_status.is_empty()
                            || acc.approval_status == "off"
                        {
                            acc.approval_status = "idle".into();
                        }
                    }
                    save_store(&self.dir, &self.store);
                    self.apply_auto_approve();
                    self.log_proxy(if value {
                        "Auto-approve diaktifkan."
                    } else {
                        "Auto-approve dimatikan."
                    });
                    self.push_state();
                }
            }
            Some("auto_approve_status") => {
                let id = msg["id"].as_str().unwrap_or("").to_string();
                let mut status = msg["status"].as_str().unwrap_or("").to_string();
                let count = msg["pending_count"].as_u64().unwrap_or(0).min(99);
                if !["off", "idle", "pending", "acted", "blocked"]
                    .contains(&status.as_str())
                {
                    return;
                }
                if !self.store.auto_approve {
                    status = "off".into();
                }
                let mut changed = false;
                if let Some(acc) = self.store.accounts.iter_mut().find(|a| a.id == id) {
                    if acc.approval_status != status
                        || acc.approval_pending_count != count
                    {
                        acc.approval_status = status;
                        acc.approval_pending_count = count;
                        changed = true;
                    }
                }
                if changed {
                    save_store(&self.dir, &self.store);
                    self.push_state();
                }
            }
            Some("auto_approve_event") => {
                let id = msg["id"].as_str().unwrap_or("").to_string();
                let event = msg["event"].as_str().unwrap_or("").to_string();
                let action = msg["action"]
                    .as_str()
                    .unwrap_or("")
                    .trim()
                    .chars()
                    .take(80)
                    .collect::<String>();
                let selector = msg["selector"]
                    .as_str()
                    .unwrap_or("")
                    .trim()
                    .chars()
                    .take(160)
                    .collect::<String>();
                let mut acted = false;
                if event == "acted" {
                    let now = now_unix();
                    if let Some(acc) =
                        self.store.accounts.iter_mut().find(|a| a.id == id)
                    {
                        acc.last_auto_approve_at = now;
                        acc.last_auto_approve_action = action.clone();
                        acc.approval_last_at = now;
                        acc.approval_last_action = action.clone();
                        if acc.auto_approve_effective {
                            acc.approval_status = "acted".into();
                        }
                        acted = true;
                    }
                    if acted {
                        save_store(&self.dir, &self.store);
                    }
                }
                if acted {
                    let label = self
                        .store
                        .accounts
                        .iter()
                        .find(|a| a.id == id)
                        .map(|a| a.name.clone())
                        .unwrap_or_else(|| id.clone());
                    self.log_proxy(&format!(
                        "Auto-approve: {label} -> {action} [{selector}]"
                    ));
                    self.push_state();
                }
            }
            Some("settings_diag") => {
                // Diagnostik non-invasif: hanya judul section yang diizinkan,
                // tanpa nilai token/rahasia apa pun.
                let id = msg["id"].as_str().unwrap_or("").to_string();
                let phase = msg["phase"].as_str().unwrap_or("").chars().take(30).collect::<String>();
                let titles = msg["titles"]
                    .as_array()
                    .map(|a| {
                        a.iter()
                            .filter_map(|v| v.as_str())
                            .take(20)
                            .map(|t| t.chars().take(40).collect::<String>())
                            .collect::<Vec<_>>()
                            .join(", ")
                    })
                    .unwrap_or_default();
                let extra_visible = msg["extra_section"].as_bool().unwrap_or(false);
                let elements = msg["elements"].as_u64().unwrap_or(0);
                let scroll_h = msg["scroll_height"].as_u64().unwrap_or(0);
                let client_h = msg["client_height"].as_u64().unwrap_or(0);
                let label = self
                    .store
                    .accounts
                    .iter()
                    .find(|a| a.id == id)
                    .map(|a| a.name.clone())
                    .unwrap_or_else(|| id.clone());
                self.log_proxy(&format!(
                    "Settings {label} ({phase}): sections=[{titles}] additional_tokens={} elems={elements} scroll={scroll_h}/{client_h}",
                    if extra_visible { "terlihat" } else { "tidak terlihat" }
                ));
            }
            Some("refresh") => {
                // Minta semua webview akun memindai ulang identitasnya.
                self.request_scans();
                self.push_state();
            }
            Some("reload") => {
                self.show_dashboard = false;
                if let Some(active) = &self.store.active {
                    if let Some(view) = self.views.get(active) {
                        let _ = view.reload();
                    }
                }
                self.show_current();
                self.push_state();
            }
            Some("home") => {
                self.show_dashboard = false;
                if let Some(active) = &self.store.active {
                    if let Some(view) = self.views.get(active) {
                        let _ = view.load_url(HOME_URL);
                    }
                }
                self.show_current();
                self.push_state();
            }
            _ => {}
        }
    }

    fn on_resize(&mut self) {
        let (w, h) = logical_size(&self.window);
        if let Some(sidebar) = &self.sidebar {
            let _ = sidebar.set_bounds(sidebar_bounds(w, h, self.sidebar_w()));
        }
        if let Some(dashboard) = &self.dashboard {
            let _ = dashboard.set_bounds(main_bounds(w, h, self.sidebar_w()));
        }
        if let Some(active) = &self.store.active {
            if let Some(view) = self.views.get(active) {
                let _ = view.set_bounds(main_bounds(w, h, self.sidebar_w()));
            }
        }
    }
}

/// Ikon jendela dari src/assets/app.ico (dipilih ukuran terbesar).
/// Mengembalikan None bila aset tidak ada / gagal didekode (fallback aman).
#[cfg(windows)]
fn load_window_icon() -> Option<tao::window::Icon> {
    static ICON_BYTES: &[u8] = include_bytes!(concat!(env!("OUT_DIR"), "/app.ico"));
    if ICON_BYTES.is_empty() {
        return None;
    }
    let dir = ico::IconDir::read(std::io::Cursor::new(ICON_BYTES)).ok()?;
    let mut best: Option<ico::IconImage> = None;
    for entry in dir.entries() {
        if let Ok(img) = entry.decode() {
            let area = img.width().saturating_mul(img.height());
            let better = best
                .as_ref()
                .map(|b| area > b.width().saturating_mul(b.height()))
                .unwrap_or(true);
            if better {
                best = Some(img);
            }
        }
    }
    let img = best?;
    tao::window::Icon::from_rgba(img.rgba_data().to_vec(), img.width(), img.height()).ok()
}

fn main() {
    let args: Vec<String> = std::env::args().collect();
    if args.len() >= 4 && args[1] == "--apply-update" {
        apply_update(&args[2], args[3].parse().unwrap_or(0));
        return;
    }
    if args.len() >= 3 && args[1] == "--cleanup-staged" {
        let staged = args[2].clone();
        std::thread::spawn(move || {
            for _ in 0..60 {
                if std::fs::remove_file(&staged).is_ok()
                    || !std::path::Path::new(&staged).exists()
                {
                    break;
                }
                std::thread::sleep(std::time::Duration::from_millis(500));
            }
        });
    }
    // Catat panic ke file log (exe GUI tidak punya console untuk stderr).
    std::panic::set_hook(Box::new(|info| {
        let dir = data_dir();
        let _ = std::fs::create_dir_all(&dir);
        let msg = format!("panic: {info}\n");
        let _ = std::fs::write(dir.join("panic.log"), msg);
    }));

    let dir = data_dir();
    let _ = std::fs::create_dir_all(dir.join("accounts"));
    let mut store = load_store(&dir);
    // Statistik pembukaan aplikasi untuk dashboard.
    let now = now_unix();
    if store.first_launch_at == 0 {
        store.first_launch_at = now;
    }
    store.last_launch_at = now;
    store.launch_count += 1;
    save_store(&dir, &store);

    let event_loop = EventLoopBuilder::<UserEvent>::with_user_event().build();
    let proxy: EventLoopProxy<UserEvent> = event_loop.create_proxy();

    #[allow(unused_mut)]
    let mut window_builder = WindowBuilder::new()
        .with_title("Muse Multi Akun")
        .with_inner_size(LogicalSize::new(1280.0, 800.0))
        .with_min_inner_size(LogicalSize::new(760.0, 480.0));
    #[cfg(windows)]
    if let Some(icon) = load_window_icon() {
        window_builder = window_builder.with_window_icon(Some(icon));
    }
    let window = window_builder
        .build(&event_loop)
        .expect("gagal membuat window");

    let proxy_configured =
        !store.proxy_host.trim().is_empty() && !store.proxy_user.trim().is_empty();
    let saved_proxy_password = store.proxy_password.clone();
    let (proxy_child, proxy_status, proxy_pubkey) = if store.proxy_enabled && proxy_configured {
        start_proxy(&dir, &store, &saved_proxy_password)
    } else {
        (
            None,
            if proxy_configured {
                "Proxy mati (IP langsung).".to_string()
            } else {
                "Proxy belum diatur. Isi host, port SSH, user, dan password di Pengaturan Proxy."
                    .to_string()
            },
            String::new(),
        )
    };

    let mut app = App {
        window,
        sidebar: None,
        dashboard: None,
        // Pertama kali app dibuka: tampilkan dashboard statistik dulu.
        show_dashboard: true,
        proxy,
        store,
        dir,
        views: HashMap::new(),
        contexts: HashMap::new(),
        last_debug: HashMap::new(),
        update_available: staged_update().is_some(),
        update_message: String::new(),
        update_latest: String::new(),
        update_checking: false,
        update_error: String::new(),
        update_checked_at: 0,
        exit_requested: false,
        proxy_active: proxy_child.is_some(),
        proxy_child,
        proxy_status,
        proxy_pubkey,
        proxy_password: saved_proxy_password,
        proxy_log: Vec::new(),
        scan_tick: 0,
    };

    event_loop.run(move |event, _, control_flow| {
        *control_flow = ControlFlow::WaitUntil(
            std::time::Instant::now() + std::time::Duration::from_secs(15),
        );
        match event {
            Event::NewEvents(StartCause::Init) => app.init(),
            Event::NewEvents(StartCause::ResumeTimeReached { .. }) => {
                app.refresh_update();
                // Webview tersembunyi bisa men-throttle timer JS; dorong scan
                // identitas/usage dari sisi Rust tiap ~30 detik.
                app.scan_tick = app.scan_tick.wrapping_add(1);
                if app.scan_tick % 2 == 0 {
                    app.request_scans();
                }
            }
            Event::UserEvent(UserEvent::ReloadUi) => {
                app.reload_ui();
            }
            Event::UserEvent(UserEvent::BuildLog(line)) => {
                app.log_proxy(&line);
                app.refresh_update();
                app.push_state();
            }
            Event::UserEvent(UserEvent::UpdateCheck(res)) => {
                app.handle_update_check(res);
            }
            Event::UserEvent(UserEvent::Ipc(body)) => {
                app.handle_ipc(&body);
                if app.exit_requested {
                    *control_flow = ControlFlow::Exit;
                }
            }
            Event::WindowEvent { event, .. } => match event {
                WindowEvent::CloseRequested => {
                    if let Some(mut child) = app.proxy_child.take() {
                        let _ = child.kill();
                    }
                    *control_flow = ControlFlow::Exit;
                }
                WindowEvent::Resized(_) | WindowEvent::ScaleFactorChanged { .. } => {
                    app.on_resize()
                }
                _ => {}
            },
            _ => {}
        }
    });
}

#[cfg(all(test, unix))]
mod update_tests {
    use super::*;
    use std::os::unix::fs::PermissionsExt;

    #[test]
    fn version_compare_and_parse() {
        assert!(version_newer("v0.3.12", "0.3.11"));
        assert!(!version_newer("v0.3.11", "0.3.11"));
        assert!(!version_newer("garbage", "0.3.11"));
        assert_eq!(
            parse_latest_tag(br#"{"tag_name":"v0.3.12"}"#).unwrap(),
            "v0.3.12"
        );
        let err = parse_latest_tag(br#"{"message":"Not Found"}"#).unwrap_err();
        assert!(err.contains("Not Found"), "err={err}");
        assert!(gh_error_message("HTTP 401: Bad credentials").contains("gh auth login"));
        assert!(gh_error_message("HTTP 404: Not Found").contains("Repo private"));
    }

    #[test]
    fn manual_check_runs_real_lookup_and_reports_errors() {
        let dir = std::env::temp_dir().join(format!("muse-gh-test-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        let script = r#"#!/bin/sh
if [ "$FAKE_GH_MODE" = "fail" ]; then
  echo "To get started with GitHub CLI, please run:  gh auth login" >&2
  exit 1
fi
if [ "$1" = "api" ]; then
  printf '%s' "$FAKE_GH_JSON"
  exit 0
fi
if [ "$1" = "release" ] && [ "$2" = "download" ]; then
  prev=""
  for a in "$@"; do
    if [ "$prev" = "--dir" ]; then
      mkdir -p "$a"
      dd if=/dev/zero of="$a/muse-multi-akun.exe" bs=1024 count=600 2>/dev/null
      exit 0
    fi
    prev="$a"
  done
fi
exit 1
"#;
        for name in ["gh", "curl", "curl.exe"] {
            let path = dir.join(name);
            let body = if name == "gh" {
                script.to_string()
            } else {
                "#!/bin/sh\necho 'curl: (6) Could not resolve host' >&2\nexit 6\n".to_string()
            };
            std::fs::write(&path, body).unwrap();
            let mut perms = std::fs::metadata(&path).unwrap().permissions();
            perms.set_mode(0o755);
            std::fs::set_permissions(&path, perms).unwrap();
        }
        let old_path = std::env::var("PATH").unwrap_or_default();
        std::env::set_var("PATH", format!("{}:{old_path}", dir.display()));

        // 1. Respons dummy "v0.3.11" -> terdeteksi sebagai rilis terbaru, bukan newer.
        std::env::set_var("FAKE_GH_MODE", "ok");
        std::env::set_var("FAKE_GH_JSON", r#"{"tag_name":"v0.3.11"}"#);
        let mut logs = Vec::new();
        let res = check_github_release_inner(
            "gustitriprayoga/muse-multi-rust",
            "0.3.11",
            &mut |l| logs.push(l),
        );
        assert!(res.ok, "msg={}", res.message);
        assert_eq!(res.latest, "v0.3.11");
        assert!(!res.newer && !res.downloaded);
        assert!(res.message.contains("Sudah versi terbaru (v0.3.11)"));
        assert!(res.message.contains("v0.3.11"));

        // 2. Respons dummy lebih baru -> newer + terunduh ke staging.
        std::env::set_var("FAKE_GH_JSON", r#"{"tag_name":"v9.9.9"}"#);
        let res2 = check_github_release_inner(
            "gustitriprayoga/muse-multi-rust",
            "0.3.11",
            &mut |l| logs.push(l),
        );
        assert!(res2.ok, "msg={}", res2.message);
        assert!(res2.newer && res2.downloaded, "msg={}", res2.message);
        assert!(res2.message.contains("v9.9.9"));
        assert!(logs.iter().any(|l| l.contains("mengunduh update")));

        // 3. gh belum login -> error konkret yang bisa ditampilkan UI.
        std::env::set_var("FAKE_GH_MODE", "fail");
        let res3 = check_github_release_inner(
            "gustitriprayoga/muse-multi-rust",
            "0.3.11",
            &mut |_| {},
        );
        assert!(!res3.ok);
        assert!(res3.message.contains("gh auth login"), "msg={}", res3.message);

        std::env::set_var("PATH", old_path);
        let _ = std::fs::remove_file(
            std::path::Path::new(env!("CARGO_MANIFEST_DIR"))
                .join("target-update/release/muse-multi-akun.exe"),
        );
        let _ = std::fs::remove_dir_all(&dir);
    }
}

#[cfg(test)]
mod proxy_tests {
    use super::*;

    #[test]
    fn proxy_is_manual_and_persisted_locally() {
        let base = serde_json::json!({
            "accounts": [{ "id": "acc1", "name": "Akun 1", "color": "#4f7cff" }],
            "active": "acc1",
            "next_id": 2
        });
        let fresh: Store = serde_json::from_value(base).unwrap();
        assert!(fresh.proxy_host.is_empty());
        assert!(fresh.proxy_user.is_empty());
        assert!(fresh.proxy_password.is_empty());
        assert_eq!(fresh.proxy_ssh_port, 22);
        assert!(!fresh.proxy_enabled);

        let dir = std::env::temp_dir().join(format!("muse-proxy-test-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        let legacy = serde_json::json!({
            "accounts": [{ "id": "acc1", "name": "Akun 1", "color": "#4f7cff" }],
            "active": "acc1",
            "next_id": 2,
            "proxy_enabled": true,
            "proxy_host": "old.example.invalid",
            "proxy_ssh_port": 1234,
            "proxy_user": "root",
            "proxy_password": "secret",
            "proxy_local_port": 1082,
            "proxy_config_version": 0
        });
        std::fs::write(dir.join("accounts.json"), legacy.to_string()).unwrap();
        let mut loaded = load_store(&dir);
        assert!(loaded.proxy_host.is_empty());
        assert!(loaded.proxy_user.is_empty());
        assert!(loaded.proxy_password.is_empty());
        assert_eq!(loaded.proxy_ssh_port, 22);
        assert_eq!(loaded.proxy_local_port, 1081);
        assert!(!loaded.proxy_enabled);
        assert_eq!(loaded.proxy_config_version, 1);

        loaded.proxy_host = "vps.mine.example".into();
        loaded.proxy_user = "me".into();
        loaded.proxy_password = "pw".into();
        loaded.proxy_ssh_port = 2222;
        loaded.proxy_enabled = true;
        loaded.proxy_config_version = 1;
        save_store(&dir, &loaded);
        let again = load_store(&dir);
        assert_eq!(again.proxy_host, "vps.mine.example");
        assert_eq!(again.proxy_user, "me");
        assert_eq!(again.proxy_password, "pw");
        assert_eq!(again.proxy_ssh_port, 2222);
        assert!(again.proxy_enabled);
        let _ = std::fs::remove_dir_all(&dir);
    }
}
