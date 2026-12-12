package io.github.mooseontehloose.zplprint

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.provider.OpenableColumns
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.WindowInsets
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import io.github.mooseontehloose.zplprint.zpl.MediaTracking
import io.github.mooseontehloose.zplprint.zpl.MonoBitmap
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.Executors

class MainActivity : Activity() {

    private lateinit var settings: Settings
    private val store get() = settings.printers
    private lateinit var status: TextView
    private val worker = Executors.newSingleThreadExecutor()
    private val renderer = Executors.newSingleThreadExecutor()
    private val buttons = mutableListOf<Button>()

    // Saved printers, and the one in use (the default when the app opens).
    private var profiles = listOf<PrinterProfile>()
    private var current: PrinterProfile? = null
    private lateinit var printerAdapter: ArrayAdapter<String>
    /** True while the printer fields are being filled in, so their listeners don't save. */
    private var binding = false

    // The file being previewed, and its labels as they will print.
    private var previewUri: Uri? = null
    /** Set when another app sent labels already laid out at this size (see [PrintLabelsIntent]). */
    private var previewExactSize: LabelSize? = null
    private var previewName = ""
    private val previewLabels = mutableListOf<MonoBitmap>()
    /** How many labels the file makes; [previewLabels] fills up as they're rendered. */
    private var previewTotal = 0
    private val previewDone get() = previewTotal > 0 && previewLabels.size == previewTotal
    private var previewCopies = 1
    /** True while a print or check is running. */
    private var busy = false
    private var previewIndex = 0
    /** The label to show once the preview is rendered (restored after the screen is rebuilt). */
    private var pendingPreviewIndex = 0
    /** What [previewLabels] were rendered for; a different key means they're stale. */
    private var previewKey: String? = null
    private var renderGeneration = 0
    /** The preview came from another app, which the user goes back to once it's printed or cancelled. */
    private var fromOtherApp = false

    private lateinit var updates: UpdateCheck

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        updates.addTo(menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean =
        updates.onItem(item) || super.onOptionsItemSelected(item)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        settings = Settings(this)
        updates = UpdateCheck(this, "MooseOnTehLoose/ZplLabelPrint")
        // Opened from the launcher, not to print something: see if there's a newer release.
        if (savedInstanceState == null && intent?.action == Intent.ACTION_MAIN) updates.checkIfDue()
        status = findViewById(R.id.status)

        // Keep content clear of the status and navigation bars (edge-to-edge).
        findViewById<View>(R.id.root).setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsets.CONSUMED
        }

        bindPrinterControls()
        bindFitOptions()
        bindPreview()

        buttons += button(R.id.check) { checkPrinter() }
        buttons += button(R.id.test_label) { printTestLabel() }
        buttons += button(R.id.pick_file) {
            startActivityForResult(
                Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/pdf", "image/*"))
                },
                REQUEST_PICK,
            )
        }
        button(R.id.print_settings) {
            startActivity(Intent(android.provider.Settings.ACTION_PRINT_SETTINGS))
        }

        if (savedInstanceState == null) {
            loadPrinters(selectId = store.defaultId)
            handleIntent(intent)
        } else {
            // The screen was rebuilt (dark mode switched, say): put back the
            // printer and preview, rather than handling the launch intent again.
            loadPrinters(selectId = savedInstanceState.getString(STATE_PRINTER) ?: store.defaultId)
            status.text = savedInstanceState.getCharSequence(STATE_STATUS)
            fromOtherApp = savedInstanceState.getBoolean(STATE_FROM_OTHER_APP)
            @Suppress("DEPRECATION") // the typed getParcelable() needs API 33
            val uri = savedInstanceState.getParcelable<Uri>(STATE_PREVIEW)
            if (uri != null) {
                val exactW = savedInstanceState.getInt(STATE_EXACT_W)
                val exact = if (exactW > 0) PrintLabelsIntent.exact(exactW, savedInstanceState.getInt(STATE_EXACT_H)) else null
                showPreview(uri, savedInstanceState.getInt(STATE_PREVIEW_INDEX), exact)
                setCopies(savedInstanceState.getInt(STATE_COPIES, 1))
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_PRINTER, current?.id)
        outState.putCharSequence(STATE_STATUS, status.text)
        outState.putParcelable(STATE_PREVIEW, previewUri)
        outState.putInt(STATE_PREVIEW_INDEX, previewIndex)
        outState.putInt(STATE_COPIES, previewCopies)
        outState.putInt(STATE_EXACT_W, previewExactSize?.widthMils ?: 0)
        outState.putInt(STATE_EXACT_H, previewExactSize?.heightMils ?: 0)
        outState.putBoolean(STATE_FROM_OTHER_APP, fromOtherApp)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    override fun onDestroy() {
        worker.shutdown()
        renderer.shutdownNow()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_PICK && resultCode == RESULT_OK) data?.data?.let {
            fromOtherApp = false
            showPreview(it)
        }
    }

    @Suppress("DEPRECATION") // the typed getParcelableExtra() needs API 33
    private fun handleIntent(intent: Intent?) {
        if (intent?.action == PrintLabelsIntent.ACTION) {
            val uri = PrintLabelsIntent.uri(intent)
            val size = PrintLabelsIntent.size(intent)
            // The printer the labels were laid out for, if the app chose one.
            intent.getStringExtra(PrintLabelsIntent.EXTRA_PRINTER_ID)
                ?.takeIf { id -> store.get(id) != null && id != current?.id }
                ?.let { loadPrinters(selectId = it) }
            if (uri != null) previewFor(uri, size)
            return
        }
        val uri: Uri? = when (intent?.action) {
            Intent.ACTION_SEND -> intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
            Intent.ACTION_VIEW -> intent.data
            else -> null
        }
        if (uri != null) previewFor(uri, null)
    }

    /**
     * Labels sent by another app: previewed, and until they're printed, going
     * back (or Cancel) tells it nothing was printed.
     */
    private fun previewFor(uri: Uri, size: LabelSize?) {
        fromOtherApp = true
        setResult(RESULT_CANCELED, Intent().putExtra(PrintLabelsIntent.EXTRA_PRINTED, 0))
        showPreview(uri, exactSize = size)
    }

    /** Back to the app that sent the labels, saying how many were printed. */
    private fun returnToSender(printed: Int) {
        setResult(if (printed > 0) RESULT_OK else RESULT_CANCELED, Intent().putExtra(PrintLabelsIntent.EXTRA_PRINTED, printed))
        fromOtherApp = false
        finish()
    }

    // ---- Saved printers ----

    private fun bindPrinterControls() {
        printerAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, mutableListOf<String>())
        val list = findViewById<Spinner>(R.id.printer_list)
        list.adapter = printerAdapter
        list.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val p = profiles.getOrNull(position) ?: return
                if (p.id != current?.id) select(p)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        buttons += button(R.id.find_printers) { findPrinters() }
        buttons += button(R.id.add_printer) { addByAddress() }
        button(R.id.make_default) {
            current?.let { store.defaultId = it.id; loadPrinters(selectId = it.id) }
        }
        button(R.id.delete_printer) { confirmDelete() }

        findViewById<EditText>(R.id.printer_name).afterChange { edit { p -> p.name = it } }
        findViewById<EditText>(R.id.host).afterChange { edit { p -> p.host = it.trim() } }
        findViewById<EditText>(R.id.port).afterChange { text ->
            text.toIntOrNull()?.takeIf { it in 1..65535 }?.let { port -> edit { p -> p.port = port } }
        }

        val sizes = findViewById<Spinner>(R.id.label_size)
        sizes.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            LabelSize.ALL.map { it.label } + getString(R.string.custom_size_item),
        )
        sizes.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val custom = position == LabelSize.ALL.size
                findViewById<View>(R.id.custom_size).visibility = if (custom) View.VISIBLE else View.GONE
                val p = current
                val size = if (custom) LabelSize.custom(p?.customWidthMils ?: 4000, p?.customHeightMils ?: 6000)
                else LabelSize.ALL[position]
                if (p?.labelSize != size) edit { it.labelSize = size }
                refreshPreview()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        findViewById<EditText>(R.id.custom_width).afterChange { text ->
            parseInches(text, LabelSize.CUSTOM_WIDTH_MILS)?.let { w ->
                edit { it.customWidthMils = w }
                refreshPreview()
            }
        }
        findViewById<EditText>(R.id.custom_height).afterChange { text ->
            parseInches(text, LabelSize.CUSTOM_HEIGHT_MILS)?.let { h ->
                edit { it.customHeightMils = h }
                refreshPreview()
            }
        }

        val darknessLabel = findViewById<TextView>(R.id.darkness_label)
        findViewById<SeekBar>(R.id.darkness).setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                darknessLabel.text = getString(R.string.darkness, progress)
                edit { it.darkness = progress }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        findViewById<CheckBox>(R.id.rotate180).setOnCheckedChangeListener { _, checked -> edit { it.rotate180 = checked } }

        val dpis = findViewById<Spinner>(R.id.printer_dpi)
        dpis.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            LabelSize.RESOLUTIONS.map { getString(R.string.dpi_item, it) },
        )
        dpis.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val dpi = LabelSize.RESOLUTIONS[position]
                if (current?.dpi != dpi) edit { it.dpi = dpi }
                refreshPreview()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        val language = findViewById<Spinner>(R.id.printer_language)
        language.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            LANGUAGES.map { (_, label) -> getString(label) },
        )
        language.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val l = LANGUAGES[position].first
                if (current?.language != l) {
                    edit { if (l == PrintLanguage.TSPL) it.becomeTspl() else it.becomeZpl() }
                    current?.let { showLanguageSettings(it) }
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        val speed = findViewById<Spinner>(R.id.speed)
        speed.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            SPEEDS.map { if (it == 0) getString(R.string.speed_default) else getString(R.string.speed_ips, it) },
        )
        speed.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val ips = SPEEDS[position]
                if (current?.speedIps != ips) edit { it.speedIps = ips }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        val tracking = findViewById<Spinner>(R.id.tracking)
        tracking.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            TRACKING.map { (_, label) -> getString(label) },
        )
        tracking.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val t = TRACKING[position].first
                if (current?.tracking != t) edit { it.tracking = t }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        findViewById<EditText>(R.id.offset_x).afterChange { text -> parseMm(text)?.let { mm -> edit { it.offsetXmm = mm } } }
        findViewById<EditText>(R.id.offset_y).afterChange { text -> parseMm(text)?.let { mm -> edit { it.offsetYmm = mm } } }
    }

    /** Re-reads the saved printers and selects [selectId] (or the default, or the first). */
    private fun loadPrinters(selectId: String?) {
        profiles = store.allDefaultFirst()
        val chosen = profiles.firstOrNull { it.id == selectId }
            ?: profiles.firstOrNull { it.id == store.defaultId }
            ?: profiles.firstOrNull()
        refreshPrinterNames()
        val empty = profiles.isEmpty()
        findViewById<View>(R.id.printer_list).visibility = if (empty) View.GONE else View.VISIBLE
        findViewById<View>(R.id.printer_empty).visibility = if (empty) View.VISIBLE else View.GONE
        findViewById<View>(R.id.printer_fields).visibility = if (empty) View.GONE else View.VISIBLE
        current = null
        if (chosen != null) {
            findViewById<Spinner>(R.id.printer_list).setSelection(profiles.indexOf(chosen))
            select(chosen)
        } else {
            updatePreviewTitle()
        }
    }

    /**
     * Updates the names in the printer list, keeping the selection. The list
     * is changed in one go, so it never looks empty and loses its selection.
     */
    private fun refreshPrinterNames() {
        val defaultId = store.defaultId
        printerAdapter.setNotifyOnChange(false) // notifyDataSetChanged() turns it back on
        printerAdapter.clear()
        printerAdapter.addAll(profiles.map { p ->
            val name = p.name.ifBlank { getString(R.string.new_printer) }
            val shown = if (p.id == defaultId) getString(R.string.default_suffix, name) else name
            if (p.host.isBlank()) shown else "$shown — ${p.address}"
        })
        printerAdapter.notifyDataSetChanged()
    }

    private fun select(p: PrinterProfile) {
        current = p
        binding = true
        findViewById<EditText>(R.id.printer_name).setText(p.name)
        findViewById<EditText>(R.id.host).setText(p.host)
        findViewById<EditText>(R.id.port).setText(p.port.toString())
        val custom = p.labelSizeId == LabelSize.CUSTOM_ID
        findViewById<Spinner>(R.id.label_size).setSelection(if (custom) LabelSize.ALL.size else LabelSize.ALL.indexOf(p.labelSize))
        findViewById<View>(R.id.custom_size).visibility = if (custom) View.VISIBLE else View.GONE
        findViewById<EditText>(R.id.custom_width).setText(LabelSize.inches(p.customWidthMils))
        findViewById<EditText>(R.id.custom_height).setText(LabelSize.inches(p.customHeightMils))
        findViewById<SeekBar>(R.id.darkness).progress = p.darkness
        findViewById<TextView>(R.id.darkness_label).text = getString(R.string.darkness, p.darkness)
        findViewById<Spinner>(R.id.printer_language).setSelection(LANGUAGES.indexOfFirst { it.first == p.language })
        showLanguageSettings(p)
        findViewById<Spinner>(R.id.printer_dpi).setSelection(LabelSize.RESOLUTIONS.indexOf(p.dpi).coerceAtLeast(0))
        findViewById<Spinner>(R.id.tracking).setSelection(TRACKING.indexOfFirst { it.first == p.tracking })
        findViewById<EditText>(R.id.offset_x).setText(formatMm(p.offsetXmm))
        findViewById<EditText>(R.id.offset_y).setText(formatMm(p.offsetYmm))
        binding = false

        val isDefault = p.id == store.defaultId
        findViewById<View>(R.id.default_note).visibility = if (isDefault) View.VISIBLE else View.GONE
        findViewById<View>(R.id.make_default).visibility = if (isDefault) View.GONE else View.VISIBLE
        refreshPreview()
    }

    /** Shows the settings that change with the printer's language: orientation and speed. */
    private fun showLanguageSettings(p: PrinterProfile) {
        val wasBinding = binding
        binding = true
        findViewById<CheckBox>(R.id.rotate180).apply {
            text = getString(if (p.language == PrintLanguage.TSPL) R.string.rotate180_tspl else R.string.rotate180)
            isChecked = p.rotate180
        }
        findViewById<Spinner>(R.id.speed).setSelection(SPEEDS.indexOf(p.speedIps).coerceAtLeast(0))
        binding = wasBinding
    }

    /** Changes the selected printer and saves it. */
    private fun edit(change: (PrinterProfile) -> Unit) {
        if (binding) return
        val p = current ?: return
        change(p)
        store.save(p)
        refreshPrinterNames()
        updatePreviewTitle()
    }

    private fun confirmDelete() {
        val p = current ?: return
        AlertDialog.Builder(this)
            .setMessage(getString(R.string.delete_confirm, p.name))
            .setPositiveButton(R.string.delete_printer) { _, _ ->
                store.delete(p.id)
                loadPrinters(selectId = store.defaultId)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // ---- Finding printers on the network ----

    private fun findPrinters() {
        val found = mutableListOf<PrinterFinder.Found>()
        val adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, mutableListOf<String>())
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.find_title_searching)
            .setAdapter(adapter) { _, which ->
                found.getOrNull(which)?.let { f -> saveFound(f, store.movedTo(f.host, f.port, f.name, found.map { "${it.host}:${it.port}" }.toSet())) }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()

        fun moved(f: PrinterFinder.Found): PrinterProfile? =
            store.movedTo(f.host, f.port, f.name, found.map { "${it.host}:${it.port}" }.toSet())

        fun describe(f: PrinterFinder.Found): String {
            val saved = store.findByAddress(f.host, f.port)
            val movedFrom = moved(f)
            val how = when {
                saved != null -> getString(R.string.find_saved)
                movedFrom != null -> getString(R.string.find_moved, f.source, movedFrom.name, movedFrom.host)
                f.documentPrinter -> getString(R.string.find_document_printer, f.source)
                else -> f.source
            }
            return getString(R.string.find_item, saved?.name ?: f.name ?: f.host, "${f.host}:${f.port}", how)
        }

        val finder = PrinterFinder(
            this,
            onFound = { f ->
                val i = found.indexOfFirst { it.host == f.host && it.port == f.port }
                if (i < 0) {
                    found += f
                } else {
                    val old = found[i]
                    // Prefer a Bonjour name over a DNS name over none.
                    val bonjour = old.source == BONJOUR || f.source == BONJOUR
                    val name = if (f.source == BONJOUR) f.name ?: old.name else old.name ?: f.name
                    found[i] = old.copy(
                        name = name,
                        source = if (bonjour) BONJOUR else old.source,
                        documentPrinter = old.documentPrinter || f.documentPrinter,
                    )
                }
                // Likely label printers first; office printers last.
                found.sortBy { it.documentPrinter }
                adapter.clear()
                adapter.addAll(found.map(::describe))
            },
            onDone = {
                if (!dialog.isShowing) return@PrinterFinder
                if (found.isEmpty()) {
                    dialog.dismiss()
                    AlertDialog.Builder(this)
                        .setTitle(R.string.find_title_none)
                        .setMessage(R.string.find_none_message)
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                } else {
                    dialog.setTitle(getString(R.string.find_title_found, found.size))
                }
            },
        )
        dialog.setOnDismissListener { finder.stop() }
        dialog.show()
        finder.start()
    }

    /** Saves a printer found on the network, or offers to update [movedFrom] to its new address. */
    private fun saveFound(f: PrinterFinder.Found, movedFrom: PrinterProfile? = null) {
        val existing = store.findByAddress(f.host, f.port)
        if (existing != null) {
            loadPrinters(selectId = existing.id)
            status.text = getString(R.string.already_saved, existing.name)
            return
        }
        if (movedFrom != null) {
            AlertDialog.Builder(this)
                .setTitle(getString(R.string.moved_title, movedFrom.name))
                .setMessage(getString(R.string.moved_message, movedFrom.name, movedFrom.host, f.host))
                .setPositiveButton(R.string.moved_update) { _, _ ->
                    movedFrom.host = f.host
                    movedFrom.port = f.port
                    store.save(movedFrom)
                    loadPrinters(selectId = movedFrom.id)
                    status.text = getString(R.string.moved_done, movedFrom.name, movedFrom.address)
                }
                .setNeutralButton(R.string.moved_new) { _, _ -> saveFound(f) }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            return
        }
        val p = store.create(f.name ?: getString(R.string.printer_at, f.host), f.host, f.port, deviceName = f.name.orEmpty())
        loadPrinters(selectId = p.id)
        // Not an office printer: asking it ~HI could print a page saying so.
        if (f.documentPrinter) status.text = getString(R.string.saved_document_printer, p.name)
        else runInBackground(getString(R.string.saved_identifying, p.name)) { identify(p) }
    }

    // ---- Fitting options ----

    private fun bindFitOptions() {
        checkbox(R.id.trim, settings.trimMargins) { settings.trimMargins = it; refreshPreview() }
        checkbox(R.id.auto_rotate, settings.autoRotate) { settings.autoRotate = it; refreshPreview() }
    }

    // ---- Preview ----

    private fun bindPreview() {
        button(R.id.preview_prev) { showPreviewLabel(previewIndex - 1) }
        button(R.id.preview_next) { showPreviewLabel(previewIndex + 1) }
        button(R.id.preview_cancel) {
            hidePreview()
            if (fromOtherApp) returnToSender(0)
        }
        button(R.id.preview_print) { printPreview() }
        button(R.id.copies_minus) { setCopies(previewCopies - 1) }
        button(R.id.copies_plus) { setCopies(previewCopies + 1) }
        setCopies(1)
    }

    private fun setCopies(n: Int) {
        previewCopies = n.coerceIn(1, MAX_COPIES)
        findViewById<TextView>(R.id.copies_count).text = String.format(java.util.Locale.getDefault(), "%d", previewCopies)
        findViewById<Button>(R.id.copies_minus).isEnabled = previewCopies > 1
        findViewById<Button>(R.id.copies_plus).isEnabled = previewCopies < MAX_COPIES
        updatePrintButton()
    }

    /** Print is available once every label is rendered, and nothing else is running. */
    private fun updatePrintButton() {
        val total = previewTotal * previewCopies
        findViewById<Button>(R.id.preview_print).apply {
            isEnabled = previewDone && !busy
            text = resources.getQuantityString(R.plurals.print_n, total.coerceAtLeast(1), total)
        }
    }

    /** Renders [uri] for the selected printer and shows it, ready to print. */
    private fun showPreview(uri: Uri, index: Int = 0, exactSize: LabelSize? = null) {
        previewUri = uri
        previewExactSize = exactSize
        pendingPreviewIndex = index
        previewName = displayName(uri)
        previewKey = null
        previewLabels.clear()
        previewTotal = 0
        setCopies(1)
        findViewById<View>(R.id.preview_panel).visibility = View.VISIBLE
        findViewById<ScrollView>(R.id.root).let { it.post { it.smoothScrollTo(0, 0) } }
        refreshPreview()
    }

    private fun hidePreview() {
        renderGeneration++
        previewUri = null
        previewExactSize = null
        previewLabels.clear()
        previewTotal = 0
        previewKey = null
        findViewById<ImageView>(R.id.preview_image).setImageDrawable(null)
        findViewById<View>(R.id.preview_panel).visibility = View.GONE
    }

    private fun renderKey(size: LabelSize, dpi: Int) =
        if (previewExactSize != null) "exact:${size.widthMils}x${size.heightMils}/$dpi"
        else "${size.id}:${size.widthMils}x${size.heightMils}/$dpi/${settings.trimMargins}/${settings.autoRotate}"

    /** The size to render the preview at: the sending app's, or the printer's labels. */
    private fun previewSize(): LabelSize = previewExactSize ?: current?.labelSize ?: LabelSize.DEFAULT

    /** Re-renders the preview if the label size or fitting options changed. */
    private fun refreshPreview() {
        val uri = previewUri ?: return
        updatePreviewTitle()
        val size = previewSize()
        val dpi = current?.dpi ?: LabelSize.DPI
        val key = renderKey(size, dpi)
        if (key == previewKey) return
        previewKey = key
        val generation = ++renderGeneration
        // Labels laid out by another app are printed as they are.
        val options = if (previewExactSize != null) LabelRenderer.Options(trimMargins = false, autoRotate = false, dpi = dpi)
        else settings.renderOptions(dpi)

        // Start again, keeping the label being looked at.
        if (previewLabels.isNotEmpty()) pendingPreviewIndex = previewIndex
        previewLabels.clear()
        previewTotal = 0
        updatePrintButton()
        findViewById<ImageView>(R.id.preview_image).setImageDrawable(null)
        findViewById<View>(R.id.preview_progress).visibility = View.VISIBLE
        findViewById<TextView>(R.id.preview_info).text = getString(R.string.preview_rendering)
        renderer.execute {
            // Each label is shown as soon as it's ready, so a long PDF can be
            // looked through while the rest renders.
            val result = runCatching {
                LabelRenderer.renderUri(
                    contentResolver, uri, cacheDir, size, options,
                    progress = { index, count, label ->
                        runOnUiThread { if (generation == renderGeneration) addPreviewLabel(index, count, label) }
                    },
                    isCancelled = { generation != renderGeneration },
                )
            }
            runOnUiThread {
                if (generation != renderGeneration || isDestroyed) return@runOnUiThread
                result.onFailure { e ->
                    hidePreview()
                    status.text = getString(R.string.cant_open, previewName, e.message ?: e.toString())
                }
            }
        }
    }

    private fun addPreviewLabel(index: Int, count: Int, label: MonoBitmap) {
        if (isDestroyed || index != previewLabels.size) return
        previewTotal = count
        previewLabels += label
        val wanted = pendingPreviewIndex.coerceIn(0, count - 1)
        when {
            index == wanted -> {
                findViewById<View>(R.id.preview_progress).visibility = View.GONE
                pendingPreviewIndex = 0
                showPreviewLabel(index)
            }
            index > wanted -> showPreviewLabel(previewIndex) // update the count and arrows
        }
        updatePrintButton()
    }

    private fun showPreviewLabel(index: Int) {
        val labels = previewLabels
        if (labels.isEmpty()) return
        val newIndex = index.coerceIn(0, labels.size - 1)
        val imageView = findViewById<ImageView>(R.id.preview_image)
        if (newIndex != previewIndex || imageView.drawable == null) {
            val label = labels[newIndex]
            imageView.setImageBitmap(Bitmap.createBitmap(label.toArgb(), label.width, label.height, Bitmap.Config.ARGB_8888))
        }
        previewIndex = newIndex

        val size = previewSize()
        findViewById<TextView>(R.id.preview_info).text = if (previewDone) {
            getString(R.string.preview_info, previewIndex + 1, previewTotal, size.label, current?.dpi ?: LabelSize.DPI)
        } else {
            getString(R.string.preview_info_partial, previewIndex + 1, previewTotal, labels.size + 1)
        }
        val many = previewTotal > 1
        findViewById<Button>(R.id.preview_prev).apply {
            visibility = if (many) View.VISIBLE else View.INVISIBLE
            isEnabled = previewIndex > 0
        }
        findViewById<Button>(R.id.preview_next).apply {
            visibility = if (many) View.VISIBLE else View.INVISIBLE
            isEnabled = previewIndex < labels.size - 1
        }
    }

    private fun updatePreviewTitle() {
        if (previewUri == null) return
        val to = current?.let { it.name.ifBlank { it.address } } ?: getString(R.string.find_title_none)
        findViewById<TextView>(R.id.preview_title).text = getString(R.string.preview_title, previewName, to)
        // Labels laid out at a set size: say so if the printer has other labels loaded.
        val exact = previewExactSize
        val loaded = current?.labelSize
        val mismatch = exact != null && loaded != null &&
            (exact.widthMils != loaded.widthMils || exact.heightMils != loaded.heightMils)
        findViewById<TextView>(R.id.preview_note).apply {
            visibility = if (mismatch) View.VISIBLE else View.GONE
            if (mismatch) text = getString(R.string.preview_size_mismatch, exact!!.label, loaded!!.label)
        }
    }

    private fun printPreview() {
        val p = current ?: return
        if (!previewDone || previewKey != renderKey(previewSize(), p.dpi)) return
        // Each copy is a full set, in order (collated), as the Print dialog does.
        val labels = List(previewCopies) { previewLabels.toList() }.flatten()
        runInBackground(getString(R.string.printing_file, previewName, p.name), onSuccess = {
            hidePreview()
            if (fromOtherApp) {
                // What was sent (or that the printer ran out partway), shown over the other app.
                Toast.makeText(this, status.text, Toast.LENGTH_LONG).show()
                returnToSender(labels.size)
            }
        }) {
            send(labels, p)
        }
    }

    // ---- Printing ----

    private fun checkPrinter() {
        val p = current ?: return
        runInBackground("Contacting ${p.address}…") { identify(p) }
    }

    /**
     * Asks [p] what it is (on the worker thread) and sets it up to match: its
     * language, its resolution where that can be known, and its model as its
     * name if it has none of its own yet. Returns what was found, in words.
     */
    private fun identify(p: PrinterProfile): String {
        val found = p.client().identify() ?: return getString(R.string.check_no_reply)
        // TSPL printers don't say their model is enough to tell their resolution
        // by: try the name it was found under too.
        val dpi = found.dpi ?: if (found.language == PrintLanguage.TSPL) {
            listOf(p.deviceName, p.name).firstNotNullOfOrNull { PrinterClient.tsplDpiForModel(it) }
        } else null
        val model = found.model?.takeIf { it.isNotBlank() }
        val switched = p.language != found.language
        val newDpi = dpi?.takeIf { it != p.dpi }
        val placeholder = p.name.isBlank() || p.name == getString(R.string.new_printer) || p.name == getString(R.string.printer_at, p.host)
        val rename = model != null && placeholder
        val learnName = model != null && p.deviceName.isBlank()
        if (switched || newDpi != null || rename || learnName) {
            runOnUiThread {
                if (switched) if (found.language == PrintLanguage.TSPL) p.becomeTspl() else p.becomeZpl()
                if (newDpi != null) p.dpi = newDpi
                if (rename) p.name = model!!
                if (learnName) p.deviceName = model!!
                store.save(p)
                loadPrinters(selectId = p.id)
            }
        }
        val shownDpi = newDpi ?: p.dpi
        val parts = mutableListOf<String>()
        if (found.language == PrintLanguage.ZPL) {
            parts += getString(R.string.check_zpl, found.reply)
            if (dpi != null) parts += getString(if (newDpi != null) R.string.check_dpi_set else R.string.check_dpi_same, dpi)
            if (switched) parts += getString(R.string.check_now_zpl)
        } else {
            parts += getString(R.string.check_tspl)
            if (model != null) parts += getString(R.string.check_tspl_model, model)
            parts += if (dpi != null) getString(if (newDpi != null) R.string.check_dpi_set else R.string.check_dpi_same, dpi)
            else getString(R.string.check_tspl_dpi_unknown, shownDpi)
            if (switched) parts += getString(R.string.check_now_tspl, PrinterProfile.TSPL_SPEED_IPS)
        }
        return parts.joinToString(" ")
    }

    /** Adds a printer by its address, then asks it what it is. */
    private fun addByAddress() {
        val pad = (20 * resources.displayMetrics.density).toInt()
        val field = EditText(this).apply {
            hint = getString(R.string.add_address_hint)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            isSingleLine = true
        }
        val box = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(field)
            addView(TextView(context).apply { setText(R.string.add_address_note) })
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.add_printer)
            .setView(box)
            .setPositiveButton(R.string.add_address_ok, null)
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val (host, port) = PrinterProfile.parseAddress(field.text.toString())
                ?: return@setOnClickListener run { field.error = getString(R.string.add_address_invalid) }
            dialog.dismiss()
            store.findByAddress(host, port)?.let {
                loadPrinters(selectId = it.id)
                status.text = getString(R.string.already_saved, it.name)
                return@setOnClickListener
            }
            val p = store.create(getString(R.string.printer_at, host), host, port)
            loadPrinters(selectId = p.id)
            runInBackground(getString(R.string.saved_identifying, p.name)) { identify(p) }
        }
    }

    private fun printTestLabel() {
        val p = current ?: return
        val size = p.labelSize
        runInBackground("Printing a test label on ${p.name}…") {
            send(listOf(testLabel(size, p)), p)
        }
    }

    /**
     * Sends [labels] after checking that the printer can print, then asks it
     * again, so running out of labels partway through is reported. Returns
     * the message to show.
     */
    private fun send(labels: List<MonoBitmap>, p: PrinterProfile): String {
        val client = p.client()
        if (p.reportsStatus) client.checkReady()
        client.send(p.encode(p.aligned(labels)))
        val after = if (!p.reportsStatus) emptyList()
        else runCatching { client.hostStatus()?.problems() }.getOrNull().orEmpty()
        val n = labels.size
        return if (after.isEmpty()) resources.getQuantityString(R.plurals.sent_labels, n, n, p.name)
        else resources.getQuantityString(R.plurals.sent_but, n, n, p.name, PrinterClient.joinWithAnd(after))
    }

    private fun runInBackground(start: String, onSuccess: () -> Unit = {}, task: () -> String) {
        if (current?.isConfigured != true) {
            status.text = getString(R.string.printer_not_configured)
            return
        }
        status.text = start
        busy = true
        buttons.forEach { it.isEnabled = false }
        updatePrintButton()
        worker.execute {
            var ok = true
            val message = try {
                task()
            } catch (e: PrinterClient.UnreachableException) {
                ok = false
                getString(R.string.unreachable_hint, e.message)
            } catch (e: Exception) {
                ok = false
                "Failed: ${e.message ?: e}"
            }
            runOnUiThread {
                status.text = message
                busy = false
                buttons.forEach { it.isEnabled = true }
                updatePrintButton()
                if (ok) onSuccess()
            }
        }
    }

    /** A label with a border, text, a gray ramp and an arrow showing which way is up. */
    private fun testLabel(size: LabelSize, p: PrinterProfile): MonoBitmap {
        val w = size.widthDots(p.dpi)
        val h = size.heightDots(p.dpi)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 6f
        canvas.drawRect(8f, 8f, w - 8f, h - 8f, paint)
        paint.style = Paint.Style.FILL

        val text = h / 14f
        paint.typeface = Typeface.DEFAULT_BOLD
        paint.textSize = text
        canvas.drawText("▲ TOP", 30f, 30f + text, paint)
        paint.typeface = Typeface.DEFAULT
        paint.textSize = text * 0.6f
        val lines = listOf(
            "Label Printer test",
            "${size.label} at ${p.dpi} dpi",
            "${p.name} (${p.host})",
            DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date()),
        )
        lines.forEachIndexed { i, line -> canvas.drawText(line, 30f, 30f + text * (2.2f + i * 0.8f), paint) }

        // Gray ramp, to check darkness and dithering.
        val rampTop = 30f + text * 5.6f
        val rampHeight = text * 0.9f
        if (rampTop + rampHeight < h - 20) {
            val steps = 10
            val stepWidth = (w - 60f) / steps
            for (i in 0 until steps) {
                val g = 255 - 255 * (i + 1) / steps
                paint.color = Color.rgb(g, g, g)
                canvas.drawRect(30f + i * stepWidth, rampTop, 30f + (i + 1) * stepWidth, rampTop + rampHeight, paint)
            }
        }

        val label = LabelRenderer.render(
            LabelRenderer.ImageSource(bitmap), size,
            LabelRenderer.Options(trimMargins = false, autoRotate = false, dpi = p.dpi),
        )
        bitmap.recycle()
        return label
    }

    private fun displayName(uri: Uri): String =
        runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment ?: "file"

    private fun button(id: Int, onClick: () -> Unit): Button =
        findViewById<Button>(id).apply { setOnClickListener { onClick() } }

    private fun checkbox(id: Int, value: Boolean, onChange: (Boolean) -> Unit) {
        findViewById<CheckBox>(id).apply {
            isChecked = value
            setOnCheckedChangeListener { _, checked -> onChange(checked) }
        }
    }

    private fun EditText.afterChange(onChange: (String) -> Unit) = addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        override fun afterTextChanged(s: Editable?) = onChange(s.toString())
    })

    /** "0.5", "-1" or "" (zero); null for something unfinished like "-". Limited to ±10 mm. */
    private fun parseMm(text: String): Float? =
        if (text.isBlank()) 0f else text.replace(',', '.').toFloatOrNull()?.coerceIn(-10f, 10f)

    /** "3.5" inches to mils, if within [range]; null for anything else. */
    private fun parseInches(text: String, range: IntRange): Int? =
        text.replace(',', '.').toDoubleOrNull()?.let { Math.round(it * 1000).toInt() }?.takeIf { it in range }

    private fun formatMm(mm: Float): String =
        if (mm == 0f) "" else mm.toString().removeSuffix(".0")

    companion object {
        private const val REQUEST_PICK = 1
        private const val STATE_PRINTER = "printer"
        private const val STATE_STATUS = "status"
        private const val STATE_PREVIEW = "preview"
        private const val STATE_PREVIEW_INDEX = "previewIndex"
        private const val STATE_COPIES = "copies"
        private const val STATE_EXACT_W = "exactWidth"
        private const val STATE_EXACT_H = "exactHeight"
        private const val STATE_FROM_OTHER_APP = "fromOtherApp"
        private const val MAX_COPIES = 99
        private val LANGUAGES = listOf(
            PrintLanguage.ZPL to R.string.language_zpl,
            PrintLanguage.TSPL to R.string.language_tspl,
        )
        /** 0 is the printer's own speed. */
        private val SPEEDS = listOf(0) + PrinterProfile.SPEEDS.toList()
        private val TRACKING = listOf(
            MediaTracking.MARK to R.string.tracking_mark,
            MediaTracking.WEB to R.string.tracking_web,
            MediaTracking.CONTINUOUS to R.string.tracking_continuous,
        )
        private const val BONJOUR = "Bonjour"
    }
}
