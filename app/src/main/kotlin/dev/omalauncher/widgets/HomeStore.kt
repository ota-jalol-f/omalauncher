package dev.omalauncher.widgets

import android.content.ComponentName
import android.content.Context
import androidx.annotation.MainThread
import androidx.compose.runtime.mutableStateListOf
import androidx.core.content.edit
import dev.omalauncher.storage.LauncherData
import dev.omalauncher.Runtime
import dev.omalauncher.apps.ProfileKind
import dev.omalauncher.widgets.lang.STORE_APP
import dev.omalauncher.widgets.lang.sha256Hex
import dev.omalauncher.theme.Toml
import dev.omalauncher.upgrade.SyncedFile
import java.io.File

/** [WidgetLayout] and [Shortcuts] keep their own saved copies for a launcher before layout.toml; the file wins when they differ. */
@MainThread
class HomeStore(
    context: Context,
    private val engine: WidgetEngine,
    private val runtime: Runtime,
) {
    private val dir = LauncherData.homeDir(context)
    private val layout get() = engine.layout
    private val shortcuts get() = engine.shortcuts

    /** Keys this launcher doesn't know are written back as they were. */
    private var table: Map<String, Any> = emptyMap()

    private val synced =
        SyncedFile(File(dir, FILE), File(dir, ERRORS), "home's layout") {
            table = HomeFile.encode(table, snapshot(Screen.MAIN), Screen.entries.filter { it != Screen.MAIN && layout.has(it) }.associateWith(::snapshot))
            Toml.write(table, HomeFile.HEADER)
        }

    val errors get() = synced.errors

    private val prefs = LauncherData.prefs(context)

    init {
        synced.onWritten = { text ->
            prefs.edit { putString(WRITTEN, hash(text)) }
            engine.androidWidgets.canonicalLayoutWritten()
            val savedIds = runCatching { Toml.parse(text) }.getOrNull()?.let { parsed ->
                val decoded = HomeFile.decode(parsed, layout.columnsOf(Screen.MAIN), layout.subgrid, layout::columnsOf)
                declaredAndroidWidgetIds(listOf(decoded.layout) + decoded.screens.filterKeys { it != Screen.MAIN }.values)
            }.orEmpty()
            engine.androidWidgets.layoutWritten(savedIds)
            pendingAndroidWidgetIds.removeAll(savedIds)
            pendingAndroidWidgetPages.keys.removeAll(savedIds)
        }
    }

    private var ready = false

    private var applying = false
    private val pendingAndroidWidgetIds = linkedSetOf<Int>()
    private val pendingAndroidWidgetPages = mutableMapOf<Int, Pair<Screen, Int>>()
    private val currentAndroidWidgetTiles = mutableStateListOf<AndroidWidgetTile>()
    private val androidWidgetTilesByScreen = Screen.entries.associateWith { mutableStateListOf<AndroidWidgetTile>() }
    private var acceptedLayout = false

    fun changed() {
        if (!applying && ready && synced.readable) synced.save()
    }

    fun androidWidgetTiles(): List<AndroidWidgetTile> = currentAndroidWidgetTiles

    fun androidWidgetTiles(screen: Screen): List<AndroidWidgetTile> {
        return androidWidgetTilesByScreen.getValue(screen)
    }

    fun removeAndroidWidgetTile(id: Int) {
        pendingAndroidWidgetIds.remove(id)
        pendingAndroidWidgetPages.remove(id)
        currentAndroidWidgetTiles.removeAll { it.appWidgetId == id }
        androidWidgetTilesByScreen.values.forEach { tiles -> tiles.removeAll { it.appWidgetId == id } }
        if (acceptedLayout) synced.readable = true
        layout.remove("android-widget:$id")
    }

    fun changed(androidWidgetId: Int, page: Int? = null, screen: Screen = Screen.MAIN) {
        if (applying) return
        val provider = engine.androidWidgets.records.firstOrNull { it.appWidgetId == androidWidgetId }?.provider ?: return
        val tile = AndroidWidgetTile(androidWidgetId, provider.flattenToString())
        val tiles = androidWidgetTilesByScreen.getValue(screen)
        val targetPage = page ?: 1
        if (tiles.none { it.appWidgetId == androidWidgetId }) tiles.add(tile)
        if (currentAndroidWidgetTiles.none { it.appWidgetId == androidWidgetId }) currentAndroidWidgetTiles.add(tile)
        pendingAndroidWidgetIds += androidWidgetId
        pendingAndroidWidgetPages[androidWidgetId] = screen to targetPage
        layout.setPage("android-widget:$androidWidgetId", targetPage, screen)
        if (ready && synced.readable) synced.save()
    }

    suspend fun settle() = synced.settle()

    fun loaded() {
        if (ready) return
        val text = synced.open()
        ready = true
        when {
            text == null -> {
                synced.create()
            }
            // Unedited since the launcher wrote it: the saved layout may be newer (a launcher before this file ran in between).
            hash(text) == prefs.getString(WRITTEN, null) -> {
                read(text, atStart = true)
            }
            else -> read(text, atStart = true)
        }
        synced.start { read(it, atStart = false) }
    }

    private fun read(
        text: String,
        atStart: Boolean,
    ) {
        if (text.isBlank()) {
            synced.readable = true
            synced.setProblems(emptyList())
            table = emptyMap()
            synced.save()
            return
        }
        val parsed =
            try {
                Toml.parse(text)
            } catch (e: Toml.Error) {
                acceptedLayout = false
                synced.readable = false
                synced.setProblems(listOf("$FILE ${e.message}; nothing in it was applied, and moving things on home won't save it until it's fixed"))
                return
            }
        synced.readable = true
        table = parsed
        // Says nothing about pages, as a file of only `version`: nothing to move, and apps left out mustn't all come off.
        if ("page" !in parsed) {
            acceptedLayout = false
            synced.readable = false
            synced.setProblems(listOf("$FILE: no [[page]]; home stays as it is"))
            return
        }
        val decoded = HomeFile.decode(parsed, layout.columnsOf(Screen.MAIN), layout.subgrid, layout::columnsOf)
        acceptedLayout = decoded.isValid
        synced.readable = decoded.problems.isEmpty()
        val alreadyDeclared = declaredAndroidWidgetIds(decoded.screens.values + decoded.layout)
        val added = (pendingAndroidWidgetIds - alreadyDeclared).mapNotNull { id ->
            engine.androidWidgets.records.firstOrNull { it.appWidgetId == id }?.let {
                pendingAndroidWidgetPages[id] to AndroidWidgetTile(id, it.provider.flattenToString())
            }
        }
        val mainAdded = added.mapNotNull { (placement, tile) ->
            when {
                placement == null -> null to tile
                placement.first == Screen.MAIN -> placement.second to tile
                else -> null
            }
        }
        val main = decoded.layout.copy(pages = appendAndroidWidgetTiles(decoded.layout.pages, mainAdded))
        val screens = decoded.screens.toMutableMap().apply {
            for (screen in Screen.entries.filter { it != Screen.MAIN }) {
                val screenAdded = added.mapNotNull { (placement, tile) ->
                    placement?.takeIf { it.first == screen }?.let { it.second to tile }
                }
                if (screenAdded.isNotEmpty()) {
                    val existing = this[screen] ?: HomeLayout(layout.columnsOf(screen), emptyList())
                    put(screen, existing.copy(pages = appendAndroidWidgetTiles(existing.pages, screenAdded)))
                }
            }
            put(Screen.MAIN, main)
        }
        currentAndroidWidgetTiles.clear()
        currentAndroidWidgetTiles.addAll(screens.values.flatMap { it.pages }
            .filterIsInstance<TilePage>().flatMap { it.tiles }.filterIsInstance<AndroidWidgetTile>())
        for (screen in Screen.entries) {
            val tiles = androidWidgetTilesByScreen.getValue(screen)
            tiles.clear()
            tiles.addAll(screens[screen]?.pages.orEmpty().filterIsInstance<TilePage>().flatMap { it.tiles }.filterIsInstance<AndroidWidgetTile>())
        }
        val declaredWidgetIds = declaredAndroidWidgetIds(screens.values)
        if (acceptedLayout) {
            screens.values.flatMap { it.pages }.filterIsInstance<TilePage>().flatMap { it.tiles }
                .filterIsInstance<AndroidWidgetTile>().forEach { tile ->
                    tile.provider?.let(ComponentName::unflattenFromString)?.let {
                        engine.androidWidgets.registerFromLayout(tile.appWidgetId, it)
                    }
                }
        }
        val problems = ArrayList(decoded.problems)
        val gone = apply(main, problems)
        for (screen in Screen.entries) {
            if (screen == Screen.MAIN) continue
            val section = screens[screen]
            if (section != null) applyOn(screen, section, problems) else if (layout.has(screen)) layout.reset(screen)
        }
        if (acceptedLayout) {
            val knownWidgetIds = engine.androidWidgets.records.map { it.appWidgetId }.toSet()
            val placed = screens.values.flatMap { screen ->
                screen.pages.filterIsInstance<TilePage>().flatMap { it.tiles }
            }.filterIsInstance<AndroidWidgetTile>()
            val validIds = placed.mapNotNull { tile ->
                val record = engine.androidWidgets.records.firstOrNull { it.appWidgetId == tile.appWidgetId }
                val provider = tile.provider?.let(ComponentName::unflattenFromString) ?: record?.provider
                provider?.let { tile.appWidgetId to it }
            }.toMap()
            engine.androidWidgets.reconcile(validIds, declaredWidgetIds, layoutAccepted = decoded.isValid)
            for (id in knownWidgetIds - validIds.keys) layout.remove("android-widget:$id")
            val registeredIds = engine.androidWidgets.records.map { it.appWidgetId }.toSet()
            if ((declaredWidgetIds - registeredIds).isNotEmpty()) synced.readable = false
        }
        if (atStart && gone) problems.removeAll { it.endsWith(MISSING) }
        synced.setProblems(problems)
        if ((atStart && gone) || decoded.layout.subgrid != layout.subgrid || screens.any { (screen, l) -> l.columns != layout.columnsOf(screen) } ||
            decoded.layout.pages.filterIsInstance<TilePage>().flatMap { it.tiles }.filterIsInstance<AndroidWidgetTile>().any { it.provider == null } ||
            added.isNotEmpty()) {
            if (synced.readable) synced.save()
        }
    }

    private fun snapshot(screen: Screen): HomeLayout {
        val pages = ArrayList<PageEntry>()
        val byPage = engine.itemsByPageOn(screen)
        for (page in byPage.keys.sorted()) {
            val items = byPage.getValue(page)
            for (item in items) if (item is WidgetItem && item.isFace) pages += FacePage(item.key)
            val tiles =
                items
                    .filterNot { it.isFace }
                    .sortedWith(compareBy({ layout.cell(it.key, screen)?.y ?: Int.MAX_VALUE }, { layout.cell(it.key, screen)?.x ?: Int.MAX_VALUE }))
                    .map { item ->
                        val cell = layout.cell(item.key, screen)
                        when (item) {
                            is WidgetItem -> WidgetTile(item.key, cell)
                            is Shortcut -> AppTile(fileKey(item.key), cell)
                            is Folder -> FolderTile(item.name, item.apps.map { fileKey(it.key) }, cell)
                            is AndroidWidgetItem -> AndroidWidgetTile(item.appWidgetId, item.provider?.flattenToString(), cell)
                        }
                    }
            if (tiles.isNotEmpty()) pages += TilePage(tiles)
        }
        return HomeLayout(layout.columnsOf(screen), pages, layout.subgrid)
    }

    private fun applyOn(
        screen: Screen,
        section: HomeLayout,
        problems: MutableList<String>,
    ) {
        val numbers = HomeFile.numbers(section.pages)
        val cols = layout.columnsOf(screen)
        val onHome = engine.itemsByPageOn(Screen.MAIN).values.flatten().associateBy { it.key }
        val specs = engine.specs.filter(engine::onHome).associateBy { it.file.name }
        val placed = HashSet<String>()
        val moves = ArrayList<Pair<HomeItem, Int>>()
        val cells = HashMap<String, Cell?>()
        val prefix = "${screen.key}."

        fun item(
            tile: Tile,
            where: String,
        ): HomeItem? {
            val key =
                when (tile) {
                    is WidgetTile -> tile.file
                    is AppTile -> shortcutKey(tile.app)
                    is FolderTile -> tile.apps.firstNotNullOfOrNull(::shortcutKey)?.let { first -> shortcuts.items.firstOrNull { it.key == first }?.folder }
                    is AndroidWidgetTile -> "android-widget:${tile.appWidgetId}"
                }
            val item = key?.let(onHome::get) ?: (tile as? AndroidWidgetTile)?.let { saved ->
                if (!acceptedLayout) null else {
                    val provider = saved.provider?.let(ComponentName::unflattenFromString)
                        ?: engine.androidWidgets.records.firstOrNull { it.appWidgetId == saved.appWidgetId }?.provider
                    AndroidWidgetItem(saved.appWidgetId, provider = provider)
                }
            }
            return when {
                item == null -> null.also {
                    val label = when (tile) {
                        is WidgetTile -> tile.file
                        is AppTile -> tile.app
                        is FolderTile -> "the folder"
                        is AndroidWidgetTile -> "Android widget ${tile.appWidgetId}"
                    }
                    problems += "$where: $label isn't on home; the pages at the top put things on home"
                }
                !placed.add(item.key) -> null.also { problems += "$where: ${item.key} is on this screen already; left out here" }
                else -> item
            }
        }

        section.pages.forEachIndexed { i, entry ->
            val page = numbers[i]
            val where = "${prefix}page ${i + 1}"
            when (entry) {
                is FacePage -> {
                    val item = item(WidgetTile(entry.file), where) ?: return@forEachIndexed
                    if (!item.isFace) problems += "$where: ${entry.file} isn't a face; write it as a tile" else moves += item to page
                }
                is TilePage -> {
                    val taken = ArrayList<Cell>()
                    entry.tiles.forEachIndexed { j, tile ->
                        val at = "$where, tile ${j + 1}"
                        val item = item(tile, at) ?: return@forEachIndexed
                        if (item.isFace) {
                            problems += "$at: ${item.key} is a face; write it as a page, face = \"${item.key}\""
                            return@forEachIndexed
                        }
                        moves += item to page
                        val size = (item as? AndroidWidgetItem)?.size?.let(::units) ?: sizeOf(item.key, screen, specs, cols)
                        cells[item.key] = cell(tile.cell, size, section, cols, item.resizable, taken, at, problems)?.let { c ->
                            if (item is AndroidWidgetItem && item.providerSizeReady) clampAndroid(c, item.minSize, item.maxSize, cols) else c
                        }
                    }
                }
            }
        }

        applying = true
        try {
            for ((item, page) in moves) if (layout.page(item.key, screen) != page) engine.moveToPage(item, page, screen)
            for ((key, cell) in cells) if (cell == null) layout.clearCell(key, screen) else layout.set(key, cell, screen)
            layout.save()
        } finally {
            applying = false
        }
    }

    private fun apply(
        file: HomeLayout,
        problems: MutableList<String>,
    ): Boolean {
        val numbers = HomeFile.numbers(file.pages)
        val specs = engine.specs.filter(engine::onHome).associateBy { it.file.name }
        val cols = layout.columnsOf(Screen.MAIN)
        var gone = false
        val placed = HashSet<String>()
        val widgets = ArrayList<Pair<WidgetSpec, Int>>()
        val androidWidgets = ArrayList<Pair<AndroidWidgetItem, Int>>()
        val apps = ArrayList<Shortcut>()
        val folders = ArrayList<FolderEntry>()
        val cells = HashMap<String, Cell?>()
        val known = shortcuts.items.associateBy { it.key }

        fun widget(
            name: String,
            page: Int,
            face: Boolean,
            where: String,
        ): Boolean {
            val spec = specs[name]
            when {
                spec == null -> {
                    gone = true
                    problems += "$where: $name$MISSING"
                }
                spec.isFace != face -> problems += if (face) "$where: $name isn't a face; write it as a tile" else "$where: $name is a face; write it as a page, face = \"$name\""
                !placed.add(name) -> problems += "$where: $name is on home already; left out here"
                else -> {
                    widgets += spec to page
                    return true
                }
            }
            return false
        }

        fun app(
            name: String,
            page: Int,
            folder: String?,
            where: String,
        ): Shortcut? {
            val key = shortcutKey(name)
            val app = key?.let { known[it] ?: newShortcut(it) }
            return when {
                app == null -> null.also { problems += "$where: $name isn't an app on this phone; see the drawer" }
                !placed.add(app.key) -> null.also { problems += "$where: $name is on home already; left out here" }
                else -> app.copy(page = page, folder = folder).also { apps += it }
            }
        }

        file.pages.forEachIndexed { i, entry ->
            val page = numbers[i]
            val where = "page ${i + 1}"
            when (entry) {
                is FacePage -> widget(entry.file, page, face = true, where)
                is TilePage -> {
                    val taken = ArrayList<Cell>()
                    entry.tiles.forEachIndexed { j, tile ->
                        val at = "$where, tile ${j + 1}"
                        val key: String
                        val size: Pair<Int, Int>
                        when (tile) {
                            is WidgetTile -> {
                                if (!widget(tile.file, page, face = false, at)) return@forEachIndexed
                                key = tile.file
                                size = sizeOf(key, Screen.MAIN, specs, cols)
                            }
                            is AppTile -> {
                                key = app(tile.app, page, null, at)?.key ?: return@forEachIndexed
                                size = 1 to 1
                            }
                            is FolderTile -> {
                                val first = tile.apps.firstNotNullOfOrNull(::shortcutKey)
                                val folder = first?.let { known[it] }?.folder ?: ("folder:" + System.currentTimeMillis().toString(36) + "-$i-$j")
                                val members = tile.apps.mapNotNull { app(it, page, folder, at) }
                                if (members.isEmpty()) return@forEachIndexed
                                folders += FolderEntry(folder, page, tile.name)
                                key = folder
                                size = 1 to 1
                            }
                            is AndroidWidgetTile -> {
                                val record = engine.androidWidgets.records.firstOrNull { it.appWidgetId == tile.appWidgetId }
                                val provider = tile.provider?.let(ComponentName::unflattenFromString) ?: record?.provider
                                if (provider != null) engine.androidWidgets.registerFromLayout(tile.appWidgetId, provider)
                                if (provider == null) {
                                    problems += "$at: Android widget ${tile.appWidgetId} has no provider identity; kept in the saved layout"
                                    val item = AndroidWidgetItem(tile.appWidgetId, page, null, providerSizeReady = false, providerSizeFits = false)
                                    if (!placed.add(item.key)) {
                                        problems += "$at: Android widget ${tile.appWidgetId} is on home already; left out here"
                                        return@forEachIndexed
                                    }
                                    androidWidgets += item to page
                                    key = item.key
                                    size = tile.cell?.let { it.w to it.h } ?: (1 to 1)
                                } else {
                                    val canonicalRecord = record ?: AndroidWidgetRecord(tile.appWidgetId, provider)
                                    val dimensions = engine.androidWidgets.providerSize(tile.appWidgetId, Screen.MAIN, layout.geometry?.takeIf { geometry -> geometry.screen == Screen.MAIN })
                                    val item = AndroidWidgetItem(
                                        appWidgetId = tile.appWidgetId, page = page, provider = canonicalRecord.provider,
                                        minSize = dimensions.minimum,
                                        maxSize = dimensions.maximum, size = dimensions.target, resizeMode = dimensions.resizeMode,
                                        providerSizeReady = dimensions.geometryReady, providerSizeFits = dimensions.fits,
                                    )
                                    if (!placed.add(item.key)) {
                                        problems += "$at: Android widget ${tile.appWidgetId} is on home already; left out here"
                                        return@forEachIndexed
                                    }
                                    androidWidgets += item to page
                                    key = item.key
                                    size = units(dimensions.target)
                                }
                            }
                        }
                        if (key in cells) return@forEachIndexed
                        cells[key] = cell(tile.cell, size, file, cols, tile is WidgetTile || tile is AndroidWidgetTile, taken, at, problems)?.let { c ->
                            if (tile !is AndroidWidgetTile || tile.provider == null) return@let c
                            val dimensions = engine.androidWidgets.providerSize(tile.appWidgetId, Screen.MAIN, layout.geometry?.takeIf { it.screen == Screen.MAIN })
                            if (dimensions.geometryReady) clampAndroid(c, dimensions.minimum, dimensions.maximum, cols) else c
                        }
                    }
                }
            }
        }

        applying = true
        try {
            for ((spec, page) in widgets) if (layout.page(spec.file.name, Screen.MAIN) != page) engine.moveToPage(WidgetItem(spec), page, Screen.MAIN)
            for ((item, page) in androidWidgets) if (layout.page(item.key, Screen.MAIN) != page) engine.moveToPage(item, page, Screen.MAIN)
            shortcuts.replace(apps, folders)
            for ((key, cell) in cells) if (cell == null) layout.clearCell(key, Screen.MAIN) else layout.set(key, cell, Screen.MAIN)
            layout.save()
        } finally {
            applying = false
        }
        return gone
    }

    private fun sizeOf(
        key: String,
        screen: Screen,
        specs: Map<String, WidgetSpec>,
        cols: Int,
    ): Pair<Int, Int> {
        layout.cell(key, screen)?.let { return it.w to it.h }
        val (w, h) = specs[key]?.size ?: (cols / 2 to 3)
        return w * layout.subgrid to h * layout.subgrid
    }

    private fun cell(
        cell: Cell?,
        size: Pair<Int, Int>,
        file: HomeLayout,
        to: Int,
        resizable: Boolean,
        taken: MutableList<Cell>,
        at: String,
        problems: MutableList<String>,
    ): Cell? {
        val c = cell?.let { rescaled(it, size, file, to, resizable) }
        return when {
            c == null -> null
            c.x + c.w > to * layout.subgrid -> null.also { problems += "$at: off the grid's $to columns; it took the first free spot" }
            taken.any { it.overlaps(c) } -> null.also { problems += "$at: overlaps a tile before it; it took the first free spot" }
            else -> c.also { taken += it }
        }
    }

    private fun units(cells: Pair<Int, Int>) = cells.first * layout.subgrid to cells.second * layout.subgrid

    private fun clampAndroid(
        c: Cell,
        minimum: Pair<Int, Int>,
        maximum: Pair<Int, Int>?,
        cols: Int,
    ) = clampCellSize(c, units(minimum), maximum?.let(::units), cols * layout.subgrid)

    private fun rescaled(
        c: Cell,
        size: Pair<Int, Int>,
        file: HomeLayout,
        to: Int,
        resizable: Boolean,
    ): Cell {
        val unsized = resizable && (c.w <= 0 || c.h <= 0)
        val placed = (if (unsized) c.copy(w = 1, h = 1) else c).regridded(file.columns, to, file.subgrid, layout.subgrid, whole = !resizable)
        return if (unsized) placed.copy(w = size.first, h = size.second) else placed
    }

    private fun fileKey(key: String): String {
        if (!key.startsWith(APP)) return key
        val app = key.removePrefix(APP)
        if ('@' in app) return app
        val pkg = app.substringBefore('/')
        val drawer = runtime.androidApps.apps.filter { it.profile == null && it.component.packageName == pkg }
        return if (drawer.size == 1 && drawer[0].key == app) pkg else app
    }

    private fun shortcutKey(name: String): String? {
        val n = name.trim()
        if (PREFIXES.any { n.startsWith(it) }) return if (n.startsWith(APP)) APP + kindKey(n.removePrefix(APP)) else n
        if ('/' in n) return APP + kindKey(n)
        runtime.androidApps.apps.firstOrNull { it.profile == null && it.component.packageName == n }?.let { return APP + it.key }
        return shortcuts.items.firstOrNull { it.key.startsWith(APP) && it.profile == null && it.component?.packageName == n }?.key
    }

    private fun kindKey(name: String): String {
        val kind = ProfileKind.entries.firstOrNull { name.endsWith("@${it.word}") } ?: return name
        val owner = name.removeSuffix("@${kind.word}")
        val component = ComponentName.unflattenFromString(owner)
        val app =
            runtime.androidApps.apps.firstOrNull {
                it.profileKind == kind &&
                    if (component != null) it.component == component else it.component.packageName == owner
            }
        return app?.key ?: name
    }

    private fun newShortcut(key: String): Shortcut? =
        when {
            key.startsWith(APP) -> runtime.androidApps.apps.firstOrNull { APP + it.key == key }?.let { Shortcut(key, 1, it.label, component = it.component, profile = it.profile) }
            key.startsWith(LINUX) -> runtime.linuxApps.apps.firstOrNull { LINUX + it.id == key }?.let { Shortcut(key, 1, it.name, linux = it) }
            key.startsWith(OWL) -> engine.specs.app(key.removePrefix(OWL))?.let { Shortcut(key, 1, it.name, owl = it.file.name) }
            key.startsWith(SHORTCUT) ->
                runtime.androidApps.shortcuts.firstOrNull { SHORTCUT + it.key == key }?.let {
                    Shortcut(key, 1, it.label, profile = it.profile, androidShortcut = it.ref)
                }
            key == STORE_APP -> Shortcut(key, 1, runtime.storeLabel)
            else -> null
        }

    companion object {
        const val FILE = "layout.toml"
        const val ERRORS = "errors.txt"

        const val GUEST_DIR = ".config/omalauncher/home"

        private const val WRITTEN = "home_layout_written"
        private const val MISSING = " isn't in widgets/; left out"
        private const val APP = "app:"
        private const val LINUX = "linux:"
        private const val OWL = "owl:"
        private const val SHORTCUT = "shortcut:"
        private val PREFIXES = listOf(APP, LINUX, OWL, SHORTCUT, STORE_APP)
    }

    private fun hash(text: String) = sha256Hex(text.toByteArray())
}
