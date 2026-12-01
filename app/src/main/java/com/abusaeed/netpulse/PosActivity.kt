package com.abusaeed.netpulse

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** POS / retailer finder: search, nearby shops, SE summary and the signal at each shop. */
class PosActivity : BaseScreen() {
    override val titleRes = R.string.hub_pos

    private lateinit var results: LinearLayout
    private lateinit var input: EditText

    private val pickFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runImport(uri)
    }

    override fun buildContent() {
        PosDb.init(this)
        content.removeAllViews()
        if (PosDb.count == 0) {
            val c = card()
            c.addView(tv(str(R.string.pos_empty_title), 17f, p.text, true), mw())
            c.addView(tv(str(R.string.pos_empty_help), 14f, p.label).apply { setPadding(0, dp(6), 0, dp(10)) }, mw())
            c.addView(button("📥 " + str(R.string.pos_import), Sig.GREEN) { pickFile.launch(arrayOf("*/*")) }, mw())
            note(str(R.string.pos_privacy))
            return
        }

        // summary
        val all = PosDb.all
        val telco = all.count { it.type == "Telco" }
        val c = card()
        c.addView(tv(getString(R.string.pos_count_fmt, all.size, telco, all.size - telco), 16f, p.text, true), mw())
        val fmt = SimpleDateFormat("d MMM yyyy", Locale.getDefault())
        c.addView(tv(PosDb.source + "  •  " + fmt.format(Date(PosDb.importedAt)) + "  •  " +
            getString(R.string.pos_sig_count_fmt, PosDb.signalCount()), 12f, p.label).apply { setPadding(0, dp(4), 0, 0) }, mw())

        // search
        input = EditText(this).apply {
            hint = str(R.string.pos_search_hint)
            setSingleLine()
            setTextColor(p.text); setHintTextColor(p.label)
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setOnEditorActionListener { _, a, e ->
                if (a == EditorInfo.IME_ACTION_SEARCH || e?.keyCode == KeyEvent.KEYCODE_ENTER) { doSearch(); true } else false
            }
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(button("🔍", p.button) { doSearch() }, LinearLayout.LayoutParams(dp(56), ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(6) })
        content.addView(row, mw().apply { topMargin = dp(6) })

        val btns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8), 0, dp(4)) }
        btns.addView(button("📍 " + str(R.string.pos_nearby), Sig.GREEN) { showNearby() }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        btns.addView(button("📡 " + str(R.string.pos_by_tower), p.button) { showTowers() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8) })
        btns.addView(button("📊 " + str(R.string.pos_by_se), p.button) { showStats() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8) })
        content.addView(btns, mw())

        results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(results, mw())
        val tw = intent.getStringExtra("tower")
        if (tw != null) { intent.removeExtra("tower"); showTower(tw) } else showNearby()

        section(str(R.string.pos_data))
        val b2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        b2.addView(button("📥 " + str(R.string.pos_import_new), p.button) { pickFile.launch(arrayOf("*/*")) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        b2.addView(button("🗑 " + str(R.string.site_clear), 0xFF8E2A2A.toInt()) {
            AlertDialog.Builder(this).setMessage(R.string.pos_clear_confirm)
                .setPositiveButton(R.string.remove) { _, _ -> PosDb.clear(); buildContent() }
                .setNegativeButton(R.string.cancel, null).show()
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8) })
        content.addView(b2, mw())
        note(str(R.string.pos_privacy))
    }

    // ---------- lists ----------

    private fun doSearch() {
        val q = input.text.toString()
        // a tower name → that tower's shops
        if (q.isNotBlank()) {
            val towers = PosDb.byTower()
            towers.firstOrNull { it.first.equals(q.trim(), true) }?.let { showTower(it.first); return }
            val part = towers.filter { it.first.contains(q.trim(), true) }
            if (part.isNotEmpty() && PosDb.search(q).isEmpty()) { showTowers(q.trim()); return }
        }
        results.removeAllViews()
        val hits = PosDb.search(q)
        section(if (hits.isEmpty()) str(R.string.pos_none) else getString(R.string.pos_found_fmt, hits.size), results)
        val me = Monitor.freshLoc()
        hits.forEach { posRow(it, me?.let { l -> dist(l.latitude, l.longitude, it) }) }
        if (hits.size == 1) showPos(hits[0])
    }

    private fun showNearby() {
        results.removeAllViews()
        val me = Monitor.freshLoc()
        if (me == null) { section(str(R.string.pos_nearby), results); note(str(R.string.waiting_gps), results); return }
        val near = PosDb.nearby(me.latitude, me.longitude, 15)
        section(str(R.string.pos_nearby), results)
        if (near.isEmpty()) note(str(R.string.pos_none_near), results)
        near.forEach { posRow(it.pos, it.distM) }
    }

    private fun howIcon(h: Int) = when (h) { 0 -> "📄"; 1 -> "📶"; else -> "📏" }

    private fun showTowers(filter: String = "") {
        results.removeAllViews()
        val all = PosDb.byTower()
        val list = if (filter.isBlank()) all else all.filter { it.first.contains(filter, true) }
        section(getString(R.string.pos_towers_fmt, list.size), results)
        if (all.isEmpty()) { note(str(if (SiteDb.count == 0) R.string.pos_need_sites else R.string.pos_none), results); return }
        note(str(R.string.pos_tower_legend), results)
        list.forEach { (name, shops) ->
            val k = card(results)
            val st = SiteDb.byName(name)
            val telco = shops.count { it.type == "Telco" }
            k.addView(tv("📡 $name  —  " + getString(R.string.pos_count_short_fmt, shops.size), 15f, p.text, true), mw())
            val sub = listOfNotNull(st?.address?.ifBlank { null }, st?.area?.ifBlank { null }, "Telco $telco • ERS ${shops.size - telco}")
            k.addView(tv(sub.joinToString("  •  "), 12f, p.label), mw())
            k.isClickable = true
            k.setOnClickListener { showTower(name) }
        }
        val un = PosDb.unassigned()
        if (un > 0) note(getString(R.string.pos_unassigned_fmt, un), results)
    }

    private fun showTower(name: String) {
        results.removeAllViews()
        val shops = PosDb.posOfTower(name)
        val st = SiteDb.byName(name)
        val telco = shops.count { it.type == "Telco" }
        val h = card(results)
        h.addView(tv("📡 $name", 18f, p.accent, true), mw())
        st?.let { s0 ->
            if (s0.address.isNotBlank()) kvRow(h, str(R.string.pos_address), s0.address)
            if (s0.area.isNotBlank()) kvRow(h, str(R.string.pos_thana), s0.area)
            val me = Monitor.freshLoc()
            if (me != null && !s0.lat.isNaN()) {
                val d = FloatArray(1)
                android.location.Location.distanceBetween(me.latitude, me.longitude, s0.lat, s0.lon, d)
                kvRow(h, str(R.string.pos_from_you), Prefs.distance(d[0].toDouble()))
            }
        }
        kvRow(h, str(R.string.pos_total), "${shops.size}   (Telco $telco • ERS ${shops.size - telco})", Sig.GREEN)
        val bySe = shops.groupBy { it["se"].ifBlank { "—" } }.entries.sortedByDescending { it.value.size }
        kvRow(h, str(R.string.pos_se), bySe.joinToString("\n") { "${it.key}: ${it.value.size}" })
        h.addView(button("📤 " + str(R.string.pos_share_list), p.button) { shareTower(name, shops) }, mw().apply { topMargin = dp(8) })
        section(getString(R.string.pos_found_fmt, shops.size), results)
        shops.forEach { x ->
            val t = PosDb.towerOf(x)
            val k = card(results)
            k.addView(tv("🏪 " + x.name.ifBlank { x.code }, 15f, p.text, true), mw())
            val l1 = listOfNotNull(x.code, x.type, phone(x["ers"]).ifBlank { null }, x["se"].ifBlank { null }).joinToString("  •  ")
            k.addView(tv(l1, 12f, p.label), mw())
            if (x["address"].isNotBlank()) k.addView(tv("📍 " + x["address"], 13f, p.text), mw())
            val l3 = listOfNotNull(x["route"].ifBlank { null }, visitDay(x["visit"]).ifBlank { null },
                t?.let { howIcon(it.how) + (it.distM?.let { d -> " " + Prefs.distance(d) } ?: "") }).joinToString("  •  ")
            if (l3.isNotBlank()) k.addView(tv(l3, 12f, p.label), mw())
            k.isClickable = true
            k.setOnClickListener { showPos(x) }
        }
    }

    private fun shareTower(name: String, shops: List<PosDb.Pos>) {
        val sb = StringBuilder("📡 $name — ${shops.size} POS\n")
        SiteDb.byName(name)?.address?.takeIf { it.isNotBlank() }?.let { sb.append(it).append("\n") }
        shops.forEachIndexed { i, x ->
            sb.append("\n").append(i + 1).append(". ").append(x.name).append(" (").append(x.code).append(", ").append(x.type).append(")")
            phone(x["ers"]).takeIf { it.isNotBlank() }?.let { sb.append("\n   Flexi: ").append(it) }
            x["address"].takeIf { it.isNotBlank() }?.let { sb.append("\n   ").append(it) }
            x["se"].takeIf { it.isNotBlank() }?.let { sb.append("\n   SE: ").append(it) }
        }
        try {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"; putExtra(Intent.EXTRA_TEXT, sb.toString())
            }, name))
        } catch (e: Exception) { }
    }

    private fun showStats() {
        results.removeAllViews()
        section(str(R.string.pos_by_se), results)
        val k = card(results)
        var t = 0; var e = 0
        PosDb.stats().forEach { (se, tc, er) ->
            t += tc; e += er
            kvRow(k, se, "${tc + er}   (T $tc • E $er)")
        }
        kvRow(k, str(R.string.pos_total), "${t + e}   (T $t • E $e)", Sig.GREEN)
    }

    private fun dist(lat: Double, lon: Double, p0: PosDb.Pos): Double? {
        if (!p0.hasLoc) return null
        val d = FloatArray(1)
        android.location.Location.distanceBetween(lat, lon, p0.lat, p0.lon, d)
        return d[0].toDouble()
    }

    private fun posRow(x: PosDb.Pos, distM: Double?) {
        val k = card(results)
        val sig = PosDb.signals(x).joinToString("  ") { "${it.op} ${it.level}" }
        k.addView(tv(x.name.ifBlank { x.code }, 15f, p.text, true), mw())
        val sub = listOfNotNull(x.code, x.type, x["se"].ifBlank { null }, PosDb.towerOf(x)?.let { "📡 " + it.name }, distM?.let { Prefs.distance(it) },
            sig.ifBlank { null }?.let { "📶 $it" }).joinToString("  •  ")
        k.addView(tv(sub, 12f, p.label), mw())
        k.isClickable = true
        k.setOnClickListener { showPos(x) }
    }

    // ---------- detail ----------

    private fun phone(s: String): String { val d = s.filter { it.isDigit() }; return if (d.length >= 10) "0" + d.takeLast(10) else s }

    private fun visitDay(f: String): String {
        if (f.isBlank()) return ""
        val l = f.lowercase(Locale.US)
        return when {
            "sat" in l && "sun" in l -> "Everyday"
            "sat" in l -> "Sat, Mon, Wed"
            "sun" in l -> "Sun, Tue, Thu"
            "mon" in l || "wed" in l -> "Sat, Mon, Wed"
            else -> "Sun, Tue, Thu"
        }
    }

    private fun showPos(x: PosDb.Pos) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(8), dp(18), dp(8)); setBackgroundColor(p.bg) }
        fun row(k: Int, v: String) { if (v.isNotBlank() && v != "0") kvRow(box, str(k), v) }
        row(R.string.pos_code, x.code)
        row(R.string.pos_flexi, phone(x["ers"]))
        row(R.string.pos_type, x.type)
        row(R.string.pos_owner, x["owner"])
        row(R.string.pos_owner_no, phone(x["ownerNo"]))
        row(R.string.pos_contact, x["contact"])
        row(R.string.pos_address, x["address"])
        row(R.string.pos_thana, x["thana"])
        row(R.string.pos_se, x["se"])
        PosDb.towerOf(x)?.let { t ->
            row(R.string.pos_tower, howIcon(t.how) + " " + t.name + (t.distM?.let { " • " + Prefs.distance(it) } ?: "") +
                "\n" + str(when (t.how) { 0 -> R.string.pos_how_report; 1 -> R.string.pos_how_measured; else -> R.string.pos_how_nearest }))
        }
        row(R.string.pos_route, listOf(x["route"], x["routeCode"]).filter { it.isNotBlank() }.joinToString(" • "))
        row(R.string.pos_visit, visitDay(x["visit"]))
        row(R.string.pos_status, listOf("Retailer" to x["retailer"], "ERS" to x["ersSt"], "Telco" to x["telco"], "SC" to x["sc"], "MFS" to x["mfs"])
            .filter { it.second.isNotBlank() }.joinToString("\n") { "${it.first}: ${it.second}" })

        // network at the shop
        section(str(R.string.pos_network), box)
        val me = Monitor.freshLoc()
        if (x.hasLoc) {
            me?.let { l -> dist(l.latitude, l.longitude, x)?.let { kvRow(box, str(R.string.pos_from_you), Prefs.distance(it)) } }
            SiteDb.nearestTo(x.lat, x.lon).firstOrNull()?.let { m ->
                kvRow(box, str(R.string.pos_near_site), m.site.name + "  •  " + Prefs.distance(m.distM))
            }
        } else kvRow(box, str(R.string.pos_location), str(R.string.pos_no_loc), p.label)
        val sigs = PosDb.signals(x)
        if (sigs.isEmpty()) note(str(R.string.pos_no_signal), box)
        val tf = SimpleDateFormat("d MMM HH:mm", Locale.getDefault())
        sigs.forEach { s ->
            kvRow(box, s.op + " " + s.tech, "${s.level} dBm" + (s.qual?.let { " / $it dB" } ?: "") + "  •  " + tf.format(Date(s.t)), Sig.color(s.tech, s.level))
        }

        val d = AlertDialog.Builder(this)
            .setTitle("🏪 " + x.name.ifBlank { x.code })
            .setView(ScrollView(this).apply { addView(box) })
            .setNegativeButton(R.string.cancel, null)
        val ownerNo = phone(x["ownerNo"]).ifBlank { phone(x["ers"]) }
        if (ownerNo.length >= 11) d.setPositiveButton(R.string.pos_call) { _, _ ->
            try { startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$ownerNo"))) } catch (e: Exception) { }
        }
        if (x.hasLoc) d.setNeutralButton(R.string.pos_map) { _, _ ->
            val u = Uri.parse("geo:${x.lat},${x.lon}?q=${x.lat},${x.lon}(" + Uri.encode(x.name.ifBlank { x.code }) + ")")
            try { startActivity(Intent(Intent.ACTION_VIEW, u)) }
            catch (e: Exception) {
                try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://maps.google.com/?q=${x.lat},${x.lon}"))) } catch (e2: Exception) { }
            }
        }
        d.show()
    }

    // ---------- import ----------

    private fun runImport(uri: Uri) {
        var display = "file"
        try {
            contentResolver.query(uri, null, null, null, null)?.use { c ->
                val col = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (col >= 0 && c.moveToFirst()) display = c.getString(col) ?: display
            }
        } catch (e: Exception) { }
        Toast.makeText(this, R.string.site_importing, Toast.LENGTH_SHORT).show()
        Thread {
            val msg = try {
                val r = PosDb.importFile(uri, display)
                getString(R.string.pos_import_ok_fmt, r.count, r.withLocation, r.sheet)
            } catch (e: Exception) {
                getString(R.string.site_import_fail_fmt, e.message ?: e.javaClass.simpleName)
            }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                AlertDialog.Builder(this).setTitle(R.string.hub_pos).setMessage(msg).setPositiveButton(android.R.string.ok, null).show()
                buildContent()
            }
        }.start()
    }
}
