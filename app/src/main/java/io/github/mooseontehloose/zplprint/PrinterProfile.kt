package io.github.mooseontehloose.zplprint

import android.content.Context
import io.github.mooseontehloose.zplprint.zpl.MediaTracking
import io.github.mooseontehloose.zplprint.zpl.MonoBitmap
import io.github.mooseontehloose.zplprint.zpl.ZplOptions
import java.util.UUID
import kotlin.math.roundToInt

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
    /** Dots per inch: 203 unless the printer reports otherwise (see [LabelSize.RESOLUTIONS]). */
    var dpi: Int = LabelSize.DPI,
    var tracking: MediaTracking = MediaTracking.MARK,
    /** Alignment: millimetres to move the print right (negative: left), as the label reads. */
    var offsetXmm: Float = 0f,
    /** Alignment: millimetres to move the print down (negative: up), as the label reads. */
    var offsetYmm: Float = 0f,
    /** The custom label size, used when [labelSizeId] is [LabelSize.CUSTOM_ID]. */
    var customWidthMils: Int = 4000,
    var customHeightMils: Int = 6000,
    /**
     * What the printer calls itself (its Bonjour name, web page title or
     * model), to recognise it if it turns up at a new address.
     */
    var deviceName: String = "",
) {
    var labelSize: LabelSize
        get() = if (labelSizeId == LabelSize.CUSTOM_ID) LabelSize.custom(customWidthMils, customHeightMils)
        else LabelSize.byId(labelSizeId)
        set(v) {
            labelSizeId = v.id
            if (v.id == LabelSize.CUSTOM_ID) {
                customWidthMils = v.widthMils
                customHeightMils = v.heightMils
            }
        }

    /** The name to match against printers found on the network. */
    val matchName: String get() = deviceName.ifBlank { name }

    val isConfigured: Boolean get() = host.isNotBlank()
    val address: String get() = "$host:$port"

    fun client() = PrinterClient(host, port)
    fun zplOptions() = ZplOptions(darkness = darkness, rotate180 = rotate180, tracking = tracking)

    /** Millimetres to dots at this printer's resolution. */
    fun mmToDots(mm: Float): Int = (mm * dpi / 25.4f).roundToInt()

    /**
     * The labels as they go to this printer, moved by the alignment offsets.
     * The preview shows them unmoved: the offsets correct the printer, so the
     * printed label should look like the preview.
     */
    fun aligned(labels: List<MonoBitmap>): List<MonoBitmap> {
        val dx = mmToDots(offsetXmm)
        val dy = mmToDots(offsetYmm)
        return labels.map { it.shifted(dx, dy) }
    }

    override fun toString() = name
}

/**
 * The saved printers, in the order they were added, and which one is the
 * default. Each field is its own preference key ("p.<id>.host" and so on).
 */
class PrinterStore(context: Context, prefsName: String = "printers") {
    private val prefs = context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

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
            dpi = prefs.getInt("p.$id.dpi", LabelSize.DPI),
            tracking = runCatching { MediaTracking.valueOf(prefs.getString("p.$id.tracking", null)!!) }
                .getOrDefault(MediaTracking.MARK),
            offsetXmm = prefs.getFloat("p.$id.offsetX", 0f),
            offsetYmm = prefs.getFloat("p.$id.offsetY", 0f),
            customWidthMils = prefs.getInt("p.$id.customW", 4000),
            customHeightMils = prefs.getInt("p.$id.customH", 6000),
            deviceName = prefs.getString("p.$id.device", "")!!,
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
            .putInt("p.${p.id}.dpi", p.dpi)
            .putString("p.${p.id}.tracking", p.tracking.name)
            .putFloat("p.${p.id}.offsetX", p.offsetXmm)
            .putFloat("p.${p.id}.offsetY", p.offsetYmm)
            .putInt("p.${p.id}.customW", p.customWidthMils)
            .putInt("p.${p.id}.customH", p.customHeightMils)
            .putString("p.${p.id}.device", p.deviceName)
            .apply()
        if (p.id !in order) order = order + p.id
        if (prefs.getString("default", null) == null) defaultId = p.id
    }

    fun delete(id: String) {
        val e = prefs.edit()
        for (k in listOf("name", "host", "port", "size", "darkness", "rotate180", "dpi", "tracking", "offsetX", "offsetY", "customW", "customH", "device")) e.remove("p.$id.$k")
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

    fun create(name: String, host: String, port: Int = 9100, deviceName: String = ""): PrinterProfile =
        PrinterProfile(UUID.randomUUID().toString(), name, host, port, deviceName = deviceName).also { save(it) }

    /**
     * The saved printer that seems to have moved to [host]: one whose name
     * matches [foundName] but whose old address isn't among [stillAnswering].
     * Null unless exactly one printer matches, so two printers of the same
     * model are never mixed up.
     */
    fun movedTo(host: String, port: Int, foundName: String?, stillAnswering: Set<String>): PrinterProfile? {
        if (foundName.isNullOrBlank() || findByAddress(host, port) != null) return null
        return all().filter {
            it.matchName.equals(foundName, ignoreCase = true) && it.address !in stillAnswering
        }.singleOrNull()
    }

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
