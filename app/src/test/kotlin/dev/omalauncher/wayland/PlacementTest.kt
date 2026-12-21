package dev.omalauncher.wayland

import org.junit.Assert.assertEquals
import org.junit.Test

class PlacementTest {
    private val window = Geometry(0, 0, 1000, 800)
    private val flips = Placement.FLIP_X or Placement.FLIP_Y
    private val slides = Placement.SLIDE_X or Placement.SLIDE_Y

    private fun menu(
        x: Int,
        y: Int,
        adjust: Int,
    ) = Placement(Geometry(x, y, 60, 20), 200, 300, anchor = 6, gravity = 8, adjust = adjust)

    @Test fun aMenuOpensUnderItsButton() = assertEquals(Geometry(100, 70, 200, 300), menu(100, 50, flips or slides).within(window))

    @Test fun aMenuWithNoRoomBelowOpensAbove() = assertEquals(Geometry(100, 400, 200, 300), menu(100, 700, flips).within(window))

    @Test fun aMenuAtTheRightEdgeSlidesIn() = assertEquals(Geometry(800, 70, 200, 300), menu(900, 50, slides).within(window))

    @Test fun aMenuThatFitsNeitherWaySlides() =
        assertEquals(Geometry(100, 100, 200, 300), menu(100, 200, flips or slides).within(Geometry(0, 0, 1000, 400)))

    @Test fun aMenuTallerThanTheWindowIsCutToIt() = assertEquals(Geometry(100, 70, 200, 330), menu(100, 50, Placement.RESIZE_Y).copy(height = 900).within(Geometry(0, 0, 1000, 400)))

    @Test fun theOffsetTurnsWithTheMenu() =
        assertEquals(Geometry(100, 395, 200, 300), menu(100, 700, flips).copy(offsetY = 5).within(window))

    @Test fun nothingMovesWithoutLeave() = assertEquals(Geometry(900, 720, 200, 300), menu(900, 700, 0).within(window))

    @Test fun aSubmenuIsPlacedInItsParentsCoordinates() =
        assertEquals(Geometry(-200, 10, 200, 300), Placement(Geometry(0, 10, 200, 20), 200, 300, anchor = 7, gravity = 8, adjust = flips).within(Geometry(-700, -50, 1000, 800)))
}
