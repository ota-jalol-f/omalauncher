package dev.omalauncher.ui.desk

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Environment
import android.text.format.Formatter
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.MimeTypeMap
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import dev.omalauncher.R
import dev.omalauncher.desk.shell.DeskProtocol
import dev.omalauncher.desk.shell.ShellLink
import dev.omalauncher.ui.desk.chrome.DeskStyle
import dev.omalauncher.linux.shellQuote
import dev.omalauncher.ui.desk.chrome.Glyph
import dev.omalauncher.ui.desk.chrome.MenuItem
import java.io.File
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.launch
import kotlin.concurrent.thread

@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class FilesContent(
    private val screen: DeskScreen,
    override val icon: Drawable?,
) : DeskContent {
    private val style: DeskStyle = screen.style
    private val context = screen.ui
    private val shell: ShellLink get() = screen.host.shell
    private val rootView = FrameLayout(context)
    override val view: View get() = rootView
    override val appKey get() = DeskApps.FILES
    override val title get() = context.getString(R.string.desk_files) + " — " + location.name
    private val list = ListView(context)
    private val path: TextView
    private val message: TextView
    private val sidebar = LinearLayout(context)
    private var entries: List<Item> = emptyList()
    private var selected = -1
    private val chosen = sortedSetOf<Int>()
    private var anchor = -1
    private var downMeta = 0
    private var pressedAt = -1
    private var dragging = false
    private var location = Place(phoneRoot, context.getString(R.string.desk_files_phone), linux = false)
    private val backStack = ArrayList<Place>()
    private val forwardStack = ArrayList<Place>()
    private var window: DeskWindow? = null
    private var prompt: Prompt? = null
    private var lastClick = 0L
    private var lastClicked = -1

    private class Place(
        val path: String,
        val name: String,
        val linux: Boolean,
    )

    private class Item(
        val name: String,
        val directory: Boolean,
        val size: Long,
        val modified: Long,
    )

    private class Prompt(
        val view: View,
        val field: TextView,
        val value: StringBuilder,
        val done: (String) -> Unit,
    )

    private val adapter =
        object : BaseAdapter() {
            override fun getCount() = entries.size

            override fun getItem(position: Int) = entries[position]

            override fun getItemId(position: Int) = position.toLong()

            override fun getView(
                position: Int,
                convertView: View?,
                parent: ViewGroup?,
            ): View {
                val item = entries[position]
                val row = (convertView as? LinearLayout) ?: newRow()
                val icon = row.getChildAt(0) as ImageView
                val name = row.getChildAt(1) as TextView
                val size = row.getChildAt(2) as TextView
                val date = row.getChildAt(3) as TextView
                icon.setImageDrawable(Glyph(if (item.directory) Glyph.Kind.FOLDER else Glyph.Kind.FILE, if (item.directory) style.accent else style.textDim))
                name.text = item.name
                size.text = if (item.directory) context.resources.getQuantityString(R.plurals.desk_files_items, item.size.toInt(), item.size.toInt()) else Formatter.formatShortFileSize(context, item.size)
                date.text = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(item.modified))
                row.background = style.round(if (position in chosen) style.selected else if (position % 2 == 1) 0x08FFFFFF else 0, 6f)
                row.setOnTouchListener { _, e -> touched(position, e) }
                row.setOnClickListener {
                    val now = android.os.SystemClock.uptimeMillis()
                    val plain = downMeta and (KeyEvent.META_CTRL_ON or KeyEvent.META_META_ON or KeyEvent.META_SHIFT_ON) == 0
                    if (plain && lastClicked == position && now - lastClick < DeskWindow.DOUBLE_CLICK_MS) {
                        chosen.map { entries[it] }.ifEmpty { listOf(item) }.forEach(::open)
                    } else {
                        click(position, downMeta)
                    }
                    lastClick = now
                    lastClicked = position
                }
                return row
            }

            private fun newRow(): LinearLayout {
                val row = LinearLayout(context)
                row.gravity = Gravity.CENTER_VERTICAL
                row.setPadding(style.dp(14), 0, style.dp(14), 0)
                row.addView(ImageView(context), LinearLayout.LayoutParams(style.dp(18), style.dp(18)).apply { rightMargin = style.dp(12) })
                row.addView(style.text("", 13f, style.text), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                row.addView(style.text("", 12f, style.textDim).apply { gravity = Gravity.END }, LinearLayout.LayoutParams(style.dp(90), LinearLayout.LayoutParams.WRAP_CONTENT))
                row.addView(style.text("", 12f, style.textDim).apply { gravity = Gravity.END }, LinearLayout.LayoutParams(style.dp(150), LinearLayout.LayoutParams.WRAP_CONTENT))
                row.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, style.dp(30))
                return row
            }
        }

    init {
        rootView.setBackgroundColor(style.panelSolid)
        val row = LinearLayout(context)
        sidebar.orientation = LinearLayout.VERTICAL
        sidebar.setPadding(style.dp(8), style.dp(10), style.dp(8), style.dp(10))
        sidebar.setBackgroundColor(0xFF1A1B20.toInt())
        row.addView(sidebar, LinearLayout.LayoutParams(style.dp(190), LinearLayout.LayoutParams.MATCH_PARENT))
        val main = LinearLayout(context)
        main.orientation = LinearLayout.VERTICAL
        val toolbar = LinearLayout(context)
        toolbar.gravity = Gravity.CENTER_VERTICAL
        toolbar.setPadding(style.dp(8), 0, style.dp(8), 0)
        toolbar.addView(tool(Glyph.Kind.BACK) { goBack() })
        toolbar.addView(tool(Glyph.Kind.FORWARD) { forward() })
        toolbar.addView(tool(Glyph.Kind.UP) { up() })
        path = style.text("", 13f, style.text, bold = true)
        path.setPadding(style.dp(10), 0, style.dp(10), 0)
        toolbar.addView(path, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        toolbar.addView(tool(Glyph.Kind.PLUS) { newFolder() })
        main.addView(toolbar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, style.dp(42)))
        main.addView(View(context).apply { setBackgroundColor(style.line) }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1))
        val header = LinearLayout(context)
        header.setPadding(style.dp(44), 0, style.dp(14), 0)
        header.gravity = Gravity.CENTER_VERTICAL
        header.addView(style.text(context.getString(R.string.desk_files_name), 11.5f, style.textFaint), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(style.text(context.getString(R.string.desk_files_size), 11.5f, style.textFaint).apply { gravity = Gravity.END }, LinearLayout.LayoutParams(style.dp(90), LinearLayout.LayoutParams.WRAP_CONTENT))
        header.addView(style.text(context.getString(R.string.desk_files_modified), 11.5f, style.textFaint).apply { gravity = Gravity.END }, LinearLayout.LayoutParams(style.dp(150), LinearLayout.LayoutParams.WRAP_CONTENT))
        main.addView(header, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, style.dp(26)))
        val stack = FrameLayout(context)
        list.divider = null
        list.selector = android.graphics.drawable.ColorDrawable(0)
        list.adapter = adapter
        stack.addView(list, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        message = style.text("", 13.5f, style.textDim).apply {
            gravity = Gravity.CENTER
            isSingleLine = false
            visibility = View.GONE
        }
        stack.addView(message, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        main.addView(stack, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        row.addView(main, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        rootView.addView(row, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        list.setOnGenericMotionListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_BUTTON_PRESS && e.actionButton == MotionEvent.BUTTON_SECONDARY) {
                val i = list.pointToPosition(e.x.toInt(), e.y.toInt())
                contextMenu(i, e.rawX.toInt(), e.rawY.toInt())
                true
            } else {
                false
            }
        }
        list.setOnTouchListener { _, e ->
            val i = list.pointToPosition(e.x.toInt(), e.y.toInt())
            if (e.actionMasked == MotionEvent.ACTION_DOWN && i < 0 && e.buttonState and MotionEvent.BUTTON_SECONDARY == 0) select(-1)
            touched(i, e)
        }
        buildSidebar()
    }

    override fun restyled(): DeskContent = FilesContent(screen, icon).also { it.location = location }

    override fun attached(window: DeskWindow) {
        this.window = window
        load()
    }

    private fun tool(
        kind: Glyph.Kind,
        action: () -> Unit,
    ) = ImageView(context).apply {
        setImageDrawable(Glyph(kind, style.text))
        setPadding(style.dp(6), style.dp(6), style.dp(6), style.dp(6))
        style.hoverable(this, 6f)
        setOnClickListener { action() }
        layoutParams = LinearLayout.LayoutParams(style.dp(30), style.dp(30)).apply { rightMargin = style.dp(2) }
    }

    private fun places(): List<Place> =
        buildList {
            add(Place(phoneRoot, context.getString(R.string.desk_files_phone), false))
            for ((dir, name) in listOf(
                Environment.DIRECTORY_DOWNLOADS to R.string.desk_files_downloads,
                Environment.DIRECTORY_DOCUMENTS to R.string.desk_files_documents,
                Environment.DIRECTORY_PICTURES to R.string.desk_files_pictures,
                Environment.DIRECTORY_DCIM to R.string.desk_files_camera,
                Environment.DIRECTORY_MUSIC to R.string.desk_files_music,
                Environment.DIRECTORY_MOVIES to R.string.desk_files_videos,
            )) add(Place("$phoneRoot/$dir", context.getString(name), false))
            if (screen.host.runtime.linuxReady) add(Place(screen.host.runtime.proot.home.path, context.getString(R.string.desk_files_linux), true))
        }

    private fun buildSidebar() {
        sidebar.removeAllViews()
        for (p in places()) {
            val v = LinearLayout(context)
            v.gravity = Gravity.CENTER_VERTICAL
            v.setPadding(style.dp(8), 0, style.dp(8), 0)
            v.addView(ImageView(context).apply { setImageDrawable(Glyph(if (p.linux) Glyph.Kind.TERMINAL else if (p.path == phoneRoot) Glyph.Kind.SCREEN else Glyph.Kind.FOLDER, style.accent)) }, LinearLayout.LayoutParams(style.dp(18), style.dp(18)))
            v.addView(style.text(p.name, 13f, style.text).apply { setPadding(style.dp(10), 0, 0, 0) })
            val current = p.path == location.path
            v.background = style.round(if (current) style.selected else 0, 7f)
            if (!current) style.hoverable(v, 7f)
            v.setOnClickListener { go(p) }
            sidebar.addView(v, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, style.dp(32)).apply { bottomMargin = style.dp(2) })
        }
    }

    fun show(guest: String) {
        val proot = screen.host.runtime.proot
        val home = proot.account.home
        val storage = dev.omalauncher.storage.PhoneStorage.GUEST
        val name = guest.trimEnd('/').substringAfterLast('/')
        val place =
            when {
                guest == storage || guest.startsWith("$storage/") -> Place(phoneRoot + guest.removePrefix(storage), name, false)
                guest == home || guest.startsWith("$home/") -> Place(proot.home.path + guest.removePrefix(home), name, true)
                else -> return
            }
        go(place)
    }

    override fun park(): (DeskScreen) -> DeskContent? {
        val at = location
        return { s -> FilesContent(s, icon).also { it.go(at, remember = false) } }
    }

    private fun go(
        p: Place,
        remember: Boolean = true,
    ) {
        if (remember) {
            backStack += location
            forwardStack.clear()
        }
        location = p
        selected = -1
        load()
    }

    private fun goBack() {
        val p = backStack.removeLastOrNull() ?: return
        forwardStack += location
        go(p, remember = false)
    }

    private fun forward() {
        val p = forwardStack.removeLastOrNull() ?: return
        backStack += location
        go(p, remember = false)
    }

    private fun up() {
        val parent = File(location.path).parent ?: return
        val top = if (location.linux) screen.host.runtime.proot.rootfs.path else "/storage/emulated"
        if (!parent.startsWith(top) || parent == "/storage/emulated") return
        go(Place(parent, File(parent).name, location.linux))
    }

    private fun load() {
        val p = location
        path.text = displayPath(p)
        window?.setTitle(title)
        buildSidebar()
        thread(name = "desk-files") {
            val loaded: List<Item>? =
                if (p.linux) {
                    File(p.path).listFiles()?.filter { !it.name.startsWith(".") }?.map { Item(it.name, it.isDirectory, if (it.isDirectory) (it.list()?.size ?: 0).toLong() else it.length(), it.lastModified()) }
                } else if (!shell.up) {
                    null
                } else {
                    shell.list(p.path)?.map { Item(it.name, it.directory, it.size, it.modified) }
                }
            rootView.post {
                if (location !== p) return@post
                if (loaded == null) {
                    entries = emptyList()
                    message.text = context.getString(if (!p.linux && !shell.up) R.string.desk_need_shell else R.string.desk_files_unreadable)
                    message.visibility = View.VISIBLE
                } else {
                    entries = loaded.sortedWith(compareBy<Item>({ !it.directory }, { it.name.lowercase() }))
                    message.text = context.getString(R.string.desk_files_empty)
                    message.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
                }
                adapter.notifyDataSetChanged()
            }
        }
    }

    private fun displayPath(p: Place): String {
        if (p.linux) return "~" + p.path.removePrefix(screen.host.runtime.proot.home.path)
        return context.getString(R.string.desk_files_phone) + p.path.removePrefix(phoneRoot)
    }

    private fun full(item: Item) = location.path.trimEnd('/') + "/" + item.name

    private fun guest(item: Item): String? {
        val proot = screen.host.runtime.proot
        if (location.linux) return proot.account.home + full(item).removePrefix(proot.home.path)
        if (!dev.omalauncher.storage.PhoneStorage.supported() || !full(item).startsWith(phoneRoot)) return null
        return dev.omalauncher.storage.PhoneStorage.GUEST + full(item).removePrefix(phoneRoot)
    }

    private fun open(item: Item) {
        if (item.directory) return go(Place(full(item), item.name, location.linux))
        val guest = guest(item)
        val defaults = screen.host.defaults
        if (guest == null || !screen.host.runtime.linuxReady) return openOnPhone(item)
        screen.host.scope.launch {
            val handler = defaults.handler(defaults.type(guest))
            if (handler != null) defaults.open(handler.entry, guest) else openOnPhone(item)
        }
    }

    private fun openOnPhone(item: Item) {
        if (location.linux) {
            guest(item)?.let { screen.host.runtime.launchApp("xdg-open " + shellQuote(it)) }
            return
        }
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(item.name.substringAfterLast('.', "").lowercase()) ?: "*/*"
        thread(name = "desk-open") {
            val uri = shell.mediaUri(full(item)) ?: Uri.fromFile(File(full(item))).toString()
            val intent = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(uri), mime)
            rootView.post { screen.openIntent(intent, listOf("-d", uri, "-t", mime, "--grant-read-uri-permission"), item.name) }
        }
    }

    private fun openWith(
        item: Item,
        always: Boolean,
        done: (List<MenuItem>) -> Unit,
    ) {
        val guest = guest(item) ?: return done(listOf(MenuItem(context.getString(R.string.desk_files_android_app)) { openOnPhone(item) }))
        val defaults = screen.host.defaults
        screen.host.scope.launch {
            val type = defaults.type(guest)
            val current = defaults.handler(type)?.entry
            val apps = defaults.openers(type)
            done(
                apps.map { app ->
                    MenuItem(app.name, checked = always && app.entry == current) {
                        screen.host.scope.launch {
                            if (always) defaults.choose(type, app.entry)
                            defaults.open(app.entry, guest)
                        }
                    }
                } +
                    MenuItem(context.getString(R.string.desk_files_android_app), separatorBefore = apps.isNotEmpty(), checked = always && current == null) {
                        screen.host.scope.launch {
                            if (always) defaults.choose(type, dev.omalauncher.linux.LinuxDefaults.ANDROID)
                            openOnPhone(item)
                        }
                    },
            )
        }
    }

    private fun contextMenu(
        index: Int,
        x: Int,
        y: Int,
    ) {
        val item = entries.getOrNull(index)
        val many = picked().takeIf { it.size > 1 && item != null && index in chosen }
        val items =
            buildList {
                if (many != null) {
                    add(MenuItem(context.getString(R.string.desk_files_open)) { many.forEach(::open) })
                    add(MenuItem(context.getString(R.string.desk_files_delete_many, many.size), separatorBefore = true) { delete(many) })
                    add(MenuItem(context.getString(R.string.desk_files_copy_path), separatorBefore = true) { copyPaths(many) })
                } else if (item != null) {
                    add(MenuItem(context.getString(R.string.desk_files_open)) { open(item) })
                    if (!item.directory && screen.host.runtime.linuxReady) {
                        add(MenuItem(context.getString(R.string.desk_files_open_with), more = { done -> openWith(item, always = false, done) }))
                        add(MenuItem(context.getString(R.string.desk_files_always_with), more = { done -> openWith(item, always = true, done) }))
                    }
                    add(MenuItem(context.getString(R.string.desk_files_rename), separatorBefore = true) { rename(item) })
                    add(MenuItem(context.getString(R.string.desk_files_delete)) { delete(item) })
                    add(MenuItem(context.getString(R.string.desk_files_copy_path), separatorBefore = true) { copyPath(item) })
                }
                add(MenuItem(context.getString(R.string.desk_files_new_folder), separatorBefore = item != null) { newFolder() })
            }
        screen.showMenu(items, Rect(x, y, x, y))
    }

    private fun copyPath(item: Item) = copyPaths(listOf(item))

    private fun copyPaths(items: List<Item>) {
        val text = items.joinToString("\n") { if (location.linux) screen.host.runtime.proot.account.home + full(it).removePrefix(screen.host.runtime.proot.home.path) else full(it) }
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(items.first().name, text))
    }

    private fun op(
        op: Int,
        path: String,
        other: String? = null,
    ) {
        val linux = location.linux
        thread(name = "desk-files") {
            if (linux) {
                val f = File(path)
                when (op) {
                    DeskProtocol.OP_DELETE -> f.deleteRecursively()
                    DeskProtocol.OP_RENAME -> other?.let { f.renameTo(File(f.parentFile, it)) }
                    DeskProtocol.OP_MKDIR -> f.mkdirs()
                }
            } else {
                shell.fileOp(op, path, other)
            }
            rootView.post { load() }
        }
    }

    private fun rename(item: Item) = ask(context.getString(R.string.desk_files_rename), item.name) { name -> if (name.isNotBlank() && name != item.name && '/' !in name) op(DeskProtocol.OP_RENAME, full(item), name) }

    private fun newFolder() = ask(context.getString(R.string.desk_files_new_folder), context.getString(R.string.desk_files_untitled)) { name -> if (name.isNotBlank() && '/' !in name) op(DeskProtocol.OP_MKDIR, location.path.trimEnd('/') + "/" + name) }

    private fun delete(item: Item) = delete(listOf(item))

    private fun delete(items: List<Item>) {
        val question = if (items.size == 1) context.getString(R.string.desk_files_delete_ask, items[0].name) else context.getString(R.string.desk_files_delete_many_ask, items.size)
        val gone = { items.forEach { op(DeskProtocol.OP_DELETE, full(it)) } }
        val box = dialog(question, null) { gone() }
        prompt = Prompt(box, TextView(context), StringBuilder()) { gone() }
    }

    private fun ask(
        question: String,
        initial: String,
        done: (String) -> Unit,
    ) {
        val value = StringBuilder(initial)
        lateinit var field: TextView
        val box =
            dialog(question, value) { done(value.toString().trim()) }.also { v ->
                field = v.findViewWithTag("field")
            }
        prompt = Prompt(box, field, value, done)
        screen.focus(window ?: return)
    }

    private fun dialog(
        question: String,
        value: StringBuilder?,
        confirm: () -> Unit,
    ): View {
        prompt?.let { rootView.removeView(it.view) }
        val scrim = FrameLayout(context).apply {
            setBackgroundColor(0x88000000.toInt())
            setOnClickListener { closePrompt() }
        }
        val box = LinearLayout(context)
        box.orientation = LinearLayout.VERTICAL
        box.background = style.round(style.panelSolid, 12f, style.line)
        box.setPadding(style.dp(18), style.dp(16), style.dp(18), style.dp(14))
        box.isClickable = true
        box.addView(style.text(question, 14f, style.text, bold = true).apply { isSingleLine = false })
        if (value != null) {
            val field = style.text(value, 14f, style.text).apply {
                tag = "field"
                background = style.round(0x22FFFFFF, 7f, style.accent)
                setPadding(style.dp(10), 0, style.dp(10), 0)
                setOnClickListener { screen.host.activity?.askKeyboard() }
            }
            box.addView(field, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, style.dp(34)).apply { topMargin = style.dp(12) })
        }
        val buttons = LinearLayout(context)
        buttons.gravity = Gravity.END
        buttons.addView(button(context.getString(R.string.desk_cancel), false) { closePrompt() })
        buttons.addView(button(context.getString(R.string.desk_ok), true) {
            closePrompt()
            confirm()
        })
        box.addView(buttons, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = style.dp(14) })
        scrim.addView(box, FrameLayout.LayoutParams(style.dp(380), FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        rootView.addView(scrim, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        return scrim
    }

    private fun button(
        label: String,
        primary: Boolean,
        click: () -> Unit,
    ) = style.text(label, 13f, if (primary) 0xFFFFFFFF.toInt() else style.text, bold = primary).apply {
        gravity = Gravity.CENTER
        background = style.round(if (primary) style.accent else 0x22FFFFFF, 7f)
        setPadding(style.dp(16), 0, style.dp(16), 0)
        setOnClickListener { click() }
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, style.dp(30)).apply { leftMargin = style.dp(8) }
    }

    private fun closePrompt() {
        prompt?.let { rootView.removeView(it.view) }
        prompt = null
    }

    private fun select(index: Int) {
        selected = index
        chosen.clear()
        if (index >= 0) chosen += index
        anchor = index
        adapter.notifyDataSetChanged()
    }

    private fun click(
        index: Int,
        meta: Int,
    ) {
        when {
            meta and KeyEvent.META_SHIFT_ON != 0 && anchor >= 0 -> {
                if (meta and (KeyEvent.META_CTRL_ON or KeyEvent.META_META_ON) == 0) chosen.clear()
                chosen.addAll(minOf(anchor, index)..maxOf(anchor, index))
                selected = index
            }
            meta and (KeyEvent.META_CTRL_ON or KeyEvent.META_META_ON) != 0 -> {
                if (!chosen.remove(index)) chosen += index
                selected = index
                anchor = index
            }
            else -> return select(index)
        }
        adapter.notifyDataSetChanged()
    }

    private fun touched(
        position: Int,
        e: MotionEvent,
    ): Boolean {
        val mouse = e.isFromSource(android.view.InputDevice.SOURCE_MOUSE)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downMeta = e.metaState
                if (e.buttonState and MotionEvent.BUTTON_SECONDARY != 0) {
                    if (position >= 0 && position !in chosen) select(position)
                    if (position < 0) select(-1)
                    contextMenu(position, e.rawX.toInt(), e.rawY.toInt())
                    return true
                }
                dragging = false
                pressedAt = if (mouse) position else -1
                downY = e.rawY
                if (mouse) list.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                if (!mouse || (!dragging && kotlin.math.abs(e.rawY - downY) < style.dp(6))) return false
                dragging = true
                val at = IntArray(2)
                list.getLocationOnScreen(at)
                val y = (e.rawY - at[1]).toInt()
                val over = list.pointToPosition(style.dp(20), y).takeIf { it >= 0 } ?: if (y < 0) list.firstVisiblePosition else entries.size - 1
                val from = if (pressedAt >= 0) pressedAt else entries.size - 1
                chosen.clear()
                if (from >= 0 && over >= 0) chosen.addAll(minOf(from, over)..maxOf(from, over))
                anchor = from
                selected = over
                adapter.notifyDataSetChanged()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val was = dragging
                dragging = false
                pressedAt = -1
                if (was) return true
            }
        }
        return false
    }

    private var downY = 0f

    private fun picked(): List<Item> = chosen.mapNotNull(entries::getOrNull)

    override fun key(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) return true
        prompt?.let { p ->
            when (event.keyCode) {
                KeyEvent.KEYCODE_ESCAPE -> closePrompt()
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    closePrompt()
                    p.done(p.value.toString().trim())
                }
                KeyEvent.KEYCODE_DEL -> if (p.value.isNotEmpty()) p.value.setLength(p.value.length - 1)
                else -> event.unicodeChar.takeIf { it > 0 }?.let { p.value.append(it.toChar()) }
            }
            p.field.text = p.value
            return true
        }
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_DOWN -> select((selected + 1).coerceAtMost(entries.size - 1)).also { list.smoothScrollToPosition(selected) }
            KeyEvent.KEYCODE_DPAD_UP -> select((selected - 1).coerceAtLeast(0)).also { list.smoothScrollToPosition(selected) }
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> picked().forEach(::open)
            KeyEvent.KEYCODE_A -> if (event.isCtrlPressed || event.isMetaPressed) {
                chosen.clear()
                chosen.addAll(entries.indices)
                adapter.notifyDataSetChanged()
            } else {
                return false
            }
            KeyEvent.KEYCODE_DEL -> up()
            KeyEvent.KEYCODE_FORWARD_DEL -> picked().takeIf { it.isNotEmpty() }?.let { delete(it) }
            KeyEvent.KEYCODE_F2 -> entries.getOrNull(selected)?.let(::rename)
            KeyEvent.KEYCODE_F5 -> load()
            else -> return false
        }
        return true
    }

    override fun text(value: CharSequence): Boolean {
        val p = prompt ?: return false
        for (ch in value) {
            if (ch == '\n') {
                closePrompt()
                p.done(p.value.toString().trim())
                return true
            }
            p.value.append(ch)
        }
        p.field.text = p.value
        return true
    }

    override fun back(): Boolean {
        if (prompt != null) closePrompt() else up()
        return true
    }

    companion object {
        val phoneRoot: String = Environment.getExternalStorageDirectory().path
    }
}
