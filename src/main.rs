#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet};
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
  var proxyCheckBusy = false;
  window.__checkProxy = function () {
    if (proxyCheckBusy) return;
    proxyCheckBusy = true;
    var finished = false;
    var timer = null;
    var done = function (ip, ok) {
      if (finished) return;
      finished = true;
      proxyCheckBusy = false;
      if (timer) clearTimeout(timer);
      try { window.ipc.postMessage(JSON.stringify({ type: "proxy_result", id: ACCOUNT_ID, ip: ip || "", ok: !!ok })); } catch (e) {}
    };
    timer = setTimeout(function () { done("", false); }, 8000);
    var getIp = function (url) {
      return fetch(url, { cache: "no-store" }).then(function (r) { return r.json(); });
    };
    getIp("https://api.ipify.org?format=json")
      .then(function (j) { done(j && j.ip, !!(j && j.ip)); })
      .catch(function () {
        getIp("https://api64.ipify.org?format=json")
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


  function settingsSleep(ms) {
    return new Promise(function (resolve) { setTimeout(resolve, ms); });
  }
  // __SETTINGS_PARSER_START__
  function settingsLines(raw) {
    return String(raw || "").replace(/\r/g, "").split("\n")
      .map(function (l) { return l.replace(/\s+/g, " ").trim(); })
      .filter(Boolean);
  }
  function parseTokenAmount(raw) {
    if (typeof raw === "number") {
      return isFinite(raw) && raw >= 0 ? Math.round(raw) : -1;
    }
    var s = String(raw || "").trim().replace(/\s+/g, "");
    var m = s.match(/^(\d[\d.,]*)([kKmMbBtT])?$/);
    if (!m) return -1;
    var num = m[1];
    var suf = (m[2] || "").toUpperCase();
    var mult = suf === "K" ? 1000 : suf === "M" ? 1000000 : suf === "B" ? 1000000000 : suf === "T" ? 1000000000000 : 1;
    var val;
    var hasComma = num.indexOf(",") >= 0, hasDot = num.indexOf(".") >= 0;
    if (hasComma && hasDot) {
      var decSep = num.lastIndexOf(",") > num.lastIndexOf(".") ? "," : ".";
      var thouSep = decSep === "," ? "." : ",";
      val = parseFloat(num.split(thouSep).join("").replace(decSep, "."));
    } else if (suf && (hasComma || hasDot)) {
      var sep = hasComma ? "," : ".";
      var parts = num.split(sep);
      if (parts.length === 2 && parts[1].length <= 2) val = parseFloat(parts[0] + "." + parts[1]);
      else val = parseFloat(num.split(sep).join(""));
    } else {
      val = parseFloat(num.replace(/,/g, ""));
    }
    if (!isFinite(val)) return -1;
    return Math.round(val * mult);
  }
  function parsePercentValue(raw) {
    var v = parseFloat(String(raw || "").replace(",", "."));
    return isFinite(v) ? Math.max(0, Math.min(100, v)) : -1;
  }
  function parseDeviceSummary(text) {
    var lines = settingsLines(text);
    var out = { count: 0, other: "" };
    if (!lines.length) return out;
    var others = [];
    var skip = /^(phones\s*&\s*computers|devices|browsers?|active sessions?|this device)$/i;
    var statusRe = /^(Active|Just now|\d+\s*(?:s|m|h|d|w)\s*ago|Kemarin|\d+\s*menit lalu|\d+\s*jam lalu|\d+\s*hari lalu)(?:\s*[·•|-]\s*(.+))?$/i;
    var inlineRe = /^(.+?)\s*\(\s*(Active|Just now|\d+\s*(?:s|m|h|d|w)\s*ago|Kemarin|\d+\s*menit lalu|\d+\s*jam lalu|\d+\s*hari lalu)\s*[·•|-]\s*([^)]+)\)\s*$/i;
    for (var i = 0; i < lines.length; i++) {
      var line = lines[i];
      var nm = "", status = "", rest = "";
      var im = line.match(inlineRe);
      if (im) {
        nm = im[1].trim(); status = im[2].trim(); rest = im[3].trim();
      } else {
        var sm = line.match(statusRe);
        if (!sm) continue;
        status = sm[1].trim();
        rest = (sm[2] || "").trim();
        var prev = i > 0 ? lines[i - 1] : "";
        if (prev && !skip.test(prev) && !statusRe.test(prev) && !/^(.+?)\s*\(/.test(prev) &&
            !/^(available|connected|featured|general|devices|connectors|wallet|secure store|messaging channels)$/i.test(prev) &&
            !/\bon\s+(Windows|macOS|Linux|Android|iOS|Chrome|Edge|Safari|Firefox)\b/i.test(prev)) {
          nm = prev;
        }
      }
      if (!nm && !/^(Active|Just now|\d+\s*[smhdw]\s*ago)/i.test(status)) continue;
      out.count++;
      var active = /^(Active|Just now)/i.test(status);
      if (!active) {
        var timePart = rest ? (status + " · " + rest) : status;
        var shortTime = status;
        var label = (nm ? nm + " · " : "") + shortTime;
        if (others.indexOf(label) < 0) others.push(label);
      }
    }
    out.other = others.join(", ").slice(0, 160);
    return out;
  }
  function parseSettingsSnapshots(snap) {
    snap = snap || {};
    var general = snap.general || "";
    var lines = settingsLines(general);
    var text = lines.join("\n");
    var res = {
      plan_name: "", usage_percent: -1, usage_reset_text: "",
      additional_tokens_percent: -1, additional_tokens_left_text: "",
      additional_tokens_left_value: -1,
      devices_count: -1, other_devices_text: "",
      whatsapp_connected: false, connectors_connected_count: -1,
      wallet_methods_count: -1, secure_store_count: -1
    };
    // Plan
    var pm = text.match(/\b((?:free|pro|plus|premium|team|business|enterprise|starter|basic|hobby|trial)\s+plan)\b/i);
    if (pm) {
      res.plan_name = pm[1].replace(/\s+/g, " ").trim();
      res.plan_name = res.plan_name.charAt(0).toUpperCase() + res.plan_name.slice(1).toLowerCase();
    }
    // Reset text
    var rm = text.match(/Weekly limit resets on\s+[^\n]{1,60}/i) || text.match(/\b(?:resets?|reset)\s+on\s+[^\n]{1,60}/i);
    if (rm) res.usage_reset_text = rm[0].replace(/\s+/g, " ").trim().slice(0, 80);
    // Usage block
    var usageIdx = -1, extraIdx = -1;
    for (var i = 0; i < lines.length; i++) {
      if (usageIdx < 0 && /^usage$/i.test(lines[i])) usageIdx = i;
      if (extraIdx < 0 && /^additional tokens$/i.test(lines[i])) extraIdx = i;
    }
    var usageLines = [];
    if (usageIdx >= 0) {
      var usageEnd = extraIdx > usageIdx ? extraIdx : lines.length;
      usageLines = lines.slice(usageIdx + 1, usageEnd);
    } else if (extraIdx > 0) {
      usageLines = lines.slice(0, extraIdx);
    } else {
      usageLines = lines.slice();
    }
    var utext = usageLines.join("\n");
    var um = utext.match(/(\d{1,3}(?:[.,]\d+)?)\s*%\s*(?:used|terpakai|digunakan)/i);
    if (um) res.usage_percent = parsePercentValue(um[1]);
    if (res.usage_percent < 0) {
      um = utext.match(/(\d{1,3}(?:[.,]\d+)?)\s*%\s*(?:remaining|left|tersisa|sisa)/i);
      if (um) res.usage_percent = parsePercentValue(100 - parseFloat(um[1].replace(",", ".")));
    }
    if (res.usage_percent < 0) {
      um = utext.match(/(\d{1,3}(?:[.,]\d+)?)\s*%/);
      if (um) res.usage_percent = parsePercentValue(um[1]);
    }
    // Additional tokens block
    var extraText = "";
    if (extraIdx >= 0) {
      extraText = lines.slice(extraIdx + 1, Math.min(lines.length, extraIdx + 14)).join("\n");
    } else {
      var em = general.match(/Additional tokens[\s\S]{0,320}/i);
      if (em) extraText = em[0];
    }
    if (extraText) {
      var ep = extraText.match(/(\d{1,3}(?:[.,]\d+)?)\s*%\s*(?:used|terpakai|digunakan)?/i);
      if (ep) res.additional_tokens_percent = parsePercentValue(ep[1]);
      var lm = extraText.match(/(\d[\d.,]*\s*[kKmMbBtT]?)\s*(?:tokens?|token)?\s*(?:left|remaining|tersisa|sisa)/i) ||
               extraText.match(/(\d[\d.,]*\s*[kKmMbBtT]?)\s+tokens?\b/i);
      if (lm) {
        res.additional_tokens_left_text = lm[1].replace(/\s+/g, "");
        res.additional_tokens_left_value = parseTokenAmount(lm[1]);
      }
    }
    // Devices
    if (snap.devices) {
      var dv = parseDeviceSummary(snap.devices);
      res.devices_count = dv.count;
      res.other_devices_text = dv.other;
    }
    // Messaging channels: WhatsApp
    if (snap.messaging !== undefined) {
      var ml = settingsLines(snap.messaging);
      for (var mi = 0; mi < ml.length; mi++) {
        if (!/whatsapp/i.test(ml[mi])) continue;
        var around = ml.slice(mi, Math.min(ml.length, mi + 4)).join(" ");
        var neg = /whatsapp[^.\n]{0,50}(not connected|disconnected|belum terhubung|tidak terhubung)|(not connected|disconnected|belum terhubung|tidak terhubung)[^.\n]{0,30}whatsapp/i.test(around);
        if (!neg && /whatsapp[\s\S]{0,80}?\b(connected|terhubung)\b/i.test(around)) res.whatsapp_connected = true;
        break;
      }
    }
    // Connectors connected count
    if (snap.connectors !== undefined && settingsLines(snap.connectors).length) {
      var cl = settingsLines(snap.connectors);
      var ci = -1;
      for (var c = 0; c < cl.length; c++) if (/^connected$/i.test(cl[c])) { ci = c; break; }
      var count = 0;
      if (ci >= 0) {
        var stop = /^(available|featured|all|browse|discover|connectors?|available connectors)$/i;
        var action = /^(connect|disconnect|manage|settings?|view|see all|show all|remove|add)$/i;
        var started = false;
        for (var k = ci + 1; k < cl.length; k++) {
          var l2 = cl[k];
          if (/^(available|featured)$/i.test(l2) && !started) continue;
          if (stop.test(l2) && started) break;
          if (stop.test(l2)) { started = false; continue; }
          if (action.test(l2) || /^\d+$/.test(l2)) continue;
          started = true;
          if (l2.length <= 50 && !/%/.test(l2)) count++;
        }
      }
      if (count === 0) {
        for (var q = 1; q < cl.length; q++) {
          if (/^connected$/i.test(cl[q]) && !/^(available|featured)$/i.test(cl[q - 1]) && cl[q - 1].length <= 40) count++;
        }
      }
      res.connectors_connected_count = count;
    }
    // Wallet payment methods
    if (snap.wallet !== undefined && settingsLines(snap.wallet).length) {
      var wl = settingsLines(snap.wallet);
      var ws = -1, we = wl.length;
      for (var w = 0; w < wl.length; w++) {
        if (/^payment methods\b/i.test(wl[w])) {
          ws = w;
          var nm2 = wl[w].match(/\((\d+)\)/);
          if (nm2) { res.wallet_methods_count = parseInt(nm2[1], 10); break; }
        } else if (ws >= 0 && /^(purchase history|preapproved purchases)\b/i.test(wl[w])) { we = w; break; }
      }
      if (res.wallet_methods_count < 0 && ws >= 0) {
        var wc = 0;
        var waction = /^(add|add payment method|manage|edit|remove|default|set as default|payment methods?|purchase history|preapproved purchases|wallet)$/i;
        for (var x = ws + 1; x < we; x++) {
          if (waction.test(wl[x]) || wl[x].length > 60) continue;
          wc++;
        }
        res.wallet_methods_count = wc;
      }
    }
    // Secure store count (masked emails / bullets only; raw text never leaves page)
    if (snap.secure !== undefined && settingsLines(snap.secure).length) {
      var sl = settingsLines(snap.secure);
      var sc = 0;
      if (/(no (saved )?(passwords?|items?|logins?)|belum ada|kosong)/i.test(sl.join("\n"))) sc = 0;
      else {
        for (var s = 0; s < sl.length; s++) {
          if (/[A-Za-z0-9*•·._%+-]+@[A-Za-z0-9.-]+/.test(sl[s]) || /[•*·]{3,}/.test(sl[s])) sc++;
        }
      }
      res.secure_store_count = sc;
    }
    return res;
  }
  // __SETTINGS_PARSER_END__

  function settingsVisible(el) {
    if (!el || el.isConnected === false || el.disabled) return false;
    var r = el.getBoundingClientRect ? el.getBoundingClientRect() : { width: 1, height: 1 };
    return el.offsetParent !== null && r.width > 0 && r.height > 0;
  }
  function settingsButtonText(el) {
    return String((el.innerText || el.textContent || el.getAttribute("aria-label") || el.getAttribute("title") || "")).trim().replace(/\s+/g, " ");
  }
  function settingsFindDialog() {
    var ds = document.querySelectorAll('[role="dialog"]');
    for (var i = 0; i < ds.length; i++) if (settingsVisible(ds[i])) return ds[i];
    return null;
  }
  function settingsClickDialogTab(dialog, re) {
    var els = dialog.querySelectorAll('button, [role="tab"], [role="menuitem"], a');
    for (var i = 0; i < els.length; i++) {
      var t = settingsButtonText(els[i]);
      if (re.test(t) && settingsVisible(els[i])) { els[i].click(); return true; }
    }
    return false;
  }
  async function settingsWaitFor(fn, ms) {
    var end = Date.now() + ms;
    while (Date.now() < end) {
      var v = fn();
      if (v) return v;
      await settingsSleep(120);
    }
    return null;
  }
  var settingsScraping = false;
  var settingsLastAttempt = 0;
  async function settingsScrapeNow(force) {
    if (settingsScraping) return;
    if (!force && Date.now() - settingsLastAttempt < 120000) return;
    if (!/(^|\.)muse\.ai$/.test(location.hostname)) return;
    if (detectStatus(!!(netIdentity.email || netIdentity.username)) !== "login") return;
    if (settingsFindDialog()) return;
    if (window.__museBroadcastIsBusy && window.__museBroadcastIsBusy()) return;
    try {
      if (typeof aaApprovalCards === "function") {
        var pend = aaApprovalCards();
        if (pend && pend.length) return;
      }
    } catch (e) {}
    settingsScraping = true;
    settingsLastAttempt = Date.now();
    var opened = false;
    var stage = "open";
    try {
      var trigger = null;
      var btns = document.querySelectorAll("button, [role='button']");
      for (var i = 0; i < btns.length; i++) {
        var b = btns[i];
        if (!settingsVisible(b)) continue;
        if (b.closest && b.closest('[role="menu"]')) continue;
        var bt = settingsButtonText(b);
        if (/^(settings|pengaturan)$/i.test(bt) || /^(settings|pengaturan)$/i.test(b.getAttribute("aria-label") || "")) { trigger = b; break; }
      }
      if (!trigger) throw new Error("Tombol Settings tidak ditemukan");
      trigger.click();
      var dialog = await settingsWaitFor(settingsFindDialog, 800);
      if (!dialog) {
        stage = "open-menu";
        var mi = await settingsWaitFor(function () {
          var items = document.querySelectorAll('[role="menuitem"]');
          for (var j = 0; j < items.length; j++) {
            if (settingsVisible(items[j]) && /^settings\b/i.test(settingsButtonText(items[j]))) return items[j];
          }
          return null;
        }, 1500);
        if (!mi) throw new Error("Menu item Settings tidak ditemukan");
        mi.click();
        dialog = await settingsWaitFor(settingsFindDialog, 2500);
      }
      if (!dialog) throw new Error("Dialog Settings tidak muncul");
      opened = true;
      var snap = { general: "", devices: "", connectors: "", wallet: "", secure: "", messaging: "" };
      // General
      stage = "general";
      if (!settingsClickDialogTab(dialog, /^general$/i)) settingsClickDialogTab(dialog, /^(general|umum)$/i);
      await settingsSleep(600);
      try {
        if (dialog.scrollHeight > dialog.clientHeight) dialog.scrollTop = dialog.scrollHeight;
        var heads = dialog.querySelectorAll("h1,h2,h3,h4,[role='heading'],button,[role='tab'],div,span");
        for (var h = 0; h < heads.length && h < 500; h++) {
          if (/^additional tokens$/i.test(settingsButtonText(heads[h])) && heads[h].scrollIntoView) {
            heads[h].scrollIntoView({ block: "center" });
            break;
          }
        }
        window.dispatchEvent(new Event("scroll"));
      } catch (e) {}
      await settingsSleep(450);
      snap.general = String(dialog.innerText || dialog.textContent || "").slice(0, 30000);
      // Devices
      stage = "devices";
      if (settingsClickDialogTab(dialog, /^devices$/i)) {
        await settingsSleep(500);
        snap.devices = String(dialog.innerText || dialog.textContent || "").slice(0, 20000);
      }
      // Messaging channels
      stage = "messaging";
      if (settingsClickDialogTab(dialog, /^messaging channels$/i)) {
        await settingsSleep(500);
        snap.messaging = String(dialog.innerText || dialog.textContent || "").slice(0, 12000);
      }
      // Connectors
      stage = "connectors";
      if (settingsClickDialogTab(dialog, /^connectors$/i)) {
        await settingsSleep(500);
        snap.connectors = String(dialog.innerText || dialog.textContent || "").slice(0, 20000);
      }
      // Wallet
      stage = "wallet";
      if (settingsClickDialogTab(dialog, /^wallet$/i)) {
        await settingsSleep(500);
        snap.wallet = String(dialog.innerText || dialog.textContent || "").slice(0, 12000);
      }
      // Secure store
      stage = "secure-store";
      if (settingsClickDialogTab(dialog, /^secure store$/i)) {
        await settingsSleep(500);
        snap.secure = String(dialog.innerText || dialog.textContent || "").slice(0, 12000);
      }
      var parsed = parseSettingsSnapshots(snap);
      try {
        window.ipc.postMessage(JSON.stringify({
          type: "settings_scrape", id: ACCOUNT_ID,
          plan_name: parsed.plan_name,
          usage_percent: parsed.usage_percent >= 0 ? parsed.usage_percent : null,
          usage_reset_text: parsed.usage_reset_text,
          additional_tokens_percent: parsed.additional_tokens_percent >= 0 ? parsed.additional_tokens_percent : null,
          additional_tokens_left_text: parsed.additional_tokens_left_text,
          additional_tokens_left_value: parsed.additional_tokens_left_value >= 0 ? parsed.additional_tokens_left_value : null,
          devices_count: parsed.devices_count >= 0 ? parsed.devices_count : null,
          other_devices_text: parsed.other_devices_text,
          whatsapp_connected: !!parsed.whatsapp_connected,
          connectors_connected_count: parsed.connectors_connected_count >= 0 ? parsed.connectors_connected_count : null,
          wallet_methods_count: parsed.wallet_methods_count >= 0 ? parsed.wallet_methods_count : null,
          secure_store_count: parsed.secure_store_count >= 0 ? parsed.secure_store_count : null
        }));
      } catch (e) {}
    } catch (e) {
      try {
        window.ipc.postMessage(JSON.stringify({ type: "settings_error", id: ACCOUNT_ID,
          stage: stage, message: String(e && e.message || e).slice(0, 180) }));
      } catch (e2) {}
    } finally {
      if (opened) {
        try {
          var opts = { key: "Escape", code: "Escape", keyCode: 27, which: 27, bubbles: true, cancelable: true };
          var tgt = document.activeElement || document.body;
          tgt.dispatchEvent(new KeyboardEvent("keydown", opts));
          tgt.dispatchEvent(new KeyboardEvent("keyup", opts));
          document.dispatchEvent(new KeyboardEvent("keydown", opts));
          document.dispatchEvent(new KeyboardEvent("keyup", opts));
          if (window.dispatchEvent) window.dispatchEvent(new KeyboardEvent("keydown", opts));
        } catch (e3) {}
        await settingsSleep(250);
        if (settingsFindDialog()) {
          try {
            var dlg = settingsFindDialog();
            var cbs = dlg.querySelectorAll("button");
            for (var c = 0; c < cbs.length; c++) {
              var lab = settingsButtonText(cbs[c]);
              var aria = String(cbs[c].getAttribute("aria-label") || "");
              if (/^(close|tutup|done|selesai)$/i.test(lab) || /^(close|tutup)$/i.test(aria)) { cbs[c].click(); break; }
            }
          } catch (e4) {}
          await settingsSleep(200);
          if (settingsFindDialog()) {
            try {
              window.ipc.postMessage(JSON.stringify({ type: "settings_error", id: ACCOUNT_ID,
                stage: "close", message: "Dialog Settings masih terbuka setelah Escape" }));
            } catch (e5) {}
          }
        }
      }
      settingsScraping = false;
    }
  }
  window.__museMultiScrapeSettings = function (force) {
    settingsScrapeNow(!!force);
  };
  var settingsDueSent = false;
  function maybeSendSettingsDue() {
    if (settingsDueSent) return;
    if (!/(^|\.)muse\.ai$/.test(location.hostname)) return;
    if (detectStatus(!!(netIdentity.email || netIdentity.username || netIdentity.name)) !== "login") return;
    settingsDueSent = true;
    try { window.ipc.postMessage(JSON.stringify({ type: "settings_due", id: ACCOUNT_ID })); } catch (e) {}
  }

  // Approval center handlers ada di blok __APPROVAL_CENTER__ setelah aaApprovalCards.

  // Broadcast: kirim satu pesan ke composer, klik Send sekali, tunggu balasan.
  // __BROADCAST_START__
  var broadcastEpoch = 0;
  var broadcastDone = {};
  var broadcastRunning = 0;
  window.__museBroadcastCancel = function () { broadcastEpoch++; broadcastRunning = 0; };
  window.__museBroadcastIsBusy = function () { return broadcastRunning > 0; };
  window.__museBroadcastAccount = async function (bid, accountId, text) {
    var key = String(bid) + "|" + String(accountId);
    if (broadcastDone[key]) return;
    broadcastDone[key] = "running";
    broadcastRunning++;
    var epoch = broadcastEpoch;
    var alive = function () { return epoch === broadcastEpoch; };
    var progress = function (status, detail) {
      try {
        window.ipc.postMessage(JSON.stringify({ type: "broadcast_progress",
          broadcastId: String(bid), accountId: String(accountId),
          status: status, detail: String(detail || "").slice(0, 160) }));
      } catch (e) {}
    };
    // Log global terstruktur: hanya tahap/ringkasan, tidak pernah teks pesan.
    var blog = function (level, stage, message) {
      try {
        window.ipc.postMessage(JSON.stringify({ type: "broadcast_log",
          broadcastId: String(bid), accountId: String(accountId),
          level: String(level || "info"), stage: String(stage || ""),
          message: String(message || "").slice(0, 200) }));
      } catch (e) {}
    };
    var sleep = settingsSleep;
    try {
      // Halaman akun yang baru dibuat bisa masih about:blank / sedang
      // navigasi. Tunggu sebentar sampai domain muse.ai termuat, lalu lapor
      // "started" supaya Rust berhenti mengirim ulang skrip.
      var hostEnd = Date.now() + 15000;
      while (Date.now() < hostEnd) {
        if (!alive()) return;
        if (/(^|\.)muse\.ai$/.test(location.hostname)) break;
        await sleep(250);
      }
      blog("info", "page_check", "halaman dicek, host=" + String(location.hostname || "-"));
      progress("started", "Skrip diterima halaman");
      if (!/(^|\.)muse\.ai$/.test(location.hostname)) { blog("warn", "skipped", "bukan halaman muse.ai"); broadcastDone[key] = "skipped"; progress("skipped", "Bukan halaman muse.ai"); return; }
      if (aaIsLogin()) { blog("warn", "skipped", "belum login"); broadcastDone[key] = "skipped"; progress("skipped", "Belum login"); return; }
      // Halaman akun bisa masih memuat saat broadcast dimulai (webview belum
      // pernah dibuka); tunggu composer muncul sebelum menyerah.
      var ta = null;
      var composerStart = Date.now();
      var composerEnd = composerStart + 20000;
      blog("info", "composer_wait", "menunggu composer (maks 20 dtk)");
      while (Date.now() < composerEnd) {
        if (!alive()) return;
        ta = document.querySelector('textarea[aria-label="Message"]');
        if (!ta) {
          var alt = document.querySelectorAll("textarea");
          for (var ai = 0; ai < alt.length; ai++) {
            var al = String(alt[ai].getAttribute("aria-label") || "");
            if (/message|pesan|chat/i.test(al)) { ta = alt[ai]; break; }
          }
        }
        if (ta) break;
        await sleep(500);
      }
      if (!ta) { blog("warn", "composer_missing", "composer tidak ditemukan dalam 20 dtk"); broadcastDone[key] = "skipped"; progress("skipped", "Composer belum muncul (halaman akun belum siap)"); return; }
      blog("ok", "composer_found", "composer ditemukan setelah " + Math.round((Date.now() - composerStart) / 100) / 10 + " dtk");
      var baseMsg = {}, baseTurns = {};
      var before = document.querySelectorAll('[data-message-item="true"]');
      for (var i = 0; i < before.length; i++) {
        var bmid = before[i].getAttribute("data-message-id") || "";
        var btid = before[i].getAttribute("data-message-turn-id") || "";
        if (bmid) baseMsg[bmid] = true;
        if (btid) baseTurns[btid] = true;
      }
      // Muse menulis status di bawah bubble user (mis. "Delivery not
      // confirmed"). Jangan pernah melaporkan sukses sebelum status ini dicek.
      var deliveryFailRe = /(delivery\s+not\s+confirmed|delivery\s+failed|not\s+delivered|failed\s+to\s+send|pesan\s+tidak\s+terkirim|tidak\s+terkirim|belum\s+terkirim|pengiriman\s+belum\s+dikonfirmasi)/i;
      var deliveryText = function (el) {
        var parts = [];
        try {
          if (!el) return "";
          parts.push(String(el.innerText || el.textContent || ""));
          var sib = el.nextElementSibling;
          if (sib) parts.push(String(sib.innerText || sib.textContent || ""));
          var p = el.parentElement;
          for (var i = 0; p && i < 2; i++) {
            var count = p.querySelectorAll ? p.querySelectorAll('[data-message-item="true"]').length : 0;
            if (count > 1) break;
            parts.push(String(p.innerText || p.textContent || ""));
            p = p.parentElement;
          }
        } catch (e) {}
        return parts.join(" ");
      };
      var deliveryNotConfirmed = function () {
        try {
          var body = String(text || "").trim().toLowerCase();
          var uels = document.querySelectorAll('[data-message-item="true"][data-message-role="user"]');
          for (var u = 0; u < uels.length; u++) {
            var umid = uels[u].getAttribute("data-message-id") || "";
            if (!umid || baseMsg[umid]) continue;
            var probe = deliveryText(uels[u]).toLowerCase();
            // Jangan salah tuduh bila user memang mengetik frasa status itu.
            if (body) probe = probe.split(body).join(" ");
            if (deliveryFailRe.test(probe)) return true;
          }
        } catch (e) {}
        return false;
      };
      ta.focus();
      blog("info", "typing", "mengetik pesan (" + String(text || "").length + " karakter)");
      var setter = null;
      try {
        var proto = window.HTMLTextAreaElement && HTMLTextAreaElement.prototype;
        var desc = proto && Object.getOwnPropertyDescriptor(proto, "value");
        setter = desc && desc.set;
      } catch (e) {}
      if (setter) setter.call(ta, text); else ta.value = text;
      try { ta.dispatchEvent(new InputEvent("input", { bubbles: true, inputType: "insertText", data: text })); }
      catch (e) { ta.dispatchEvent(new Event("input", { bubbles: true })); }
      ta.dispatchEvent(new Event("change", { bubbles: true }));
      var send = null;
      blog("info", "send_wait", "menunggu tombol Send aktif (maks 10 dtk)");
      for (var t = 0; t < 100; t++) {
        if (!alive()) return;
        var cands = document.querySelectorAll('button[aria-label="Send"], button[aria-label*="send" i]');
        send = null;
        for (var s = 0; s < cands.length; s++) {
          var c = cands[s];
          var cr = c.getBoundingClientRect ? c.getBoundingClientRect() : { width: 1, height: 1 };
          if (c.isConnected !== false && !c.disabled && c.getAttribute("aria-disabled") !== "true" && (cr.width > 0 || cr.height > 0)) { send = c; break; }
        }
        if (send) break;
        await sleep(100);
      }
      if (!alive()) return;
      if (!send) { blog("warn", "send_inactive", "tombol Send tidak aktif setelah 10 dtk"); broadcastDone[key] = "failed"; progress("failed", "Tombol Send tidak aktif"); return; }
      if (typeof aaClick === "function") aaClick(send); else send.click();
      blog("ok", "send_clicked", "tombol Send diklik");
      var userIds = [];
      var userEnd = Date.now() + 8000;
      while (Date.now() < userEnd) {
        if (!alive()) return;
        var uels = document.querySelectorAll('[data-message-item="true"][data-message-role="user"]');
        userIds = [];
        for (var u = 0; u < uels.length; u++) {
          var umid = uels[u].getAttribute("data-message-id") || "";
          if (umid && !baseMsg[umid]) userIds.push(umid);
        }
        if (userIds.length) break;
        await sleep(150);
      }
      if (!alive()) return;
      // Beri Muse waktu menulis status pengiriman di bawah bubble. Kalau
      // statusnya gagal, laporkan failed, bukan sukses palsu.
      var deliveryEnd = Date.now() + 3000;
      while (Date.now() < deliveryEnd) {
        if (!alive()) return;
        if (deliveryNotConfirmed()) {
          broadcastDone[key] = "failed";
          blog("warn", "delivery_not_confirmed", "Muse menampilkan Delivery not confirmed");
          progress("unconfirmed", "Delivery not confirmed (pesan belum terkonfirmasi)");
          return;
        }
        await sleep(250);
      }
      if (!alive()) return;
      broadcastDone[key] = "sent";
      blog("ok", "sent", userIds.length ? "terkirim dengan ID pesan" : "terkirim tanpa ID pesan");
      progress("sent", userIds.length ? "Terkirim" : "Terkirim (ID pesan belum terbaca)");
      var replyStart = Date.now();
      var replyEnd = replyStart + 45000;
      var nextBeat = 10;
      blog("info", "waiting_reply", "mulai menunggu balasan (maks 45 dtk)");
      while (Date.now() < replyEnd) {
        if (!alive()) return;
        // Status bisa muncul terlambat; koreksi sukses awal menjadi gagal.
        if (deliveryNotConfirmed()) {
          broadcastDone[key] = "failed";
          blog("warn", "delivery_not_confirmed", "Muse menampilkan Delivery not confirmed");
          progress("unconfirmed", "Delivery not confirmed (pesan belum terkonfirmasi)");
          return;
        }
        var aels = document.querySelectorAll('[data-message-item="true"][data-message-role="assistant"]');
        var replyIds = [];
        var replyTexts = [];
        for (var a = 0; a < aels.length; a++) {
          var amid = aels[a].getAttribute("data-message-id") || "";
          var atid = aels[a].getAttribute("data-message-turn-id") || "";
          if (!amid || baseMsg[amid]) continue;
          if (!atid || !baseTurns[atid]) {
            replyIds.push(amid);
            var rtxt = String(aels[a].innerText || aels[a].textContent || "").trim();
            if (rtxt) replyTexts.push(rtxt.slice(0, 2000));
          }
        }
        if (replyIds.length) {
          broadcastDone[key] = "done";
          blog("ok", "reply_detected", "balasan terdeteksi (" + replyIds.length + " pesan)");
          try {
            window.ipc.postMessage(JSON.stringify({ type: "broadcast_reply",
              broadcastId: String(bid), accountId: String(accountId), messageIds: replyIds.slice(0, 10),
              text: replyTexts.join("\n\n").slice(0, 4000) }));
          } catch (e) {}
          return;
        }
        var elapsed = Math.floor((Date.now() - replyStart) / 1000);
        if (elapsed >= nextBeat && elapsed < 45) {
          blog("info", "waiting_reply", "masih menunggu balasan, " + elapsed + "/45 dtk");
          nextBeat += 10;
        }
        await sleep(1000);
      }
      if (alive()) { blog("warn", "reply_timeout", "balasan belum terdeteksi dalam 45 dtk"); broadcastDone[key] = "done"; progress("reply_timeout", "Terkirim, balasan belum terdeteksi dalam 45 detik"); }
    } catch (e) {
      broadcastDone[key] = "failed";
      blog("error", "js_error", "error JS: " + String(e && e.message || e).slice(0, 120));
      progress("failed", "Error: " + String(e && e.message || e).slice(0, 120));
    } finally {
      broadcastRunning = Math.max(0, broadcastRunning - 1);
    }
  };
  // __BROADCAST_END__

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
      if (status === "login") maybeSendSettingsDue();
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
      try { aaPushPendingApprovals(); } catch (e) {}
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
  // __AA_SCOPE_START__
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
  // Approval center: daftar kartu yang sama dipakai untuk list dan aksi manual.
  function collectApprovalCards() {
    var out = [];
    try {
      if (aaIsLogin()) return out;
      var cards = aaApprovalCards();
      for (var i = 0; i < cards.length && i < 20; i++) {
        var raw = aaScopeText(cards[i]);
        var clean = String(raw || "").replace(/\s+/g, " ").trim();
        if (!clean) continue;
        out.push(cards[i]);
      }
    } catch (e) {}
    return out;
  }
  function collectApprovalItems() {
    var items = [];
    try {
      var cards = collectApprovalCards();
      for (var i = 0; i < cards.length; i++) {
        var raw = aaScopeText(cards[i]);
        var clean = String(raw || "").replace(/\s+/g, " ").trim();
        var parts = String(raw || "").split("\n").map(function (s) { return s.trim(); }).filter(Boolean);
        var title = (parts[0] || "Approval").slice(0, 100);
        items.push({ title: title, summary: clean.slice(0, 240) });
      }
    } catch (e) {}
    return items;
  }
  window.__musePendingApprovals = function (requestId) {
    var items = collectApprovalItems();
    try {
      window.ipc.postMessage(JSON.stringify({ type: "pending_approvals_result",
        id: ACCOUNT_ID, requestId: String(requestId || ""), items: items }));
    } catch (e) {}
  };
  // Dorong perubahan daftar approval dari halaman akun (scan berkala),
  // supaya dashboard tetap terisi walau webview belum siap saat diminta.
  var approvalPushSig = null;
  function aaPushPendingApprovals() {
    try {
      if (!/(^|\.)muse\.ai$/.test(location.hostname)) return;
      var items = collectApprovalItems();
      var sig = JSON.stringify(items);
      if (sig === approvalPushSig) return;
      approvalPushSig = sig;
      window.ipc.postMessage(JSON.stringify({ type: "pending_approvals_result",
        id: ACCOUNT_ID, requestId: "", items: items }));
    } catch (e) {}
  }
  function aaCardButtons(card) {
    var out = [];
    if (!card) return out;
    if (card.tagName === "BUTTON" && aaVisible(card)) out.push(card);
    var btns = card.querySelectorAll
      ? card.querySelectorAll('button, [role="button"], [role="menuitem"]') : [];
    for (var i = 0; i < btns.length; i++) {
      var b = btns[i];
      if (!aaVisible(b)) continue;
      if (out.indexOf(b) < 0) out.push(b);
    }
    return out;
  }
  function aaPickApprovalButton(card, decision) {
    var btns = aaCardButtons(card);
    var wantDeny = decision === "deny";
    var skip = /options|more|detail|hide|show|tampilkan|sembunyikan/i;
    var pick = function (el, primaryOnly) {
      var raw = aaText(el);
      var t = aaNorm(raw);
      if (!t || t.length > 40 || t.indexOf("\n") >= 0) return false;
      if (skip.test(raw)) return false;
      if (wantDeny) return AA_DENY.test(t);
      if (/^(allow options|more allow)/i.test(raw)) return false;
      if (primaryOnly) {
        return !!(el.matches && el.matches(AA_PRIMARY_SEL)) && aaIsAllow(raw);
      }
      return aaIsAllow(raw);
    };
    if (!wantDeny) {
      for (var p = 0; p < btns.length; p++) {
        if (pick(btns[p], true)) return btns[p];
      }
    }
    for (var i = 0; i < btns.length; i++) {
      if (pick(btns[i], false)) return btns[i];
    }
    return null;
  }
  window.__museApprovalAction = function (payload) {
    var p = payload || {};
    var requestId = String(p.requestId || "");
    var index = parseInt(p.index, 10);
    var decision = p.decision === "deny" ? "deny" : (p.decision === "approve" ? "approve" : "");
    var reply = function (status, detail, selector) {
      try {
        window.ipc.postMessage(JSON.stringify({ type: "approval_action_result",
          id: ACCOUNT_ID, requestId: requestId, index: index,
          decision: decision, status: status,
          detail: String(detail || "").slice(0, 160),
          selector: String(selector || "").slice(0, 160) }));
      } catch (e) {}
    };
    try {
      if (!decision) { reply("blocked", "Keputusan tidak dikenal"); return; }
      if (isNaN(index) || index < 0) { reply("blocked", "Index tidak valid"); return; }
      if (!/(^|\.)muse\.ai$/.test(location.hostname)) { reply("blocked", "Bukan halaman muse.ai"); return; }
      if (aaIsLogin()) { reply("blocked", "Belum login"); return; }
      var cards = collectApprovalCards();
      var card = cards[index];
      if (!card || card.isConnected === false || (document.contains && !document.contains(card))) {
        reply("blocked", "Kartu approval tidak ditemukan");
        return;
      }
      var btn = aaPickApprovalButton(card, decision);
      if (!btn) {
        reply("blocked", decision === "deny" ? "Tombol tolak tidak ditemukan" : "Tombol setujui tidak ditemukan");
        return;
      }
      if (btn.isConnected === false || (document.contains && !document.contains(btn))) {
        reply("blocked", "Tombol tidak lagi terpasang");
        return;
      }
      if (!aaClick(btn)) { reply("blocked", "Klik gagal"); return; }
      aaLastActedAt = Date.now();
      reply("ok", aaNorm(aaText(btn)), aaSelector(btn));
      setTimeout(function () {
        try {
          var fresh = collectApprovalItems();
          window.ipc.postMessage(JSON.stringify({ type: "pending_approvals_result",
            id: ACCOUNT_ID, requestId: requestId, items: fresh }));
        } catch (e) {}
      }, 700);
    } catch (e) {
      reply("error", String((e && e.message) || e));
    }
  };
  // __APPROVAL_CENTER_END__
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
          // 1. Menu "Always allow" yang sudah terbuka, HANYA di dalam kartu approval nyata.
          var menus = document.querySelectorAll('[role="menuitem"]');
          for (var i = 0; i < menus.length; i++) {
            var m = menus[i];
            if (!aaVisible(m)) continue;
            var mt = aaText(m);
            if (mt.toLowerCase().indexOf("always allow") < 0) continue;
            var menuScope = m.closest('[role="menu"]') || m;
            if (menuScope === document.body) menuScope = m;
            var mApproval = aaApprovalScope(menuScope) || aaApprovalScope(m);
            if (!mApproval) continue;
            var mc = aaScopeText(mApproval);
            if (aaSensitive(mc) || aaResolved(mc)) continue;
            if (!aaStuckOk("menu|" + mt.slice(0, 40))) continue;
            if (aaAct(m, mt)) return;
          }
          // 2. Dropdown opsi allow (aria-label eksplisit; maks 1x per 15 detik),
          //    HANYA bila tombolnya berada di dalam kartu approval nyata.
          var dd = document.querySelectorAll(
            'button[aria-label*="allow options" i], button[aria-label*="More allow" i]');
          for (var j = 0; j < dd.length; j++) {
            var d = dd[j];
            if (!aaVisible(d) || d.getAttribute("aria-expanded") === "true") continue;
            var dScope = aaApprovalScope(d);
            if (!dScope) continue;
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
  setInterval(function () { scan(false); }, 4000);
  if (__PROXY_ACTIVE__) setTimeout(function () { if (window.__checkProxy) window.__checkProxy(); }, 1500);
})();
"##;

fn iso8601_utc(ts: u64) -> String {
    let days = (ts / 86400) as i64;
    let secs = ts % 86400;
    let z = days + 719468;
    let era = if z >= 0 { z } else { z - 146096 } / 146097;
    let doe = z - era * 146097;
    let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365;
    let y = yoe + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    let y = if m <= 2 { y + 1 } else { y };
    format!("{:04}-{:02}-{:02}T{:02}:{:02}:{:02}Z", y, m, d, secs / 3600, (secs % 3600) / 60, secs % 60)
}

fn settings_scrape_due(acc: &Account) -> bool {
    acc.settings_scraped_at == 0 || now_unix().saturating_sub(acc.settings_scraped_at) > 6 * 3600
}

fn apply_settings_scrape(acc: &mut Account, msg: &serde_json::Value) -> bool {
    let mut changed = false;
    let plan_name = msg["plan_name"].as_str().unwrap_or("").trim().chars().take(80).collect::<String>();
    if !plan_name.is_empty() && acc.plan_name != plan_name {
        acc.plan_name = plan_name.clone();
        changed = true;
    }
    if !plan_name.is_empty() && acc.plan != plan_name {
        acc.plan = plan_name;
        changed = true;
    }
    let usage = msg["usage_percent"].as_f64().unwrap_or(-1.0);
    let usage = if (0.0..=100.0).contains(&usage) { usage } else { -1.0 };
    if (acc.usage_percent - usage).abs() > 0.001 {
        acc.usage_percent = usage;
        changed = true;
    }
    if usage >= 0.0 && (acc.usage_used_percent - usage).abs() > 0.001 {
        acc.usage_used_percent = usage;
        acc.usage_updated_at = now_unix();
        changed = true;
    }
    let reset_text = msg["usage_reset_text"].as_str().unwrap_or("").trim().chars().take(100).collect::<String>();
    if acc.usage_reset_text != reset_text {
        acc.usage_reset_text = reset_text.clone();
        changed = true;
    }
    if !reset_text.is_empty() && acc.usage_reset != reset_text {
        acc.usage_reset = reset_text;
        changed = true;
    }
    let extra_pct = msg["additional_tokens_percent"].as_f64().unwrap_or(-1.0);
    let extra_pct = if (0.0..=100.0).contains(&extra_pct) { extra_pct } else { -1.0 };
    if (acc.additional_tokens_percent - extra_pct).abs() > 0.001 {
        acc.additional_tokens_percent = extra_pct;
        changed = true;
    }
    let left_text = msg["additional_tokens_left_text"].as_str().unwrap_or("").trim().chars().take(40).collect::<String>();
    if acc.additional_tokens_left_text != left_text {
        acc.additional_tokens_left_text = left_text.clone();
        changed = true;
    }
    let left_val = msg["additional_tokens_left_value"]
        .as_i64()
        .or_else(|| msg["additional_tokens_left_value"].as_f64().map(|v| v.round() as i64))
        .unwrap_or(-1);
    let left_val = if left_val >= 0 { left_val } else { -1 };
    if acc.additional_tokens_left_value != left_val {
        acc.additional_tokens_left_value = left_val;
        changed = true;
    }
    if !left_text.is_empty() {
        let extra = if extra_pct >= 0.0 {
            format!("Token tambahan: {} ({}% used)", left_text, extra_pct)
        } else {
            format!("Token tambahan: {}", left_text)
        };
        if acc.usage_extra != extra {
            acc.usage_extra = extra;
            changed = true;
        }
    }
    let dev = msg["devices_count"].as_i64().unwrap_or(-1);
    if acc.devices_count != dev {
        acc.devices_count = dev;
        changed = true;
    }
    let other = msg["other_devices_text"].as_str().unwrap_or("").trim().chars().take(160).collect::<String>();
    if acc.other_devices_text != other {
        acc.other_devices_text = other;
        changed = true;
    }
    let wa = msg["whatsapp_connected"].as_bool().unwrap_or(false);
    if acc.whatsapp_connected != wa {
        acc.whatsapp_connected = wa;
        changed = true;
    }
    for (key, slot) in [
        ("connectors_connected_count", &mut acc.connectors_connected_count),
        ("wallet_methods_count", &mut acc.wallet_methods_count),
        ("secure_store_count", &mut acc.secure_store_count),
    ] {
        let v = msg[key].as_i64().unwrap_or(-1);
        if *slot != v {
            *slot = v;
            changed = true;
        }
    }
    let scraped = msg["scraped_at"].as_u64().unwrap_or_else(now_unix);
    if acc.settings_scraped_at != scraped {
        acc.settings_scraped_at = scraped;
        changed = true;
    }
    changed
}

/// Validasi pesan `approval_action` dari dashboard UI.
fn parse_approval_action(msg: &serde_json::Value) -> Result<(String, usize, &'static str), String> {
    let account_id = msg["accountId"].as_str().unwrap_or("").trim().to_string();
    if account_id.is_empty() {
        return Err("accountId kosong".into());
    }
    let decision = match msg["decision"].as_str().unwrap_or("").trim() {
        "approve" => "approve",
        "deny" => "deny",
        other => {
            return Err(format!(
                "decision tidak dikenal: {}",
                other.chars().take(20).collect::<String>()
            ))
        }
    };
    let index = match msg["index"].as_u64() {
        Some(i) if i <= 20 => i as usize,
        _ => return Err("index tidak valid".into()),
    };
    Ok((account_id, index, decision))
}

/// Terapkan hasil aksi approval manual ke data akun.
/// approve sukses -> "acted" (Berjalan), deny sukses -> "blocked" (Ditahan),
/// aksi gagal -> "blocked" dengan alasan di approval_last_action.
fn apply_approval_action_result(
    acc: &mut Account,
    decision: &str,
    status: &str,
    detail: &str,
    now: u64,
) -> bool {
    acc.approval_last_at = now;
    if status == "ok" {
        acc.approval_last_action = if decision == "deny" {
            "Tolak manual".into()
        } else {
            "Setujui manual".into()
        };
        acc.approval_status = if decision == "deny" {
            "blocked".into()
        } else {
            "acted".into()
        };
    } else {
        let reason = if detail.trim().is_empty() { status } else { detail.trim() };
        acc.approval_last_action = format!("Gagal: {reason}").chars().take(80).collect::<String>();
        acc.approval_status = "blocked".into();
    }
    true
}

/// Teks balasan broadcast dari halaman akun (maks 4000 karakter).
fn parse_broadcast_reply_text(msg: &serde_json::Value) -> String {
    msg["text"]
        .as_str()
        .unwrap_or("")
        .chars()
        .take(4000)
        .collect::<String>()
}

/// Baris log hasil cek proxy per akun agar jelas akun mana yang benar lewat proxy.
fn proxy_result_log_line(
    label: &str,
    proxy_active: bool,
    ok: bool,
    ip: &str,
    other_ip: Option<&str>,
) -> String {
    if !proxy_active {
        return if ok && !ip.is_empty() {
            format!("[proxy] {label}: proxy nonaktif, IP keluar langsung {ip}")
        } else {
            format!("[proxy] {label}: proxy nonaktif, cek IP gagal")
        };
    }
    if ok && !ip.is_empty() {
        match other_ip {
            Some(other) if other != ip => format!(
                "[proxy] {label}: terhubung via proxy (IP keluar {ip}) BEDA dari akun lain ({other}), cek konfigurasi"
            ),
            _ => format!("[proxy] {label}: terhubung via proxy (IP keluar {ip})"),
        }
    } else {
        format!("[proxy] {label}: GAGAL lewat proxy (tidak ada respons IP)")
    }
}

/// Ringkasan satu batch cek proxy: akun mana yang benar lewat proxy,
/// mana yang IP-nya berbeda, dan mana yang gagal.
fn proxy_batch_summary_line(accounts: &[Account], proxy_active: bool) -> Option<String> {
    if !proxy_active {
        return None;
    }
    let checked: Vec<&Account> = accounts.iter().filter(|a| a.proxy_checked_at > 0).collect();
    if checked.is_empty() {
        return None;
    }
    let mut counts: HashMap<&str, usize> = HashMap::new();
    for acc in &checked {
        if !acc.proxy_ip.is_empty() {
            *counts.entry(acc.proxy_ip.as_str()).or_insert(0) += 1;
        }
    }
    let expected = counts
        .iter()
        .max_by_key(|(ip, n)| (**n, std::cmp::Reverse(ip.len())))
        .map(|(ip, _)| *ip);
    let mut ok = 0usize;
    let mut failed: Vec<String> = Vec::new();
    let mut different: Vec<String> = Vec::new();
    for acc in &checked {
        let name = if acc.name.trim().is_empty() { acc.id.as_str() } else { acc.name.as_str() };
        if acc.proxy_ip.is_empty() {
            failed.push(name.to_string());
        } else if Some(acc.proxy_ip.as_str()) == expected {
            ok += 1;
        } else {
            different.push(format!("{name} ({})", acc.proxy_ip));
        }
    }
    let total = accounts.len();
    let ip = expected.unwrap_or("-");
    if failed.is_empty() && different.is_empty() && ok == total {
        return Some(format!(
            "[proxy] Ringkasan {ok}/{total} akun: semua terhubung via proxy (IP keluar {ip})"
        ));
    }
    let mut line = format!("[proxy] Ringkasan {ok}/{total} akun terhubung via proxy (IP {ip})");
    if !different.is_empty() {
        line.push_str(&format!("; IP berbeda: {}", different.join(", ")));
    }
    if !failed.is_empty() {
        line.push_str(&format!("; gagal: {}", failed.join(", ")));
    }
    Some(line)
}

/// Ambil id akun dari pesan IPC `switch` (kontrak dashboard: `id`).
fn parse_switch_id(msg: &serde_json::Value) -> Option<String> {
    let id = msg["id"]
        .as_str()
        .or_else(|| msg["accountId"].as_str())
        .unwrap_or("")
        .trim();
    if id.is_empty() {
        None
    } else {
        Some(id.to_string())
    }
}

/// Mode tampilan yang dikirim ke UI: "dashboard" (statistik), "group_chat"
/// (halaman penuh Grup Chat dari sidebar), atau "account" (webview akun).
fn view_mode(show_dashboard: bool, show_group_chat: bool) -> &'static str {
    if show_dashboard {
        if show_group_chat {
            "group_chat"
        } else {
            "dashboard"
        }
    } else {
        "account"
    }
}

/// Bentuk daftar approval yang dikirim ke dashboard.
/// Kontrak tetap: `{accountId, count, items}` untuk setiap akun terdaftar.
fn approvals_payload(
    accounts: &[Account],
    pending: &HashMap<String, Vec<serde_json::Value>>,
) -> Vec<serde_json::Value> {
    let mut approvals = Vec::new();
    for acc in accounts {
        let items = pending.get(&acc.id).cloned().unwrap_or_default();
        approvals.push(serde_json::json!({
            "accountId": acc.id,
            "count": items.len(),
            "items": items,
        }));
    }
    approvals
}

/// Normalisasi item pending dari halaman akun (maks 20 item, judul 100, ringkasan 240).
fn parse_pending_items(msg: &serde_json::Value) -> Vec<serde_json::Value> {
    let mut items = Vec::new();
    if let Some(arr) = msg["items"].as_array() {
        for it in arr.iter().take(20) {
            let title = it["title"]
                .as_str()
                .unwrap_or("Approval")
                .chars()
                .take(100)
                .collect::<String>();
            let summary = it["summary"]
                .as_str()
                .unwrap_or("")
                .chars()
                .take(240)
                .collect::<String>();
            items.push(serde_json::json!({ "title": title, "summary": summary }));
        }
    }
    items
}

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
    // Data hasil scrape Settings (v0.4.0).
    #[serde(default)]
    plan_name: String,
    #[serde(default = "minus_one")]
    usage_percent: f64,
    #[serde(default)]
    usage_reset_text: String,
    #[serde(default = "minus_one")]
    additional_tokens_percent: f64,
    #[serde(default)]
    additional_tokens_left_text: String,
    #[serde(default = "minus_one_i64")]
    additional_tokens_left_value: i64,
    #[serde(default)]
    settings_scraped_at: u64,
    #[serde(default)]
    whatsapp_connected: bool,
    #[serde(default = "minus_one_i64")]
    connectors_connected_count: i64,
    #[serde(default = "minus_one_i64")]
    wallet_methods_count: i64,
    #[serde(default = "minus_one_i64")]
    secure_store_count: i64,
    #[serde(default = "minus_one_i64")]
    devices_count: i64,
    #[serde(default)]
    other_devices_text: String,
}

fn default_approval_status() -> String {
    "off".into()
}

fn minus_one() -> f64 {
    -1.0
}

fn minus_one_i64() -> i64 {
    -1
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
            plan_name: String::new(),
            usage_percent: -1.0,
            usage_reset_text: String::new(),
            additional_tokens_percent: -1.0,
            additional_tokens_left_text: String::new(),
            additional_tokens_left_value: -1,
            settings_scraped_at: 0,
            whatsapp_connected: false,
            connectors_connected_count: -1,
            wallet_methods_count: -1,
            secure_store_count: -1,
            devices_count: -1,
            other_devices_text: String::new(),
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
    FlushGlobalLog,
}

fn ui_event_handler_name(name: &str) -> String {
    let mut out = String::from("on");
    for part in name.split('_').filter(|p| !p.is_empty()) {
        let mut chars = part.chars();
        if let Some(first) = chars.next() {
            out.extend(first.to_uppercase());
            out.push_str(chars.as_str());
        }
    }
    out
}

/// Kontrak Rust -> UI: panggil `window.on<CamelCase>` (mis. onApprovalActionResult)
/// dan tetap kirim CustomEvent snake_case sebagai jalur cadangan.
fn ui_event_script(name: &str, payload: &serde_json::Value) -> String {
    let handler = ui_event_handler_name(name);
    let js = serde_json::to_string(payload).unwrap_or_else(|_| "null".into());
    format!(
        "(function(){{var p={js};try{{if(typeof window.{handler}==='function')window.{handler}(p);}}catch(e){{}}try{{window.dispatchEvent(new CustomEvent('{name}',{{detail:p}}));}}catch(e){{}}}})();"
    )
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
    match std::fs::read_to_string(&path) {
        Ok(text) => match serde_json::from_str::<Store>(&text) {
            Ok(mut store) => {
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
            Err(e) => append_log_line(dir, "store", &format!("gagal parse accounts.json: {e}")),
        },
        Err(e) => {
            if path.exists() {
                append_log_line(dir, "store", &format!("gagal membaca accounts.json: {e}"));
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

fn append_log_line(dir: &std::path::Path, tag: &str, msg: &str) {
    use std::io::Write;
    let line = format!("[{}] [{}] {}", fmt_time_wib(now_unix()), tag, msg);
    if let Ok(mut f) = std::fs::OpenOptions::new()
        .create(true).append(true).open(dir.join("proxy.log"))
    {
        let _ = writeln!(f, "{line}");
    }
}

fn save_store(dir: &PathBuf, store: &Store) {
    if let Err(e) = std::fs::create_dir_all(dir) {
        append_log_line(dir, "store", &format!("gagal membuat folder data: {e}"));
        return;
    }
    let text = match serde_json::to_string_pretty(store) {
        Ok(t) => t,
        Err(e) => {
            append_log_line(dir, "store", &format!("gagal serialisasi accounts.json: {e}"));
            return;
        }
    };
    if let Err(e) = std::fs::write(dir.join("accounts.json"), text) {
        append_log_line(dir, "store", &format!("gagal menulis accounts.json: {e}"));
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

/// Bounds webview akun saat "dibangunkan" di latar belakang: jauh di luar
/// jendela, jadi WebView2 menganggap halaman aktif (timer JS berjalan) tanpa
/// menutupi UI yang sedang dipakai user.
fn background_bounds() -> Rect {
    Rect {
        position: dpi::LogicalPosition::new(-20000.0, 0.0).into(),
        size: dpi::LogicalSize::new(1024.0, 768.0).into(),
    }
}

/// Argumen Chromium untuk tiap webview akun.
///
/// WebView2 men-throttle timer halaman yang tidak terlihat (1 detik, lalu 1
/// menit setelah beberapa saat). Tanpa argumen ini, broadcast dan scrape
/// Settings menggantung sampai akun dibuka manual. `wry` mengganti seluruh
/// argumen default saat method ini dipakai, jadi default-nya ikut ditulis.
#[cfg(any(windows, test))]
fn account_browser_args(proxy_port: Option<u16>) -> String {
    let mut args = String::from("--disable-features=msWebOOUI,msPdfOOUI,msSmartScreenProtection,CalculateNativeWinOcclusion");
    args.push_str(" --disable-background-timer-throttling");
    args.push_str(" --disable-backgrounding-occluded-windows");
    args.push_str(" --disable-renderer-backgrounding");
    if let Some(port) = proxy_port {
        args.push_str(&format!(" --proxy-server=socks5://127.0.0.1:{port}"));
    }
    args
}

/// Status WhatsApp per akun dari scrape Settings (Messaging channels).
fn whatsapp_status_label(acc: &Account) -> &'static str {
    if acc.whatsapp_connected {
        "WhatsApp Connected"
    } else if acc.settings_scraped_at > 0 {
        "WhatsApp belum Connected"
    } else {
        "WhatsApp belum dicek"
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

fn broadcast_tally(results: &HashMap<String, String>) -> (usize, usize, usize, usize, usize) {
    let mut sent = 0;
    let mut skipped = 0;
    let mut failed = 0;
    let mut unconfirmed = 0;
    for status in results.values() {
        match status.as_str() {
            "sent" => sent += 1,
            "skipped" => skipped += 1,
            "unconfirmed" => unconfirmed += 1,
            _ => failed += 1,
        }
    }
    (sent, skipped, failed, unconfirmed, results.len())
}

struct BroadcastCurrent {
    account_id: String,
    stage: String,
    deadline: u64,
    /// Waktu terakhir skrip broadcast dikirim ulang (halaman belum siap).
    last_nudge: u64,
    /// Awal dan panjang tahap berjalan, untuk heartbeat log global.
    stage_since: u64,
    stage_budget: u64,
    last_heartbeat: u64,
}

/// Satu entri log global terstruktur untuk panel Log Global di dashboard.
#[derive(Clone, serde::Serialize)]
#[serde(rename_all = "camelCase")]
struct GlobalLogEntry {
    ts: u64,
    time: String,
    level: String,
    scope: String,
    broadcast_id: String,
    account_id: String,
    account_name: String,
    stage: String,
    message: String,
}

/// Ring buffer log global (terbaru di akhir). Tidak memuat teks pesan user,
/// token, cookie, atau password.
struct GlobalLog {
    entries: std::collections::VecDeque<GlobalLogEntry>,
    capacity: usize,
}

impl GlobalLog {
    const DEFAULT_CAPACITY: usize = 300;

    fn new(capacity: usize) -> Self {
        Self {
            entries: std::collections::VecDeque::new(),
            capacity: capacity.max(1),
        }
    }

    fn record(
        &mut self,
        now: u64,
        level: &str,
        scope: &str,
        broadcast_id: &str,
        account_id: &str,
        account_name: &str,
        stage: &str,
        message: &str,
    ) {
        let level = match level {
            "ok" | "warn" | "error" => level,
            _ => "info",
        };
        while self.entries.len() >= self.capacity {
            self.entries.pop_front();
        }
        self.entries.push_back(GlobalLogEntry {
            ts: now,
            time: fmt_time_wib(now),
            level: level.to_string(),
            scope: scope.to_string(),
            broadcast_id: broadcast_id.to_string(),
            account_id: account_id.to_string(),
            account_name: account_name.to_string(),
            stage: stage.to_string(),
            message: message.to_string(),
        });
    }

    fn snapshot_json(&self) -> serde_json::Value {
        serde_json::json!({ "entries": self.entries.iter().collect::<Vec<_>>() })
    }

    fn format_line(entry: &GlobalLogEntry) -> String {
        let mut ctx = String::new();
        if !entry.broadcast_id.is_empty() {
            ctx.push_str(&entry.broadcast_id);
            ctx.push(' ');
        }
        if !entry.account_name.is_empty() {
            ctx.push_str(&entry.account_name);
        } else if !entry.account_id.is_empty() {
            ctx.push_str(&entry.account_id);
        }
        let who = if ctx.trim().is_empty() {
            String::new()
        } else {
            format!(" {}", ctx.trim())
        };
        format!(
            "[{}] [{}] [{}]{}: {}",
            entry.time, entry.scope, entry.stage, who, entry.message
        )
    }
}

/// Catat mulai + daftar akun antre ke log global (dipakai handle_broadcast_send
/// dan diuji terpisah tanpa WebView).
fn record_broadcast_send_log(
    log: &mut GlobalLog,
    now: u64,
    bid: &str,
    count: usize,
    accounts: &[(String, String, String)],
) {
    log.record(
        now,
        "info",
        "broadcast",
        bid,
        "",
        "",
        "start",
        &format!("mulai {bid}: {count} akun"),
    );
    for (id, name, wa) in accounts {
        log.record(
            now,
            "info",
            "broadcast",
            bid,
            id,
            name,
            "queued",
            &format!("antre ({wa})"),
        );
    }
}

fn record_broadcast_done_log(
    log: &mut GlobalLog,
    now: u64,
    bid: &str,
    sent: usize,
    skipped: usize,
    failed: usize,
    unconfirmed: usize,
    total: usize,
) {
    log.record(
        now,
        "ok",
        "broadcast",
        bid,
        "",
        "",
        "done",
        &format!(
            "selesai: {sent} terkirim, {skipped} dilewati, {failed} gagal, {unconfirmed} belum terkonfirmasi (total {total})"
        ),
    );
}

struct BroadcastJob {
    id: String,
    text: String,
    /// Teks khusus per akun (dipakai relay antar akun).
    texts: HashMap<String, String>,
    queue: Vec<String>,
    /// Semua akun peserta, tetap disimpan walau antrean sudah habis.
    members: Vec<String>,
    current: Option<BroadcastCurrent>,
    next_allowed_at: u64,
    /// Status terakhir per akun: queued | sent | skipped | failed.
    results: HashMap<String, String>,
    /// Balasan terakhir per akun untuk bahan relay putaran berikutnya.
    replies: HashMap<String, String>,
    relay: bool,
    max_hops: u32,
    hop: u32,
}

impl BroadcastJob {
    fn text_for(&self, id: &str) -> String {
        self.texts
            .get(id)
            .cloned()
            .unwrap_or_else(|| self.text.clone())
    }
}

/// Opsi relay dari UI. Default mati; batas putaran 1-3, default 2.
fn parse_relay_options(msg: &serde_json::Value) -> (bool, u32) {
    let relay = msg["relayEnabled"]
        .as_bool()
        .or_else(|| msg["relay"].as_bool())
        .unwrap_or(false);
    let hops = msg["maxHops"].as_u64().unwrap_or(2).clamp(1, 3) as u32;
    (relay, hops)
}

/// Susun pesan relay per akun: setiap akun menerima balasan akun lain saja,
/// bukan balasannya sendiri. Panjang tiap balasan dibatasi agar prompt wajar.
fn relay_texts(
    members: &[String],
    replies: &HashMap<String, String>,
    labels: &HashMap<String, String>,
) -> HashMap<String, String> {
    let mut out = HashMap::new();
    for target in members {
        let mut body = String::new();
        for source in members {
            if source == target {
                continue;
            }
            let Some(reply) = replies.get(source).map(|s| s.trim()).filter(|s| !s.is_empty())
            else {
                continue;
            };
            let label = labels
                .get(source)
                .cloned()
                .unwrap_or_else(|| source.clone());
            let clipped: String = reply.chars().take(1200).collect();
            body.push_str(&format!("{label}: {clipped}\n"));
            if body.chars().count() >= 4000 {
                break;
            }
        }
        if body.trim().is_empty() {
            continue;
        }
        let text: String = format!(
            "Pesan dari akun lain di grup:\n{}\nTanggapi sebagai akunmu sendiri. Jangan ulangi kalimat yang sama; maksimal 3 kalimat.",
            body.trim()
        )
        .chars()
        .take(4500)
        .collect();
        out.insert(target.clone(), text);
    }
    out
}

struct App {
    window: Window,
    sidebar: Option<WebView>,
    dashboard: Option<WebView>,
    /// true = panel utama menampilkan dashboard statistik (tampilan awal).
    show_dashboard: bool,
    /// true = dashboard menampilkan halaman penuh Grup Chat (dari sidebar).
    show_group_chat: bool,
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
    /// Ring buffer log global terstruktur (terpisah dari proxy_log).
    global_log: GlobalLog,
    global_log_dirty: bool,
    global_log_flush_scheduled: bool,
    global_log_last_push: Option<std::time::Instant>,
    /// Penghitung tick event loop untuk memicu scan berkala webview akun.
    scan_tick: u64,
    last_periodic: std::time::Instant,
    active_broadcast: Option<BroadcastJob>,
    broadcast_seq: u64,
    broadcast_seen: HashSet<String>,
    /// Akun yang webview-nya sengaja dibangunkan selama broadcast berjalan.
    broadcast_warm: HashSet<String>,
    pending_approvals: HashMap<String, Vec<serde_json::Value>>,
    pending_approvals_request: String,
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

    fn account_name(&self, id: &str) -> String {
        if id.is_empty() {
            return String::new();
        }
        self.store
            .accounts
            .iter()
            .find(|a| a.id == id)
            .map(|a| a.name.clone())
            .unwrap_or_else(|| id.to_string())
    }

    /// Tambah entri log global, tulis salinan ke proxy.log, lalu push ke
    /// dashboard (throttle ~10x/detik; entri terakhir tetap dikirim menyusul).
    fn log_global(
        &mut self,
        level: &str,
        scope: &str,
        bid: &str,
        account_id: &str,
        stage: &str,
        message: &str,
    ) {
        let now = now_unix();
        let name = self.account_name(account_id);
        self.global_log
            .record(now, level, scope, bid, account_id, &name, stage, message);
        if let Some(entry) = self.global_log.entries.back() {
            let line = GlobalLog::format_line(entry);
            use std::io::Write;
            if let Ok(mut f) = std::fs::OpenOptions::new()
                .create(true)
                .append(true)
                .open(self.dir.join("proxy.log"))
            {
                let _ = writeln!(f, "{line}");
            }
        }
        self.global_log_dirty = true;
        self.flush_global_log(false);
    }

    /// Tulis salinan entri log global mulai indeks `from` ke proxy.log lokal.
    fn copy_global_log_from(&self, from: usize) {
        use std::io::Write;
        let Ok(mut f) = std::fs::OpenOptions::new()
            .create(true)
            .append(true)
            .open(self.dir.join("proxy.log"))
        else {
            return;
        };
        for entry in self.global_log.entries.iter().skip(from) {
            let _ = writeln!(f, "{}", GlobalLog::format_line(entry));
        }
    }

    fn flush_global_log(&mut self, force: bool) {
        if !self.global_log_dirty && !force {
            return;
        }
        let interval = std::time::Duration::from_millis(100);
        let elapsed = self
            .global_log_last_push
            .map(|t| t.elapsed())
            .unwrap_or(interval);
        if elapsed >= interval {
            self.global_log_dirty = false;
            self.global_log_last_push = Some(std::time::Instant::now());
            let payload = self.global_log.snapshot_json();
            self.emit_ui_event("global_log", &payload);
        } else if !self.global_log_flush_scheduled {
            self.global_log_flush_scheduled = true;
            let proxy = self.proxy.clone();
            let wait = interval.saturating_sub(elapsed);
            std::thread::spawn(move || {
                std::thread::sleep(wait);
                let _ = proxy.send_event(UserEvent::FlushGlobalLog);
            });
        }
    }

    fn push_global_log_now(&self) {
        let payload = self.global_log.snapshot_json();
        self.emit_ui_event("global_log", &payload);
    }

    fn accounts_json(&self) -> serde_json::Value {
        let mut val = serde_json::to_value(&self.store.accounts).unwrap_or_else(|_| serde_json::json!([]));
        if let Some(arr) = val.as_array_mut() {
            for (i, acc) in self.store.accounts.iter().enumerate() {
                if let Some(obj) = arr.get_mut(i).and_then(|v| v.as_object_mut()) {
                    obj.insert("settings_scraped_at".into(), if acc.settings_scraped_at > 0 {
                        serde_json::json!(iso8601_utc(acc.settings_scraped_at))
                    } else { serde_json::Value::Null });
                    obj.insert("usage_percent".into(), if acc.usage_percent >= 0.0 {
                        serde_json::json!(acc.usage_percent)
                    } else { serde_json::Value::Null });
                    obj.insert("additional_tokens_percent".into(), if acc.additional_tokens_percent >= 0.0 {
                        serde_json::json!(acc.additional_tokens_percent)
                    } else { serde_json::Value::Null });
                    obj.insert("additional_tokens_left_value".into(), if acc.additional_tokens_left_value >= 0 {
                        serde_json::json!(acc.additional_tokens_left_value)
                    } else { serde_json::Value::Null });
                    for (key, v) in [
                        ("devices_count", acc.devices_count),
                        ("connectors_connected_count", acc.connectors_connected_count),
                        ("wallet_methods_count", acc.wallet_methods_count),
                        ("secure_store_count", acc.secure_store_count),
                    ] {
                        obj.insert(key.into(), if v >= 0 { serde_json::json!(v) } else { serde_json::Value::Null });
                    }
                    // Status sementara untuk indikator "Mengecek proxy…" di UI;
                    // tidak ikut disimpan ke accounts.json.
                    obj.insert("proxy_checking".into(), serde_json::json!(acc.proxy_checking));
                }
            }
        }
        val
    }

    fn state_json(&self) -> String {
        serde_json::json!({
            "accounts": self.accounts_json(),
            "active": self.store.active,
            "mode": view_mode(self.show_dashboard, self.show_group_chat),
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

        let sidebar = match WebViewBuilder::new()
            .with_html(ui_html(&self.dir, "sidebar.html", include_str!("sidebar.html")))
            .with_bounds(sidebar_bounds(w, h, self.sidebar_w()))
            .with_ipc_handler(self.ipc_handler())
            .build_as_child(&self.window)
        {
            Ok(v) => v,
            Err(e) => {
                self.log_proxy(&format!("[ui] gagal membuat webview sidebar: {e}"));
                return;
            }
        };
        self.sidebar = Some(sidebar);

        let dashboard = match WebViewBuilder::new()
            .with_html(ui_html(&self.dir, "dashboard.html", include_str!("dashboard.html")))
            .with_bounds(main_bounds(w, h, self.sidebar_w()))
            .with_ipc_handler(self.ipc_handler())
            .build_as_child(&self.window)
        {
            Ok(v) => v,
            Err(e) => {
                self.log_proxy(&format!("[ui] gagal membuat webview dashboard: {e}"));
                return;
            }
        };
        self.dashboard = Some(dashboard);

        // Muat semua akun di belakang layar agar status login dan nama/email
        // tiap akun langsung terdeteksi untuk dashboard, tanpa harus diklik
        // satu per satu. Sesi tiap akun tetap terpisah per folder.
        if self.proxy_active {
            for acc in self.store.accounts.iter_mut() {
                acc.proxy_checking = true;
            }
        }
        let ids: Vec<String> = self.store.accounts.iter().map(|a| a.id.clone()).collect();
        for id in &ids {
            self.ensure_view(id);
        }

        self.show_current();
        self.push_state();
    }

    fn clear_proxy_results(&mut self) {
        for acc in self.store.accounts.iter_mut() {
            acc.proxy_ip.clear();
            acc.proxy_checked_at = 0;
            acc.proxy_checking = false;
        }
    }

    fn request_proxy_checks(&mut self, ids: &[String]) {
        for id in ids {
            if let Some(acc) = self.store.accounts.iter_mut().find(|a| &a.id == id) {
                acc.proxy_checking = true;
            }
            self.ensure_view(id);
            if let Some(view) = self.views.get(id) {
                let _ = view.evaluate_script("window.__checkProxy && window.__checkProxy();");
            }
        }
        self.push_state();
    }

    fn retry_proxy_checks(&mut self) {
        let ids: Vec<String> = self
            .store
            .accounts
            .iter()
            .filter(|a| a.proxy_checking)
            .map(|a| a.id.clone())
            .collect();
        if ids.is_empty() {
            return;
        }
        for id in ids {
            self.ensure_view(&id);
            if let Some(view) = self.views.get(&id) {
                let _ = view.evaluate_script("window.__checkProxy && window.__checkProxy();");
            }
        }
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
            )
            .replace(
                "__PROXY_ACTIVE__",
                if self.proxy_active { "true" } else { "false" },
            );
        let mut builder = WebViewBuilder::new_with_web_context(&mut context);
        #[cfg(windows)]
        {
            let proxy_port = if self.store.proxy_enabled && self.proxy_active {
                Some(self.store.proxy_local_port)
            } else {
                None
            };
            builder = builder.with_additional_browser_args(&account_browser_args(proxy_port));
        }
        #[cfg(not(windows))]
        let _ = &mut builder;
        let view = match builder
            .with_url(HOME_URL)
            .with_bounds(main_bounds(w, h, self.sidebar_w()))
            .with_visible(false)
            .with_initialization_script(&script)
            .with_ipc_handler(self.ipc_handler())
            .with_new_window_req_handler(|_url, _features| NewWindowResponse::Allow)
            .build_as_child(&self.window)
        {
            Ok(v) => v,
            Err(e) => {
                self.log_proxy(&format!("[webview] gagal membuat webview akun {id}: {e}"));
                self.log_global(
                    "error",
                    "system",
                    "",
                    id,
                    "webview_gagal",
                    &format!("gagal membuat webview akun: {e}"),
                );
                return;
            }
        };
        self.contexts.insert(id.to_string(), context);
        self.views.insert(id.to_string(), view);
    }

    /// Akun yang webview-nya sedang dipakai broadcast (harus tetap hidup).
    fn broadcasting_account(&self) -> Option<String> {
        self.active_broadcast
            .as_ref()
            .and_then(|job| job.current.as_ref().map(|c| c.account_id.clone()))
    }

    /// Bangunkan webview akun di latar belakang: visible bagi WebView2 tetapi
    /// di luar layar, supaya timer JS broadcast berjalan tanpa akun dibuka.
    fn wake_background_view(&mut self, id: &str) {
        self.ensure_view(id);
        let active_shown = !self.show_dashboard && self.store.active.as_deref() == Some(id);
        if !active_shown {
            if let Some(view) = self.views.get(id) {
                let _ = view.set_bounds(background_bounds());
                let _ = view.set_visible(true);
            }
        }
    }

    /// Kirim skrip broadcast ke webview akun. Dipanggil ulang berkala sampai
    /// halaman melapor "started", karena webview yang baru dibuat bisa belum
    /// siap menerima skrip saat gilirannya mulai.
    fn dispatch_broadcast_script(&mut self, bid: &str, acc: &str, text: &str) {
        let had_view = self.views.contains_key(acc);
        if !had_view {
            self.log_global(
                "info",
                "broadcast",
                bid,
                acc,
                "webview_belum_ada",
                "webview belum tersedia, mencoba membuat lewat wake_background_view",
            );
        }
        self.wake_background_view(acc);
        if !self.views.contains_key(acc) {
            self.log_global(
                "error",
                "broadcast",
                bid,
                acc,
                "webview_gagal",
                "webview tidak tersedia setelah wake_background_view (gagal dibuat)",
            );
            return;
        }
        self.log_global(
            "info",
            "broadcast",
            bid,
            acc,
            if had_view { "webview_siap" } else { "webview_dibuat" },
            if had_view {
                "webview ada, dibangunkan di latar belakang"
            } else {
                "webview dibuat/dibangunkan di latar belakang"
            },
        );
        let script = format!(
            "window.__museBroadcastAccount && window.__museBroadcastAccount({},{},{});",
            serde_json::to_string(bid).unwrap_or_else(|_| "\"\"".into()),
            serde_json::to_string(acc).unwrap_or_else(|_| "\"\"".into()),
            serde_json::to_string(text).unwrap_or_else(|_| "\"\"".into())
        );
        let result = match self.views.get(acc) {
            Some(view) => view.evaluate_script(&script),
            None => return,
        };
        match result {
            Ok(_) => self.log_global(
                "info",
                "broadcast",
                bid,
                acc,
                "script_sent",
                "skrip broadcast dikirim ke halaman (evaluate_script Ok)",
            ),
            Err(e) => {
                self.log_proxy(&format!("[broadcast] {bid} {acc}: skrip belum terkirim, dicoba lagi"));
                self.log_global(
                    "warn",
                    "broadcast",
                    bid,
                    acc,
                    "script_failed",
                    &format!("gagal mengirim skrip: {e}"),
                );
            }
        }
    }

    fn show_current(&mut self) {
        if !self.show_dashboard {
            if let Some(active) = self.store.active.clone() {
                self.ensure_view(&active);
            }
        }
        let (w, h) = logical_size(&self.window);
        let broadcast_id = self.broadcasting_account();
        for (id, view) in &self.views {
            let is_active =
                !self.show_dashboard && Some(id) == self.store.active.as_ref();
            if is_active {
                let _ = view.set_bounds(main_bounds(w, h, self.sidebar_w()));
                let _ = view.set_visible(true);
            } else if Some(id) == broadcast_id.as_ref() || self.broadcast_warm.contains(id) {
                // Akun yang sedang dikirimi broadcast (atau sudah disiapkan
                // untuk gilirannya) tetap "terlihat" oleh WebView2 di luar
                // layar supaya timer JS-nya tidak di-throttle.
                let _ = view.set_bounds(background_bounds());
                let _ = view.set_visible(true);
            } else {
                let _ = view.set_visible(false);
            }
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
        self.show_group_chat = false;
        if let Some(acc) = self.store.accounts.iter_mut().find(|a| a.id == id) {
            acc.open_count += 1;
            acc.last_active_at = now_unix();
        }
        save_store(&self.dir, &self.store);
        self.show_current();
        self.push_state();
        // Aturan scrape hemat: akun dibuka -> segarkan data Settings.
        self.trigger_settings_scrape(Some(&id), true);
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

    fn ui_eval(&self, script: &str) {
        if let Some(sidebar) = &self.sidebar {
            let _ = sidebar.evaluate_script(script);
        }
        if let Some(dashboard) = &self.dashboard {
            let _ = dashboard.evaluate_script(script);
        }
    }

    fn emit_ui_event(&self, name: &str, payload: &serde_json::Value) {
        let script = ui_event_script(name, payload);
        self.ui_eval(&script);
    }

    fn trigger_settings_scrape(&self, id: Option<&str>, force: bool) {
        let js = format!(
            "window.__museMultiScrapeSettings && window.__museMultiScrapeSettings({});",
            if force { "true" } else { "false" }
        );
        match id {
            Some(id) => {
                if let Some(view) = self.views.get(id) {
                    let _ = view.evaluate_script(&js);
                }
            }
            None => {
                for view in self.views.values() {
                    let _ = view.evaluate_script(&js);
                }
            }
        }
    }

    fn handle_settings_scrape(&mut self, msg: &serde_json::Value) {
        let Some(id) = msg["id"].as_str() else { return };
        let mut changed = false;
        let mut label = id.to_string();
        let mut summary = String::new();
        if let Some(acc) = self.store.accounts.iter_mut().find(|a| a.id == id) {
            changed = apply_settings_scrape(acc, msg);
            label = acc.name.clone();
            summary = format!(
                "plan={} usage={}% reset={} extra={}% left={} ({}) devices={} other=[{}] whatsapp={} connectors={} wallet={} secure={}",
                if acc.plan_name.is_empty() { "-" } else { &acc.plan_name },
                if acc.usage_percent >= 0.0 { format!("{:.1}", acc.usage_percent) } else { "-".into() },
                if acc.usage_reset_text.is_empty() { "-" } else { &acc.usage_reset_text },
                if acc.additional_tokens_percent >= 0.0 { format!("{:.1}", acc.additional_tokens_percent) } else { "-".into() },
                if acc.additional_tokens_left_text.is_empty() { "-" } else { &acc.additional_tokens_left_text },
                acc.additional_tokens_left_value,
                acc.devices_count,
                acc.other_devices_text,
                if acc.whatsapp_connected { "connected" } else { "tidak" },
                acc.connectors_connected_count,
                acc.wallet_methods_count,
                acc.secure_store_count,
            );
        }
        self.log_proxy(&format!("[settings] {label}: {summary}"));
        if changed {
            save_store(&self.dir, &self.store);
            self.push_state();
        }
    }

    fn handle_settings_error(&mut self, msg: &serde_json::Value) {
        let id = msg["id"].as_str().unwrap_or("");
        let label = self
            .store
            .accounts
            .iter()
            .find(|a| a.id == id)
            .map(|a| a.name.clone())
            .unwrap_or_else(|| id.to_string());
        let stage = msg["stage"].as_str().unwrap_or("?").chars().take(30).collect::<String>();
        let message = msg["message"].as_str().unwrap_or("").chars().take(200).collect::<String>();
        self.log_proxy(&format!("[settings] {label} gagal ({stage}): {message}"));
    }

    fn query_pending_approvals(&self) {
        let script = format!(
            "window.__musePendingApprovals && window.__musePendingApprovals({});",
            serde_json::to_string(&self.pending_approvals_request).unwrap_or_else(|_| "\"\"".into())
        );
        for view in self.views.values() {
            let _ = view.evaluate_script(&script);
        }
    }

    fn refresh_pending_approvals(&mut self, request_id: Option<String>) {
        if let Some(req) = request_id {
            self.pending_approvals_request = req;
        }
        self.query_pending_approvals();
        self.push_approvals();
    }

    fn push_approvals(&self) {
        let approvals = approvals_payload(&self.store.accounts, &self.pending_approvals);
        let req = serde_json::to_string(&self.pending_approvals_request).unwrap_or_else(|_| "\"\"".into());
        let list = serde_json::to_string(&approvals).unwrap_or_else(|_| "[]".into());
        let script = format!(
            "(function(){{var list={list};var meta={{requestId:{req},approvals:list}};try{{if(window.onPendingApprovals)window.onPendingApprovals(list);}}catch(e){{}}try{{if(window.onPendingApprovalsResult)window.onPendingApprovalsResult(meta);}}catch(e){{}}try{{window.dispatchEvent(new CustomEvent('pending_approvals',{{detail:meta}}));}}catch(e){{}}}})();"
        );
        self.ui_eval(&script);
    }

    fn handle_broadcast_send(&mut self, msg: &serde_json::Value) {
        let text = msg["text"].as_str().unwrap_or("").trim().to_string();
        let req_bid = msg["broadcastId"].as_str().unwrap_or("").trim().to_string();
        if text.is_empty() {
            self.log_proxy("[broadcast] ditolak: teks kosong");
            self.log_global(
                "warn",
                "broadcast",
                &req_bid,
                "",
                "rejected",
                "broadcast_send ditolak: teks kosong",
            );
            return;
        }
        let mut ids: Vec<String> = Vec::new();
        if let Some(arr) = msg["accountIds"].as_array() {
            for v in arr {
                if let Some(id) = v.as_str() {
                    if !id.is_empty() && !ids.iter().any(|x| x == id) {
                        ids.push(id.to_string());
                    }
                }
            }
        }
        if ids.is_empty() {
            self.log_proxy("[broadcast] ditolak: accountIds kosong");
            self.log_global(
                "warn",
                "broadcast",
                &req_bid,
                "",
                "rejected",
                "broadcast_send ditolak: accountIds kosong",
            );
            return;
        }
        let mut bid = req_bid;
        if bid.is_empty() {
            self.broadcast_seq = self.broadcast_seq.wrapping_add(1);
            bid = format!("bc-{}-{}", now_unix(), self.broadcast_seq);
        }
        if self.broadcast_seen.contains(&bid) {
            self.log_proxy(&format!("[broadcast] {bid} duplikat diabaikan"));
            self.log_global(
                "warn",
                "broadcast",
                &bid,
                "",
                "rejected",
                "broadcast_send duplikat diabaikan",
            );
            return;
        }
        self.broadcast_seen.insert(bid.clone());
        if self.active_broadcast.is_some() {
            self.log_proxy(&format!("[broadcast] {bid} ditolak: masih ada broadcast aktif"));
            self.log_global(
                "warn",
                "broadcast",
                &bid,
                "",
                "rejected",
                "broadcast ditolak: masih ada broadcast aktif",
            );
            let total = ids.len();
            for id in &ids {
                self.emit_ui_event("broadcast_progress", &serde_json::json!({
                    "broadcastId": bid, "accountId": id, "status": "failed",
                    "detail": "Masih ada broadcast lain yang berjalan"
                }));
            }
            self.emit_ui_event("broadcast_done", &serde_json::json!({
                "broadcastId": bid, "sent": 0, "skipped": 0, "failed": total, "unconfirmed": 0, "total": total,
                "status": "failed", "detail": "Masih ada broadcast lain yang berjalan"
            }));
            return;
        }
        let (relay, max_hops) = parse_relay_options(msg);
        self.start_broadcast_job(bid, text, ids, HashMap::new(), relay, max_hops, 0);
    }

    /// Mulai satu job broadcast/relay. Dipakai pesan user (hop 0) dan
    /// putaran relay berikutnya (texts berisi prompt per akun).
    fn start_broadcast_job(
        &mut self,
        bid: String,
        text: String,
        ids: Vec<String>,
        texts: HashMap<String, String>,
        relay: bool,
        max_hops: u32,
        hop: u32,
    ) {
        let count = ids.len();
        let wa_labels: Vec<(String, String, String)> = ids
            .iter()
            .map(|id| {
                let (name, label) = match self.store.accounts.iter().find(|a| &a.id == id) {
                    Some(acc) => (acc.name.clone(), whatsapp_status_label(acc).to_string()),
                    None => (id.clone(), "Akun tidak ditemukan".to_string()),
                };
                (id.clone(), name, label)
            })
            .collect();
        let results = ids
            .iter()
            .map(|id| (id.clone(), "queued".to_string()))
            .collect::<HashMap<_, _>>();
        self.active_broadcast = Some(BroadcastJob {
            id: bid.clone(),
            text,
            texts: texts.clone(),
            queue: ids.clone(),
            members: ids.clone(),
            current: None,
            next_allowed_at: 0,
            results,
            replies: HashMap::new(),
            relay,
            max_hops,
            hop,
        });
        self.log_proxy(&format!("[broadcast] mulai {bid}: {count} akun"));
        let log_start = self.global_log.entries.len();
        record_broadcast_send_log(&mut self.global_log, now_unix(), &bid, count, &wa_labels);
        self.copy_global_log_from(log_start);
        self.global_log_dirty = true;
        if relay {
            self.log_global(
                "info",
                "broadcast",
                &bid,
                "",
                "relay_start",
                &format!("relay antar akun aktif, putaran {hop}/{max_hops}"),
            );
        }
        // "Lock sesi": bangunkan webview akun terpilih di luar layar supaya
        // sesi/halaman sudah siap sebelum gilirannya. Dilakukan bertahap
        // (3 akun awal, sisanya menyusul di tick) agar puluhan akun tidak
        // sekaligus memakan memori.
        let warm_ids: Vec<String> = ids.iter().take(3).cloned().collect();
        for id in &warm_ids {
            self.broadcast_warm.insert(id.clone());
            let existed = self.views.contains_key(id);
            self.wake_background_view(id);
            if !existed {
                self.log_global(
                    "info",
                    "broadcast",
                    &bid,
                    id,
                    "warm",
                    if self.views.contains_key(id) {
                        "sesi disiapkan: webview dibuat/dibangunkan di latar belakang"
                    } else {
                        "sesi gagal disiapkan: webview tidak tersedia"
                    },
                );
            }
        }
        if !warm_ids.is_empty() {
            self.log_proxy(&format!(
                "[broadcast] {bid}: {} sesi akun disiapkan di latar belakang",
                warm_ids.len()
            ));
        }
        for (id, _name, wa) in &wa_labels {
            self.emit_ui_event("broadcast_progress", &serde_json::json!({
                "broadcastId": bid, "accountId": id, "status": "queued", "detail": wa
            }));
        }
        self.flush_global_log(false);
        self.broadcast_tick();
    }

    fn handle_broadcast_progress(&mut self, msg: &serde_json::Value) {
        let bid = msg["broadcastId"].as_str().unwrap_or("").to_string();
        let acc = msg["accountId"].as_str().unwrap_or("").to_string();
        let status = msg["status"].as_str().unwrap_or("").to_string();
        let detail = msg["detail"].as_str().unwrap_or("").chars().take(160).collect::<String>();
        let now = now_unix();
        let mut forward = false;
        let mut release_view = false;
        let mut out_status = status.clone();
        let mut label = acc.clone();
        let mut started_now = false;
        if let Some(acc_data) = self.store.accounts.iter().find(|a| a.id == acc) {
            label = acc_data.name.clone();
        }
        if let Some(job) = self.active_broadcast.as_mut() {
            if job.id == bid && job.current.as_ref().map(|c| c.account_id.as_str()) == Some(acc.as_str()) {
                match status.as_str() {
                    "started" => {
                        // Halaman sudah menerima skrip; hentikan pengiriman ulang
                        // dan beri waktu cukup untuk composer + Send.
                        if let Some(cur) = job.current.as_mut() {
                            if cur.stage == "starting" {
                                cur.stage = "running".into();
                                cur.deadline = now + 120;
                                cur.stage_since = now;
                                cur.stage_budget = 120;
                                cur.last_heartbeat = now;
                                started_now = true;
                            }
                        }
                    }
                    "sent" => {
                        job.results.insert(acc.clone(), "sent".into());
                        if let Some(cur) = job.current.as_mut() {
                            if cur.stage != "waiting_reply" {
                                cur.stage = "waiting_reply".into();
                                cur.deadline = now + 45;
                                cur.stage_since = now;
                                cur.stage_budget = 45;
                                cur.last_heartbeat = now;
                                forward = true;
                            }
                        }
                    }
                    "reply_timeout" => {
                        // Pesan sudah terkirim; balasan belum terdeteksi bukan kegagalan kirim.
                        job.results.insert(acc.clone(), "sent".into());
                        job.current = None;
                        job.next_allowed_at = now + 3;
                        out_status = "sent".into();
                        forward = true;
                        release_view = true;
                    }
                    "skipped" | "failed" | "unconfirmed" => {
                        job.results.insert(acc.clone(), status.clone());
                        job.current = None;
                        job.next_allowed_at = now + 3;
                        forward = true;
                        release_view = true;
                    }
                    _ => { forward = true; }
                }
            }
        }
        if forward {
            self.emit_ui_event("broadcast_progress", &serde_json::json!({
                "broadcastId": bid, "accountId": acc, "status": out_status, "detail": detail
            }));
            if out_status == "skipped" || out_status == "failed" || out_status == "unconfirmed" {
                self.log_proxy(&format!("[broadcast] {bid} {label}: {out_status} ({detail})"));
            }
            let (level, stage, message) = match status.as_str() {
                "sent" => ("ok", "sent", format!("terkirim: {detail}")),
                "reply_timeout" => (
                    "warn",
                    "reply_timeout",
                    format!("terkirim, balasan belum terdeteksi: {detail}"),
                ),
                "skipped" => ("warn", "skipped", format!("dilewati: {detail}")),
                "failed" => ("error", "failed", format!("gagal: {detail}")),
                "unconfirmed" => (
                    "warn",
                    "delivery_unconfirmed",
                    format!("belum terkonfirmasi: {detail}"),
                ),
                "started" => ("ok", "started", "halaman akun siap, mulai mengirim".to_string()),
                _ => ("info", "progress", format!("{status}: {detail}")),
            };
            self.log_global(level, "broadcast", &bid, &acc, stage, &message);
        }
        if started_now {
            self.log_proxy(&format!("[broadcast] {bid} {label}: halaman akun siap, mulai mengirim"));
            self.log_global(
                "ok",
                "broadcast",
                &bid,
                &acc,
                "started",
                "halaman akun siap, mulai mengirim",
            );
        }
        if release_view {
            self.broadcast_warm.remove(&acc);
            self.show_current();
        }
    }

    /// Log terstruktur dari halaman akun (DETECTION_JS): hanya tahap dan
    /// ringkasan, tanpa teks pesan user, token, cookie, atau password.
    fn handle_broadcast_log(&mut self, msg: &serde_json::Value) {
        let bid = msg["broadcastId"].as_str().unwrap_or("").chars().take(80).collect::<String>();
        let acc = msg["accountId"].as_str().unwrap_or("").chars().take(80).collect::<String>();
        let level = msg["level"].as_str().unwrap_or("info");
        let stage = msg["stage"].as_str().unwrap_or("js").chars().take(40).collect::<String>();
        let message = msg["message"].as_str().unwrap_or("").chars().take(200).collect::<String>();
        self.log_global(level, "broadcast", &bid, &acc, &stage, &message);
    }

    fn handle_broadcast_reply(&mut self, msg: &serde_json::Value) {
        let bid = msg["broadcastId"].as_str().unwrap_or("").to_string();
        let acc = msg["accountId"].as_str().unwrap_or("").to_string();
        let ids = msg["messageIds"].as_array().cloned().unwrap_or_default();
        let text = parse_broadcast_reply_text(msg);
        let now = now_unix();
        let mut matched = false;
        let mut label = acc.clone();
        if let Some(acc_data) = self.store.accounts.iter().find(|a| a.id == acc) {
            label = acc_data.name.clone();
        }
        let mut relayed = false;
        let mut hop = 0u32;
        let mut max_hops = 0u32;
        if let Some(job) = self.active_broadcast.as_mut() {
            if job.id == bid && job.current.as_ref().map(|c| c.account_id.as_str()) == Some(acc.as_str()) {
                job.current = None;
                job.next_allowed_at = now + 3;
                if !text.trim().is_empty() {
                    job.replies.insert(acc.clone(), text.clone());
                }
                relayed = job.relay && job.hop > 0;
                hop = job.hop;
                max_hops = job.max_hops;
                matched = true;
            }
        }
        if matched {
            self.emit_ui_event("broadcast_reply", &serde_json::json!({
                "broadcastId": bid, "accountId": acc, "messageIds": ids, "text": text,
                "relayed": relayed, "turn": hop, "maxHops": max_hops
            }));
            self.log_proxy(&format!("[broadcast] {bid} {label}: balasan terdeteksi ({} pesan)", ids.len()));
            self.log_global(
                "ok",
                "broadcast",
                &bid,
                &acc,
                "reply_detected",
                &format!("balasan terdeteksi ({} pesan)", ids.len()),
            );
            self.broadcast_warm.remove(&acc);
            self.show_current();
        }
    }

    /// Hentikan relay berjalan (tombol Stop di Grup Chat). Broadcast biasa tidak
/// dibatalkan lewat jalur ini.
    fn stop_relay(&mut self) {
        let Some(job) = self.active_broadcast.take() else {
            self.log_global(
                "warn",
                "broadcast",
                "",
                "",
                "relay_stop",
                "relay_stop diabaikan: tidak ada broadcast berjalan",
            );
            return;
        };
        if !job.relay {
            let id = job.id.clone();
            self.active_broadcast = Some(job);
            self.log_global(
                "warn",
                "broadcast",
                &id,
                "",
                "relay_stop",
                "relay_stop diabaikan: broadcast ini bukan relay",
            );
            return;
        }
        let (sent, skipped, failed, unconfirmed, total) = broadcast_tally(&job.results);
        for view in self.views.values() {
            let _ = view.evaluate_script(
                "window.__museBroadcastCancel && window.__museBroadcastCancel();",
            );
        }
        self.broadcast_warm.clear();
        self.log_proxy(&format!(
            "[broadcast] {} relay dihentikan user: {sent} terkirim, {skipped} dilewati, {failed} gagal (total {total})",
            job.id
        ));
        self.log_global(
            "warn",
            "broadcast",
            &job.id,
            "",
            "relay_stop",
            &format!("relay dihentikan user pada putaran {}/{}", job.hop, job.max_hops),
        );
        self.emit_ui_event("broadcast_done", &serde_json::json!({
            "broadcastId": job.id,
            "sent": sent,
            "skipped": skipped,
            "failed": failed,
            "unconfirmed": unconfirmed,
            "total": total,
            "relay": true,
            "hop": job.hop,
            "maxHops": job.max_hops,
            "relayNext": false,
            "stopped": true
        }));
        self.emit_ui_event("relay_done", &serde_json::json!({
            "broadcastId": job.id,
            "turn": job.hop,
            "maxHops": job.max_hops,
            "stopped": true,
            "detail": "dihentikan user"
        }));
        self.show_current();
    }

    fn broadcast_tick(&mut self) {
        if self.active_broadcast.is_none() {
            return;
        }
        let now = now_unix();
        // Jaga beberapa akun berikutnya tetap "hangat" (sesi aktif) supaya
        // giliran berikutnya tidak perlu memuat halaman dari nol.
        let upcoming: Vec<String> = self
            .active_broadcast
            .as_ref()
            .map(|job| job.queue.iter().take(4).cloned().collect())
            .unwrap_or_default();
        for id in upcoming {
            if self.broadcast_warm.insert(id.clone()) {
                self.wake_background_view(&id);
            }
        }
        let mut progress_events: Vec<(String, String, String, String)> = Vec::new();
        let mut reply_timeouts: Vec<(String, String)> = Vec::new();
        let mut start: Option<(String, String, String)> = None;
        let mut nudge: Option<(String, String, String)> = None;
        let mut done_id: Option<String> = None;
        let mut skipped_invalid: Vec<(String, String)> = Vec::new();
        let mut stage_logs: Vec<(String, String, String, String, String)> = Vec::new();
        let mut restore_view = false;
        if let Some(job) = self.active_broadcast.as_mut() {
            let mut expired: Option<(String, bool, String, u64)> = None;
            let mut retry: Option<String> = None;
            if let Some(cur) = job.current.as_mut() {
                if now > cur.deadline {
                    expired = Some((
                        cur.account_id.clone(),
                        cur.stage == "waiting_reply",
                        cur.stage.clone(),
                        cur.stage_budget,
                    ));
                } else {
                    if cur.stage == "starting" && now >= cur.last_nudge + 4 {
                        // Webview yang baru dibuat bisa menerima evaluate_script
                        // sebelum halaman siap. Kirim ulang skrip sampai halaman
                        // melapor "started", bukan menggantung lalu timeout.
                        cur.last_nudge = now;
                        retry = Some(cur.account_id.clone());
                    }
                    if now >= cur.last_heartbeat + 10 {
                        cur.last_heartbeat = now;
                        let elapsed = now.saturating_sub(cur.stage_since);
                        let (stage, message) = if cur.stage == "waiting_reply" {
                            (
                                "waiting_reply",
                                format!("masih menunggu balasan, {elapsed}/{} dtk", cur.stage_budget),
                            )
                        } else {
                            (
                                "waiting_webview",
                                format!(
                                    "masih menunggu respons webview (tahap {}), {elapsed}/{} dtk",
                                    cur.stage, cur.stage_budget
                                ),
                            )
                        };
                        stage_logs.push((
                            "info".into(),
                            job.id.clone(),
                            cur.account_id.clone(),
                            stage.into(),
                            message,
                        ));
                    }
                }
            }
            if let Some((acc, waiting_reply, stage, budget)) = expired {
                if waiting_reply {
                    // Kirim sudah sukses; jangan ubah hasil menjadi gagal hanya karena
                    // balasan agent belum muncul.
                    job.results.insert(acc.clone(), "sent".into());
                    stage_logs.push((
                        "warn".into(),
                        job.id.clone(),
                        acc.clone(),
                        "timeout".into(),
                        format!("timeout menunggu balasan ({budget} dtk)"),
                    ));
                    reply_timeouts.push((job.id.clone(), acc));
                } else {
                    job.results.insert(acc.clone(), "failed".into());
                    stage_logs.push((
                        "error".into(),
                        job.id.clone(),
                        acc.clone(),
                        "timeout".into(),
                        format!("timeout tahap {stage} saat menunggu respons webview ({budget} dtk)"),
                    ));
                    progress_events.push((
                        job.id.clone(),
                        acc,
                        "failed".into(),
                        "Timeout menunggu respons webview".into(),
                    ));
                }
                job.current = None;
                job.next_allowed_at = now + 3;
                restore_view = true;
            }
            if let Some(acc) = retry {
                let text = job.text_for(&acc);
                nudge = Some((job.id.clone(), acc, text));
            }
            while job.current.is_none() && now >= job.next_allowed_at && !job.queue.is_empty() {
                let acc_id = job.queue.remove(0);
                if self.store.accounts.iter().any(|a| a.id == acc_id) {
                    job.current = Some(BroadcastCurrent {
                        account_id: acc_id.clone(),
                        stage: "starting".into(),
                        deadline: now + 60,
                        last_nudge: now,
                        stage_since: now,
                        stage_budget: 60,
                        last_heartbeat: now,
                    });
                    stage_logs.push((
                        "info".into(),
                        job.id.clone(),
                        acc_id.clone(),
                        "dequeue".into(),
                        "diambil dari antrean, mulai giliran".into(),
                    ));
                    let text = job.text_for(&acc_id);
                    start = Some((job.id.clone(), acc_id, text));
                    break;
                } else {
                    job.results.insert(acc_id.clone(), "skipped".into());
                    skipped_invalid.push((job.id.clone(), acc_id));
                }
            }
            if job.current.is_none() && job.queue.is_empty() {
                done_id = Some(job.id.clone());
                restore_view = true;
            }
        }
        for (level, bid, acc, stage, message) in stage_logs {
            self.log_global(&level, "broadcast", &bid, &acc, &stage, &message);
        }
        for (bid, acc) in reply_timeouts {
            let label = self.store.accounts.iter().find(|a| a.id == acc).map(|a| a.name.clone()).unwrap_or_else(|| acc.clone());
            self.log_proxy(&format!("[broadcast] {bid} {label}: terkirim, balasan belum terdeteksi"));
        }
        for (bid, acc, status, detail) in progress_events {
            let label = self.store.accounts.iter().find(|a| a.id == acc).map(|a| a.name.clone()).unwrap_or_else(|| acc.clone());
            self.log_proxy(&format!("[broadcast] {bid} {label}: {status} ({detail})"));
            self.log_global("warn", "broadcast", &bid, &acc, &status, &detail);
            self.emit_ui_event("broadcast_progress", &serde_json::json!({
                "broadcastId": bid, "accountId": acc, "status": status, "detail": detail
            }));
        }
        for (bid, acc) in skipped_invalid {
            self.log_proxy(&format!("[broadcast] {bid} {acc}: skipped (akun tidak ditemukan)"));
            self.log_global(
                "warn",
                "broadcast",
                &bid,
                &acc,
                "skipped",
                "akun tidak ditemukan",
            );
            self.emit_ui_event("broadcast_progress", &serde_json::json!({
                "broadcastId": bid, "accountId": acc, "status": "skipped", "detail": "Akun tidak ditemukan"
            }));
        }
        if let Some((bid, acc, text)) = start {
            // Jangan fokus ke webview latar belakang (bisa merebut fokus ketik
            // user); cukup bangunkan di luar layar agar timer JS-nya berjalan.
            self.broadcast_warm.insert(acc.clone());
            self.dispatch_broadcast_script(&bid, &acc, &text);
        }
        if let Some((bid, acc, text)) = nudge {
            self.dispatch_broadcast_script(&bid, &acc, &text);
        }
        if let Some(bid) = done_id {
            let Some(job) = self.active_broadcast.take() else {
                return;
            };
            let (sent, skipped, failed, unconfirmed, total) = broadcast_tally(&job.results);
            self.broadcast_warm.clear();
            self.log_proxy(&format!(
                "[broadcast] {bid} selesai: {sent} terkirim, {skipped} dilewati, {failed} gagal, {unconfirmed} belum terkonfirmasi (total {total})"
            ));
            let log_start = self.global_log.entries.len();
            record_broadcast_done_log(
                &mut self.global_log,
                now_unix(),
                &bid,
                sent,
                skipped,
                failed,
                unconfirmed,
                total,
            );
            self.copy_global_log_from(log_start);
            self.global_log_dirty = true;
            self.flush_global_log(false);
            // Relay putaran berikutnya: hanya jalan bila masih ada balasan
            // dari akun lain dan batas putaran belum tercapai.
            let next_texts = if job.relay && job.hop < job.max_hops {
                let labels: HashMap<String, String> = job
                    .members
                    .iter()
                    .map(|id| (id.clone(), self.account_name(id)))
                    .collect();
                relay_texts(&job.members, &job.replies, &labels)
            } else {
                HashMap::new()
            };
            if !next_texts.is_empty() {
                let next_hop = job.hop + 1;
                let members: Vec<String> = job
                    .members
                    .iter()
                    .filter(|id| next_texts.contains_key(*id))
                    .cloned()
                    .collect();
                let count = members.len();
                self.log_global(
                    "info",
                    "broadcast",
                    &bid,
                    "",
                    "relay_turn",
                    &format!(
                        "putaran {next_hop}/{}: balasan diteruskan ke {count} akun",
                        job.max_hops
                    ),
                );
                self.emit_ui_event("relay_progress", &serde_json::json!({
                    "broadcastId": bid,
                    "turn": next_hop,
                    "maxHops": job.max_hops,
                    "detail": format!("Putaran {next_hop}/{}: balasan diteruskan ke {count} akun", job.max_hops)
                }));
                let max_hops = job.max_hops;
                // Pakai broadcastId yang sama supaya UI menerima progres,
                // balasan, dan done dari seluruh rantai relay.
                self.start_broadcast_job(
                    bid,
                    String::new(),
                    members,
                    next_texts,
                    true,
                    max_hops,
                    next_hop,
                );
            } else {
                self.emit_ui_event("broadcast_done", &serde_json::json!({
                    "broadcastId": bid,
                    "sent": sent,
                    "skipped": skipped,
                    "failed": failed,
                    "unconfirmed": unconfirmed,
                    "total": total,
                    "relay": job.relay,
                    "hop": job.hop,
                    "maxHops": job.max_hops,
                    "relayNext": false,
                    "stopped": false
                }));
                if job.relay {
                    let detail = if job.hop >= job.max_hops {
                        format!("batas {} putaran tercapai", job.max_hops)
                    } else {
                        self.log_global(
                            "warn",
                            "broadcast",
                            &bid,
                            "",
                            "relay_skip",
                            "relay berhenti: tidak ada balasan dari akun lain untuk diteruskan",
                        );
                        "tidak ada balasan dari akun lain untuk diteruskan".to_string()
                    };
                    self.log_global(
                        "ok",
                        "broadcast",
                        &bid,
                        "",
                        "relay_done",
                        &format!("relay selesai: {detail}"),
                    );
                    self.emit_ui_event("relay_done", &serde_json::json!({
                        "broadcastId": bid,
                        "turn": job.hop,
                        "maxHops": job.max_hops,
                        "stopped": false,
                        "detail": detail
                    }));
                }
            }
            // Status WhatsApp yang belum diketahui diisi setelah antrean selesai
            // (scrape Settings menolak berjalan saat broadcast aktif).
            let unscraped: Vec<String> = self
                .store
                .accounts
                .iter()
                .filter(|a| a.settings_scraped_at == 0)
                .map(|a| a.id.clone())
                .collect();
            for id in unscraped {
                self.trigger_settings_scrape(Some(&id), true);
            }
        }
        if restore_view {
            self.show_current();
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
        let msg = match serde_json::from_str::<serde_json::Value>(body) {
            Ok(v) => v,
            Err(e) => {
                self.log_proxy(&format!("[ipc] pesan tidak valid diabaikan: {e}"));
                return;
            }
        };
        match msg["type"].as_str() {
            Some("ready") => self.push_state(),
            Some("detected") => self.handle_detected(&msg),
            Some("dashboard") => {
                self.show_dashboard = true;
                self.show_group_chat = false;
                self.show_current();
                self.push_state();
                // Segarkan daftar pending tiap dashboard dibuka lagi.
                self.refresh_pending_approvals(None);
            }
            Some("group_chat") => {
                // Tombol sidebar: halaman penuh Grup Chat, bukan kartu di statistik.
                self.show_dashboard = true;
                self.show_group_chat = true;
                self.show_current();
                self.push_state();
            }
            Some("switch") => {
                if let Some(id) = parse_switch_id(&msg) {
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
                self.show_group_chat = false;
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
                        self.pending_approvals.remove(&id);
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
                        self.push_approvals();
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
                    let id = msg["id"].as_str().unwrap_or("").to_string();
                    if self.store.accounts.iter().any(|a| a.id == id) {
                        vec![id]
                    } else {
                        Vec::new()
                    }
                };
                if !ids.is_empty() {
                    self.request_proxy_checks(&ids);
                    self.log_proxy(&format!("Cek proxy {} akun...", ids.len()));
                }
            }
            Some("proxy_result") => {
                let id = msg["id"].as_str().unwrap_or("").to_string();
                let ip = msg["ip"].as_str().unwrap_or("").trim().to_string();
                let ok = msg["ok"].as_bool().unwrap_or(false);
                let via_proxy = self.proxy_active;
                let mut label = id.clone();
                let mut other_ip: Option<String> = None;
                if let Some(acc) = self.store.accounts.iter().find(|a| a.id == id) {
                    label = acc.name.clone();
                }
                if via_proxy {
                    other_ip = self
                        .store
                        .accounts
                        .iter()
                        .find(|a| a.id != id && !a.proxy_ip.is_empty() && a.proxy_checked_at > 0)
                        .map(|a| a.proxy_ip.clone());
                }
                if let Some(acc) = self.store.accounts.iter_mut().find(|a| a.id == id) {
                    acc.proxy_checking = false;
                    acc.proxy_checked_at = now_unix();
                    if ok && !ip.is_empty() {
                        acc.proxy_ip = ip.clone();
                    } else {
                        acc.proxy_ip.clear();
                    }
                } else {
                    return;
                }
                self.log_proxy(&proxy_result_log_line(
                    &label,
                    via_proxy,
                    ok,
                    &ip,
                    other_ip.as_deref(),
                ));
                // Saat semua akun selesai dicek, tulis satu ringkasan agar
                // jelas akun mana yang benar-benar lewat proxy.
                if via_proxy && !self.store.accounts.iter().any(|a| a.proxy_checking) {
                    if let Some(line) =
                        proxy_batch_summary_line(&self.store.accounts, via_proxy)
                    {
                        self.log_proxy(&line);
                    }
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
                self.clear_proxy_results();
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
                        // Muat ulang semua akun agar langsung lewat proxy; halaman
                        // akan otomatis melapor IP keluar untuk log per akun.
                        self.views.clear();
                        self.contexts.clear();
                        for acc in self.store.accounts.iter_mut() {
                            acc.proxy_checking = true;
                        }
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
                        self.clear_proxy_results();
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
                        if self.proxy_active {
                            // Muat ulang webview agar benar-benar lewat tunnel;
                            // halaman otomatis melapor IP keluar per akun.
                            self.views.clear();
                            self.contexts.clear();
                            for acc in self.store.accounts.iter_mut() {
                                acc.proxy_checking = true;
                            }
                            let ids: Vec<String> = self
                                .store
                                .accounts
                                .iter()
                                .map(|a| a.id.clone())
                                .collect();
                            for id in &ids {
                                self.ensure_view(id);
                            }
                            self.show_current();
                        }
                        self.update_message =
                            "Proxy dinyalakan. Semua akun dimuat ulang lewat proxy.".into();
                        self.push_state();
                    }
                } else {
                    self.store.proxy_enabled = false;
                    self.clear_proxy_results();
                    save_store(&self.dir, &self.store);
                    if let Some(mut child) = self.proxy_child.take() {
                        let _ = child.kill();
                    }
                    self.proxy_active = false;
                    self.proxy_status = "Proxy mati (IP langsung).".into();
                    self.log_proxy("Proxy dimatikan manual.");
                    // Muat ulang webview agar kembali memakai koneksi langsung.
                    self.views.clear();
                    self.contexts.clear();
                    let ids: Vec<String> =
                        self.store.accounts.iter().map(|a| a.id.clone()).collect();
                    for id in &ids {
                        self.ensure_view(id);
                    }
                    self.show_current();
                    self.update_message =
                        "Proxy dimatikan. Akun dimuat ulang lewat koneksi langsung.".into();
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
            Some("settings_due") => {
                let id = msg["id"].as_str().unwrap_or("").to_string();
                let due = self.store.accounts.iter().find(|a| a.id == id)
                    .map(settings_scrape_due).unwrap_or(false);
                if due {
                    self.trigger_settings_scrape(Some(&id), false);
                }
            }
            Some("settings_scrape") => self.handle_settings_scrape(&msg),
            Some("settings_error") => self.handle_settings_error(&msg),
            Some("scrape_settings") => {
                let id = msg["accountId"].as_str().or_else(|| msg["id"].as_str())
                    .unwrap_or("").to_string();
                let label = self.store.accounts.iter().find(|a| a.id == id)
                    .map(|a| a.name.clone()).unwrap_or_else(|| id.clone());
                if self.store.accounts.iter().any(|a| a.id == id) {
                    self.ensure_view(&id);
                    self.trigger_settings_scrape(Some(&id), true);
                    self.log_proxy(&format!("[settings] scrape manual diminta: {label}"));
                } else {
                    self.log_proxy(&format!("[settings] scrape manual gagal: akun {id} tidak ditemukan"));
                }
            }
            Some("approval_action") => {
                let (account_id, index, decision) = match parse_approval_action(&msg) {
                    Ok(v) => v,
                    Err(err) => {
                        self.log_proxy(&format!("[approval] ditolak: {err}"));
                        return;
                    }
                };
                let request_id = msg["requestId"].as_str().unwrap_or("").to_string();
                let label = self.store.accounts.iter().find(|a| a.id == account_id)
                    .map(|a| a.name.clone()).unwrap_or_else(|| account_id.clone());
                if !self.store.accounts.iter().any(|a| a.id == account_id) {
                    self.log_proxy(&format!("[approval] gagal: akun {account_id} tidak ditemukan"));
                    self.emit_ui_event("approval_action_result", &serde_json::json!({
                        "accountId": account_id, "requestId": request_id, "index": index,
                        "decision": decision, "status": "blocked",
                        "detail": "Akun tidak ditemukan"
                    }));
                    return;
                }
                self.ensure_view(&account_id);
                let payload = serde_json::json!({
                    "requestId": request_id, "index": index, "decision": decision
                });
                let script = format!(
                    "window.__museApprovalAction && window.__museApprovalAction({});",
                    payload
                );
                if let Some(view) = self.views.get(&account_id) {
                    let _ = view.evaluate_script(&script);
                    self.log_proxy(&format!(
                        "[approval] {label}: {decision} index {index} dikirim"
                    ));
                } else {
                    self.log_proxy(&format!(
                        "[approval] gagal: webview {label} tidak tersedia"
                    ));
                    self.emit_ui_event("approval_action_result", &serde_json::json!({
                        "accountId": account_id, "requestId": request_id, "index": index,
                        "decision": decision, "status": "blocked",
                        "detail": "Webview akun tidak tersedia"
                    }));
                }
            }
            Some("approval_action_result") => {
                let id = msg["id"].as_str().unwrap_or("").to_string();
                let request_id = msg["requestId"].as_str().unwrap_or("").to_string();
                let decision = msg["decision"].as_str().unwrap_or("").to_string();
                let status = msg["status"].as_str().unwrap_or("").chars().take(20).collect::<String>();
                let detail = msg["detail"].as_str().unwrap_or("").chars().take(160).collect::<String>();
                let selector = msg["selector"].as_str().unwrap_or("").chars().take(160).collect::<String>();
                let index = msg["index"].as_u64().unwrap_or(0);
                let now = now_unix();
                let mut label = id.clone();
                let mut changed = false;
                if let Some(acc) = self.store.accounts.iter_mut().find(|a| a.id == id) {
                    label = acc.name.clone();
                    changed = apply_approval_action_result(acc, &decision, &status, &detail, now);
                }
                if changed {
                    save_store(&self.dir, &self.store);
                    self.push_state();
                }
                self.log_proxy(&format!(
                    "[approval] {label}: {} index {} -> {} ({}) [{}]",
                    if decision == "deny" { "tolak" } else { "setujui" },
                    index, status, detail, selector
                ));
                self.emit_ui_event("approval_action_result", &serde_json::json!({
                    "accountId": id, "requestId": request_id, "index": index,
                    "decision": decision, "status": status, "detail": detail
                }));
                self.push_approvals();
            }
            Some("get_pending_approvals") => {
                let req = msg["requestId"].as_str().unwrap_or("").to_string();
                // Jangan kosongkan cache: hasil lama tetap tampil sampai
                // jawaban segar datang dari tiap webview akun.
                self.refresh_pending_approvals(Some(req));
            }
            Some("pending_approvals_result") => {
                let Some(raw_id) = msg["id"].as_str() else { return };
                let id = raw_id.to_string();
                if !self.store.accounts.iter().any(|a| a.id == id) {
                    return;
                }
                let items = parse_pending_items(&msg);
                let count = items.len() as u64;
                let changed_pending = self.pending_approvals.get(&id) != Some(&items);
                if changed_pending {
                    self.pending_approvals.insert(id.clone(), items);
                }
                let mut changed = false;
                if let Some(acc) = self.store.accounts.iter_mut().find(|a| a.id == id) {
                    if acc.approval_pending_count != count {
                        acc.approval_pending_count = count;
                        changed = true;
                    }
                }
                if changed {
                    save_store(&self.dir, &self.store);
                    self.push_state();
                }
                if changed || changed_pending {
                    self.push_approvals();
                }
            }
            Some("broadcast_send") => self.handle_broadcast_send(&msg),
            Some("broadcast_progress") => self.handle_broadcast_progress(&msg),
            Some("broadcast_reply") => self.handle_broadcast_reply(&msg),
            Some("broadcast_log") => self.handle_broadcast_log(&msg),
            Some("relay_stop") => self.stop_relay(),
            Some("get_global_log") => {
                // Dashboard meminta snapshot saat halaman Grup Chat dibuka.
                self.push_global_log_now();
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
                // Tombol refresh kuota = scrape Settings paksa (sesuai aturan hemat).
                self.trigger_settings_scrape(None, true);
                self.push_state();
            }
            Some("reload") => {
                self.show_dashboard = false;
                self.show_group_chat = false;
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
                self.show_group_chat = false;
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

/// Bit `WS_EX_TOPMOST` pada extended window style Windows.
const WS_EX_TOPMOST: isize = 0x0000_0008;

/// Hapus bit topmost dari extended window style (murni, bisa diuji di semua OS).
fn strip_topmost_style(ex_style: isize) -> isize {
    ex_style & !WS_EX_TOPMOST
}

#[cfg(windows)]
mod win_zorder {
    use super::{strip_topmost_style, Window, WS_EX_TOPMOST};
    use tao::platform::windows::WindowExtWindows;

    #[link(name = "user32")]
    extern "system" {
        fn GetWindowLongPtrW(hwnd: *mut std::ffi::c_void, index: i32) -> isize;
        fn SetWindowLongPtrW(hwnd: *mut std::ffi::c_void, index: i32, value: isize) -> isize;
        fn SetWindowPos(
            hwnd: *mut std::ffi::c_void,
            insert_after: *mut std::ffi::c_void,
            x: i32,
            y: i32,
            cx: i32,
            cy: i32,
            flags: u32,
        ) -> i32;
    }

    const GWL_EXSTYLE: i32 = -20;
    const HWND_NOTOPMOST: *mut std::ffi::c_void = -2isize as *mut std::ffi::c_void;
    const SWP_NOSIZE: u32 = 0x0001;
    const SWP_NOMOVE: u32 = 0x0002;
    const SWP_NOACTIVATE: u32 = 0x0010;
    const SWP_NOOWNERZORDER: u32 = 0x0200;

    pub fn is_topmost(window: &Window) -> bool {
        let hwnd = window.hwnd() as *mut std::ffi::c_void;
        unsafe { (GetWindowLongPtrW(hwnd, GWL_EXSTYLE) & WS_EX_TOPMOST) != 0 }
    }

    /// Pastikan jendela utama berada di tumpukan z-order normal Windows, bukan
    /// always-on-top. Mengembalikan true bila sebelumnya topmost terpasang.
    pub fn release_topmost(window: &Window) -> bool {
        let hwnd = window.hwnd() as *mut std::ffi::c_void;
        unsafe {
            let ex = GetWindowLongPtrW(hwnd, GWL_EXSTYLE);
            let was_topmost = (ex & WS_EX_TOPMOST) != 0;
            if was_topmost {
                SetWindowLongPtrW(hwnd, GWL_EXSTYLE, strip_topmost_style(ex));
            }
            // Selalu minta Windows menempatkan jendela di band normal; aman
            // dipanggil walau jendela sudah bukan topmost.
            SetWindowPos(
                hwnd,
                HWND_NOTOPMOST,
                0,
                0,
                0,
                0,
                SWP_NOMOVE | SWP_NOSIZE | SWP_NOACTIVATE | SWP_NOOWNERZORDER,
            );
            was_topmost
        }
    }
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
        append_log_line(&dir, "panic", &format!("{info}"));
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
        .with_min_inner_size(LogicalSize::new(760.0, 480.0))
        .with_always_on_top(false);
    #[cfg(windows)]
    if let Some(icon) = load_window_icon() {
        window_builder = window_builder.with_window_icon(Some(icon));
    }
    let window = match window_builder.build(&event_loop) {
        Ok(w) => w,
        Err(e) => {
            append_log_line(&dir, "window", &format!("gagal membuat window: {e}"));
            eprintln!("gagal membuat window: {e}");
            return;
        }
    };
    #[cfg(windows)]
    {
        if win_zorder::release_topmost(&window) {
            append_log_line(
                &dir,
                "window",
                "window terdeteksi topmost saat start; dikembalikan ke tumpukan normal",
            );
        }
    }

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
        show_group_chat: false,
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
        global_log: GlobalLog::new(GlobalLog::DEFAULT_CAPACITY),
        global_log_dirty: false,
        global_log_flush_scheduled: false,
        global_log_last_push: None,
        scan_tick: 0,
        last_periodic: std::time::Instant::now(),
        active_broadcast: None,
        broadcast_seq: 0,
        broadcast_seen: HashSet::new(),
        broadcast_warm: HashSet::new(),
        pending_approvals: HashMap::new(),
        pending_approvals_request: String::new(),
    };

    event_loop.run(move |event, _, control_flow| {
        let wait = if app.active_broadcast.is_some() {
            std::time::Duration::from_millis(500)
        } else {
            std::time::Duration::from_secs(15)
        };
        *control_flow = ControlFlow::WaitUntil(std::time::Instant::now() + wait);
        match event {
            Event::NewEvents(StartCause::Init) => app.init(),
            Event::NewEvents(StartCause::ResumeTimeReached { .. }) => {
                app.broadcast_tick();
                if app.last_periodic.elapsed() >= std::time::Duration::from_secs(15) {
                    app.last_periodic = std::time::Instant::now();
                    #[cfg(windows)]
                    if win_zorder::is_topmost(&app.window) {
                        win_zorder::release_topmost(&app.window);
                        app.log_proxy(
                            "[window] jendela utama sempat topmost; dikembalikan ke tumpukan normal",
                        );
                    }
                    app.refresh_update();
                    // Webview tersembunyi bisa men-throttle timer JS; dorong scan
                    // identitas/usage dari sisi Rust tiap ~30 detik.
                    app.scan_tick = app.scan_tick.wrapping_add(1);
                    if app.scan_tick % 2 == 0 {
                        app.request_scans();
                    }
                    // Minta snapshot pending berkala; push hanya bila berubah.
                    app.query_pending_approvals();
                    // Cek proxy yang belum terjawab (mis. webview baru selesai load).
                    app.retry_proxy_checks();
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
            Event::UserEvent(UserEvent::FlushGlobalLog) => {
                app.global_log_flush_scheduled = false;
                app.flush_global_log(false);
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
                    for view in app.views.values() {
                        let _ = view.evaluate_script(
                            "window.__museBroadcastCancel && window.__museBroadcastCancel();");
                    }
                    app.active_broadcast = None;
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
        // Password hanya ada di accounts.json lokal; data yang dikirim ke UI
        // (accounts_json) tidak pernah memuat password proxy.
        let raw = std::fs::read_to_string(dir.join("accounts.json")).unwrap();
        assert!(raw.contains("\"proxy_password\": \"pw\""), "password harus tersimpan lokal");
        let public_accounts = serde_json::to_string(&again.accounts).unwrap();
        assert!(!public_accounts.contains("proxy_password"));
        assert!(!public_accounts.contains("pw"));
        let _ = std::fs::remove_dir_all(&dir);
    }
}

#[cfg(test)]
mod settings_and_broadcast_tests {
    use super::*;

    fn strip_html(input: &str) -> String {
        let mut out = String::new();
        let mut in_tag = false;
        let mut tag = String::new();
        for ch in input.chars() {
            if ch == '<' {
                in_tag = true;
                tag.clear();
            } else if ch == '>' {
                in_tag = false;
                let t = tag.trim().trim_start_matches('/').split_whitespace().next().unwrap_or("").to_lowercase();
                if matches!(t.as_str(), "div" | "button" | "p" | "li" | "section" | "h1" | "h2" | "h3" | "h4" | "br" | "tr") {
                    out.push('\n');
                }
            } else if in_tag {
                tag.push(ch);
            } else {
                out.push(ch);
            }
        }
        out.replace("&amp;", "&")
            .replace("&nbsp;", " ")
            .replace("&middot;", "·")
            .replace("&#x27;", "'")
    }

    fn fixture_tab(html: &str, tab: &str) -> String {
        let needle = format!("data-tab=\"{tab}\"");
        let start = html.find(&needle).unwrap_or_else(|| panic!("tab {tab} tidak ada"));
        let rest = &html[start..];
        let end = rest.find("</section>").unwrap_or(rest.len());
        strip_html(&rest[..end])
    }

    const SETTINGS_FIXTURE_HTML: &str = r##"
<section data-tab="general"><div role="dialog">
  <button>General</button><button>Devices</button><button>Connectors</button><button>Wallet</button>
  <button>Secure store</button><button>Messaging channels</button>
  <div>Usage</div><div>Free plan</div><div>Weekly limit resets on Dec 18</div>
  <div><span class="mx-0 outline-none break-words text-subheadline text-text-secondary">15% used</span></div>
  <div>Additional tokens</div><div>Never expires</div>
  <div><span class="mx-0 outline-none break-words text-subheadline text-text-secondary">0% used (28B tokens left)</span></div>
  <button>Upgrade</button>
</div></section>
<section data-tab="devices"><div role="dialog"><div>Phones &amp; computers</div>
  <div>DESKTOP-5H55ENJ</div><div>Active · Windows</div><div>Edge on Windows</div>
  <div>Galaxy Flip 2</div><div>2d ago · Android</div>
  <div>iPhone 13</div><div>4h ago · iOS</div>
</div></section>
<section data-tab="connectors"><div role="dialog">
  <button>Available</button><button>Connected</button><button>Featured</button>
  <div>Gmail</div><div>Google Calendar</div><div>Drive</div><div>Sheets</div>
</div></section>
<section data-tab="wallet"><div role="dialog">
  <div>Payment methods</div><div>Link</div><div>Shop Pay</div>
  <div>Purchase history</div><div>Preapproved purchases</div>
</div></section>
<section data-tab="secure"><div role="dialog">
  <div>Secure store</div><div>Saved passwords</div>
  <div>alex•••@gmail.com</div><div>••••••••</div><div>Add password</div>
</div></section>
<section data-tab="messaging"><div role="dialog">
  <div>Messaging channels</div><div>WhatsApp</div><div>Connected</div>
</div></section>
"##;

    fn extract_between<'a>(src: &'a str, start: &str, end: &str) -> &'a str {
        let a = src.find(start).unwrap_or_else(|| panic!("marker {start} tidak ada")) + start.len();
        let b = src[a..].find(end).unwrap_or_else(|| panic!("marker {end} tidak ada")) + a;
        &src[a..b]
    }

    fn run_node(script: &str) -> String {
        let out = std::process::Command::new("node")
            .arg("-e")
            .arg(script)
            .output()
            .expect("node harus tersedia untuk test parser");
        assert!(out.status.success(), "node gagal: {}", String::from_utf8_lossy(&out.stderr));
        String::from_utf8_lossy(&out.stdout).trim().to_string()
    }

    #[test]
    fn settings_parser_with_real_fixture_html() {
        let parser = extract_between(DETECTION_JS, "// __SETTINGS_PARSER_START__", "// __SETTINGS_PARSER_END__");
        let snap = serde_json::json!({
            "general": fixture_tab(SETTINGS_FIXTURE_HTML, "general"),
            "devices": fixture_tab(SETTINGS_FIXTURE_HTML, "devices"),
            "connectors": fixture_tab(SETTINGS_FIXTURE_HTML, "connectors"),
            "wallet": fixture_tab(SETTINGS_FIXTURE_HTML, "wallet"),
            "secure": fixture_tab(SETTINGS_FIXTURE_HTML, "secure"),
            "messaging": fixture_tab(SETTINGS_FIXTURE_HTML, "messaging"),
        });
        let script = format!(
            "{parser}\nconsole.log(JSON.stringify(parseSettingsSnapshots({})));",
            serde_json::to_string(&snap).unwrap()
        );
        let raw = run_node(&script);
        let v: serde_json::Value = serde_json::from_str(&raw).unwrap();
        assert_eq!(v["plan_name"], "Free plan", "{raw}");
        assert_eq!(v["usage_percent"], 15.0, "{raw}");
        assert!(v["usage_reset_text"].as_str().unwrap().contains("Dec 18"), "{raw}");
        assert_eq!(v["additional_tokens_percent"], 0.0, "{raw}");
        assert_eq!(v["additional_tokens_left_text"], "28B", "{raw}");
        assert_eq!(v["additional_tokens_left_value"], 28_000_000_000i64, "{raw}");
        assert_eq!(v["devices_count"], 3, "{raw}");
        assert_eq!(v["other_devices_text"], "Galaxy Flip 2 · 2d ago, iPhone 13 · 4h ago", "{raw}");
        assert_eq!(v["whatsapp_connected"], true, "{raw}");
        assert_eq!(v["connectors_connected_count"], 4, "{raw}");
        assert_eq!(v["wallet_methods_count"], 2, "{raw}");
        assert_eq!(v["secure_store_count"], 2, "{raw}");
        // Redeem invite code tidak boleh diimplementasikan/dikirim parser.
        assert!(v.get("redeem_invite_available").is_none(), "{raw}");
    }

    #[test]
    fn token_amount_parser_handles_suffixes_and_commas() {
        let parser = extract_between(DETECTION_JS, "// __SETTINGS_PARSER_START__", "// __SETTINGS_PARSER_END__");
        let script = format!(
            "{parser}\nconsole.log(JSON.stringify(['28B','1.2M','950K','12,345','1,2M'].map(parseTokenAmount)));"
        );
        let raw = run_node(&script);
        let v: Vec<i64> = serde_json::from_str(&raw).unwrap();
        assert_eq!(v, vec![28_000_000_000, 1_200_000, 950_000, 12_345, 1_200_000]);
    }

    #[test]
    fn settings_scrape_updates_account_and_serializes_contract() {
        let mut acc = Account::new("acc1".into(), "Akun 1".into(), "#4f7cff".into());
        let scraped_at = now_unix();
        let msg = serde_json::json!({
            "type": "settings_scrape", "id": "acc1",
            "plan_name": "Free plan", "usage_percent": 15.0,
            "usage_reset_text": "Weekly limit resets on Dec 18",
            "additional_tokens_percent": 0.0,
            "additional_tokens_left_text": "28B", "additional_tokens_left_value": 28_000_000_000i64,
            "devices_count": 3, "other_devices_text": "Galaxy Flip 2 · 2d ago",
            "whatsapp_connected": true, "connectors_connected_count": 4,
            "wallet_methods_count": 2, "secure_store_count": 2,
            "scraped_at": scraped_at
        });
        assert!(apply_settings_scrape(&mut acc, &msg));
        assert_eq!(acc.plan_name, "Free plan");
        assert_eq!(acc.usage_percent, 15.0);
        assert_eq!(acc.usage_reset_text, "Weekly limit resets on Dec 18");
        assert_eq!(acc.additional_tokens_percent, 0.0);
        assert_eq!(acc.additional_tokens_left_text, "28B");
        assert_eq!(acc.additional_tokens_left_value, 28_000_000_000);
        assert_eq!(acc.devices_count, 3);
        assert_eq!(acc.other_devices_text, "Galaxy Flip 2 · 2d ago");
        assert!(acc.whatsapp_connected);
        assert_eq!(acc.connectors_connected_count, 4);
        assert_eq!(acc.wallet_methods_count, 2);
        assert_eq!(acc.secure_store_count, 2);
        assert_eq!(acc.settings_scraped_at, scraped_at);
        assert!(!settings_scrape_due(&acc));
        assert!(iso8601_utc(0).starts_with("1970-01-01T00:00:00"));
        assert!(iso8601_utc(1_765_000_000).starts_with("20"));

        // Akun lama tanpa field baru tetap bisa dibaca (serde default).
        let old = serde_json::json!({ "id": "acc1", "name": "Akun 1", "color": "#4f7cff" });
        let legacy: Account = serde_json::from_value(old).unwrap();
        assert_eq!(legacy.usage_percent, -1.0);
        assert_eq!(legacy.additional_tokens_left_value, -1);
        assert_eq!(legacy.settings_scraped_at, 0);
        assert!(!legacy.whatsapp_connected);
    }

    #[test]
    fn broadcast_js_sets_value_clicks_send_once_and_reports_reply() {
        let broadcast = extract_between(DETECTION_JS, "// __BROADCAST_START__", "// __BROADCAST_END__");
        let harness = r#"
const ipc = [];
global.window = global;
global.location = { hostname: 'muse.ai', pathname: '/' };
class FakeTA {
  constructor() { this._v = ''; this.events = []; }
  focus() {}
  dispatchEvent(e) { this.events.push(e.type); }
  getAttribute(k) { return k === 'aria-label' ? 'Message' : null; }
}
Object.defineProperty(FakeTA.prototype, 'value', { get() { return this._v; }, set(v) { this._v = v; } });
global.HTMLTextAreaElement = FakeTA;
global.InputEvent = class { constructor(type, opts) { this.type = type; Object.assign(this, opts); } };
const ta = new FakeTA();
let sendClicks = 0;
const sendBtn = {
  disabled: false, isConnected: true,
  getAttribute(k) { return k === 'aria-label' ? 'Send' : null; },
  getBoundingClientRect() { return { width: 40, height: 30 }; },
  click() { sendClicks++; setTimeout(() => { msgs.push({ id: 'm-user-1', role: 'user', turn: 't-new' }); }, 20); setTimeout(() => { msgs.push({ id: 'm-assist-1', role: 'assistant', turn: 't-new', text: 'Halo dari Muse' }); }, 200); }
};
let msgs = [{ id: 'm-old', role: 'user', turn: 't-old' }];
const msgEl = (m) => ({ innerText: m.text || '', textContent: m.text || '', getAttribute(k) { if (k === 'data-message-id') return m.id; if (k === 'data-message-role') return m.role; if (k === 'data-message-turn-id') return m.turn; return null; } });
global.document = {
  querySelector(sel) { if (sel.indexOf('textarea') === 0) return ta; return null; },
  querySelectorAll(sel) {
    if (sel.indexOf('button') === 0) return [sendBtn];
    if (sel.indexOf('[data-message-item="true"][data-message-role="user"]') === 0) return msgs.filter(m => m.role === 'user').map(msgEl);
    if (sel.indexOf('[data-message-item="true"][data-message-role="assistant"]') === 0) return msgs.filter(m => m.role === 'assistant').map(msgEl);
    if (sel === '[data-message-item="true"]') return msgs.map(msgEl);
    return [];
  }
};
function aaIsLogin() { return false; }
function aaClick(el) { el.click(); }
function settingsSleep(ms) { return new Promise(r => setTimeout(r, ms)); }
window.ipc = { postMessage(s) { ipc.push(JSON.parse(s)); } };
"#;
        let script = format!(
            "{harness}\n{broadcast}\n(async () => {{\n await window.__museBroadcastAccount('bc1','acc1','Halo Muse');\n await window.__museBroadcastAccount('bc1','acc1','Halo Muse');\n await settingsSleep(300);\n console.log(JSON.stringify({{ ta: ta._v, events: ta.events, clicks: sendClicks, ipc }}));\n}})();"
        );
        let raw = run_node(&script);
        let v: serde_json::Value = serde_json::from_str(raw.lines().last().unwrap()).unwrap();
        assert_eq!(v["ta"], "Halo Muse");
        assert_eq!(v["clicks"], 1);
        let events: Vec<String> = serde_json::from_value(v["events"].clone()).unwrap();
        assert!(events.contains(&"input".to_string()));
        assert!(events.contains(&"change".to_string()));
        let ipc = v["ipc"].as_array().unwrap();
        let sent: Vec<_> = ipc.iter().filter(|m| m["type"] == "broadcast_progress" && m["status"] == "sent").collect();
        assert_eq!(sent.len(), 1, "{raw}");
        let replies: Vec<_> = ipc.iter().filter(|m| m["type"] == "broadcast_reply").collect();
        assert_eq!(replies.len(), 1, "{raw}");
        assert_eq!(replies[0]["messageIds"][0], "m-assist-1");
        assert_eq!(replies[0]["text"], "Halo dari Muse");
        assert_eq!(
            parse_broadcast_reply_text(&serde_json::json!({"text": "x".repeat(5000)})).chars().count(),
            4000
        );
    }

    #[test]
    fn broadcast_js_reports_failed_when_muse_says_delivery_not_confirmed() {
        let broadcast = extract_between(DETECTION_JS, "// __BROADCAST_START__", "// __BROADCAST_END__");
        let harness = r#"
const ipc = [];
global.window = global;
global.location = { hostname: 'muse.ai', pathname: '/' };
class FakeTA {
  constructor() { this._v = ''; }
  focus() {}
  dispatchEvent() {}
  getAttribute(k) { return k === 'aria-label' ? 'Message' : null; }
}
Object.defineProperty(FakeTA.prototype, 'value', { get() { return this._v; }, set(v) { this._v = v; } });
global.HTMLTextAreaElement = FakeTA;
global.InputEvent = class { constructor(type, opts) { this.type = type; Object.assign(this, opts); } };
const ta = new FakeTA();
let sendClicks = 0;
const sendBtn = {
  disabled: false, isConnected: true,
  getAttribute(k) { return k === 'aria-label' ? 'Send' : null; },
  getBoundingClientRect() { return { width: 40, height: 30 }; },
  click() {
    sendClicks++;
    setTimeout(() => { msgs.push({ id: 'm-user-9', role: 'user', turn: 't-new', text: 'Halo Muse', status: 'Delivery not confirmed' }); }, 20);
  }
};
let msgs = [{ id: 'm-old', role: 'user', turn: 't-old', text: 'lama' }];
const msgEl = (m) => ({
  innerText: m.text || '', textContent: m.text || '',
  nextElementSibling: m.status ? { innerText: m.status, textContent: m.status } : null,
  getAttribute(k) { if (k === 'data-message-id') return m.id; if (k === 'data-message-role') return m.role; if (k === 'data-message-turn-id') return m.turn; return null; }
});
global.document = {
  querySelector(sel) { return sel.indexOf('textarea') === 0 ? ta : null; },
  querySelectorAll(sel) {
    if (sel.indexOf('button') === 0) return [sendBtn];
    if (sel.indexOf('[data-message-item="true"][data-message-role="user"]') === 0) return msgs.filter(m => m.role === 'user').map(msgEl);
    if (sel.indexOf('[data-message-item="true"][data-message-role="assistant"]') === 0) return [];
    if (sel === '[data-message-item="true"]') return msgs.map(msgEl);
    return [];
  }
};
function aaIsLogin() { return false; }
function aaClick(el) { el.click(); }
function settingsSleep(ms) { return new Promise(r => setTimeout(r, ms)); }
window.ipc = { postMessage(s) { ipc.push(JSON.parse(s)); } };
"#;
        let script = format!(
            "{harness}\n{broadcast}\n(async () => {{\n await window.__museBroadcastAccount('bc9','acc1','Halo Muse');\n await settingsSleep(50);\n console.log(JSON.stringify({{ clicks: sendClicks, ipc }}));\n}})();"
        );
        let raw = run_node(&script);
        let v: serde_json::Value = serde_json::from_str(raw.lines().last().unwrap()).unwrap();
        assert_eq!(v["clicks"], 1, "{raw}");
        let ipc = v["ipc"].as_array().unwrap();
        assert!(
            ipc.iter().all(|m| m["status"] != "sent"),
            "status sent tidak boleh dikirim saat Delivery not confirmed: {raw}"
        );
        let unconfirmed: Vec<_> = ipc
            .iter()
            .filter(|m| m["type"] == "broadcast_progress" && m["status"] == "unconfirmed")
            .collect();
        assert_eq!(unconfirmed.len(), 1, "{raw}");
        assert!(
            unconfirmed[0]["detail"].as_str().unwrap().contains("Delivery not confirmed"),
            "{raw}"
        );
        assert_eq!(
            ipc.iter().filter(|m| m["type"] == "broadcast_reply").count(),
            0,
            "{raw}"
        );
    }

    #[test]
    fn check_proxy_reports_one_result_per_run_and_handles_failure() {
        let block = extract_between(DETECTION_JS, "window.__checkProxy = function", "var lastSent");
        let script = format!(
            "global.window = global;\nglobal.ACCOUNT_ID = 'acc1';\nconst ipc = [];\nvar proxyCheckBusy = false;\nwindow.ipc = {{ postMessage(s) {{ ipc.push(JSON.parse(s)); }} }};\nwindow.__checkProxy = function{block}\n(async () => {{\n  global.fetch = () => Promise.resolve({{ json: () => Promise.resolve({{ ip: '203.0.113.7' }}) }});\n  window.__checkProxy(); window.__checkProxy();\n  await new Promise(r => setTimeout(r, 30));\n  const okRun = ipc.slice();\n  global.fetch = () => Promise.reject(new Error('offline'));\n  window.__checkProxy();\n  await new Promise(r => setTimeout(r, 30));\n  console.log(JSON.stringify({{ okRun, all: ipc }}));\n}})();"
        );
        let raw = run_node(&script);
        let v: serde_json::Value = serde_json::from_str(raw.lines().last().unwrap()).unwrap();
        assert_eq!(v["okRun"].as_array().unwrap().len(), 1, "{raw}");
        assert_eq!(v["okRun"][0]["type"], "proxy_result", "{raw}");
        assert_eq!(v["okRun"][0]["id"], "acc1", "{raw}");
        assert_eq!(v["okRun"][0]["ip"], "203.0.113.7", "{raw}");
        assert_eq!(v["okRun"][0]["ok"], true, "{raw}");
        let all = v["all"].as_array().unwrap();
        assert_eq!(all.len(), 2, "{raw}");
        assert_eq!(all[1]["ok"], false, "{raw}");
        assert_eq!(all[1]["ip"], "", "{raw}");
    }

    #[test]
    fn proxy_batch_summary_lists_connected_different_and_failed_accounts() {
        let mut a1 = Account::new("acc1".into(), "Akun 1".into(), "#4f7cff".into());
        a1.proxy_ip = "203.0.113.7".into();
        a1.proxy_checked_at = 10;
        let mut a2 = Account::new("acc2".into(), "Akun 2".into(), "#22aa88".into());
        a2.proxy_ip = "203.0.113.7".into();
        a2.proxy_checked_at = 11;
        let mut a3 = Account::new("acc3".into(), "Akun 3".into(), "#aa6622".into());
        a3.proxy_ip = "198.51.100.9".into();
        a3.proxy_checked_at = 12;
        let mut a4 = Account::new("acc4".into(), "Akun 4".into(), "#777777".into());
        a4.proxy_checked_at = 13;
        let accounts = vec![a1, a2, a3, a4];
        let line = proxy_batch_summary_line(&accounts, true).unwrap();
        assert!(line.contains("2/4 akun terhubung via proxy"), "{line}");
        assert!(line.contains("203.0.113.7"), "{line}");
        assert!(line.contains("Akun 3 (198.51.100.9)"), "{line}");
        assert!(line.contains("gagal: Akun 4"), "{line}");
        assert!(proxy_batch_summary_line(&accounts, false).is_none());
    }

    #[test]
    fn proxy_result_log_distinguishes_proxied_and_direct_accounts() {
        let via = proxy_result_log_line("Akun 1", true, true, "203.0.113.7", None);
        assert!(via.contains("terhubung via proxy"), "{via}");
        assert!(via.contains("203.0.113.7"), "{via}");
        let mismatch = proxy_result_log_line("Akun 2", true, true, "198.51.100.9", Some("203.0.113.7"));
        assert!(mismatch.contains("BEDA"), "{mismatch}");
        let fail = proxy_result_log_line("Akun 1", true, false, "", None);
        assert!(fail.contains("GAGAL lewat proxy"), "{fail}");
        let direct = proxy_result_log_line("Akun 1", false, true, "198.51.100.9", None);
        assert!(direct.contains("proxy nonaktif"), "{direct}");
        assert!(direct.contains("langsung"), "{direct}");
    }

    #[test]
    fn approval_action_parse_and_state_transitions() {
        let ok = parse_approval_action(&serde_json::json!({
            "type": "approval_action", "accountId": "acc1", "index": 1, "decision": "approve"
        }))
        .unwrap();
        assert_eq!(ok, ("acc1".to_string(), 1, "approve"));
        let deny = parse_approval_action(&serde_json::json!({
            "accountId": "acc2", "index": 0, "decision": "deny"
        }))
        .unwrap();
        assert_eq!(deny, ("acc2".to_string(), 0, "deny"));
        assert!(parse_approval_action(&serde_json::json!({
            "accountId": "", "index": 0, "decision": "approve"
        }))
        .is_err());
        assert!(parse_approval_action(&serde_json::json!({
            "accountId": "acc1", "index": 0, "decision": "delete"
        }))
        .is_err());
        assert!(parse_approval_action(&serde_json::json!({
            "accountId": "acc1", "index": 99, "decision": "approve"
        }))
        .is_err());
        assert!(parse_approval_action(&serde_json::json!({
            "accountId": "acc1", "decision": "approve"
        }))
        .is_err());

        let mut acc = Account::new("acc1".into(), "Akun 1".into(), "#4f7cff".into());
        acc.approval_status = "pending".into();
        acc.approval_pending_count = 2;
        assert!(apply_approval_action_result(&mut acc, "approve", "ok", "Allow", 1_700_000_000));
        assert_eq!(acc.approval_status, "acted");
        assert_eq!(acc.approval_last_action, "Setujui manual");
        assert_eq!(acc.approval_last_at, 1_700_000_000);
        assert!(apply_approval_action_result(&mut acc, "deny", "ok", "Deny", 1_700_000_010));
        assert_eq!(acc.approval_status, "blocked");
        assert_eq!(acc.approval_last_action, "Tolak manual");
        assert!(apply_approval_action_result(
            &mut acc, "deny", "blocked", "Tombol tolak tidak ditemukan", 1_700_000_020
        ));
        assert_eq!(acc.approval_status, "blocked");
        assert_eq!(acc.approval_last_action, "Gagal: Tombol tolak tidak ditemukan");
    }

    #[test]
    fn approvals_payload_keeps_contract_and_known_accounts_only() {
        let a1 = Account::new("acc1".into(), "Akun 1".into(), "#4f7cff".into());
        let a2 = Account::new("acc2".into(), "Akun 2".into(), "#22aa88".into());
        let accounts = vec![a1, a2];
        let mut pending: HashMap<String, Vec<serde_json::Value>> = HashMap::new();
        pending.insert(
            "acc1".into(),
            vec![
                serde_json::json!({"title":"Instagram post","summary":"Needs approval"}),
                serde_json::json!({"title":"Gmail draft","summary":"Needs approval"}),
            ],
        );
        pending.insert("ghost".into(), vec![serde_json::json!({"title":"X","summary":"Y"})]);
        let payload = approvals_payload(&accounts, &pending);
        assert_eq!(payload.len(), 2);
        assert_eq!(payload[0]["accountId"], "acc1");
        assert_eq!(payload[0]["count"], 2);
        assert_eq!(payload[0]["items"].as_array().unwrap().len(), 2);
        assert_eq!(payload[0]["items"][0]["title"], "Instagram post");
        assert_eq!(payload[1]["accountId"], "acc2");
        assert_eq!(payload[1]["count"], 0);
        assert_eq!(payload[1]["items"].as_array().unwrap().len(), 0);
        // Field kontrak tidak berubah.
        for p in &payload {
            let obj = p.as_object().unwrap();
            let mut keys: Vec<&str> = obj.keys().map(|k| k.as_str()).collect();
            keys.sort();
            assert_eq!(keys, vec!["accountId", "count", "items"]);
        }
    }

    #[test]
    fn pending_items_parser_caps_and_switch_id_contract() {
        let raw: Vec<serde_json::Value> = (0..25)
            .map(|_| serde_json::json!({
                "title": format!("T{}", "x".repeat(120)),
                "summary": format!("S{}", "y".repeat(300))
            }))
            .collect();
        let items = parse_pending_items(&serde_json::json!({ "items": raw }));
        assert_eq!(items.len(), 20);
        assert_eq!(items[0]["title"].as_str().unwrap().chars().count(), 100);
        assert_eq!(items[0]["summary"].as_str().unwrap().chars().count(), 240);

        assert_eq!(
            parse_switch_id(&serde_json::json!({"type":"switch","id":"acc2"})),
            Some("acc2".into())
        );
        assert_eq!(
            parse_switch_id(&serde_json::json!({"type":"switch","accountId":"acc3"})),
            Some("acc3".into())
        );
        assert_eq!(parse_switch_id(&serde_json::json!({"type":"switch","id":"  "})), None);
        assert_eq!(parse_switch_id(&serde_json::json!({"type":"switch"})), None);
    }

    const APPROVAL_HARNESS: &str = r#"
const ipc = [];
global.window = global;
global.location = { hostname: 'muse.ai', pathname: '/' };
global.ACCOUNT_ID = 'acc1';
global.Event = class { constructor(t) { this.type = t; } };
global.MouseEvent = class { constructor(t) { this.type = t; } };
global.PointerEvent = class { constructor(t) { this.type = t; } };
const stats = { card1Allow: 0, card1Deny: 0, card2Allow: 0, card2Deny: 0, share: 0 };
function makeBtn(label, id, onClick) {
  return {
    tagName: 'BUTTON', isConnected: true, disabled: false, offsetParent: {},
    innerText: label, textContent: label, className: id, id: id,
    getAttribute(k) {
      if (k === 'aria-label') return label;
      if (k === 'data-testid') return id;
      return null;
    },
    matches() { return false; },
    getBoundingClientRect() { return { width: 60, height: 30 }; },
    dispatchEvent() { return true; },
    click() { if (onClick) onClick(); }
  };
}
function makeCard(text, buttons) {
  const card = {
    tagName: 'DIV', isConnected: true, _text: text, _buttons: buttons,
    get innerText() { return card._text; },
    getBoundingClientRect() { return { width: 320, height: 140 }; },
    querySelectorAll(sel) { return sel.indexOf('button') === 0 ? card._buttons : []; },
    querySelector() { return null; },
    closest(sel) { return sel.indexOf('approval') >= 0 ? card : null; },
    contains(el) { return el === card || card._buttons.indexOf(el) >= 0; }
  };
  buttons.forEach(b => { b.closest = (sel) => sel.indexOf('approval') >= 0 ? card : null; });
  return card;
}
const card1Allow = makeBtn('Allow', 'card1-allow-btn', () => { stats.card1Allow++; card1._text = 'Instagram post\nAllowed'; });
const card1Deny = makeBtn('Deny', 'card1-deny-btn', () => { stats.card1Deny++; card1._text = 'Instagram post\nDenied'; });
const card1 = makeCard('Instagram post\nNeeds approval', [card1Allow, card1Deny]);
const card2Allow = makeBtn('Allow', 'card2-allow-btn', () => { stats.card2Allow++; card2._text = 'Threads post\nAllowed'; });
const card2Deny = makeBtn('Deny', 'card2-deny-btn', () => { stats.card2Deny++; card2._text = 'Threads post\nDenied'; });
const card2 = makeCard('Threads post\nNeeds approval', [card2Allow, card2Deny]);
const shareBtn = makeBtn('Share', 'outside-share-btn', () => { stats.share++; });
global.document = {
  body: { innerText: 'Feed' },
  querySelector() { return null; },
  contains() { return true; },
  querySelectorAll(sel) {
    if (sel.indexOf('[data-testid*="approval"') === 0) return [card1, card2];
    if (sel.indexOf('button') === 0) return [shareBtn];
    if (sel.indexOf('[role="menuitem"]') === 0) return [];
    return [];
  }
};
window.ipc = { postMessage(s) { ipc.push(JSON.parse(s)); } };
"#;

    #[test]
    fn approval_action_js_clicks_only_target_card_and_honors_deny() {
        let block = extract_between(DETECTION_JS, "// __AA_SCOPE_START__", "// __APPROVAL_CENTER_END__");
        let script = format!(
            "{APPROVAL_HARNESS}\n{block}\n(async () => {{\n window.__museApprovalAction({{ requestId: 'r1', index: 1, decision: 'approve' }});\n const afterFirst = JSON.parse(JSON.stringify(stats));\n const ipcFirst = ipc.slice();\n await new Promise(r => setTimeout(r, 850));\n window.__museApprovalAction({{ requestId: 'r2', index: 0, decision: 'deny' }});\n await new Promise(r => setTimeout(r, 850));\n console.log(JSON.stringify({{ afterFirst, ipcFirst, stats, ipc }}));\n}})();"
        );
        let raw = run_node(&script);
        let v: serde_json::Value = serde_json::from_str(raw.lines().last().unwrap()).unwrap();

        // approve index 1 hanya menyentuh kartu ke-2; tombol Share di luar kartu tidak disentuh.
        assert_eq!(v["afterFirst"]["card2Allow"], 1, "{raw}");
        assert_eq!(v["afterFirst"]["card2Deny"], 0, "{raw}");
        assert_eq!(v["afterFirst"]["card1Allow"], 0, "{raw}");
        assert_eq!(v["afterFirst"]["card1Deny"], 0, "{raw}");
        assert_eq!(v["afterFirst"]["share"], 0, "{raw}");

        let ipc_first = v["ipcFirst"].as_array().unwrap();
        let res1: Vec<_> = ipc_first.iter().filter(|m| m["type"] == "approval_action_result").collect();
        assert_eq!(res1.len(), 1, "{raw}");
        assert_eq!(res1[0]["status"], "ok", "{raw}");
        assert_eq!(res1[0]["decision"], "approve", "{raw}");
        assert_eq!(res1[0]["index"], 1, "{raw}");
        assert!(res1[0]["selector"].as_str().unwrap().contains("card2-allow-btn"), "{raw}");

        // deny index 0 setelah kartu ke-2 selesai menekan tombol Tolak kartu ke-1.
        assert_eq!(v["stats"]["card1Deny"], 1, "{raw}");
        assert_eq!(v["stats"]["card1Allow"], 0, "{raw}");
        assert_eq!(v["stats"]["card2Deny"], 0, "{raw}");
        assert_eq!(v["stats"]["share"], 0, "{raw}");

        let ipc = v["ipc"].as_array().unwrap();
        let results: Vec<_> = ipc.iter().filter(|m| m["type"] == "approval_action_result").collect();
        assert_eq!(results.len(), 2, "{raw}");
        let res2 = results.iter().find(|m| m["requestId"] == "r2").unwrap();
        assert_eq!(res2["status"], "ok", "{raw}");
        assert_eq!(res2["decision"], "deny", "{raw}");
        assert_eq!(res2["index"], 0, "{raw}");
        assert!(res2["selector"].as_str().unwrap().contains("card1-deny-btn"), "{raw}");

        let pending: Vec<_> = ipc.iter().filter(|m| m["type"] == "pending_approvals_result").collect();
        let p1 = pending.iter().find(|m| m["requestId"] == "r1").unwrap();
        assert_eq!(p1["items"].as_array().unwrap().len(), 1, "{raw}");
        let p2 = pending.iter().find(|m| m["requestId"] == "r2").unwrap();
        assert_eq!(p2["items"].as_array().unwrap().len(), 0, "{raw}");
    }

    #[test]
    fn approval_action_js_blocks_missing_deny_and_detached_button() {
        let block = extract_between(DETECTION_JS, "// __AA_SCOPE_START__", "// __APPROVAL_CENTER_END__");
        let harness = r#"
const ipc = [];
global.window = global;
global.location = { hostname: 'muse.ai', pathname: '/' };
global.ACCOUNT_ID = 'acc1';
global.Event = class { constructor(t) { this.type = t; } };
global.MouseEvent = class { constructor(t) { this.type = t; } };
global.PointerEvent = class { constructor(t) { this.type = t; } };
const clicks = { aAllow: 0, bAllow: 0, bDeny: 0 };
function makeBtn(label, id, onClick) {
  return {
    tagName: 'BUTTON', isConnected: true, disabled: false, offsetParent: {},
    innerText: label, textContent: label, className: id, id: id,
    getAttribute(k) { return k === 'aria-label' ? label : (k === 'data-testid' ? id : null); },
    matches() { return false; },
    getBoundingClientRect() { return { width: 60, height: 30 }; },
    dispatchEvent() { return true; },
    click() { if (onClick) onClick(); }
  };
}
function makeCard(text, buttons) {
  const card = {
    tagName: 'DIV', isConnected: true, _text: text, _buttons: buttons,
    get innerText() { return card._text; },
    getBoundingClientRect() { return { width: 320, height: 140 }; },
    querySelectorAll(sel) { return sel.indexOf('button') === 0 ? card._buttons : []; },
    querySelector() { return null; },
    closest(sel) { return sel.indexOf('approval') >= 0 ? card : null; },
    contains(el) { return el === card || card._buttons.indexOf(el) >= 0; }
  };
  buttons.forEach(b => { b.closest = (sel) => sel.indexOf('approval') >= 0 ? card : null; });
  return card;
}
const aAllow = makeBtn('Allow', 'a-allow-btn', () => { clicks.aAllow++; });
const cardA = makeCard('Gmail draft\nNeeds approval', [aAllow]);
const bAllow = makeBtn('Allow', 'b-allow-btn', () => { clicks.bAllow++; });
const bDeny = makeBtn('Deny', 'b-deny-btn', () => { clicks.bDeny++; });
const cardB = makeCard('Threads post\nNeeds approval', [bAllow, bDeny]);
global.document = {
  body: { innerText: 'Feed' },
  querySelector() { return null; },
  contains(el) { return el !== bDeny; },
  querySelectorAll(sel) {
    if (sel.indexOf('[data-testid*="approval"') === 0) return [cardA, cardB];
    if (sel.indexOf('[role="menuitem"]') === 0) return [];
    return [];
  }
};
window.ipc = { postMessage(s) { ipc.push(JSON.parse(s)); } };
"#;
        let script = format!(
            "{harness}\n{block}\nwindow.__museApprovalAction({{ requestId: 'm1', index: 0, decision: 'deny' }});\nwindow.__museApprovalAction({{ requestId: 'm2', index: 1, decision: 'deny' }});\nsetTimeout(() => console.log(JSON.stringify({{ clicks, ipc }})), 50);"
        );
        let raw = run_node(&script);
        let v: serde_json::Value = serde_json::from_str(raw.lines().last().unwrap()).unwrap();
        assert_eq!(v["clicks"]["aAllow"], 0, "{raw}");
        assert_eq!(v["clicks"]["bAllow"], 0, "{raw}");
        assert_eq!(v["clicks"]["bDeny"], 0, "{raw}");
        let ipc = v["ipc"].as_array().unwrap();
        let results: Vec<_> = ipc.iter().filter(|m| m["type"] == "approval_action_result").collect();
        assert_eq!(results.len(), 2, "{raw}");
        let r1 = results.iter().find(|m| m["requestId"] == "m1").unwrap();
        assert_eq!(r1["status"], "blocked", "{raw}");
        assert!(r1["detail"].as_str().unwrap().contains("Tombol tolak"), "{raw}");
        let r2 = results.iter().find(|m| m["requestId"] == "m2").unwrap();
        assert_eq!(r2["status"], "blocked", "{raw}");
        assert!(r2["detail"].as_str().unwrap().contains("tidak lagi terpasang"), "{raw}");
    }

    #[test]
    fn pending_approvals_js_pushes_on_change_and_answers_requests() {
        let block = extract_between(DETECTION_JS, "// __AA_SCOPE_START__", "// __APPROVAL_CENTER_END__");
        let script = format!(
            "{APPROVAL_HARNESS}\n{block}\n(() => {{\n window.__musePendingApprovals('rq1');\n aaPushPendingApprovals();\n aaPushPendingApprovals();\n card1._text = 'Instagram post\\nAllowed';\n aaPushPendingApprovals();\n aaPushPendingApprovals();\n const res = ipc.filter(m => m.type === 'pending_approvals_result');\n console.log(JSON.stringify(res));\n}})();"
        );
        let raw = run_node(&script);
        let res: Vec<serde_json::Value> = serde_json::from_str(raw.lines().last().unwrap()).unwrap();
        // 1 jawaban permintaan eksplisit + 2 push perubahan (awal 2 item, lalu 1 item).
        assert_eq!(res.len(), 3, "{raw}");
        assert_eq!(res[0]["requestId"], "rq1", "{raw}");
        assert_eq!(res[0]["id"], "acc1", "{raw}");
        assert_eq!(res[0]["items"].as_array().unwrap().len(), 2, "{raw}");
        assert_eq!(res[1]["requestId"], "", "{raw}");
        assert_eq!(res[1]["items"].as_array().unwrap().len(), 2, "{raw}");
        assert_eq!(res[2]["items"].as_array().unwrap().len(), 1, "{raw}");
        assert_eq!(res[2]["items"][0]["title"], "Threads post", "{raw}");
    }

    #[test]
    fn ui_event_names_map_to_dashboard_handlers() {
        assert_eq!(ui_event_handler_name("approval_action_result"), "onApprovalActionResult");
        assert_eq!(ui_event_handler_name("broadcast_progress"), "onBroadcastProgress");
        assert_eq!(ui_event_handler_name("broadcast_reply"), "onBroadcastReply");
        assert_eq!(ui_event_handler_name("broadcast_done"), "onBroadcastDone");
        let script = ui_event_script("broadcast_done", &serde_json::json!({"broadcastId":"b1"}));
        assert!(script.contains("window.onBroadcastDone(p)"), "{script}");
        assert!(!script.contains("window.broadcast_done"), "{script}");
    }

    #[test]
    fn dashboard_handles_approval_result_and_broadcast_done() {
        let html = include_str!("dashboard.html");
        let dashboard_js = extract_between(html, "<script>", "</script>");
        let dashboard_json = serde_json::to_string(dashboard_js).unwrap();
        let approval_evt = ui_event_script(
            "approval_action_result",
            &serde_json::json!({
                "type": "approval_action_result",
                "accountId": "acc1", "index": 0, "decision": "approve",
                "requestId": "ap-1700000000000-123456", "status": "ok"
            }),
        );
        let progress_evt = ui_event_script(
            "broadcast_progress",
            &serde_json::json!({
                "broadcastId": "b1", "accountId": "acc1", "status": "sent", "detail": "ok"
            }),
        );
        let reply_evt = ui_event_script(
            "broadcast_reply",
            &serde_json::json!({
                "broadcastId": "b1", "accountId": "acc1", "messageIds": ["m1"]
            }),
        );
        let done_evt = ui_event_script(
            "broadcast_done",
            &serde_json::json!({
                "broadcastId": "b1", "sent": 1, "skipped": 0, "failed": 1, "total": 2,
                "status": "failed", "detail": "Masih ada broadcast lain yang berjalan"
            }),
        );
        let harness = r#"
const ipc = [];
class El {
  constructor(id) {
    this.id = id || ''; this.attrs = {}; this.children = []; this.style = {};
    this.className = ''; this.textContent = ''; this.innerHTML = ''; this.value = '';
    this.checked = false; this.disabled = false; this.isConnected = true;
    this.parentNode = null; this.onclick = null; this.onchange = null;
    this.classList = { toggle() {}, add() {}, remove() {}, contains() { return false; } };
  }
  getAttribute(k) { return Object.prototype.hasOwnProperty.call(this.attrs, k) ? this.attrs[k] : null; }
  setAttribute(k, v) { this.attrs[k] = String(v); }
  removeAttribute(k) { delete this.attrs[k]; }
  addEventListener() {}
  appendChild(c) { this.children.push(c); if (c) c.parentNode = this; return c; }
  querySelector() { return null; }
  querySelectorAll() { return []; }
  closest() { return null; }
  focus() {}
}
const els = {};
global.window = global;
window.addEventListener = function () {};
window.removeEventListener = function () {};
global.CustomEvent = class { constructor(type, opts) { this.type = type; this.detail = opts && opts.detail; } };
global.document = {
  body: new El('body'),
  getElementById(id) { if (!els[id]) els[id] = new El(id); return els[id]; },
  createElement() { return new El(); },
  querySelector() { return null; },
  querySelectorAll() { return []; },
  contains() { return true; },
  addEventListener() {}
};
window.ipc = { postMessage(s) { ipc.push(JSON.parse(s)); } };
Date.now = () => 1700000000000;
Math.random = () => 0.123456;
"#;
        let script = format!(
            "{harness}\neval({dashboard_json});\n\
window.__lastState = {{ accounts: [{{ id: 'acc1', name: 'Akun Satu', approval_status: 'pending' }}] }};\n\
window.onPendingApprovals([{{ accountId: 'acc1', items: [{{ title: 'Postingan' }}] }}]);\n\
function mkBtn(action, label) {{\n\
  const b = new El(); b.attrs['data-ap-action'] = action; b.attrs['data-ap-account'] = 'acc1'; b.attrs['data-ap-index'] = '0';\n\
  b.textContent = label; b.closest = (sel) => sel === '[data-ap-action]' ? b : null; return b;\n\
}}\n\
const approveBtn = mkBtn('approve', 'Setujui');\n\
const denyBtn = mkBtn('deny', 'Tolak');\n\
const parent = {{ querySelectorAll() {{ return [approveBtn, denyBtn]; }} }};\n\
approveBtn.parentNode = parent; denyBtn.parentNode = parent;\n\
const apListEl = document.getElementById('approvalCenterList');\n\
apListEl.onclick({{ target: approveBtn }});\n\
const afterClick = {{ msg: JSON.stringify(ipc), btnText: approveBtn.textContent, btnDisabled: approveBtn.disabled }};\n\
{approval_evt}\n\
const afterApproval = {{\n\
  badgeStatus: window.__lastState.accounts[0].approval_status,\n\
  btnText: approveBtn.textContent, btnDisabled: approveBtn.disabled,\n\
  msg: document.getElementById('approvalCenterMsg').textContent,\n\
  pending: Object.keys(window.__apPending || {{}}).length\n\
}};\n\
window.__bcast = {{ activeId: 'b1', lastDoneId: null, targetIds: ['acc1', 'acc2'], progress: {{}}, replies: [], sending: true, sel: {{}}, timer: null }};\n\
{progress_evt}\n\
{reply_evt}\n\
const midBroadcast = {{ prog: window.__bcast.progress, replies: window.__bcast.replies, sending: window.__bcast.sending }};\n\
{done_evt}\n\
const afterBroadcast = {{\n\
  sending: window.__bcast.sending, activeId: window.__bcast.activeId,\n\
  prog: window.__bcast.progress, replies: window.__bcast.replies,\n\
  msg: document.getElementById('broadcastMsg').textContent\n\
}};\n\
setTimeout(() => console.log(JSON.stringify({{ afterClick, afterApproval, midBroadcast, afterBroadcast, ipc }})), 50);"
        );
        let raw = run_node(&script);
        let v: serde_json::Value = serde_json::from_str(raw.lines().last().unwrap()).unwrap();

        // Klik tombol approval mengirim request dan mengunci tombol.
        let after_click = &v["afterClick"];
        let click_ipc: Vec<serde_json::Value> = serde_json::from_str(after_click["msg"].as_str().unwrap()).unwrap();
        let sent_action = click_ipc.iter().find(|m| m["type"] == "approval_action").expect("approval_action tidak terkirim");
        assert_eq!(sent_action["requestId"], "ap-1700000000000-123456", "{raw}");
        assert_eq!(sent_action["decision"], "approve", "{raw}");
        assert_eq!(after_click["btnText"], "Terkirim…", "{raw}");
        assert_eq!(after_click["btnDisabled"], true, "{raw}");

        // Event Rust -> UI benar-benar memanggil onApprovalActionResult dan memulihkan tombol + badge.
        assert_eq!(v["afterApproval"]["badgeStatus"], "acted", "{raw}");
        assert_eq!(v["afterApproval"]["btnText"], "Setujui", "{raw}");
        assert_eq!(v["afterApproval"]["btnDisabled"], false, "{raw}");
        assert_eq!(v["afterApproval"]["pending"], 0, "{raw}");
        assert!(v["afterApproval"]["msg"].as_str().unwrap().starts_with("Berhasil: permintaan disetujui"), "{raw}");

        // Event broadcast memanggil onBroadcastProgress / onBroadcastReply / onBroadcastDone.
        assert_eq!(v["midBroadcast"]["prog"]["acc1"]["status"], "sent", "{raw}");
        assert_eq!(v["midBroadcast"]["replies"][0]["messageIds"][0], "m1", "{raw}");
        assert_eq!(v["midBroadcast"]["sending"], true, "{raw}");
        assert_eq!(v["afterBroadcast"]["sending"], false, "{raw}");
        assert!(v["afterBroadcast"]["activeId"].is_null(), "{raw}");
        assert_eq!(v["afterBroadcast"]["prog"]["acc2"]["status"], "failed", "{raw}");
        let bmsg = v["afterBroadcast"]["msg"].as_str().unwrap();
        assert!(bmsg.contains("Broadcast selesai: 1 terkirim, 0 dilewati, 1 gagal."), "{raw}");
        assert!(bmsg.contains("Masih ada broadcast lain yang berjalan"), "{raw}");
    }

    #[test]
    fn broadcast_tally_reports_sent_skipped_failed() {
        let mut results = HashMap::new();
        results.insert("a".to_string(), "sent".to_string());
        results.insert("b".to_string(), "skipped".to_string());
        results.insert("c".to_string(), "failed".to_string());
        results.insert("d".to_string(), "unconfirmed".to_string());
        results.insert("e".to_string(), "queued".to_string());
        let (sent, skipped, failed, unconfirmed, total) = broadcast_tally(&results);
        assert_eq!((sent, skipped, failed, unconfirmed, total), (1, 1, 2, 1, 5));
    }

    #[test]
    fn auto_approve_only_clicks_inside_approval_card() {
        let block = extract_between(
            DETECTION_JS,
            "// __AA_SCOPE_START__",
            "window.__museSetAutoApprove = function",
        );
        let harness = r#"
const stats = { menu: 0, dropdown: 0, share: 0, primary: 0 };
global.window = global;
global.location = { hostname: 'muse.ai', pathname: '/' };
global.ACCOUNT_ID = 'acc1';
global.Event = class { constructor(t) { this.type = t; } };
global.MouseEvent = class { constructor(t) { this.type = t; } };
global.PointerEvent = class { constructor(t) { this.type = t; } };
var AA_ENABLED = true;
var aaTimer = null, aaNextAt = 0, aaLastDropdownAt = 0, aaStuck = {}, aaLastEvent = "";
var aaLastActedAt = 0, aaLastStatus = "", aaPendingCount = 0;
function makeBtn(label, onClick, opts) {
  opts = opts || {};
  return {
    tagName: 'BUTTON', isConnected: true, disabled: false, offsetParent: {},
    innerText: label, textContent: label, className: '', id: '',
    getAttribute(k) {
      if (k === 'aria-label') return opts.ariaLabel || label;
      if (k === 'data-hatch-approval-primary-action') return opts.primary ? 'true' : null;
      return null;
    },
    matches(sel) { return !!opts.primary && sel.indexOf('data-hatch-approval-primary-action') >= 0; },
    getBoundingClientRect() { return { width: 80, height: 30 }; },
    dispatchEvent() { return true; },
    closest(sel) {
      if (sel.indexOf('data-hatch-approval') >= 0 || sel.indexOf('approval') >= 0) return opts.card || null;
      return null;
    },
    click() { onClick(); }
  };
}
const outsideMenu = makeBtn('Always allow', () => { stats.menu++; }, { ariaLabel: 'Always allow' });
const outsideDd = makeBtn('Allow options', () => { stats.dropdown++; }, { ariaLabel: 'Allow options' });
const outsideShare = makeBtn('Share', () => { stats.share++; });
const primary = makeBtn('Allow', () => { stats.primary++; }, { primary: true, ariaLabel: 'Allow' });
const card = {
  tagName: 'DIV', isConnected: true, _text: 'Gmail draft\nNeeds approval', _buttons: [primary],
  get innerText() { return card._text; },
  getBoundingClientRect() { return { width: 320, height: 140 }; },
  querySelectorAll(sel) { return sel.indexOf('button') === 0 ? card._buttons : []; },
  querySelector() { return null; },
  closest(sel) { return (sel.indexOf('approval') >= 0 || sel.indexOf('data-hatch-approval') >= 0) ? card : null; },
  contains(el) { return el === card || card._buttons.indexOf(el) >= 0; }
};
primary.closest = (sel) => (sel.indexOf('approval') >= 0 || sel.indexOf('data-hatch-approval') >= 0) ? card : null;
outsideShare.closest = () => null;
outsideMenu.closest = () => null;
outsideDd.closest = () => null;
global.document = {
  body: { innerText: 'Feed' },
  documentElement: {},
  querySelector() { return null; },
  contains() { return true; },
  querySelectorAll(sel) {
    if (sel.indexOf('[role="menuitem"]') === 0) return [outsideMenu];
    if (sel.indexOf('allow options') >= 0) return [outsideDd];
    if (sel.indexOf('data-hatch-approval-primary-action') >= 0) return [primary];
    if (sel.indexOf('[data-testid*="approval"') === 0) return [card];
    if (sel === 'button') return [outsideShare, primary];
    return [];
  }
};
window.ipc = { postMessage() {} };
"#;
        let script = format!(
            "{harness}\n{block}\naaTick();\nsetTimeout(() => {{ console.log(JSON.stringify(stats)); process.exit(0); }}, 100);"
        );
        let raw = run_node(&script);
        let v: serde_json::Value = serde_json::from_str(raw.lines().last().unwrap()).unwrap();
        assert_eq!(v["primary"], 1, "{raw}");
        assert_eq!(v["menu"], 0, "{raw}");
        assert_eq!(v["dropdown"], 0, "{raw}");
        assert_eq!(v["share"], 0, "{raw}");
    }

    #[test]
    fn account_browser_args_keeps_defaults_and_disables_background_throttling() {
        let args = account_browser_args(None);
        assert!(args.contains("--disable-features=msWebOOUI,msPdfOOUI,msSmartScreenProtection"), "{args}");
        assert!(args.contains("CalculateNativeWinOcclusion"), "{args}");
        assert!(args.contains("--disable-background-timer-throttling"), "{args}");
        assert!(args.contains("--disable-backgrounding-occluded-windows"), "{args}");
        assert!(args.contains("--disable-renderer-backgrounding"), "{args}");
        assert!(!args.contains("--proxy-server"), "{args}");
        let proxied = account_browser_args(Some(1080));
        assert!(proxied.contains("--proxy-server=socks5://127.0.0.1:1080"), "{proxied}");
        assert!(proxied.contains("--disable-background-timer-throttling"), "{proxied}");
    }

    #[test]
    fn whatsapp_status_label_reads_settings_detection() {
        let mut acc = Account::new("a1".into(), "Akun 1".into(), "#4f7cff".into());
        assert_eq!(whatsapp_status_label(&acc), "WhatsApp belum dicek");
        acc.settings_scraped_at = 1_700_000_000;
        assert_eq!(whatsapp_status_label(&acc), "WhatsApp belum Connected");
        acc.whatsapp_connected = true;
        assert_eq!(whatsapp_status_label(&acc), "WhatsApp Connected");
    }

    #[test]
    fn broadcast_js_waits_for_composer_on_unopened_account() {
        let broadcast = extract_between(DETECTION_JS, "// __BROADCAST_START__", "// __BROADCAST_END__");
        let harness = r#"
const ipc = [];
global.window = global;
global.location = { hostname: 'muse.ai', pathname: '/' };
class FakeTA {
  constructor() { this._v = ''; this.events = []; }
  focus() {}
  dispatchEvent(e) { this.events.push(e.type); }
  getAttribute(k) { return k === 'aria-label' ? 'Message' : null; }
}
Object.defineProperty(FakeTA.prototype, 'value', { get() { return this._v; }, set(v) { this._v = v; } });
global.HTMLTextAreaElement = FakeTA;
global.InputEvent = class { constructor(type, opts) { this.type = type; Object.assign(this, opts); } };
const ta = new FakeTA();
let sendClicks = 0;
let composerReady = false;
setTimeout(() => { composerReady = true; }, 700);
const sendBtn = {
  disabled: false, isConnected: true,
  getAttribute(k) { return k === 'aria-label' ? 'Send' : null; },
  getBoundingClientRect() { return { width: 40, height: 30 }; },
  click() { sendClicks++; setTimeout(() => { msgs.push({ id: 'm-user-1', role: 'user', turn: 't-new' }); }, 20); setTimeout(() => { msgs.push({ id: 'm-assist-1', role: 'assistant', turn: 't-new', text: 'Halo dari Muse' }); }, 200); }
};
let msgs = [{ id: 'm-old', role: 'user', turn: 't-old' }];
const msgEl = (m) => ({ innerText: m.text || '', textContent: m.text || '', getAttribute(k) { if (k === 'data-message-id') return m.id; if (k === 'data-message-role') return m.role; if (k === 'data-message-turn-id') return m.turn; return null; } });
global.document = {
  querySelector(sel) { if (sel.indexOf('textarea') === 0) return composerReady ? ta : null; return null; },
  querySelectorAll(sel) {
    if (sel.indexOf('button') === 0) return [sendBtn];
    if (sel.indexOf('[data-message-item="true"][data-message-role="user"]') === 0) return msgs.filter(m => m.role === 'user').map(msgEl);
    if (sel.indexOf('[data-message-item="true"][data-message-role="assistant"]') === 0) return msgs.filter(m => m.role === 'assistant').map(msgEl);
    if (sel === '[data-message-item="true"]') return msgs.map(msgEl);
    return [];
  }
};
function aaIsLogin() { return false; }
function aaClick(el) { el.click(); }
function settingsSleep(ms) { return new Promise(r => setTimeout(r, ms)); }
window.ipc = { postMessage(s) { ipc.push(JSON.parse(s)); } };
"#;
        let script = format!(
            "{harness}\n{broadcast}\n(async () => {{\n await window.__museBroadcastAccount('bc1','acc1','Halo Muse');\n await settingsSleep(50);\n console.log(JSON.stringify({{ ta: ta._v, clicks: sendClicks, ipc }}));\n}})();"
        );
        let raw = run_node(&script);
        let v: serde_json::Value = serde_json::from_str(raw.lines().last().unwrap()).unwrap();
        let ipc = v["ipc"].as_array().unwrap();
        assert!(ipc.iter().all(|m| m["status"] != "skipped"), "{raw}");
        assert_eq!(v["clicks"], 1, "{raw}");
        assert_eq!(v["ta"], "Halo Muse", "{raw}");
        let replies: Vec<_> = ipc.iter().filter(|m| m["type"] == "broadcast_reply").collect();
        assert_eq!(replies.len(), 1, "{raw}");
        assert_eq!(replies[0]["text"], "Halo dari Muse", "{raw}");
    }

    #[test]
    fn broadcast_js_waits_for_page_then_reports_started_once() {
        let broadcast = extract_between(DETECTION_JS, "// __BROADCAST_START__", "// __BROADCAST_END__");
        let harness = r#"
const ipc = [];
global.window = global;
let host = '';
global.location = { get hostname() { return host; }, pathname: '/' };
class FakeTA {
  constructor() { this._v = ''; }
  focus() {}
  dispatchEvent() {}
  getAttribute(k) { return k === 'aria-label' ? 'Message' : null; }
}
Object.defineProperty(FakeTA.prototype, 'value', { get() { return this._v; }, set(v) { this._v = v; } });
global.HTMLTextAreaElement = FakeTA;
global.InputEvent = class { constructor(type, opts) { this.type = type; Object.assign(this, opts); } };
const ta = new FakeTA();
let clicks = 0;
const sendBtn = {
  disabled: false, isConnected: true,
  getAttribute(k) { return k === 'aria-label' ? 'Send' : null; },
  getBoundingClientRect() { return { width: 40, height: 30 }; },
  click() { clicks++; setTimeout(() => { msgs.push({ id: 'm-user-1', role: 'user', turn: 't-new' }); }, 20); setTimeout(() => { msgs.push({ id: 'm-assist-1', role: 'assistant', turn: 't-new', text: 'Halo dari Muse' }); }, 120); }
};
let msgs = [{ id: 'm-old', role: 'user', turn: 't-old' }];
const msgEl = (m) => ({ innerText: m.text || '', textContent: m.text || '', getAttribute(k) { if (k === 'data-message-id') return m.id; if (k === 'data-message-role') return m.role; if (k === 'data-message-turn-id') return m.turn; return null; } });
global.document = {
  querySelector(sel) { return sel.indexOf('textarea') === 0 ? ta : null; },
  querySelectorAll(sel) {
    if (sel.indexOf('button') === 0) return [sendBtn];
    if (sel.indexOf('[data-message-item="true"][data-message-role="user"]') === 0) return msgs.filter(m => m.role === 'user').map(msgEl);
    if (sel.indexOf('[data-message-item="true"][data-message-role="assistant"]') === 0) return msgs.filter(m => m.role === 'assistant').map(msgEl);
    if (sel === '[data-message-item="true"]') return msgs.map(msgEl);
    return [];
  }
};
function aaIsLogin() { return false; }
function aaClick(el) { el.click(); }
function settingsSleep(ms) { return new Promise(r => setTimeout(r, ms)); }
window.ipc = { postMessage(s) { ipc.push(JSON.parse(s)); } };
setTimeout(() => { host = 'muse.ai'; }, 400);
"#;
        let script = format!(
            "{harness}\n{broadcast}\n(async () => {{\n await Promise.all([\n  window.__museBroadcastAccount('bc2','acc1','Halo Muse'),\n  window.__museBroadcastAccount('bc2','acc1','Halo Muse')\n ]);\n await settingsSleep(100);\n console.log(JSON.stringify({{ clicks, ipc }}));\n}})();"
        );
        let raw = run_node(&script);
        let v: serde_json::Value = serde_json::from_str(raw.lines().last().unwrap()).unwrap();
        let ipc = v["ipc"].as_array().unwrap();
        let started: Vec<_> = ipc.iter().filter(|m| m["status"] == "started").collect();
        assert_eq!(started.len(), 1, "started harus dilaporkan sekali: {raw}");
        // Skrip yang dikirim ulang (nudge) tidak boleh mengirim pesan dua kali.
        assert_eq!(v["clicks"], 1, "{raw}");
        assert!(ipc.iter().all(|m| m["status"] != "skipped"), "{raw}");
        assert_eq!(ipc.iter().filter(|m| m["type"] == "broadcast_reply").count(), 1, "{raw}");
    }

}

#[cfg(test)]
mod view_mode_tests {
    use super::*;

    #[test]
    fn sidebar_group_chat_gets_its_own_full_page_mode() {
        assert_eq!(view_mode(true, true), "group_chat");
        assert_eq!(view_mode(true, false), "dashboard");
        assert_eq!(view_mode(false, false), "account");
        // Akun yang dibuka tidak boleh mewarisi mode grup chat.
        assert_eq!(view_mode(false, true), "account");
    }

    #[test]
    fn sidebar_button_and_dashboard_agree_on_group_chat_contract() {
        let sidebar = include_str!("sidebar.html");
        assert!(
            sidebar.contains("type: 'group_chat'"),
            "tombol sidebar harus mengirim IPC group_chat"
        );
        let dashboard = include_str!("dashboard.html");
        assert!(
            dashboard.contains("s.mode === 'group_chat'"),
            "dashboard harus punya mode group_chat"
        );
    }
}

#[cfg(test)]
mod relay_tests {
    use super::*;

    #[test]
    fn relay_options_default_off_and_clamp_hops() {
        let empty = serde_json::json!({});
        assert_eq!(parse_relay_options(&empty), (false, 2));
        let on = serde_json::json!({"relay": true, "maxHops": 9});
        assert_eq!(parse_relay_options(&on), (true, 3));
        let ui = serde_json::json!({"relayEnabled": true, "maxHops": 2});
        assert_eq!(parse_relay_options(&ui), (true, 2));
        let low = serde_json::json!({"relay": true, "maxHops": 0});
        assert_eq!(parse_relay_options(&low), (true, 1));
    }

    #[test]
    fn relay_texts_send_other_accounts_replies_not_own() {
        let members = vec!["acc1".to_string(), "acc5".to_string()];
        let mut replies = HashMap::new();
        replies.insert("acc1".to_string(), "Halo dari akun satu".to_string());
        replies.insert("acc5".to_string(), "Halo dari akun lima".to_string());
        let mut labels = HashMap::new();
        labels.insert("acc1".to_string(), "Akun 1".to_string());
        labels.insert("acc5".to_string(), "Akun 5".to_string());
        let texts = relay_texts(&members, &replies, &labels);
        assert_eq!(texts.len(), 2);
        let to_five = &texts["acc5"];
        assert!(to_five.contains("Akun 1: Halo dari akun satu"), "{to_five}");
        assert!(!to_five.contains("Halo dari akun lima"), "{to_five}");
        assert!(to_five.contains("maksimal 3 kalimat"), "{to_five}");
        let to_one = &texts["acc1"];
        assert!(to_one.contains("Akun 5: Halo dari akun lima"), "{to_one}");
        assert!(!to_one.contains("Halo dari akun satu"), "{to_one}");
    }

    #[test]
    fn relay_texts_skip_when_no_other_reply_and_cap_length() {
        let members = vec!["acc1".to_string(), "acc5".to_string()];
        let mut replies = HashMap::new();
        replies.insert("acc1".to_string(), "x".repeat(9000));
        let labels = HashMap::new();
        let texts = relay_texts(&members, &replies, &labels);
        assert!(!texts.contains_key("acc1"));
        let to_five = &texts["acc5"];
        assert!(to_five.chars().count() <= 4500, "panjang {}", to_five.chars().count());
        assert_eq!(
            relay_texts(&members, &HashMap::new(), &labels).len(),
            0
        );
    }

    #[test]
    fn relay_ipc_and_events_are_wired_in_main_rs() {
        let src = include_str!("main.rs");
        assert!(src.contains(r#"Some("relay_stop")"#), "IPC relay_stop hilang");
        assert!(src.contains(r#""relay_progress""#), "event relay_progress hilang");
        assert!(src.contains(r#""relay_start""#), "stage relay_start hilang");
        assert!(src.contains(r#""relay_turn""#), "stage relay_turn hilang");
        assert!(src.contains(r#""relay_done""#), "stage relay_done hilang");
        let dashboard = include_str!("dashboard.html");
        assert!(
            dashboard.contains("relayEnabled"),
            "UI harus mengirim relayEnabled"
        );
        assert!(
            dashboard.contains("relay_progress"),
            "UI harus mendengar relay_progress"
        );
        assert!(
            dashboard.contains("type: 'relay_stop'"),
            "UI harus mengirim relay_stop"
        );
    }
}

#[cfg(test)]
mod global_log_tests {
    use super::*;

    #[test]
    fn ring_buffer_keeps_last_300_entries_with_camel_case_contract() {
        let mut log = GlobalLog::new(GlobalLog::DEFAULT_CAPACITY);
        for i in 0..305 {
            log.record(
                1_700_000_000 + i,
                if i == 304 { "error" } else { "info" },
                "broadcast",
                "bc-1",
                "acc1",
                "Akun 1",
                "queued",
                &format!("antre ke-{i}"),
            );
        }
        assert_eq!(log.entries.len(), 300);
        // Entri tertua yang tersisa adalah nomor 5, terbaru nomor 304.
        assert!(log.entries.front().unwrap().message.contains("ke-5"));
        assert!(log.entries.back().unwrap().message.contains("ke-304"));
        let snap = log.snapshot_json();
        let entries = snap["entries"].as_array().unwrap();
        assert_eq!(entries.len(), 300);
        let last = &entries[299];
        for key in [
            "ts",
            "time",
            "level",
            "scope",
            "broadcastId",
            "accountId",
            "accountName",
            "stage",
            "message",
        ] {
            assert!(last.get(key).is_some(), "field {key} hilang: {last}");
        }
        assert_eq!(last["broadcastId"], "bc-1");
        assert_eq!(last["accountId"], "acc1");
        assert_eq!(last["accountName"], "Akun 1");
        assert_eq!(last["level"], "error");
        assert_eq!(last["time"], fmt_time_wib(1_700_000_304));
        assert_eq!(fmt_time_wib(0), "07:00:00");
    }

    #[test]
    fn entries_never_carry_message_text_and_unknown_levels_fall_back_to_info() {
        let mut log = GlobalLog::new(10);
        log.record(0, "verbose", "broadcast", "b", "a", "A", "typing", "mengetik pesan (12 karakter)");
        let entry = log.entries.front().unwrap();
        assert_eq!(entry.level, "info");
        assert_eq!(entry.scope, "broadcast");
        assert!(!entry.message.contains("Halo"));
        assert!(GlobalLog::format_line(entry).contains("[broadcast] [typing] b A: mengetik"));
    }

    #[test]
    fn global_log_ipc_contract_is_wired_in_main_rs() {
        let src = include_str!("main.rs");
        assert!(src.contains(r#"Some("get_global_log")"#), "handler get_global_log hilang");
        assert!(src.contains(r#"self.push_global_log_now()"#), "reply snapshot hilang");
        let snap = GlobalLog::new(GlobalLog::DEFAULT_CAPACITY).snapshot_json();
        let script = ui_event_script("global_log", &snap);
        assert!(script.contains("window.onGlobalLog"), "{script}");
        assert!(script.contains("CustomEvent('global_log'"), "{script}");
        assert!(script.contains("\"entries\""), "{script}");
    }

    #[test]
    fn broadcast_log_records_start_antre_and_done() {
        let mut log = GlobalLog::new(300);
        let accounts = vec![
            ("acc1".to_string(), "Akun 1".to_string(), "WhatsApp Connected".to_string()),
            ("acc2".to_string(), "Akun 2".to_string(), "WhatsApp belum dicek".to_string()),
        ];
        record_broadcast_send_log(&mut log, 1_700_000_000, "bc-9", 2, &accounts);
        record_broadcast_done_log(&mut log, 1_700_000_010, "bc-9", 1, 1, 0, 0, 2);
        let stages: Vec<&str> = log.entries.iter().map(|e| e.stage.as_str()).collect();
        assert_eq!(stages, vec!["start", "queued", "queued", "done"]);
        assert!(log.entries[0].message.contains("mulai bc-9: 2 akun"));
        assert!(log.entries[1].message.contains("antre (WhatsApp Connected)"));
        assert_eq!(log.entries[1].account_name, "Akun 1");
        assert_eq!(log.entries[2].account_name, "Akun 2");
        assert!(log.entries[3].message.contains("1 terkirim, 1 dilewati, 0 gagal, 0 belum terkonfirmasi (total 2)"));
    }

    #[test]
    fn broadcast_js_emits_stage_logs_without_message_text() {
        let block = extract_between(DETECTION_JS, "// __BROADCAST_START__", "// __BROADCAST_END__");
        for stage in [
            "broadcast_log",
            "page_check",
            "composer_wait",
            "composer_found",
            "composer_missing",
            "typing",
            "send_wait",
            "send_inactive",
            "send_clicked",
            "sent",
            "waiting_reply",
            "reply_detected",
            "reply_timeout",
            "js_error",
        ] {
            assert!(block.contains(stage), "stage {stage} belum dilog di DETECTION_JS");
        }
        assert!(
            block.contains("String(text || \"\").length"),
            "log hanya boleh memuat panjang pesan, bukan isinya"
        );
        assert!(!block.contains("message: String(text"), "teks pesan tidak boleh masuk log");
    }

    fn extract_between<'a>(src: &'a str, start: &str, end: &str) -> &'a str {
        let from = src.find(start).expect("awal blok tidak ditemukan") + start.len();
        let to = from + src[from..].find(end).expect("akhir blok tidak ditemukan");
        &src[from..to]
    }
}

#[cfg(test)]
mod window_zorder_tests {
    use super::*;

    #[test]
    fn strip_topmost_style_removes_only_topmost_bit() {
        assert_eq!(strip_topmost_style(0x0000_0108), 0x0000_0100);
        assert_eq!(strip_topmost_style(0x0000_0100), 0x0000_0100);
        assert_eq!(strip_topmost_style(0), 0);
    }

    #[test]
    fn main_window_never_requests_always_on_top() {
        let src = include_str!("main.rs");
        let app = src.split("mod window_zorder_tests").next().unwrap();
        assert!(app.contains(".with_always_on_top(false)"));
        assert!(!app.contains(".with_always_on_top(true)"));
        assert!(app.contains("HWND_NOTOPMOST"));
    }
}
