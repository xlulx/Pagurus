package io.github.xlulx.pagurus.ui

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Whether the app lays itself out for a tablet: set once by the activity, from the window's size. */
val LocalTablet = staticCompositionLocalOf { false }

/** Material's "medium" width class, on the window's shorter side so that turning the device keeps the layout. */
val TABLET_MIN_SHORTER_SIDE = 600.dp

fun isTablet(width: Dp, height: Dp): Boolean = minOf(width, height) >= TABLET_MIN_SHORTER_SIDE
