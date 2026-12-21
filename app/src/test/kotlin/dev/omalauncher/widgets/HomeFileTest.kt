package dev.omalauncher.widgets

import dev.omalauncher.theme.Toml
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeFileTest {
    private val layout =
        HomeLayout(
            6,
            listOf(
                FacePage("terminal.owl"),
                TilePage(
                    listOf(
                        WidgetTile("50-memory.owl", Cell(0, 0, 3, 4)),
                        AppTile("org.mozilla.firefox", Cell(3, 0, 1, 1)),
                        FolderTile("Work", listOf("com.slack", "linux:foot"), Cell(4, 0, 1, 1)),
                        FolderTile(null, listOf("a", "b"), Cell(5, 0, 1, 1)),
                        AndroidWidgetTile(123, cell = Cell(0, 4, 2, 2)),
                    ),
                ),
                TilePage(listOf(WidgetTile("60-owl.owl", Cell(0, 0, 6, 3)))),
            ),
        )

    @Test fun readsWhatItWrites() {
        val text = Toml.write(HomeFile.encode(emptyMap(), layout), HomeFile.HEADER)
        val decoded = HomeFile.decode(Toml.parse(text), 6)
        assertEquals(emptyList<String>(), decoded.problems)
        assertEquals(layout.copy(pages = layout.pages.map { p -> if (p is TilePage) TilePage(p.tiles.map(::unsized)) else p }), decoded.layout)
    }

    private fun unsized(t: Tile) =
        when (t) {
            is WidgetTile -> t
            is AppTile -> t.copy(cell = t.cell?.copy(w = 0, h = 0))
            is FolderTile -> t.copy(cell = t.cell?.copy(w = 0, h = 0))
            is AndroidWidgetTile -> t
        }

    @Test fun spacesNameAFolderWithoutAName() {
        assertNull(HomeFile.folderName(""))
        assertEquals(" ", HomeFile.folderName("   "))
        assertEquals("Work", HomeFile.folderName("  Work "))
        for (blank in listOf(" ", "\u00A0", "\u200B", "\u3164", " \u2800 ")) assertNull(blank, HomeFile.shownName(HomeFile.folderName(blank)))
        assertEquals("Work", HomeFile.shownName("Work"))
        assertNull(HomeFile.shownName(null))
    }

    @Test fun aFolderNamedWithASpaceStaysUntitled() {
        val untitled = HomeLayout(6, listOf(TilePage(listOf(FolderTile(" ", listOf("a", "b"), Cell(0, 0, 1, 1))))))
        val text = Toml.write(HomeFile.encode(emptyMap(), untitled), HomeFile.HEADER)
        assertTrue(text, "folder = \" \"" in text)
        val decoded = HomeFile.decode(Toml.parse(text), 6)
        assertEquals(emptyList<String>(), decoded.problems)
        assertEquals(" ", ((decoded.layout.pages.single() as TilePage).tiles.single() as FolderTile).name)
    }

    @Test fun writesAndReadsAndroidWidgetIds() {
        val source = HomeLayout(6, listOf(TilePage(listOf(AndroidWidgetTile(431, "pkg/.Provider", Cell(1, 2, 3, 4))))))
        val text = Toml.write(HomeFile.encode(emptyMap(), source), HomeFile.HEADER)
        val decoded = HomeFile.decode(Toml.parse(text), 6)
        assertEquals(emptyList<String>(), decoded.problems)
        assertTrue(decoded.isValid)
        assertEquals(source, decoded.layout)
    }

    @Test fun addsNewAndroidWidgetToRequestedExistingPage() {
        val pages = listOf(
            TilePage(listOf(AppTile("first.page"))),
            TilePage(listOf(AppTile("current.page"))),
        )

        val placed = appendAndroidWidgetTiles(pages, listOf(2 to AndroidWidgetTile(432, "pkg/.Provider")))

        assertEquals(pages[0], placed[0])
        assertEquals(TilePage(listOf(AppTile("current.page"), AndroidWidgetTile(432, "pkg/.Provider"))), placed[1])
    }

    @Test fun rejectsMalformedAndroidWidgetProvider() {
        val decoded = HomeFile.decode(Toml.parse("[[page]]\ntiles = [ { androidWidget = 431, provider = \"not-a-component\" } ]\n"), 6)
        assertTrue(decoded.problems.any { "provider takes a flattened component name" in it })
        assertTrue(!decoded.isValid)
    }

    @Test fun keepsValidOrdinaryTilesWhenAnotherTileHasSemanticErrors() {
        val decoded = HomeFile.decode(
            Toml.parse("[[page]]\ntiles = [ { app = \"pkg/.Main\" }, { app = 4 } ]\n"),
            6,
        )
        assertTrue(decoded.layout.pages.filterIsInstance<TilePage>().flatMap { it.tiles }.any { it is AppTile && it.app == "pkg/.Main" })
        assertTrue(decoded.problems.isNotEmpty())
    }

    @Test fun androidWidgetResizeModeAllowsOnlyProviderAxes() {
        assertEquals(false to false, allowedResizeDimensions(android.appwidget.AppWidgetProviderInfo.RESIZE_NONE))
        assertEquals(true to false, allowedResizeDimensions(android.appwidget.AppWidgetProviderInfo.RESIZE_HORIZONTAL))
        assertEquals(false to true, allowedResizeDimensions(android.appwidget.AppWidgetProviderInfo.RESIZE_VERTICAL))
        assertEquals(true to true, allowedResizeDimensions(android.appwidget.AppWidgetProviderInfo.RESIZE_BOTH))
    }

    @Test fun androidWidgetResizeEdgesIgnoreForbiddenAxes() {
        val diagonal = ResizeEdges(left = true, right = false, top = true, bottom = false)
        assertEquals(ResizeEdges(false, false, false, false), allowedResizeEdges(diagonal, android.appwidget.AppWidgetProviderInfo.RESIZE_NONE))
        assertEquals(ResizeEdges(true, false, false, false), allowedResizeEdges(diagonal, android.appwidget.AppWidgetProviderInfo.RESIZE_HORIZONTAL))
        assertEquals(ResizeEdges(false, false, true, false), allowedResizeEdges(diagonal, android.appwidget.AppWidgetProviderInfo.RESIZE_VERTICAL))
        assertEquals(diagonal, allowedResizeEdges(diagonal, android.appwidget.AppWidgetProviderInfo.RESIZE_BOTH))
    }

    @Test fun clampsResizeToProviderMaximumAndKeepsOppositeEdge() {
        val original = Cell(1, 2, 2, 3)
        assertEquals(Cell(1, 2, 3, 4), clampResize(original, Cell(1, 2, 5, 8), 1 to 1, 3 to 4, 6))
        assertEquals(Cell(0, 2, 3, 3), clampResize(original, Cell(0, 2, 5, 3), 1 to 1, 3 to 4, 6))
        assertEquals(Cell(2, 2, 1, 3), clampResize(original, Cell(2, 2, 1, 3), 1 to 1, 3 to 4, 6))
    }

    @Test fun clampsImportedCellSpansToProviderBounds() {
        assertEquals(
            Cell(2, 3, 3, 4),
            clampCellSize(Cell(2, 3, 5, 8), 2 to 2, 3 to 4, 6),
        )
    }

    @Test fun reconciliationProtectsDeclaredAndPendingHostIds() {
        assertEquals(
            setOf(5),
            appWidgetIdsToDelete(
                hostIds = setOf(1, 2, 3, 4, 5),
                declaredIds = setOf(1, 2),
                pendingIds = setOf(3, 4),
            ),
        )
    }

    @Test fun legacyIdsWithoutRecordsKeepTheirMigrationPreferences() {
        assertEquals(
            setOf(431),
            legacyWidgetIdsWithoutRecords(
                legacyIds = setOf(431, 432),
                hostIds = setOf(431),
                recordedIds = emptySet(),
            ),
        )
    }

    @Test fun declaredWidgetIdsDoNotDependOnProviderMetadata() {
        assertEquals(
            setOf(431),
            declaredAndroidWidgetIds(
                listOf(HomeLayout(6, listOf(TilePage(listOf(AndroidWidgetTile(431)))))),
            ),
        )
    }

    @Test fun ignoresProviderResizeMinimumAndClampsTargetToMaximum() {
        assertEquals(
            AndroidWidgetCellSize(1 to 1, 3 to 3, 3 to 3),
            providerCellSize(
                geometry = WidgetGridGeometry(72f, 72f, 8, 432, 432, 6, 6, Screen.MAIN, false),
                screen = Screen.MAIN,
                turned = false,
                minWidthPx = 152,
                minHeightPx = 152,
                targetCellWidth = 5,
                targetCellHeight = 5,
                maxResizeWidthPx = 224,
                maxResizeHeightPx = 224,
            ),
        )
    }

    @Test fun convertsProviderDimensionsToSameCellCountsAtEachDensity() {
        fun sizeAtDensity(density: Float) =
            providerCellSize(
                geometry = WidgetGridGeometry(72f * density, 72f * density, (8 * density).toInt(), 432, 432, 6, 6, Screen.MAIN, false),
                screen = Screen.MAIN,
                turned = false,
                minWidthPx = (152 * density).toInt(),
                minHeightPx = (152 * density).toInt(),
                targetCellWidth = null,
                targetCellHeight = null,
                maxResizeWidthPx = 0,
                maxResizeHeightPx = 0,
            )

        assertEquals(3 to 3, sizeAtDensity(1f).target)
        assertEquals(3 to 3, sizeAtDensity(2f).target)
    }

    @Test fun keepsTargetCellCountsIndependentOfDisplayDensity() {
        fun sizeAtDensity(density: Float) =
            providerCellSize(
                geometry = WidgetGridGeometry(72f * density, 72f * density, (8 * density).toInt(), 432, 432, 6, 6, Screen.MAIN, false),
                screen = Screen.MAIN,
                turned = false,
                minWidthPx = (152 * density).toInt(),
                minHeightPx = (80 * density).toInt(),
                targetCellWidth = 3,
                targetCellHeight = 2,
                maxResizeWidthPx = 0,
                maxResizeHeightPx = 0,
            )

        assertEquals(3 to 2, sizeAtDensity(1f).target)
        assertEquals(3 to 2, sizeAtDensity(2f).target)
    }

    @Test fun usesProviderMinimumForInitialTargetWhenResizeBoundsAreAbsent() {
        assertEquals(
            AndroidWidgetCellSize(1 to 1, 3 to 3, 6 to 6),
            providerCellSize(
                geometry = WidgetGridGeometry(72f, 72f, 8, 432, 432, 6, 6, Screen.MAIN, false),
                screen = Screen.MAIN,
                turned = false,
                minWidthPx = 152,
                minHeightPx = 152,
                targetCellWidth = null,
                targetCellHeight = null,
                maxResizeWidthPx = 0,
                maxResizeHeightPx = 0,
            ),
        )
    }

    @Test fun keepsKeysItDoesntKnow() {
        val table = Toml.parse("version = 1\nfuture = \"x\"\n[[page]]\nface = \"a.owl\"\n")
        assertEquals("x", HomeFile.encode(table, layout)["future"])
    }

    @Test fun writesAndReadsACoverSection() {
        val cover = HomeLayout(4, listOf(TilePage(listOf(WidgetTile("50-memory.owl", Cell(0, 0, 4, 3)), AppTile("org.mozilla.firefox", Cell(0, 3, 1, 1)))), TilePage(listOf(WidgetTile("60-owl.owl", null)))))
        val text = Toml.write(HomeFile.encode(emptyMap(), layout, mapOf(Screen.COVER to cover)), HomeFile.HEADER)
        val mainPages = text.lastIndexOf("[[page]]")
        val section = text.indexOf("[cover]\ncolumns = 4\n")
        assertTrue(text, section > mainPages && text.indexOf("[[cover.page]]", section) > section)
        val decoded = HomeFile.decode(Toml.parse(text), 6)
        assertEquals(emptyList<String>(), decoded.problems)
        assertEquals(setOf(Screen.MAIN, Screen.COVER), decoded.screens.keys)
        assertEquals(decoded.layout, decoded.screens[Screen.MAIN])
        assertEquals(cover.copy(pages = cover.pages.map { p -> if (p is TilePage) TilePage(p.tiles.map(::unsized)) else p }), decoded.screens[Screen.COVER])
    }

    @Test fun writesAndReadsAnUnfoldedSectionOnItsOwnGrid() {
        val unfolded = HomeLayout(12, listOf(TilePage(listOf(WidgetTile("50-memory.owl", Cell(0, 0, 6, 4)), WidgetTile("60-owl.owl", Cell(6, 0, 6, 3))))))
        val cover = HomeLayout(6, listOf(TilePage(listOf(WidgetTile("60-owl.owl", Cell(0, 0, 6, 3))))))
        val text = Toml.write(HomeFile.encode(emptyMap(), layout, mapOf(Screen.COVER to cover, Screen.UNFOLDED to unfolded)), HomeFile.HEADER)
        assertTrue(text, text.contains("[unfolded]\ncolumns = 12\n") && text.contains("[[unfolded.page]]"))
        val decoded = HomeFile.decode(Toml.parse(text), 6)
        assertEquals(emptyList<String>(), decoded.problems)
        assertEquals(unfolded, decoded.screens[Screen.UNFOLDED])
        assertEquals(cover, decoded.screens[Screen.COVER])
        val bare = HomeFile.decode(Toml.parse("[[page]]\nface = \"a.owl\"\n[[unfolded.page]]\ntiles = [ { widget = \"b.owl\", x = 6, y = 0, w = 6, h = 2 } ]\n"), 6) { if (it == Screen.UNFOLDED) 12 else 6 }
        assertEquals(12, bare.screens.getValue(Screen.UNFOLDED).columns)
        assertEquals(6, bare.layout.columns)
    }

    @Test fun aFileWithoutACoverSectionHasNoCoverLayout() {
        val decoded = HomeFile.decode(Toml.parse("[[page]]\nface = \"a.owl\"\n"), 6)
        assertEquals(setOf(Screen.MAIN), decoded.screens.keys)
        val bad = HomeFile.decode(Toml.parse("[[page]]\nface = \"a.owl\"\n[cover]\ncolumns = 0\n[[cover.page]]\nother = 1\n"), 6)
        assertEquals(setOf(Screen.MAIN, Screen.COVER), bad.screens.keys)
        assertEquals(6, bad.screens.getValue(Screen.COVER).columns)
        val problems = bad.problems.joinToString("\n")
        assertTrue(problems, "cover.columns:" in problems && "cover.page 1: other isn't a page's" in problems)
    }

    @Test fun numbersPagesFromTheFirstOfTiles() {
        assertEquals(listOf(-1, 0, 1, 2, 3), HomeFile.numbers(listOf(FacePage("a"), FacePage("b"), TilePage(emptyList()), FacePage("c"), TilePage(emptyList()))))
        assertEquals(listOf(1), HomeFile.numbers(listOf(TilePage(emptyList()))))
        assertEquals(listOf(-1, 0), HomeFile.numbers(listOf(FacePage("a"), FacePage("b"))))
    }

    @Test fun tilesWithoutAPlaceTakeTheFirstFreeSpot() {
        val decoded = HomeFile.decode(Toml.parse("[[page]]\ntiles = [ { widget = \"a.owl\" }, { app = \"b\", x = 2, y = 1 } ]\n"), 6)
        assertEquals(emptyList<String>(), decoded.problems)
        assertEquals(TilePage(listOf(WidgetTile("a.owl", null), AppTile("b", Cell(2, 1, 0, 0)))), decoded.layout.pages.single())
    }

    @Test fun saysWhatItCouldntRead() {
        val text =
            """
            columns = 2.5
            [[page]]
            face = "a.owl"
            tiles = [ { widget = "b.owl", x = 1 }, { app = "c", widget = "d" }, { app = "" }, { widget = "e.owl", x = 0, y = 0, w = 0, h = 2 }, "f" ]
            other = 1
            """.trimIndent()
        val decoded = HomeFile.decode(Toml.parse(text), 6)
        assertEquals(6, decoded.layout.columns)
        assertEquals(listOf(FacePage("a.owl"), TilePage(listOf(WidgetTile("b.owl", null), WidgetTile("e.owl", Cell(0, 0, 0, 0))))), decoded.layout.pages)
        val problems = decoded.problems.joinToString("\n")
        for (part in listOf("columns:", "other isn't a page's", "its tiles went on the next", "tile 1: x and y", "tile 2: a tile is one of", "tile 3: app takes", "tile 4: w takes", "tile 5: write a tile")) {
            assertTrue(problems, part in problems)
        }
    }

    @Test fun writesTheSubgridOnlyWhenCellsAreSplit() {
        val whole = Toml.write(HomeFile.encode(emptyMap(), layout), HomeFile.HEADER)
        assertTrue(whole, "\nsubgrid =" !in whole)
        assertTrue(whole, "version = 1\n" in whole)
        assertEquals(whole, Toml.write(HomeFile.encode(Toml.parse(whole), HomeFile.decode(Toml.parse(whole), 6).layout), HomeFile.HEADER))
        val fine = layout.copy(subgrid = 3, pages = listOf(TilePage(listOf(WidgetTile("50-memory.owl", Cell(0, 0, 4, 5)), AppTile("org.mozilla.firefox", Cell(6, 0, 3, 3))))))
        val text = Toml.write(HomeFile.encode(emptyMap(), fine), HomeFile.HEADER)
        assertTrue(text, "version = 2\ncolumns = 6\nsubgrid = 3\n" in text)
        val decoded = HomeFile.decode(Toml.parse(text), 6)
        assertEquals(emptyList<String>(), decoded.problems)
        assertEquals(fine.copy(pages = fine.pages.map { p -> if (p is TilePage) TilePage(p.tiles.map(::unsized)) else p }), decoded.layout)
    }

    @Test fun aFileWithoutASubgridCountsWholeCells() {
        val decoded = HomeFile.decode(Toml.parse("[[page]]\nface = \"a.owl\"\n[[cover.page]]\nface = \"a.owl\"\n"), 6, subgrid = 3)
        assertEquals(1, decoded.layout.subgrid)
        assertEquals(1, decoded.screens.getValue(Screen.COVER).subgrid)
    }

    @Test fun theSubgridGoesWithTheLayoutNotTheTable() {
        val table = Toml.parse("version = 1\ncolumns = 6\nsubgrid = 3\n[[page]]\nface = \"a.owl\"\n")
        val back = HomeFile.encode(table, layout.copy(subgrid = 1))
        assertTrue(back.keys.toString(), "subgrid" !in back)
        assertEquals(listOf("version", "columns", "subgrid", "page"), HomeFile.encode(emptyMap(), layout.copy(subgrid = 2), mapOf(Screen.COVER to layout.copy(subgrid = 2))).keys.take(4))
        assertEquals(1, HomeFile.encode(emptyMap(), layout.copy(subgrid = 2), mapOf(Screen.COVER to layout.copy(subgrid = 2))).keys.count { "subgrid" in it })
    }

    @Test fun aBadSubgridReadsAsTheCurrentOne() {
        for (bad in listOf("0", "2.5", "11", "\"3\"")) {
            val decoded = HomeFile.decode(Toml.parse("version = 2\nsubgrid = $bad\n[[page]]\nface = \"a.owl\"\n"), 6, subgrid = 4)
            assertEquals(bad, 4, decoded.layout.subgrid)
            assertTrue(decoded.problems.toString(), decoded.problems.single().startsWith("subgrid:"))
        }
    }

    @Test fun aSubgridLeftByAnOlderAppReadsAsWholeCells() {
        val decoded = HomeFile.decode(Toml.parse("version = 1\ncolumns = 6\nsubgrid = 3\n[[page]]\ntiles = [ { widget = \"a.owl\", x = 1, y = 0, w = 2, h = 2 } ]\n"), 6, subgrid = 3)
        assertEquals(1, decoded.layout.subgrid)
        assertEquals(listOf(TilePage(listOf(WidgetTile("a.owl", Cell(1, 0, 2, 2))))), decoded.layout.pages)
        assertTrue(decoded.problems.toString(), decoded.problems.single().startsWith("subgrid:"))
    }

    @Test fun aSubgridWithVersionTwoCounts() {
        val decoded = HomeFile.decode(Toml.parse("version = 2\ncolumns = 6\nsubgrid = 3\n[[page]]\nface = \"a.owl\"\n"), 6)
        assertEquals(3, decoded.layout.subgrid)
        assertEquals(emptyList<String>(), decoded.problems)
    }
}
