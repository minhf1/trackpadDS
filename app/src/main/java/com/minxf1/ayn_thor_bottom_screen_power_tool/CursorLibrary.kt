package com.minxf1.ayn_thor_bottom_screen_power_tool

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Looper
import android.util.Base64
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID

/** Metadata for one stored custom cursor. Hotspot is normalized 0..1 over the image rectangle. */
data class CursorEntry(
    val id: String,
    val name: String,
    val hotX: Float = 0.5f,
    val hotY: Float = 0.5f,
    val tint: Boolean = false
)

internal data class ParsedCursor(val sourceId: String, val entry: CursorEntry, val bytes: ByteArray, val sha: String)

internal class ParsedCursorBackup(val entries: List<ParsedCursor>)

internal class CursorRestore(
    /** Backup id to local id. */
    val idMap: Map<String, String>,
    val changed: Boolean,
    private val undo: () -> Unit
) {
    fun rollback() = undo()
}

/**
 * Private, bounded store of user cursor images. Original bytes live in internal storage, metadata in a
 * dedicated preference file. All mutations are serialized across instances. Methods that decode images
 * or read from content providers must not run on the main thread.
 */
class CursorLibrary(context: Context) {
    private val app = context.applicationContext
    private val meta = app.getSharedPreferences(META_STORE, Context.MODE_PRIVATE)
    private val dir get() = File(app.filesDir, DIR_NAME)

    private class Record(val entry: CursorEntry, val size: Int, val sha: String, val origin: String?) {
        fun same(other: Record) = entry == other.entry && size == other.size && sha == other.sha && origin == other.origin
    }

    fun list(): List<CursorEntry> = synchronized(lock) {
        readRecords().filter { fileFor(it.entry.id).isFile }.map { it.entry }
    }

    internal fun contains(id: String): Boolean = synchronized(lock) {
        validId(id) && readRecords().any { it.entry.id == id } && fileFor(id).isFile
    }

    fun load(id: String): Bitmap {
        requireBackground()
        require(validId(id)) { "Invalid cursor id" }
        val bytes = synchronized(lock) {
            val record = readRecords().firstOrNull { it.entry.id == id }
                ?: throw NoSuchElementException("Unknown cursor")
            val data = runCatching { fileFor(id).readBytes() }.getOrElse { throw IOException("Cursor data missing") }
            if (data.size != record.size || sha256(data) != record.sha) throw IOException("Cursor data damaged")
            data
        }
        return CursorDecoder.decode(bytes)
    }

    fun importImage(uri: Uri, name: String): CursorEntry {
        requireBackground()
        val bytes = readBounded(checkNotNull(app.contentResolver.openInputStream(uri)) { "Cannot open image" })
        CursorDecoder.decode(bytes).recycle()
        return synchronized(lock) {
            sweep()
            val records = readRecords()
            require(records.size < MAX_ENTRIES) { "Cursor library is full" }
            require(records.sumOf { it.size } + bytes.size <= MAX_TOTAL_BYTES) { "Cursor library storage limit reached" }
            val id = newId(records.map { it.entry.id }.toSet())
            val entry = CursorEntry(id, cleanName(name))
            val file = writeFile(id, bytes)
            try {
                commit(records + Record(entry, bytes.size, sha256(bytes), null))
            } catch (t: Throwable) {
                file.delete()
                throw t
            }
            entry
        }
    }

    fun update(entry: CursorEntry) {
        val updated = entry.copy(name = cleanName(entry.name), hotX = unit(entry.hotX), hotY = unit(entry.hotY))
        synchronized(lock) {
            val records = readRecords()
            val index = records.indexOfFirst { it.entry.id == entry.id }
            if (index < 0) throw NoSuchElementException("Unknown cursor")
            val old = records[index]
            commit(records.toMutableList().also { it[index] = Record(updated, old.size, old.sha, old.origin) })
            bumpRevision(clearIf = null)
        }
    }

    fun delete(id: String) {
        synchronized(lock) {
            sweep()
            val records = readRecords()
            val removed = records.any { it.entry.id == id }
            if (removed) {
                commit(records.filter { it.entry.id != id })
                if (validId(id)) fileFor(id).delete()
            }
            val active = app.getSharedPreferences(Stores.UI, Context.MODE_PRIVATE).getString(CURSOR_ASSET_KEY, "")
            if (removed || active == id) bumpRevision(clearIf = id)
        }
    }

    // ---- Backup support -------------------------------------------------------------------------------

    internal fun exportJson(): JSONObject = synchronized(lock) {
        val entries = JSONArray()
        for (record in readRecords()) {
            val data = runCatching { fileFor(record.entry.id).readBytes() }.getOrNull() ?: continue
            if (data.size != record.size || sha256(data) != record.sha) continue
            val e = record.entry
            entries.put(
                JSONObject().put("id", e.id).put("name", e.name).put("hotX", e.hotX.toDouble())
                    .put("hotY", e.hotY.toDouble()).put("tint", e.tint)
                    .put("data", Base64.encodeToString(data, Base64.NO_WRAP))
            )
        }
        JSONObject().put("version", BACKUP_VERSION).put("entries", entries)
    }

    /** Merges parsed entries. Fails before any mutation if limits would be exceeded. */
    internal fun restore(parsed: ParsedCursorBackup): CursorRestore = synchronized(lock) {
        sweep()
        val oldRaw = meta.getString(RECORDS_KEY, null)
        val records = readRecords().toMutableList()
        val idMap = linkedMapOf<String, String>()
        val pending = mutableListOf<Pair<String, ByteArray>>()
        val taken = records.map { it.entry.id }.toMutableSet().apply { parsed.entries.forEach { add(it.sourceId) } }
        val reserved = records.map { it.entry.id }.toSet()
        var changed = false
        for (imp in parsed.entries) {
            val index = records.indexOfFirst { it.sha == imp.sha && (it.entry.id == imp.sourceId || it.origin == imp.sourceId) }
            if (index >= 0) {
                val old = records[index]
                val updated = Record(imp.entry.copy(id = old.entry.id), old.size, old.sha, old.origin)
                if (!updated.same(old)) {
                    records[index] = updated
                    changed = true
                }
                idMap[imp.sourceId] = old.entry.id
            } else {
                val localId = if (imp.sourceId !in reserved && records.none { it.entry.id == imp.sourceId } &&
                    !fileFor(imp.sourceId).exists()) imp.sourceId else newId(taken)
                taken += localId
                records += Record(imp.entry.copy(id = localId), imp.bytes.size, imp.sha, imp.sourceId.takeIf { localId != imp.sourceId })
                pending += localId to imp.bytes
                idMap[imp.sourceId] = localId
                changed = true
            }
        }
        require(records.size <= MAX_ENTRIES) { "Cursor library would exceed $MAX_ENTRIES entries" }
        require(records.sumOf { it.size } <= MAX_TOTAL_BYTES) { "Cursor library would exceed storage limit" }
        val created = mutableListOf<File>()
        try {
            for ((id, bytes) in pending) created += writeFile(id, bytes)
            if (changed) commit(records)
        } catch (t: Throwable) {
            created.forEach { it.delete() }
            putRaw(oldRaw)
            throw t
        }
        CursorRestore(idMap, changed) {
            synchronized(lock) {
                putRaw(oldRaw)
                created.forEach { it.delete() }
            }
        }
    }

    // ---- Storage helpers (call under lock) -------------------------------------------------------------

    private fun fileFor(id: String) = File(dir, "$id.img")

    private fun readRecords(): List<Record> {
        val raw = meta.getString(RECORDS_KEY, null) ?: return emptyList()
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val seen = mutableSetOf<String>()
        val result = mutableListOf<Record>()
        for (i in 0 until array.length()) {
            runCatching {
                val o = array.getJSONObject(i)
                val id = o.getString("id")
                require(validId(id) && seen.add(id))
                val hx = o.getDouble("hotX").toFloat()
                val hy = o.getDouble("hotY").toFloat()
                require(hx.isFinite() && hy.isFinite())
                val sha = o.getString("sha")
                val origin = if (o.has("origin")) o.getString("origin").takeIf { validId(it) } else null
                result += Record(
                    CursorEntry(id, cleanName(o.getString("name")), hx.coerceIn(0f, 1f), hy.coerceIn(0f, 1f), o.getBoolean("tint")),
                    o.getInt("size"), sha, origin
                )
            }
        }
        return result
    }

    // KTX edit(commit = true) discards the commit result; durability failures must be detected here.
    @Suppress("UseKtx", "ApplySharedPref")
    private fun commit(records: List<Record>) {
        val array = JSONArray()
        for (r in records) {
            val o = JSONObject().put("id", r.entry.id).put("name", r.entry.name)
                .put("hotX", r.entry.hotX.toDouble()).put("hotY", r.entry.hotY.toDouble())
                .put("tint", r.entry.tint).put("size", r.size).put("sha", r.sha)
            r.origin?.let { o.put("origin", it) }
            array.put(o)
        }
        val previous = meta.getString(RECORDS_KEY, null)
        if (!meta.edit().putString(RECORDS_KEY, array.toString()).commit()) {
            putRaw(previous)
            throw IOException("Cannot save cursor library")
        }
    }

    private fun putRaw(raw: String?) {
        meta.edit(commit = true) { if (raw == null) remove(RECORDS_KEY) else putString(RECORDS_KEY, raw) }
    }

    private fun writeFile(id: String, bytes: ByteArray): File {
        val folder = dir
        if (!folder.isDirectory && !folder.mkdirs() && !folder.isDirectory) throw IOException("Cannot create library")
        val target = fileFor(id)
        val temp = File(folder, "$id.tmp")
        try {
            FileOutputStream(temp).use { out ->
                out.write(bytes)
                out.fd.sync()
            }
            if (!temp.renameTo(target)) throw IOException("Cannot store cursor")
        } catch (t: Throwable) {
            temp.delete()
            target.takeIf { !readRecords().any { r -> r.entry.id == id } }?.delete()
            throw t
        }
        return target
    }

    /** Removes files and temporaries no record refers to, e.g. after an interrupted write. */
    private fun sweep() {
        val known = readRecords().map { "${it.entry.id}.img" }.toSet()
        dir.listFiles()?.forEach { if (it.name !in known) it.delete() }
    }

    private fun newId(taken: Set<String>): String {
        while (true) {
            val id = UUID.randomUUID().toString()
            if (id !in taken && !fileFor(id).exists()) return id
        }
    }

    private fun bumpRevision(clearIf: String?) {
        val ui = app.getSharedPreferences(Stores.UI, Context.MODE_PRIVATE)
        val next = ui.getInt(CURSOR_REVISION_KEY, 0).let { if (it >= Int.MAX_VALUE - 1 || it < 0) 1 else it + 1 }
        ui.edit(commit = true) {
            if (clearIf != null && ui.getString(CURSOR_ASSET_KEY, "") == clearIf) remove(CURSOR_ASSET_KEY)
            putInt(CURSOR_REVISION_KEY, next)
        }
    }

    companion object {
        const val MAX_ENTRIES = 16
        const val MAX_TOTAL_BYTES = 6 * 1024 * 1024
        const val BACKUP_VERSION = 1
        internal const val META_STORE = "cursor_library_store"
        internal const val DIR_NAME = "cursor_library"
        private const val RECORDS_KEY = "records"
        private const val MAX_NAME = 40
        private val ID_PATTERN = Regex("[A-Za-z0-9_-]{1,64}")
        private val lock = Any()

        internal fun validId(id: String) = ID_PATTERN.matches(id)

        internal fun cleanName(raw: String): String {
            val label = raw.substringAfterLast('/').substringAfterLast('\\')
            val cleaned = label.filter { !it.isISOControl() && it.code !in 0x202A..0x202E && it.code !in 0x2066..0x2069 }
                .replace(Regex("\\s+"), " ").trim().take(MAX_NAME).trim()
            return cleaned.ifEmpty { "Cursor" }
        }

        private fun unit(v: Float): Float {
            require(v.isFinite()) { "Hotspot must be finite" }
            return v.coerceIn(0f, 1f)
        }

        internal fun requireBackground() {
            check(Looper.getMainLooper().thread != Thread.currentThread()) { "Cursor image work must not run on the main thread" }
        }

        private fun sha256(bytes: ByteArray) =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        private fun readBounded(stream: InputStream): ByteArray = stream.use {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val n = it.read(buffer)
                if (n < 0) break
                require(out.size() + n <= CursorDecoder.MAX_BYTES) { "Image is too large" }
                out.write(buffer, 0, n)
            }
            require(out.size() > 0) { "Image is empty" }
            out.toByteArray()
        }

        /** Validates a backup section without touching storage. Decoding requires a background thread. */
        internal fun parseBackup(section: JSONObject): ParsedCursorBackup {
            requireBackground()
            val version = section.get("version")
            require(version is Int && version == BACKUP_VERSION) { "Unsupported cursor library version" }
            val array = section.getJSONArray("entries")
            require(array.length() <= MAX_ENTRIES) { "Too many cursors" }
            val ids = mutableSetOf<String>()
            var total = 0
            val parsed = (0 until array.length()).map { i ->
                val o = array.getJSONObject(i)
                val id = o.getString("id")
                require(validId(id) && ids.add(id)) { "Invalid cursor id" }
                val hx = o.get("hotX")
                val hy = o.get("hotY")
                require(hx is Number && hy is Number) { "Invalid hotspot" }
                require(o.get("tint") is Boolean) { "Invalid tint" }
                val encoded = o.getString("data")
                require(encoded.length <= CursorDecoder.MAX_BYTES / 3 * 4 + 8) { "Image is too large" }
                val bytes = try {
                    Base64.decode(encoded, Base64.NO_WRAP)
                } catch (e: IllegalArgumentException) {
                    throw IllegalArgumentException("Invalid image data")
                }
                require(bytes.isNotEmpty() && bytes.size <= CursorDecoder.MAX_BYTES) { "Invalid image size" }
                total += bytes.size
                require(total <= MAX_TOTAL_BYTES) { "Cursors exceed storage limit" }
                CursorDecoder.decode(bytes).recycle()
                val entry = CursorEntry(
                    id, cleanName(o.getString("name")), unit(hx.toFloat()), unit(hy.toFloat()), o.getBoolean("tint")
                )
                ParsedCursor(id, entry, bytes, sha256(bytes))
            }
            return ParsedCursorBackup(parsed)
        }
    }
}
