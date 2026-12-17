package com.museai.container

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

object NodeRunner {
    fun available(): Boolean = runCatching {
        val process = ProcessBuilder("node", "--version").redirectErrorStream(true).start()
        process.waitFor(5, TimeUnit.SECONDS) && process.exitValue() == 0
    }.getOrDefault(false)

    fun run(script: String): String {
        val dir = File(System.getProperty("java.io.tmpdir"), "muse-node-test")
        dir.mkdirs()
        val file = File(dir, "harness-${System.nanoTime()}.js")
        file.writeText(script)
        val process = ProcessBuilder("node", file.absolutePath)
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader().readText()
        process.waitFor(30, TimeUnit.SECONDS)
        file.delete()
        return output
    }
}

class IdentityScanTest {
    @Test
    fun jsonPayloadNameWinsOverTitleAttribute() {
        assumeTrue("node tidak tersedia", NodeRunner.available())
        val script = """
            global.window = global;
            const store = {
              _data: { 'muse-user': JSON.stringify({ user: { displayName: 'Tuk', email: 'tuk@example.com' } }) },
              get length() { return Object.keys(this._data).length; },
              key(i) { return Object.keys(this._data)[i]; },
              getItem(k) { return this._data[k] || null; }
            };
            global.localStorage = store;
            const titleSpan = { title: 'Tuk Title', getAttribute(k) { return k === 'title' ? 'Tuk Title' : null; } };
            global.document = {
              querySelectorAll(sel) { return sel === 'script' ? [] : [titleSpan]; },
              body: { innerText: 'dashboard' }
            };
            ${IdentityScan.IDENTITY_JS}
            const picked = window.__musePickIdentityName('Tuk Title');
            console.log(JSON.stringify({ picked }));
        """.trimIndent()
        val out = NodeRunner.run(script)
        val json = out.lines().last { it.trim().startsWith("{") }
        org.junit.Assert.assertTrue(out, json.contains("\"picked\":\"Tuk\""))
    }

    @Test
    fun fallsBackToTitleWhenNoPayload() {
        assumeTrue("node tidak tersedia", NodeRunner.available())
        val script = """
            global.window = global;
            global.localStorage = { length: 0, key() { return null; }, getItem() { return null; } };
            global.document = { querySelectorAll() { return []; }, body: { innerText: '' } };
            ${IdentityScan.IDENTITY_JS}
            console.log(JSON.stringify({ picked: window.__musePickIdentityName('Tuk Title') }));
        """.trimIndent()
        val out = NodeRunner.run(script)
        org.junit.Assert.assertTrue(out, out.contains("\"picked\":\"Tuk Title\""))
    }
}

class AutoApproveTest {
    private fun harness(buttonsJs: String, menuJs: String = "[]"): String {
        return """
            global.window = global;
            const clicks = {};
            function track(id) { clicks[id] = (clicks[id] || 0) + 1; }
            function btn(id, label, scoped) {
              return {
                id, innerText: label, disabled: false, isConnected: true, offsetParent: {},
                getAttribute() { return null; },
                getBoundingClientRect() { return { width: 80, height: 30 }; },
                closest(sel) { return scoped && sel.indexOf('approval') >= 0 ? scoped : null; },
                click() { track(id); }
              };
            }
            const card = { innerText: 'Instagram post\nNeeds approval', isConnected: true };
            ${buttonsJs}
            const menuItems = ${menuJs};
            global.document = {
              body: { innerText: '' }, documentElement: { innerText: '' },
              contains(el) { return el && el.isConnected !== false; },
              querySelector(sel) {
                if (sel.indexOf('allow options') >= 0) return null;
                if (sel.indexOf('primary-action') >= 0) return null;
                return null;
              },
              querySelectorAll(sel) {
                if (sel === '[role="menuitem"]') return menuItems;
                if (sel === 'button') return allButtons;
                return [];
              }
            };
            ${AutoApprove.AUTO_APPROVE_JS}
            const result = window.__museAutoApproveTick();
            console.log(JSON.stringify({ result, clicks }));
        """.trimIndent()
    }

    @Test
    fun clicksOnlyButtonInsideApprovalCard() {
        assumeTrue("node tidak tersedia", NodeRunner.available())
        val script = harness(
            buttonsJs = """
                const inside = btn('insideAllow', 'Allow', card);
                const outside = btn('outsideShare', 'Share', null);
                const allButtons = [outside, inside];
            """.trimIndent()
        )
        val out = NodeRunner.run(script)
        val json = out.lines().last { it.trim().startsWith("{") }
        org.junit.Assert.assertTrue(out, json.contains("\"insideAllow\":1"))
        org.junit.Assert.assertFalse(out, json.contains("outsideShare"))
    }

    @Test
    fun doesNotClickReviewOrAllowSenjaOutsideCard() {
        assumeTrue("node tidak tersedia", NodeRunner.available())
        val script = harness(
            buttonsJs = """
                const review = btn('reviewBtn', 'Review', null);
                const allowSenja = btn('allowSenjaBtn', 'Allow Senja', null);
                const allButtons = [review, allowSenja];
            """.trimIndent()
        )
        val out = NodeRunner.run(script)
        val json = out.lines().last { it.trim().startsWith("{") }
        org.junit.Assert.assertTrue(out, json.contains("\"result\":\"idle\""))
        org.junit.Assert.assertFalse(out, json.contains("reviewBtn"))
        org.junit.Assert.assertFalse(out, json.contains("allowSenjaBtn"))
    }

    @Test
    fun doesNotClickAlwaysAllowMenuOutsideCard() {
        assumeTrue("node tidak tersedia", NodeRunner.available())
        val script = harness(
            buttonsJs = "const allButtons = [];",
            menuJs = "[btn('menuAlways', 'Always allow', null)]"
        )
        val out = NodeRunner.run(script)
        val json = out.lines().last { it.trim().startsWith("{") }
        org.junit.Assert.assertTrue(out, json.contains("\"result\":\"idle\""))
        org.junit.Assert.assertFalse(out, json.contains("menuAlways"))
    }
}