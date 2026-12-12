package io.github.mooseontehloose.zplprint

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Saved printers, in their own preferences file so the app's printers are untouched. */
@RunWith(AndroidJUnit4::class)
class PrinterStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var store: PrinterStore

    @Before
    fun setUp() {
        clear()
        store = PrinterStore(context, PREFS)
    }

    @After
    fun clear() {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun savesEverySetting() {
        val p = store.create("Shipping", "192.168.1.8", deviceName = "WHTP203e")
        p.dpi = 300
        p.offsetXmm = 0.5f
        p.labelSize = LabelSize.custom(3000, 1500)
        p.becomeTspl()
        p.speedIps = 3
        store.save(p)
        assertEquals(p, PrinterStore(context, PREFS).get(p.id))
    }

    @Test
    fun firstPrinterIsTheDefaultAndDeletingMovesIt() {
        val a = store.create("A", "10.0.0.1")
        val b = store.create("B", "10.0.0.2")
        assertEquals(a.id, store.defaultId)
        store.defaultId = b.id
        assertEquals(listOf("B", "A"), store.allDefaultFirst().map { it.name })
        store.delete(b.id)
        assertEquals(a.id, store.defaultId)
    }

    @Test
    fun recognisesAPrinterAtANewAddress() {
        val shipping = store.create("Shipping", "192.168.1.8", deviceName = "WHTP203e")
        assertEquals(shipping.id, store.movedTo("192.168.1.23", 9100, "WHTP203e", emptySet())?.id)
        // Not if the old address still answers: that's a second printer.
        assertNull(store.movedTo("192.168.1.23", 9100, "WHTP203e", setOf("192.168.1.8:9100")))
        // Not for a different printer, or one already saved at that address.
        assertNull(store.movedTo("192.168.1.23", 9100, "ZD421", emptySet()))
        assertNull(store.movedTo("192.168.1.8", 9100, "WHTP203e", emptySet()))
    }

    @Test
    fun printersSavedBeforeDeviceNamesMatchByTheirName() {
        // 0.1.0-beta saved found printers without a device name.
        val old = store.create("WHTP203e", "192.168.1.8")
        assertEquals(old.id, store.movedTo("192.168.1.23", 9100, "WHTP203e", emptySet())?.id)
    }

    @Test
    fun twoPrintersOfTheSameModelAreNeverMixedUp() {
        store.create("Desk", "192.168.1.8", deviceName = "WHTP203e")
        store.create("Shipping", "192.168.1.9", deviceName = "WHTP203e")
        assertNull(store.movedTo("192.168.1.23", 9100, "WHTP203e", emptySet()))
    }

    private companion object {
        const val PREFS = "printers-test"
    }
}
