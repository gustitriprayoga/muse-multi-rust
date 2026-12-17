package com.museai.container

/**
 * Pemindaian nama akun dari payload halaman (JSON/RSC/localStorage/script),
 * padanan `deepFind` + `scanTextPayload` versi Windows. Nama dari payload
 * selalu menang atas atribut title.
 */
object IdentityScan {
    val IDENTITY_JS = """
(function(){
  if (window.__museIdentityScanDefined) return;
  window.__museIdentityScanDefined = true;

  var SKIP_KEYS = /^(session|sessions|chat|chats|conversation|conversations|thread|threads|assistant|agent|workspace|project|vm|device|channel|message|messages|history)$/i;
  var netName = '';
  var netEmail = '';

  function normKey(k){ return String(k).toLowerCase().replace(/[_-]/g, ''); }
  function cleanName(v){
    if (typeof v !== 'string') return '';
    var s = v.trim().replace(/\s+/g, ' ');
    if (s.length < 2 || s.length > 40) return '';
    if (!/^[A-Za-zÀ-ÿ][A-Za-zÀ-ÿ'’ .\-]*(?:\s+[A-Za-zÀ-ÿ][A-Za-zÀ-ÿ'’ .\-]*){0,2}$/.test(s)) return '';
    if (/^(share|close|copy|menu|settings|log ?out|logout|help|info|cancel|save|back|open|more|edit|delete|remove|add|search|chat|home|profile|account|notifications?|download|upload|refresh|reload|invite|upgrade|billing|usage|general|additional tokens|new chat|log in|login|sign in|sign up|pengaturan|akun|profil|beranda|bantuan|muse|dashboard)$/i.test(s)) return '';
    return s;
  }
  function cleanEmail(v){
    if (typeof v !== 'string') return '';
    var m = v.match(/[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}/);
    if (!m) return '';
    var email = m[0].toLowerCase();
    if (email.split('@')[0].length < 2) return '';
    if (/sentry|example|wixpress|schema\.org/i.test(email)) return '';
    return email;
  }
  function deepFind(obj, depth, out, path){
    if (!obj || typeof obj !== 'object' || depth > 5) return;
    path = path || '';
    if (Array.isArray(obj)) {
      for (var i = 0; i < Math.min(obj.length, 20); i++) deepFind(obj[i], depth + 1, out, path);
      return;
    }
    var directName = '', directEmail = '', first = '', last = '', nameRank = 0;
    for (var k in obj) {
      if (!Object.prototype.hasOwnProperty.call(obj, k)) continue;
      var nk = normKey(k), v = obj[k];
      if (nk === 'email' || nk === 'emailaddress' || nk === 'mail') {
        directEmail = directEmail || cleanEmail(v);
      } else if (nk === 'displayname' || nk === 'fullname' || nk === 'name' || nk === 'username') {
        var rank = nk === 'username' ? 1 : (nk === 'name' ? 2 : 3);
        var cand = cleanName(v);
        if (cand && rank > nameRank) { directName = cand; nameRank = rank; }
      } else if (nk === 'firstname' || nk === 'givenname') {
        first = cleanName(v);
      } else if (nk === 'lastname' || nk === 'familyname') {
        last = cleanName(v);
      }
    }
    if (!directName && first) directName = cleanName(first + ' ' + last);
    if (directEmail && !out.email) out.email = directEmail;
    var identityPath = /user|profile|account|viewer|owner|member|subscription|workspace|\/me(\/|$)/i.test(path) ||
      (path === '' && !!directEmail);
    if (directName && !out.name && (directEmail || identityPath)) out.name = directName;
    for (var k2 in obj) {
      if (!Object.prototype.hasOwnProperty.call(obj, k2)) continue;
      if (SKIP_KEYS.test(k2)) continue;
      var v2 = obj[k2];
      if (v2 && typeof v2 === 'object') deepFind(v2, depth + 1, out, path + '/' + k2);
    }
  }

  window.__museScanTextPayload = function(txt){
    try {
      if (!txt || txt.length > 800000) return;
      if (txt.indexOf('@') < 0 && txt.indexOf('isplay') < 0) return;
      var em = txt.match(/[A-Za-z0-9._%+-]{2,}@[A-Za-z0-9.-]+\.[A-Za-z]{2,}/);
      if (em) { var ce = cleanEmail(em[0]); if (ce) netEmail = netEmail || ce; }
      var nm = txt.match(/\\?"(?:display_?name|full_?name|name|username)\\?"\s*:\s*\\?"([^"\\]{2,60})\\?"/i);
      if (nm) {
        var cn = cleanName(nm[1]);
        var idx = txt.indexOf(nm[0]);
        var before = idx > 0 ? txt.slice(Math.max(0, idx - 200), idx) : '';
        if (cn && !netName && /user|profile|account|viewer|owner|member/i.test(before)) netName = cn;
      }
    } catch (e) {}
  };

  window.__museScanPayloadName = function(){
    try {
      if (netName) return netName;
      var stores = [];
      try { if (window.localStorage) stores.push(window.localStorage); } catch (e) {}
      try { if (window.sessionStorage) stores.push(window.sessionStorage); } catch (e) {}
      for (var s = 0; s < stores.length; s++) {
        var store = stores[s];
        for (var i = 0; i < store.length; i++) {
          var key = store.key(i) || '';
          if (!/user|profile|account|auth|viewer/i.test(key)) continue;
          if (/token|password|secret|credential|refresh/i.test(key)) continue;
          var raw = store.getItem(key);
          if (!raw || raw.length > 200000) continue;
          try {
            var out = { name: '', email: '' };
            deepFind(JSON.parse(raw), 0, out, '');
            if (out.name) { netName = out.name; netEmail = netEmail || out.email; return netName; }
          } catch (e) { window.__museScanTextPayload(raw); }
          if (netName) return netName;
        }
      }
      var scripts = document.querySelectorAll ? document.querySelectorAll('script') : [];
      for (var j = 0; j < scripts.length; j++) {
        var text = scripts[j].textContent || '';
        if (text.length < 20 || (text.indexOf('@') < 0 && text.indexOf('isplay') < 0)) continue;
        window.__museScanTextPayload(text);
        if (netName) return netName;
      }
    } catch (e) {}
    return netName || '';
  };

  window.__musePickIdentityName = function(fallback){
    var payload = window.__museScanPayloadName ? window.__museScanPayloadName() : '';
    if (payload) return payload;
    return fallback || '';
  };
})();
""".trimIndent()

    /** Versi nama dari email, dipakai bila payload hanya memberi email. */
    fun nameFromEmail(email: String?): String {
        val local = email.orEmpty().substringBefore('@').replace(Regex("[0-9]+$"), "")
        val parts = local.split(Regex("[._-]+")).filter { it.length > 1 }
        if (parts.isEmpty()) return ""
        return parts.joinToString(" ") { part ->
            part.replaceFirstChar { ch -> ch.uppercase() }
        }
    }
}