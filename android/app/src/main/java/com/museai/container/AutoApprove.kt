package com.museai.container

import org.json.JSONObject

data class AutoApproveLogEntry(
    val tsMillis: Long,
    val accountId: String,
    val accountLabel: String,
    val action: String,
    val label: String,
    val summary: String
) {
    val isHeld: Boolean get() = action == "hold_sensitive"

    fun toJson(): JSONObject = JSONObject().apply {
        put("ts", tsMillis)
        put("accountId", accountId)
        put("accountLabel", accountLabel)
        put("action", action)
        put("label", label)
        put("summary", summary)
    }

    companion object {
        fun fromJson(obj: JSONObject): AutoApproveLogEntry = AutoApproveLogEntry(
            tsMillis = obj.optLong("ts", 0L),
            accountId = obj.optString("accountId", ""),
            accountLabel = obj.optString("accountLabel", ""),
            action = obj.optString("action", ""),
            label = obj.optString("label", ""),
            summary = obj.optString("summary", "")
        )
    }
}

/**
 * Auto Approve: port dari evaluate_and_approve_pure_js (Hermes muse-auto-approve) ke WebView
 * Muse per akun. Aturan klik & hold SENSITIF identik dengan versi desktop.
 */
object AutoApprove {
    const val MAX_LOG_ENTRIES = 20
    const val TICK_MS = 2500L

    /** Script idempoten: definisi logika + ticker. Dipanggil di setiap onPageFinished. */
    val AUTO_APPROVE_JS = """
        (function() {
          if (window.__museAutoApproveDefined) return 'already';
          window.__museAutoApproveDefined = true;

          var sensitiveRegex = /\b(purchase|buy|payment|bayar|checkout|credit card|transfer|delete account|hapus akun)\b/i;
          var allowedPrimary = ["allow", "allow once", "always allow",
            "post", "post to story", "share post", "share reel", "publish"];

          function isVisible(el) {
            if (!el || el.disabled) return false;
            if (el.isConnected === false) return false;
            if (document.contains && !document.contains(el)) return false;
            var rect = el.getBoundingClientRect();
            return el.offsetParent !== null && rect.width > 0 && rect.height > 0;
          }
          function isSocialAction(text) {
            var t = (text || "").toLowerCase();
            return t.indexOf("threads") !== -1 || t.indexOf("instagram") !== -1 ||
              t.indexOf("facebook") !== -1 || t.indexOf("tiktok") !== -1 ||
              t.indexOf("youtube") !== -1 || t.indexOf("post") !== -1 ||
              t.indexOf("story") !== -1 || t.indexOf("reel") !== -1 ||
              t.indexOf("comment") !== -1 || t.indexOf("reply") !== -1;
          }
          function checkSensitive(cardText) {
            if (isSocialAction(cardText)) return false;
            return sensitiveRegex.test(cardText || "");
          }
          function cardScope(el) {
            if (!el || !el.closest) return null;
            var c = el.closest('[data-testid*="approval"], [data-hatch-approval], [class*="approval"]');
            if (!c || c === document.body || c === document.documentElement) return null;
            return c;
          }
          function report(payload) {
            try {
              if (window.MuseContainerBridge && window.MuseContainerBridge.onAutoApproveEvent) {
                window.MuseContainerBridge.onAutoApproveEvent(JSON.stringify(payload));
              }
            } catch (e) {}
          }
          function dedupeReport(payload, key) {
            var now = Date.now();
            var last = window.__museAutoApproveReported || {};
            if (last[key] && now - last[key] < 60000) return;
            last[key] = now;
            window.__museAutoApproveReported = last;
            report(payload);
          }

          window.__museAutoApproveTick = function() {
            try {
              // 1. Menu "Always allow" sudah terbuka -> klik langsung.
              var menuItems = Array.prototype.slice.call(document.querySelectorAll('[role="menuitem"]'));
              var alwaysItem = null;
              for (var i = 0; i < menuItems.length; i++) {
                if (!isVisible(menuItems[i])) continue;
                var mt = (menuItems[i].innerText || "").trim().toLowerCase();
                if (mt.indexOf("always allow") !== -1) { alwaysItem = menuItems[i]; break; }
              }
              if (alwaysItem) {
                // Hanya menu yang benar-benar berada di dalam kartu approval.
                var ascope = cardScope(alwaysItem);
                if (!ascope || ascope.isConnected === false) { alwaysItem = null; } else {
                var alabel = (alwaysItem.innerText || "").trim().slice(0, 80);
                alwaysItem.click();
                window.__museMoreTriedAt = 0;
                report({ action: 'always_allow_clicked', label: alabel, summary: alabel });
                return 'always';
                }
              }

              // 2. Dropdown "More allow options" (gating 15 dtk anti-loop).
              var now = Date.now();
              var moreBtn = document.querySelector('button[aria-label*="allow options" i], button[aria-label*="More allow" i]');
              if (moreBtn && isVisible(moreBtn) && moreBtn.getAttribute('aria-expanded') !== 'true') {
                if (!window.__museMoreTriedAt || (now - window.__museMoreTriedAt > 15000)) {
                  var mscope = cardScope(moreBtn);
                  if (!mscope) return 'idle';
                  var mtext = (mscope.innerText || '');
                  if (!checkSensitive(mtext)) {
                    window.__museMoreTriedAt = now;
                    moreBtn.click();
                    report({ action: 'clicked_more', label: 'more allow options', summary: mtext.split('\n')[0].slice(0, 80) });
                    return 'more';
                  }
                }
              }

              var lastClick = window.__museAutoApproveLastClick || { key: '', at: 0 };

              // 3. Tombol aksi utama (hanya Allow / Always Allow / Post).
              var primaryBtn = document.querySelector('[data-hatch-approval-primary-action="true"]');
              if (primaryBtn && isVisible(primaryBtn)) {
                var btnText = (primaryBtn.innerText || '').trim();
                if (allowedPrimary.indexOf(btnText.toLowerCase()) !== -1) {
                  var pscope = cardScope(primaryBtn);
                  if (!pscope) return 'idle';
                  var ptext = (pscope.innerText || '');
                  if (checkSensitive(ptext)) {
                    dedupeReport({ action: 'hold_sensitive', label: btnText, text: ptext.slice(0, 100),
                      summary: ptext.split('\n')[0].slice(0, 80) }, 'hold:' + ptext.slice(0, 120));
                    return 'hold';
                  }
                  var pkey = btnText + '|' + ptext.slice(0, 80);
                  if (lastClick.key === pkey && now - lastClick.at < 10000) return 'idle';
                  window.__museAutoApproveLastClick = { key: pkey, at: now };
                  primaryBtn.click();
                  window.__museMoreTriedAt = 0;
                  report({ action: 'approved', label: btnText, summary: ptext.split('\n')[0].slice(0, 80) });
                  return 'approved';
                }
              }

              // 4. Fallback tombol dengan label aman.
              var allButtons = Array.prototype.slice.call(document.querySelectorAll('button'));
              for (var b = 0; b < allButtons.length; b++) {
                var btn = allButtons[b];
                if (!isVisible(btn)) continue;
                var txt = (btn.innerText || '').trim();
                if (allowedPrimary.indexOf(txt.toLowerCase()) === -1) continue;
                var scope = cardScope(btn);
                if (!scope) continue;
                var stext = (scope.innerText || '');
                if (checkSensitive(stext)) {
                  dedupeReport({ action: 'hold_sensitive', label: txt, text: stext.slice(0, 100),
                    summary: stext.split('\n')[0].slice(0, 80) }, 'hold:' + stext.slice(0, 120));
                  return 'hold';
                }
                var key = txt + '|' + stext.slice(0, 80);
                if (lastClick.key === key && now - lastClick.at < 10000) return 'idle';
                window.__museAutoApproveLastClick = { key: key, at: now };
                btn.click();
                window.__museMoreTriedAt = 0;
                report({ action: 'approved', label: txt, summary: stext.split('\n')[0].slice(0, 80) });
                return 'approved';
              }

              // 5. Buka antrean review task.
              var queueBtn = null;
              for (var q = 0; q < allButtons.length; q++) {
                if (!isVisible(allButtons[q])) continue;
                var qtxt = (allButtons[q].innerText || '').trim();
                if (qtxt === 'Review' || qtxt.indexOf('Allow Senja') === 0) { queueBtn = allButtons[q]; break; }
              }
              if (queueBtn) {
                // Tombol "Review"/"Allow Senja" di luar kartu approval tidak boleh disentuh.
                var qscope = cardScope(queueBtn);
                if (!qscope || qscope.isConnected === false) return 'idle';
                var qsummary = queueBtn.innerText.split('\n')[0].slice(0, 80);
                queueBtn.click();
                window.__museMoreTriedAt = 0;
                report({ action: 'opened_queue', label: 'Review', summary: qsummary });
                return 'queue';
              }
            } catch (e) {
              return 'error';
            }
            return 'idle';
          };

          window.__museAutoApproveSet = function(on) {
            window.__museAutoApproveEnabled = !!on;
            if (on) {
              if (!window.__museAutoApproveTimer) {
                window.__museAutoApproveTimer = setInterval(function() { window.__museAutoApproveTick(); }, $TICK_MS);
              }
            } else if (window.__museAutoApproveTimer) {
              clearInterval(window.__museAutoApproveTimer);
              window.__museAutoApproveTimer = null;
            }
            return window.__museAutoApproveEnabled;
          };
          return 'defined';
        })();
    """.trimIndent()

    fun setEnabledScript(enabled: Boolean) =
        "window.__museAutoApproveSet && window.__museAutoApproveSet($enabled)"
}