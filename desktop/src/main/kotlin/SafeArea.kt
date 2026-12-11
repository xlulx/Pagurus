package io.github.xlulx.pagurus.desktop

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.sqrt

/** The part of the screen that is surely visible: inside the camera cutout, curved edges and rounded corners. */
object SafeArea {
    data class Edges(val left: Int = 0, val top: Int = 0, val right: Int = 0, val bottom: Int = 0)

    /** Radii of the top-left, top-right, bottom-right and bottom-left corners, in pixels; 0 where square. */
    data class Corners(val topLeft: Int = 0, val topRight: Int = 0, val bottomRight: Int = 0, val bottomLeft: Int = 0)

    fun insets(cutout: Edges, waterfall: Edges, corners: Corners): Edges = Edges(
        left = maxOf(cutout.left, waterfall.left, cornerInset(corners.topLeft), cornerInset(corners.bottomLeft)),
        top = maxOf(cutout.top, waterfall.top, cornerInset(corners.topLeft), cornerInset(corners.topRight)),
        right = maxOf(cutout.right, waterfall.right, cornerInset(corners.topRight), cornerInset(corners.bottomRight)),
        bottom = maxOf(cutout.bottom, waterfall.bottom, cornerInset(corners.bottomLeft), cornerInset(corners.bottomRight)),
    )

    /** How far in from both edges a rectangle's corner is inside a rounded corner of this radius. */
    fun cornerInset(radius: Int): Int = max(0, ceil(radius * (1 - 1 / sqrt(2.0))).toInt())
}
