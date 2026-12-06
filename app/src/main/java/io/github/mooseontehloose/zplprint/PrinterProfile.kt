package io.github.mooseontehloose.zplprint

import android.content.Context
import io.github.mooseontehloose.zplprint.zpl.ZplOptions
import java.util.UUID

/** A saved printer: where it is, and the label stock and settings it uses. */
data class PrinterProfile(
    val id: String,
    var name: String,
    var host: String,
    var port: Int = 9100,
    var labelSizeId: String = LabelSize.DEFAULT.id,
    /** ZPL darkness 0-30. */
    var darkness: Int = 15,
    /** Print upside down (^POI), as LPrint does. */
    var rotate180: Boolean = true,
) {
    var labelSize: LabelSize
        get() = LabelSize.byId(labelSizeId)
        set(v) { labelSizeId = v.id }

    val isConfigured: Boolean get() = host.isNotBlank()
    val address: String get() = "$host:$port"

    fun client() = PrinterClient(host, port)
    fun zplOptions() = ZplOptions(darkness = darkness, rotate180 = rotate180)

    override fun toString() = name
}

/**
 * The saved printers, in the order they were added, and which one is the
 * default. Each field is its own preference key ("p.<id>.host" and so on).
 */
class PrinterStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("printers", Context.MODE_PRIVATE)

    private var order: List<String>
        get() = prefs.getString("order", "")!!.split(',').filter { it.isNotEmpty() }
        set(v) = prefs.edit().putString("order", v.joinToString(",")).apply()

    fun all(): List<PrinterProfile> = order.mapNotNull { get(it) }

    /** The default printer first, then the rest in order. */
    fun allDefaultFirst(): List<PrinterProfile> {
        val d = defaultId
        return all().sortedBy { if (it.id == d) 0 else 1 }
    }

    fun get(id: String?): PrinterProfile? {
        if (id == null || prefs.getString("p.$id.host", null) == null) return null
        return PrinterProfile(
            id = id,
            name = prefs.getString("p.$id.name", null) ?: "Printer",
            host = prefs.getString("p.$id.host", "")!!,
            port = prefs.getInt("p.$id.port", 9100),
            labelSizeId = prefs.getString("p.$id.size", LabelSize.DEFAULT.id)!!,
            darkness = prefs.getInt("p.$id.darkness", 15),
            rotate180 = prefs.getBoolean("p.$id.rotate180", true),
        )
    }

    /** Adds [p], or updates it if it's already saved. The first printer saved becomes the default. */
    fun save(p: PrinterProfile) {
        prefs.edit()
            .putString("p.${p.id}.name", p.name.trim())
            .putString("p.${p.id}.host", p.host.trim())
            .putInt("p.${p.id}.port", p.port)
            .putString("p.${p.id}.size", p.labelSizeId)
            .putInt("p.${p.id}.darkness", p.darkness.coerceIn(0, 30))
            .putBoolean("p.${p.id}.rotate180", p.rotate180)
            .apply()
        if (p.id !in order) order = order + p.id
        if (prefs.getString("default", null) == null) defaultId = p.id
    }

    fun delete(id: String) {
        val e = prefs.edit()
        for (k in listOf("name", "host", "port", "size", "darkness", "rotate180")) e.remove("p.$id.$k")
        e.apply()
        order = order - id
        if (prefs.getString("default", null) == id) defaultId = order.firstOrNull()
    }

    /** The default printer's id: the one chosen, or else the first saved. */
    var defaultId: String?
        get() = prefs.getString("default", null)?.takeIf { it in order } ?: order.firstOrNull()
        set(v) = prefs.edit().putString("default", v).apply()

    fun default(): PrinterProfile? = get(defaultId)

    fun findByAddress(host: String, port: Int): PrinterProfile? =
        all().firstOrNull { it.host.equals(host.trim(), ignoreCase = true) && it.port == port }

    fun create(name: String, host: String, port: Int = 9100): PrinterProfile =
        PrinterProfile(UUID.randomUUID().toString(), name, host, port).also { save(it) }

    /** Turns the single printer of version 1.0 into a saved printer. */
    fun migrateFrom(old: android.content.SharedPreferences, name: String) {
        if (prefs.getBoolean("migrated", false)) return
        val host = old.getString("host", "")!!
        if (host.isNotBlank() && order.isEmpty()) {
            save(
                PrinterProfile(
                    id = UUID.randomUUID().toString(),
                    name = name,
                    host = host,
                    port = old.getInt("port", 9100),
                    labelSizeId = old.getString("labelSize", null) ?: LabelSize.DEFAULT.id,
                    darkness = old.getInt("darkness", 15),
                    rotate180 = old.getBoolean("rotate180", true),
                ),
            )
        }
        prefs.edit().putBoolean("migrated", true).apply()
    }
}
