package com.abusaeed.netpulse

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * One-file backup of everything the user built up on the phone: site list,
 * confirmed towers, cell names, tower estimates, POS list and the signal at
 * each shop, settings, history, speed tests, security events (and optionally
 * drive-test logs). Restore it on the same or another phone.
 */
object Backup {

    private val PREFS = listOf(
        "settings", "cell_names", "cell_towers", "site_db", "site_links", "site_estimates",
        "pos_db", "pos_signal", "known_cells",
    )
    private val FILES = listOf("site_db.tsv", "pos_db.tsv", "speedtests.csv", "security.csv")
    private val DIRS = listOf("history", "sites")
    private const val MAGIC = "netpulse-backup"

    data class Summary(val prefs: Int, val files: Int, val bytes: Long)

    private fun logsDir(ctx: Context) = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "logs")

    // ---------- backup ----------

    /** Blocking — run on a background thread. */
    fun export(ctx: Context, uri: Uri, withLogs: Boolean): Summary {
        val app = ctx.applicationContext
        var nFiles = 0
        var bytes = 0L
        val out = app.contentResolver.openOutputStream(uri, "w") ?: throw Exception("Could not create the file")
        ZipOutputStream(out.buffered()).use { z ->
            // preferences as typed JSON
            val root = JSONObject().put("magic", MAGIC).put("version", 1).put("created", System.currentTimeMillis())
                .put("app", try { app.packageManager.getPackageInfo(app.packageName, 0).versionName ?: "" } catch (e: Exception) { "" })
            val prefs = JSONObject()
            PREFS.forEach { name ->
                val o = JSONObject()
                app.getSharedPreferences(name, Context.MODE_PRIVATE).all.forEach { (k, v) ->
                    val e = JSONObject()
                    when (v) {
                        is String -> e.put("t", "s").put("v", v)
                        is Int -> e.put("t", "i").put("v", v)
                        is Long -> e.put("t", "l").put("v", v)
                        is Float -> e.put("t", "f").put("v", v.toDouble())
                        is Boolean -> e.put("t", "b").put("v", v)
                        is Set<*> -> e.put("t", "ss").put("v", JSONArray(v.map { it.toString() }))
                        else -> return@forEach
                    }
                    o.put(k, e)
                }
                prefs.put(name, o)
            }
            root.put("prefs", prefs)
            z.putNextEntry(ZipEntry("prefs.json"))
            z.write(root.toString().toByteArray(Charsets.UTF_8))
            z.closeEntry()

            fun add(f: File, entry: String) {
                if (!f.isFile) return
                z.putNextEntry(ZipEntry(entry))
                f.inputStream().use { it.copyTo(z) }
                z.closeEntry()
                nFiles++; bytes += f.length()
            }
            FILES.forEach { add(File(app.filesDir, it), "files/$it") }
            DIRS.forEach { d -> File(app.filesDir, d).listFiles()?.forEach { add(it, "files/$d/${it.name}") } }
            if (withLogs) logsDir(app).listFiles()?.forEach { add(it, "logs/${it.name}") }
        }
        return Summary(PREFS.size, nFiles, bytes)
    }

    // ---------- restore ----------

    /** Blocking — run on a background thread. The app must restart afterwards. */
    fun restore(ctx: Context, uri: Uri): Summary {
        val app = ctx.applicationContext
        val inp = app.contentResolver.openInputStream(uri) ?: throw Exception("Could not open the file")
        val tmp = File(app.cacheDir, "restore").apply { deleteRecursively(); mkdirs() }
        var prefsJson: String? = null
        ZipInputStream(inp.buffered()).use { z ->
            var e = z.nextEntry
            while (e != null) {
                val name = e.name
                if (!e.isDirectory && !name.contains("..")) {
                    if (name == "prefs.json") prefsJson = z.readBytes().toString(Charsets.UTF_8)
                    else if (name.startsWith("files/") || name.startsWith("logs/")) {
                        val f = File(tmp, name)
                        f.parentFile?.mkdirs()
                        f.outputStream().use { z.copyTo(it) }
                    }
                }
                e = z.nextEntry
            }
        }
        val root = try { JSONObject(prefsJson ?: "") } catch (ex: Exception) { null }
        if (root == null || root.optString("magic") != MAGIC) {
            tmp.deleteRecursively()
            throw Exception("This is not a NetPulse backup file")
        }

        // preferences
        val prefs = root.getJSONObject("prefs")
        PREFS.forEach { name ->
            val o = prefs.optJSONObject(name) ?: return@forEach
            val ed = app.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear()
            o.keys().forEach { k ->
                val e = o.getJSONObject(k)
                when (e.optString("t")) {
                    "s" -> ed.putString(k, e.getString("v"))
                    "i" -> ed.putInt(k, e.getInt("v"))
                    "l" -> ed.putLong(k, e.getLong("v"))
                    "f" -> ed.putFloat(k, e.getDouble("v").toFloat())
                    "b" -> ed.putBoolean(k, e.getBoolean("v"))
                    "ss" -> {
                        val a = e.getJSONArray("v")
                        ed.putStringSet(k, (0 until a.length()).map { a.getString(it) }.toSet())
                    }
                }
            }
            ed.commit()
        }

        // files: replace the backed-up kinds only
        var n = 0
        var bytes = 0L
        val tf = File(tmp, "files")
        if (tf.isDirectory) {
            FILES.forEach { File(app.filesDir, it).delete() }
            DIRS.forEach { File(app.filesDir, it).deleteRecursively() }
            tf.walkTopDown().filter { it.isFile }.forEach { f ->
                val dest = File(app.filesDir, f.relativeTo(tf).path)
                dest.parentFile?.mkdirs()
                f.copyTo(dest, overwrite = true); n++; bytes += f.length()
            }
        }
        val tl = File(tmp, "logs")
        if (tl.isDirectory) {
            val ld = logsDir(app).apply { mkdirs() }
            tl.listFiles()?.forEach { f -> f.copyTo(File(ld, f.name), overwrite = true); n++; bytes += f.length() }
        }
        tmp.deleteRecursively()
        return Summary(prefs.length(), n, bytes)
    }
}
