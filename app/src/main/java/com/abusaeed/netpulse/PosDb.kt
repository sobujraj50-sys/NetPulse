package com.abusaeed.netpulse

import android.content.Context
import android.location.Location
import android.net.Uri
import java.io.File
import java.util.Locale

/**
 * Retailer (POS) list imported from the distributor's "Retailer Profile Report"
 * (.xlsx / .csv). Search by POS code / Flexi (ERS) number / name, nearby shops,
 * and the network signal measured while standing at each shop.
 * Everything stays on the phone.
 */
object PosDb {

    /** Field order in storage. */
    private val FIELDS = listOf(
        "pos" to listOf("POSCODE"),
        "name" to listOf("POSNAME", "NAME", "RETAILERNAME"),
        "ers" to listOf("ERSNO", "ERSMSISDN", "FLEXINO", "FLEXI"),
        "owner" to listOf("OWNERNAME"),
        "ownerNo" to listOf("OWNERCONTACTNO", "OWNERNO"),
        "contact" to listOf("CONTACTPERSON"),
        "address" to listOf("ADDRESS", "ADRESS"),
        "se" to listOf("PARTNERNAMESE", "SENAME"),
        "seNo" to listOf("SEERSMSISDN", "SEMSISDN"),
        "route" to listOf("ROUTE", "ROUTENAME"),
        "routeCode" to listOf("ROUTECODE"),
        "visit" to listOf("ROUTEFREQUENCY", "VISITDAY"),
        "thana" to listOf("THANA", "UPAZILA"),
        "posType" to listOf("POSTYPE"),
        "category" to listOf("POSCATEGORY"),
        "retailer" to listOf("RETAILERSTATUS"),
        "ersSt" to listOf("ERSSTATUS"),
        "telco" to listOf("TELCOSTATUS"),
        "sc" to listOf("SCSTATUS"),
        "mfs" to listOf("MFSSTATUS"),
        "lat" to listOf("LATITUDE", "LAT"),
        "lon" to listOf("LONGITUDE", "LON", "LONG", "LNG"),
        "bts" to listOf("BTSCODE", "BTSNAME", "BTSID", "BTS", "SITECODE", "SITENAME", "SITEID", "TOWER"),
    )
    private val IDX = FIELDS.mapIndexed { i, f -> f.first to i }.toMap()

    class Pos(private val v: List<String>) {
        operator fun get(k: String): String = v.getOrNull(IDX[k] ?: -1) ?: ""
        val code get() = this["pos"]
        val name get() = this["name"]
        val lat: Double = this["lat"].toDoubleOrNull()?.takeIf { it != 0.0 && it in -90.0..90.0 } ?: Double.NaN
        val lon: Double = this["lon"].toDoubleOrNull()?.takeIf { it != 0.0 && it in -180.0..180.0 } ?: Double.NaN
        val hasLoc get() = !lat.isNaN() && !lon.isNaN()
        /** Same rule as the Excel / bot: Telco when TELCO_STATUS is active, else ERS. */
        val type: String get() {
            val typ = this["posType"].replace("|| ", "|").uppercase(Locale.US)
            val cat = this["category"].replace("|| ", "|").uppercase(Locale.US)
            return when {
                typ == "SC" && this["retailer"].equals("ACTIVE", true) -> "SC"
                cat in setOf("BRAND PROMOTER|SC", "ESE|SC", "SC|SE PCO") -> "SEPCO"
                this["telco"].equals("ACTIVE", true) -> "Telco"
                else -> "ERS"
            }
        }
        fun row() = v
    }

    data class Near(val pos: Pos, val distM: Double)
    data class Signal(val op: String, val tech: String, val level: Int, val qual: Int?, val t: Long, val site: String, val cell: String)


    private lateinit var app: Context
    private var list: List<Pos> = emptyList()

    private fun file() = File(app.filesDir, "pos_db.tsv")
    private fun prefs() = app.getSharedPreferences("pos_db", Context.MODE_PRIVATE)
    private fun sigPrefs() = app.getSharedPreferences("pos_signal", Context.MODE_PRIVATE)

    fun init(ctx: Context) {
        if (::app.isInitialized) return
        app = ctx.applicationContext
        load()
    }

    val count get() = list.size

    fun reload() { if (::app.isInitialized) load() }
    val all: List<Pos> get() = list
    val source get() = prefs().getString("source", "") ?: ""
    val importedAt get() = prefs().getLong("at", 0L)

    private fun load() {
        towerCache = null
        val f = file()
        list = if (!f.exists()) emptyList() else try {
            f.readLines().filter { it.isNotBlank() }.map { Pos(it.split('\t')) }
        } catch (e: Exception) { emptyList() }
    }

    fun clear() {
        file().delete(); prefs().edit().clear().apply(); sigPrefs().edit().clear().apply(); load()
    }

    // ---------- POS ↔ tower ----------

    /** How the tower was decided: 0 = report column, 1 = measured at the shop, 2 = nearest site. */
    data class Tower(val name: String, val how: Int, val distM: Double?) {
        val site: SiteDb.Site? get() = SiteDb.byName(name)
    }

    private var towerCache: Map<String, Tower>? = null

    fun invalidateTowers() { towerCache = null }

    private fun computeTowers(): Map<String, Tower> {
        val measured = HashMap<String, String>()
        sigPrefs().all.forEach { (k, v) ->
            val site = v.toString().split('|').getOrNull(4).orEmpty()
            if (site.isNotEmpty()) measured[k.substringBefore('|')] = site
        }
        val out = HashMap<String, Tower>()
        list.forEach { x ->
            val dist = if (x.hasLoc) SiteDb.nearestTo(x.lat, x.lon).firstOrNull() else null
            val t = when {
                x["bts"].isNotBlank() -> Tower(x["bts"], 0, null)
                measured[x.code] != null -> Tower(measured[x.code]!!, 1, SiteDb.byName(measured[x.code]!!)?.let { st ->
                    if (x.hasLoc && !st.lat.isNaN()) FloatArray(1).also { d -> Location.distanceBetween(x.lat, x.lon, st.lat, st.lon, d) }[0].toDouble() else null })
                dist != null && dist.distM <= 15_000 -> Tower(dist.site.name, 2, dist.distM)
                else -> null
            }
            if (t != null) out[x.code] = t
        }
        return out
    }

    private fun towers(): Map<String, Tower> = towerCache ?: computeTowers().also { towerCache = it }

    fun towerOf(x: Pos): Tower? = towers()[x.code]

    /** Tower name → its shops, biggest first. */
    fun byTower(): List<Pair<String, List<Pos>>> {
        val t = towers()
        return list.filter { t[it.code] != null }.groupBy { t[it.code]!!.name }
            .entries.sortedWith(compareByDescending<Map.Entry<String, List<Pos>>> { it.value.size }.thenBy { it.key })
            .map { it.key to it.value }
    }

    fun posOfTower(name: String): List<Pos> {
        val t = towers()
        return list.filter { t[it.code]?.name.equals(name, true) }
            .sortedBy { t[it.code]?.distM ?: 0.0 }
    }

    fun unassigned(): Int { val t = towers(); return list.count { t[it.code] == null } }

    // ---------- search ----------

    private fun last10(s: String): String { val d = s.filter { it.isDigit() }; return if (d.length >= 10) d.takeLast(10) else "" }

    fun search(q0: String, limit: Int = 40): List<Pos> {
        val q = q0.trim()
        if (q.isEmpty()) return emptyList()
        val compact = q.replace(" ", "")
        if (Regex("^[Bb][Dd]\\d{3,}$").matches(compact)) {
            val c = compact.uppercase(Locale.US)
            list.firstOrNull { it.code.equals(c, true) }?.let { return listOf(it) }
            return list.filter { it.code.uppercase(Locale.US).startsWith(c) }.take(limit)
        }
        val digits = q.filter { it.isDigit() }
        if (digits.length >= 10 && digits.length == q.count { it.isLetterOrDigit() }) {
            val k = last10(digits)
            return list.filter { last10(it["ers"]) == k || last10(it["ownerNo"]) == k }.take(limit)
        }
        if (digits.length in 4..9 && digits.length == q.count { it.isLetterOrDigit() })
            return list.filter { it["ers"].filter { c -> c.isDigit() }.contains(digits) || it.code.contains(digits) }.take(limit)
        val s = q.lowercase(Locale.ROOT)
        return list.filter {
            it.name.lowercase(Locale.ROOT).contains(s) || it["owner"].lowercase(Locale.ROOT).contains(s) ||
                it["address"].lowercase(Locale.ROOT).contains(s) || it["route"].lowercase(Locale.ROOT).contains(s)
        }.take(limit)
    }

    fun nearby(lat: Double, lon: Double, limit: Int = 15, maxM: Double = 5000.0): List<Near> {
        val d = FloatArray(1)
        return list.asSequence().filter { it.hasLoc }.map {
            Location.distanceBetween(lat, lon, it.lat, it.lon, d); Near(it, d[0].toDouble())
        }.filter { it.distM <= maxM }.sortedBy { it.distM }.take(limit).toList()
    }

    fun stats(): List<Triple<String, Int, Int>> {
        val m = LinkedHashMap<String, IntArray>()
        list.forEach {
            val k = it["se"].ifBlank { "—" }
            val a = m.getOrPut(k) { IntArray(2) }
            if (it.type == "Telco") a[0]++ else a[1]++
        }
        return m.entries.sortedBy { it.key }.map { Triple(it.key, it.value[0], it.value[1]) }
    }

    // ---------- signal at the shop ----------

    private var lastCheck = 0L

    /** Called every update: when the user is within 40 m of a shop, remember the signal there. */
    fun record(s: Snapshot?, loc: Location?) {
        if (list.isEmpty() || s == null || loc == null || loc.accuracy > 40f) return
        val now = System.currentTimeMillis()
        if (now - lastCheck < 5000) return
        lastCheck = now
        val c = s.serving ?: return
        val level = c.level ?: return
        val near = nearby(loc.latitude, loc.longitude, 1, 40.0).firstOrNull() ?: return
        val op = Operators.find(c.mcc, c.mnc)?.short ?: s.operatorName.ifBlank { "?" }
        val key = near.pos.code + "|" + op
        val site = SiteDb.siteFor(c)?.name ?: ""
        sigPrefs().edit().putString(key, "${c.tech}|$level|${c.qual ?: ""}|$now|$site|${SiteFinder.siteLabel(c)}").apply()
        if (site.isNotEmpty()) towerCache = null
    }

    fun signals(p: Pos): List<Signal> = sigPrefs().all.mapNotNull { (k, v) ->
        if (!k.startsWith(p.code + "|")) return@mapNotNull null
        val a = v.toString().split('|')
        val lvl = a.getOrNull(1)?.toIntOrNull() ?: return@mapNotNull null
        Signal(k.substringAfter('|'), a.getOrNull(0) ?: "", lvl, a.getOrNull(2)?.toIntOrNull(), a.getOrNull(3)?.toLongOrNull() ?: 0L,
            a.getOrNull(4) ?: "", a.getOrNull(5) ?: "")
    }.sortedBy { it.op }

    fun signalCount(): Int = sigPrefs().all.keys.map { it.substringBefore('|') }.toSet().size

    // ---------- import ----------

    data class ImportResult(val count: Int, val withLocation: Int, val sheet: String)

    private fun norm(s: String) = s.uppercase(Locale.US).replace(Regex("[^A-Z0-9]"), "")

    /** Blocking — call from a background thread. */
    fun importFile(uri: Uri, displayName: String): ImportResult {
        val bytes = app.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw Exception("Could not open the file")
        if (bytes.size > 60_000_000) throw Exception("File is too large")
        val tables = SiteDb.readTables(bytes)
        var best: Triple<String, List<List<String>>, IntArray>? = null
        for ((sheet, rows) in tables) {
            for (hi in 0 until minOf(rows.size, 15)) {
                val h = rows[hi].map { norm(it) }
                if ("POSCODE" !in h) continue
                val cols = IntArray(FIELDS.size) { i -> FIELDS[i].second.firstNotNullOfOrNull { n -> h.indexOf(n).takeIf { it >= 0 } } ?: -1 }
                val data = rows.drop(hi + 1).filter { r -> r.getOrNull(cols[0])?.isNotBlank() == true }
                if (data.size > (best?.second?.size ?: 0)) best = Triple(sheet, data, cols)
                break
            }
        }
        val (sheet, data, cols) = best ?: throw Exception("No POS_CODE column found. Use the Retailer Profile Report export.")
        fun cl(s: String) = s.replace('\t', ' ').replace('\r', ' ').replace('\n', ' ')
            .replace("​", "").replace("‌", "").replace("‍", "").replace("﻿", "").trim()
        val out = data.map { r -> FIELDS.indices.joinToString("\t") { i -> if (cols[i] >= 0) cl(r.getOrNull(cols[i]) ?: "") else "" } }
            .distinctBy { it.substringBefore('\t').uppercase(Locale.US) }
        file().writeText(out.joinToString("\n") + "\n")
        prefs().edit().putString("source", displayName).putLong("at", System.currentTimeMillis()).apply()
        load()
        towerCache = null
        return ImportResult(list.size, list.count { it.hasLoc }, sheet)
    }
}
