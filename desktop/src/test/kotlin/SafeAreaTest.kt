package io.github.xlulx.pagurus.desktop

import io.github.xlulx.pagurus.desktop.SafeArea.Corners
import io.github.xlulx.pagurus.desktop.SafeArea.Edges
import org.junit.Assert.assertEquals
import org.junit.Test

class SafeAreaTest {
    @Test
    fun `a square screen without cutout keeps everything`() {
        assertEquals(Edges(), SafeArea.insets(Edges(), Edges(), Corners()))
    }

    @Test
    fun `a rounded corner moves both of its edges in by the part it cuts`() {
        // 100 px radius: a corner 30 px in from both edges is inside the curve.
        assertEquals(30, SafeArea.cornerInset(100))
        assertEquals(Edges(left = 30, top = 30), SafeArea.insets(Edges(), Edges(), Corners(topLeft = 100)))
    }

    @Test
    fun `each edge takes the largest of cutout, curved edge and corners`() {
        val insets = SafeArea.insets(
            cutout = Edges(left = 90),
            waterfall = Edges(left = 20, top = 10, right = 20, bottom = 10),
            corners = Corners(topLeft = 100, topRight = 100, bottomRight = 100, bottomLeft = 100),
        )
        assertEquals(Edges(left = 90, top = 30, right = 30, bottom = 30), insets)
    }
}
