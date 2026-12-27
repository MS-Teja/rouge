package com.zerobuffer.cast.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** One set of drawn icons, the same hand as the TV's home screen: a 1.8 line with round ends on a 24 grid. */
object Glyph {
    val Tv = line("M5.500,5H18.500A2.500,2.500 0,0 1,21 7.500V14.500A2.500,2.500 0,0 1,18.500 17H5.500A2.500,2.500 0,0 1,3 14.500V7.500A2.500,2.500 0,0 1,5.500 5Z", "M8.500,20.500H15.500")
    val Sliders = line("M4,8H13M17,8H20M4,16H7M11,16H20", ring(15f, 8f, 2f), ring(9f, 16f, 2f))
    val Play = line("M7.500,5.600V18.400C7.500,19.200 8.400,19.700 9.100,19.200L18.700,12.800C19.300,12.400 19.300,11.600 18.700,11.200L9.100,4.800C8.400,4.300 7.500,4.800 7.500,5.600Z")
    val PlayFull = solid("M7.500,5.200V18.800C7.500,19.800 8.600,20.400 9.400,19.800L19.400,13.100C20.100,12.600 20.100,11.500 19.400,11L9.400,4.200C8.600,3.600 7.500,4.200 7.500,5.200Z")
    val PauseFull = solid("M7.500,4.500H8.900A1.500,1.500 0,0 1,10.400 6V18A1.500,1.500 0,0 1,8.900 19.500H7.500A1.500,1.500 0,0 1,6 18V6A1.500,1.500 0,0 1,7.500 4.500ZM15.100,4.500H16.500A1.500,1.500 0,0 1,18 6V18A1.500,1.500 0,0 1,16.500 19.500H15.100A1.500,1.500 0,0 1,13.600 18V6A1.500,1.500 0,0 1,15.100 4.500Z")
    val NextFull = solid("M5,6.700V17.300C5,18.200 6,18.700 6.700,18.200L13.900,12.900C14.500,12.500 14.500,11.500 13.900,11.100L6.700,5.800C6,5.300 5,5.800 5,6.700ZM17.200,5.500H17.800A1.200,1.200 0,0 1,19 6.700V17.300A1.200,1.200 0,0 1,17.800 18.500H17.200A1.200,1.200 0,0 1,16 17.300V6.700A1.200,1.200 0,0 1,17.200 5.500Z")
    val StopFull = solid("M7.500,5.500H16.500A2,2 0,0 1,18.500 7.500V16.500A2,2 0,0 1,16.500 18.500H7.500A2,2 0,0 1,5.500 16.500V7.500A2,2 0,0 1,7.500 5.500Z")
    val Browse = line(ring(12f, 12f, 9f), "M15.800,8.200L13.600,13.600L8.200,15.800L10.400,10.400Z")
    val Library = line("M5,4V20M9.500,4V20M14,4.500L18.500,19.500")
    val Queue = line("M4,6H20M4,12H13M4,18H13M17,12.500V19.500L21.500,16Z")
    val PlayNext = line("M4,6H11M4,12H11M4,18H20M17.500,14V4.500M14,8L17.500,4.500L21,8")
    val Playlist = line("M6.500,9H17.500A2.500,2.500 0,0 1,20 11.500V17.500A2.500,2.500 0,0 1,17.500 20H6.500A2.500,2.500 0,0 1,4 17.500V11.500A2.500,2.500 0,0 1,6.500 9Z", "M6.500,5.800H17.500M9,3H15")
    val Drag = line("M5,9.500H19M5,14.500H19")
    val Plus = line("M12,5V19M5,12H19")
    val Minus = line("M5,12H19")
    val More = line("M5.500,12H5.510M12,12H12.010M18.500,12H18.510", width = 2.8f)
    val Subtitles = line("M6,5H18A3,3 0,0 1,21 8V16A3,3 0,0 1,18 19H6A3,3 0,0 1,3 16V8A3,3 0,0 1,6 5Z", "M7,14.500H11M14.500,14.500H17")
    val Audio = line("M5,10V14M9.500,6V18M14,8.500V15.500M18.500,5V19")
    val Speed = line("M4.900,17.500A9,9 0,1 1,19.100 17.500M12,13L16,8.500")
    val Back10 = line("M12,4.500A8,8 0,1 1,4.500 9.700M12,1.800L9,4.500L12,7.200")
    val Forward10 = line("M12,4.500A8,8 0,1 0,19.500 9.700M12,1.800L15,4.500L12,7.200")
    val Check = line("M5,12.500L9.500,17L19,7.500")
    val Close = line("M6,6L18,18M18,6L6,18")
    val Back = line("M15,5L8,12L15,19")
    val Forward = line("M9,5L16,12L9,19")
    val Down = line("M5,9L12,16L19,9")
    val Up = line("M5,15L12,8L19,15")
    val Search = line(ring(10.5f, 10.5f, 6.5f), "M15.500,15.500L20.500,20.500")
    val Trash = line("M4.500,6.500H19.500M9.500,6.500V4.500H14.500V6.500M6.500,6.500L7.500,20H16.500L17.500,6.500M10.500,10.500V16M13.500,10.500V16")
    val Pencil = line("M4.500,19.500L5.500,15.500L16,5L19,8L8.500,18.500Z")
    val Folder = line("M3.500,7.500V17A2,2 0,0 0,5.500 19H18.500A2,2 0,0 0,20.500 17V9.500A2,2 0,0 0,18.500 7.500H12L10,5H5.500A2,2 0,0 0,3.500 7Z")
    val Phone = line("M8.500,2.500H15.500A2,2 0,0 1,17.500 4.500V19.500A2,2 0,0 1,15.500 21.500H8.500A2,2 0,0 1,6.500 19.500V4.500A2,2 0,0 1,8.500 2.500Z", "M11,18.500H13")
    val Globe = line(ring(12f, 12f, 9f), "M3,12H21M12,3C15,6 15.500,9 15.500,12C15.500,15 15,18 12,21C9,18 8.500,15 8.500,12C8.500,9 9,6 12,3Z")
    val History = line("M4.200,9.500A8.300,8.300 0,1 1,3.800 13M4,4.500V9.500H9M12,7.500V12.500L15.500,14.500")
    val Film = line("M5.500,4.500H18.500A2,2 0,0 1,20.500 6.500V17.500A2,2 0,0 1,18.500 19.500H5.500A2,2 0,0 1,3.500 17.500V6.500A2,2 0,0 1,5.500 4.500Z", "M10,9V15L15,12Z")
    val Shield = line("M12,3L19,5.500V11.500C19,16 16,19.500 12,21C8,19.500 5,16 5,11.500V5.500Z")
    val ShieldOn = line("M12,3L19,5.500V11.500C19,16 16,19.500 12,21C8,19.500 5,16 5,11.500V5.500Z", "M9,11.800L11.300,14L15.200,9.800")
    val Reload = line("M19.500,12A7.500,7.500 0,1 1,17 6.400M17.500,2.800V6.800H13.500")
    val Star = line("M12,3.800L14.500,9.100L20.300,9.800L16,13.800L17.100,19.600L12,16.700L6.900,19.600L8,13.800L3.700,9.800L9.500,9.100Z")
    val StarFull = solid("M12,3.200L14.700,9L21,9.700L16.300,14L17.600,20.300L12,17.100L6.400,20.300L7.700,14L3,9.700L9.300,9Z")
    val Volume = line("M4,9.500V14.500H7.500L12,18.500V5.500L7.500,9.500Z", "M15.500,9A4.200,4.200 0,0 1,15.500 15M18,6.500A7.800,7.800 0,0 1,18 17.500")
    val Tabs = line("M9,8H18A2,2 0,0 1,20 10V18A2,2 0,0 1,18 20H9A2,2 0,0 1,7 18V10A2,2 0,0 1,9 8Z", "M4,15V6A2,2 0,0 1,6 4H15")
    val Desktop = line("M5,4H19A2,2 0,0 1,21 6V14A2,2 0,0 1,19 16H5A2,2 0,0 1,3 14V6A2,2 0,0 1,5 4Z", "M12,16V20M8,20H16")
    val Refresh = Reload
    val Sort = line("M7,5V19M3.500,15.500L7,19L10.500,15.500M13.500,6H20.500M13.500,11H18.500M13.500,16H16.500")

    private fun ring(x: Float, y: Float, r: Float) = "M${x - r},${y}A$r,$r 0,1 1,${x + r} ${y}A$r,$r 0,1 1,${x - r} ${y}Z"

    private fun line(vararg paths: String, width: Float = 1.8f): ImageVector = ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f).apply {
        paths.forEach {
            addPath(addPathNodes(it), stroke = SolidColor(Color.White), strokeLineWidth = width, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
        }
    }.build()

    private fun solid(path: String): ImageVector = ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
        .apply { addPath(addPathNodes(path), fill = SolidColor(Color.White)) }.build()
}
