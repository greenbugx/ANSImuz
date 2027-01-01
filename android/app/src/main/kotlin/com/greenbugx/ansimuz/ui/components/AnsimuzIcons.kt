package com.greenbugx.ansimuz.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Lightweight built-in vector icon set avoiding the large `material-icons-extended`
 * dependency while keeping crisp 24dp Material-style iconography.
 */
object AnsimuzIcons {
    private fun filled(
        name: String,
        block: ImageVector.Builder.() -> Unit,
    ): ImageVector =
        ImageVector
            .Builder(
                name = name,
                defaultWidth = 24.dp,
                defaultHeight = 24.dp,
                viewportWidth = 24f,
                viewportHeight = 24f,
            ).apply(block)
            .build()

    private fun stroked(
        name: String,
        strokeWidth: Float = 2f,
        block: ImageVector.Builder.() -> Unit,
    ): ImageVector =
        ImageVector
            .Builder(
                name = name,
                defaultWidth = 24.dp,
                defaultHeight = 24.dp,
                viewportWidth = 24f,
                viewportHeight = 24f,
            ).apply(block)
            .build()

    val Home: ImageVector by lazy {
        stroked("Home") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(3f, 10.5f)
                lineTo(12f, 3f)
                lineTo(21f, 10.5f)
                moveTo(5.5f, 9.5f)
                verticalLineTo(20f)
                horizontalLineTo(18.5f)
                verticalLineTo(9.5f)
                moveTo(9.5f, 20f)
                verticalLineTo(14f)
                horizontalLineTo(14.5f)
                verticalLineTo(20f)
            }
        }
    }

    val Search: ImageVector by lazy {
        stroked("Search") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(11f, 4f)
                arcTo(7f, 7f, 0f, isMoreThanHalf = true, isPositiveArc = false, 11f, 18f)
                arcTo(7f, 7f, 0f, isMoreThanHalf = true, isPositiveArc = false, 11f, 4f)
                moveTo(20f, 20f)
                lineTo(16.2f, 16.2f)
            }
        }
    }

    val Settings: ImageVector by lazy {
        stroked("Settings") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 9f)
                arcTo(3f, 3f, 0f, true, false, 12f, 15f)
                arcTo(3f, 3f, 0f, true, false, 12f, 9f)
                moveTo(19.4f, 15f)
                lineTo(21f, 13.5f)
                verticalLineTo(10.5f)
                lineTo(19.4f, 9f)
                lineTo(19.6f, 6.8f)
                lineTo(17.2f, 4.4f)
                lineTo(15f, 4.6f)
                lineTo(13.5f, 3f)
                horizontalLineTo(10.5f)
                lineTo(9f, 4.6f)
                lineTo(6.8f, 4.4f)
                lineTo(4.4f, 6.8f)
                lineTo(4.6f, 9f)
                lineTo(3f, 10.5f)
                verticalLineTo(13.5f)
                lineTo(4.6f, 15f)
                lineTo(4.4f, 17.2f)
                lineTo(6.8f, 19.6f)
                lineTo(9f, 19.4f)
                lineTo(10.5f, 21f)
                horizontalLineTo(13.5f)
                lineTo(15f, 19.4f)
                lineTo(17.2f, 19.6f)
                lineTo(19.6f, 17.2f)
                close()
            }
        }
    }

    val Play: ImageVector by lazy {
        filled("Play") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(7f, 4.5f)
                lineTo(19.5f, 12f)
                lineTo(7f, 19.5f)
                close()
            }
        }
    }

    val Pause: ImageVector by lazy {
        filled("Pause") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(6.5f, 5f)
                horizontalLineTo(10.5f)
                verticalLineTo(19f)
                horizontalLineTo(6.5f)
                close()
                moveTo(13.5f, 5f)
                horizontalLineTo(17.5f)
                verticalLineTo(19f)
                horizontalLineTo(13.5f)
                close()
            }
        }
    }

    val SkipNext: ImageVector by lazy {
        filled("SkipNext") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(5.5f, 5.5f)
                lineTo(15f, 12f)
                lineTo(5.5f, 18.5f)
                close()
                moveTo(16f, 5.5f)
                horizontalLineTo(18.5f)
                verticalLineTo(18.5f)
                horizontalLineTo(16f)
                close()
            }
        }
    }

    val SkipPrevious: ImageVector by lazy {
        filled("SkipPrevious") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(18.5f, 5.5f)
                lineTo(9f, 12f)
                lineTo(18.5f, 18.5f)
                close()
                moveTo(5.5f, 5.5f)
                horizontalLineTo(8f)
                verticalLineTo(18.5f)
                horizontalLineTo(5.5f)
                close()
            }
        }
    }

    val Shuffle: ImageVector by lazy {
        stroked("Shuffle") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(3f, 7f)
                horizontalLineTo(7f)
                lineTo(16f, 17f)
                horizontalLineTo(20.5f)
                moveTo(18f, 14.5f)
                lineTo(21f, 17f)
                lineTo(18f, 19.5f)
                moveTo(3f, 17f)
                horizontalLineTo(7f)
                lineTo(10.2f, 13.5f)
                moveTo(13.8f, 10.5f)
                lineTo(16f, 7f)
                horizontalLineTo(20.5f)
                moveTo(18f, 4.5f)
                lineTo(21f, 7f)
                lineTo(18f, 9.5f)
            }
        }
    }

    val Repeat: ImageVector by lazy {
        stroked("Repeat") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 11f)
                verticalLineTo(9f)
                arcTo(3f, 3f, 0f, false, true, 7f, 6f)
                horizontalLineTo(19f)
                moveTo(16.5f, 3.5f)
                lineTo(19.5f, 6f)
                lineTo(16.5f, 8.5f)
                moveTo(20f, 13f)
                verticalLineTo(15f)
                arcTo(3f, 3f, 0f, false, true, 17f, 18f)
                horizontalLineTo(5f)
                moveTo(7.5f, 15.5f)
                lineTo(4.5f, 18f)
                lineTo(7.5f, 20.5f)
            }
        }
    }

    val QueueMusic: ImageVector by lazy {
        stroked("QueueMusic") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 7f)
                horizontalLineTo(15f)
                moveTo(4f, 12f)
                horizontalLineTo(15f)
                moveTo(4f, 17f)
                horizontalLineTo(11f)
                moveTo(18f, 17f)
                verticalLineTo(8f)
                lineTo(21f, 9.5f)
            }
        }
    }

    val ArrowBack: ImageVector by lazy {
        stroked("ArrowBack") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.1f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(19f, 12f)
                horizontalLineTo(5f)
                moveTo(11f, 6f)
                lineTo(5f, 12f)
                lineTo(11f, 18f)
            }
        }
    }

    val ChevronDown: ImageVector by lazy {
        stroked("ChevronDown") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.1f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(6f, 9f)
                lineTo(12f, 15f)
                lineTo(18f, 9f)
            }
        }
    }

    val Add: ImageVector by lazy {
        stroked("Add") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.1f,
                strokeLineCap = StrokeCap.Round,
            ) {
                moveTo(12f, 5f)
                verticalLineTo(19f)
                moveTo(5f, 12f)
                horizontalLineTo(19f)
            }
        }
    }

    val Close: ImageVector by lazy {
        stroked("Close") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.1f,
                strokeLineCap = StrokeCap.Round,
            ) {
                moveTo(6f, 6f)
                lineTo(18f, 18f)
                moveTo(18f, 6f)
                lineTo(6f, 18f)
            }
        }
    }

    val Delete: ImageVector by lazy {
        stroked("Delete") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(5f, 7f)
                horizontalLineTo(19f)
                moveTo(9f, 7f)
                verticalLineTo(4.5f)
                horizontalLineTo(15f)
                verticalLineTo(7f)
                moveTo(7f, 7f)
                lineTo(8f, 19.5f)
                horizontalLineTo(16f)
                lineTo(17f, 7f)
            }
        }
    }

    val ArrowUp: ImageVector by lazy {
        stroked("ArrowUp") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(6f, 15f)
                lineTo(12f, 9f)
                lineTo(18f, 15f)
            }
        }
    }

    val ArrowDown: ImageVector by lazy {
        stroked("ArrowDown") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(6f, 9f)
                lineTo(12f, 15f)
                lineTo(18f, 9f)
            }
        }
    }

    val MusicNote: ImageVector by lazy {
        stroked("MusicNote") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(10f, 17f)
                arcTo(2.5f, 2.5f, 0f, true, false, 5f, 17f)
                arcTo(2.5f, 2.5f, 0f, true, false, 10f, 17f)
                moveTo(10f, 17f)
                verticalLineTo(6f)
                lineTo(19f, 4f)
                verticalLineTo(15f)
                moveTo(19f, 15f)
                arcTo(2.5f, 2.5f, 0f, true, false, 14f, 15f)
                arcTo(2.5f, 2.5f, 0f, true, false, 19f, 15f)
            }
        }
    }

    val Refresh: ImageVector by lazy {
        stroked("Refresh") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(20f, 12f)
                arcTo(8f, 8f, 0f, true, true, 17.5f, 6.2f)
                moveTo(20f, 4f)
                verticalLineTo(8.5f)
                horizontalLineTo(15.5f)
            }
        }
    }

    val Person: ImageVector by lazy {
        stroked("Person") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 5f)
                arcTo(3.5f, 3.5f, 0f, true, false, 12f, 12f)
                arcTo(3.5f, 3.5f, 0f, true, false, 12f, 5f)
                moveTo(5f, 19.5f)
                curveTo(5f, 15.8f, 8f, 14f, 12f, 14f)
                curveTo(16f, 14f, 19f, 15.8f, 19f, 19.5f)
            }
        }
    }

    val PersonAdd: ImageVector by lazy {
        stroked("PersonAdd") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(9.5f, 5.3f)
                arcTo(3.2f, 3.2f, 0f, true, false, 9.5f, 11.7f)
                arcTo(3.2f, 3.2f, 0f, true, false, 9.5f, 5.3f)
                moveTo(3.5f, 19f)
                curveTo(3.5f, 15.8f, 6.2f, 14f, 9.5f, 14f)
                curveTo(12.8f, 14f, 15.5f, 15.8f, 15.5f, 19f)
                moveTo(18.5f, 8f)
                verticalLineTo(14f)
                moveTo(15.5f, 11f)
                horizontalLineTo(21.5f)
            }
        }
    }

    val DesktopMonitor: ImageVector by lazy {
        stroked("DesktopMonitor") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(5.5f, 4.5f)
                horizontalLineTo(18.5f)
                curveTo(19.6f, 4.5f, 20.5f, 5.4f, 20.5f, 6.5f)
                verticalLineTo(14f)
                curveTo(20.5f, 15.1f, 19.6f, 16f, 18.5f, 16f)
                horizontalLineTo(5.5f)
                curveTo(4.4f, 16f, 3.5f, 15.1f, 3.5f, 14f)
                verticalLineTo(6.5f)
                curveTo(3.5f, 5.4f, 4.4f, 4.5f, 5.5f, 4.5f)
                close()
                moveTo(12f, 16f)
                verticalLineTo(19.5f)
                moveTo(8.5f, 19.5f)
                horizontalLineTo(15.5f)
            }
        }
    }

    val Disc: ImageVector by lazy {
        stroked("Disc") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
            ) {
                moveTo(12f, 3.5f)
                arcTo(8.5f, 8.5f, 0f, true, false, 12f, 20.5f)
                arcTo(8.5f, 8.5f, 0f, true, false, 12f, 3.5f)
                moveTo(12f, 9.5f)
                arcTo(2.5f, 2.5f, 0f, true, false, 12f, 14.5f)
                arcTo(2.5f, 2.5f, 0f, true, false, 12f, 9.5f)
            }
        }
    }

    val Equalizer: ImageVector by lazy {
        stroked("Equalizer") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
            ) {
                moveTo(6f, 14f)
                verticalLineTo(19f)
                moveTo(12f, 6f)
                verticalLineTo(19f)
                moveTo(18f, 10f)
                verticalLineTo(19f)
            }
        }
    }

    val DragHandle: ImageVector by lazy {
        stroked("DragHandle") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
            ) {
                moveTo(5f, 6f)
                horizontalLineTo(19f)
                moveTo(5f, 12f)
                horizontalLineTo(19f)
                moveTo(5f, 18f)
                horizontalLineTo(19f)
            }
        }
    }

    val Sparkle: ImageVector by lazy {
        filled("Sparkle") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(12f, 3.5f)
                curveTo(12.6f, 8.2f, 15.8f, 11.4f, 20.5f, 12f)
                curveTo(15.8f, 12.6f, 12.6f, 15.8f, 12f, 20.5f)
                curveTo(11.4f, 15.8f, 8.2f, 12.6f, 3.5f, 12f)
                curveTo(8.2f, 11.4f, 11.4f, 8.2f, 12f, 3.5f)
                close()
            }
        }
    }

    val MoreHoriz: ImageVector by lazy {
        filled("MoreHoriz") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(6.5f, 12f)
                arcTo(1.5f, 1.5f, 0f, true, false, 3.5f, 12f)
                arcTo(1.5f, 1.5f, 0f, true, false, 6.5f, 12f)
                moveTo(13.5f, 12f)
                arcTo(1.5f, 1.5f, 0f, true, false, 10.5f, 12f)
                arcTo(1.5f, 1.5f, 0f, true, false, 13.5f, 12f)
                moveTo(20.5f, 12f)
                arcTo(1.5f, 1.5f, 0f, true, false, 17.5f, 12f)
                arcTo(1.5f, 1.5f, 0f, true, false, 20.5f, 12f)
            }
        }
    }

    val MoreVert: ImageVector by lazy {
        filled("MoreVert") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(13.5f, 5f)
                arcTo(1.5f, 1.5f, 0f, true, false, 10.5f, 5f)
                arcTo(1.5f, 1.5f, 0f, true, false, 13.5f, 5f)
                moveTo(13.5f, 12f)
                arcTo(1.5f, 1.5f, 0f, true, false, 10.5f, 12f)
                arcTo(1.5f, 1.5f, 0f, true, false, 13.5f, 12f)
                moveTo(13.5f, 19f)
                arcTo(1.5f, 1.5f, 0f, true, false, 10.5f, 19f)
                arcTo(1.5f, 1.5f, 0f, true, false, 13.5f, 19f)
            }
        }
    }

    val ExpandDiagonal: ImageVector by lazy {
        stroked("ExpandDiagonal") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(14.5f, 5.5f)
                horizontalLineTo(18.5f)
                verticalLineTo(9.5f)
                moveTo(18.5f, 5.5f)
                lineTo(13.2f, 10.8f)
                moveTo(9.5f, 18.5f)
                horizontalLineTo(5.5f)
                verticalLineTo(14.5f)
                moveTo(5.5f, 18.5f)
                lineTo(10.8f, 13.2f)
            }
        }
    }

    val Heart: ImageVector by lazy {
        stroked("Heart") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 20f)
                curveTo(12f, 20f, 4f, 14.8f, 4f, 9.2f)
                curveTo(4f, 6.4f, 6.2f, 4.5f, 8.8f, 4.5f)
                curveTo(10.3f, 4.5f, 11.4f, 5.3f, 12f, 6.3f)
                curveTo(12.6f, 5.3f, 13.7f, 4.5f, 15.2f, 4.5f)
                curveTo(17.8f, 4.5f, 20f, 6.4f, 20f, 9.2f)
                curveTo(20f, 14.8f, 12f, 20f, 12f, 20f)
                close()
            }
        }
    }

    val HeartBroken: ImageVector by lazy {
        stroked("HeartBroken") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 20f)
                curveTo(12f, 20f, 4f, 14.8f, 4f, 9.2f)
                curveTo(4f, 6.4f, 6.2f, 4.5f, 8.8f, 4.5f)
                curveTo(10.3f, 4.5f, 11.4f, 5.3f, 12f, 6.3f)
                curveTo(12.6f, 5.3f, 13.7f, 4.5f, 15.2f, 4.5f)
                curveTo(17.8f, 4.5f, 20f, 6.4f, 20f, 9.2f)
                curveTo(20f, 14.8f, 12f, 20f, 12f, 20f)
                close()
                moveTo(12f, 6.4f)
                lineTo(10.5f, 10.2f)
                lineTo(13.4f, 12.8f)
                lineTo(11.3f, 16.4f)
                lineTo(12f, 19.6f)
            }
        }
    }

    val Check: ImageVector by lazy {
        stroked("Check", strokeWidth = 2.2f) {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(5f, 12.5f)
                lineTo(9.5f, 17f)
                lineTo(19f, 7.5f)
            }
        }
    }

    val Bell: ImageVector by lazy {
        stroked("Bell") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(18f, 14.5f)
                verticalLineTo(10f)
                curveTo(18f, 6.7f, 15.3f, 4f, 12f, 4f)
                curveTo(8.7f, 4f, 6f, 6.7f, 6f, 10f)
                verticalLineTo(14.5f)
                lineTo(4.2f, 17f)
                horizontalLineTo(19.8f)
                close()
                moveTo(10f, 19.5f)
                curveTo(10.5f, 20.4f, 11.2f, 20.8f, 12f, 20.8f)
                curveTo(12.8f, 20.8f, 13.5f, 20.4f, 14f, 19.5f)
            }
        }
    }

    val BatteryUnlimited: ImageVector by lazy {
        stroked("BatteryUnlimited") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(13f, 3f)
                lineTo(6f, 13f)
                horizontalLineTo(12f)
                lineTo(11f, 21f)
                lineTo(18f, 11f)
                horizontalLineTo(12f)
                close()
            }
        }
    }

    val Library: ImageVector by lazy {
        stroked("Library") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(5f, 5f)
                verticalLineTo(19f)
                moveTo(9.5f, 5f)
                verticalLineTo(19f)
                moveTo(14f, 5.5f)
                lineTo(19f, 18.5f)
            }
        }
    }

    val Info: ImageVector by lazy {
        stroked("Info") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 21f)
                curveTo(16.97f, 21f, 21f, 16.97f, 21f, 12f)
                curveTo(21f, 7.03f, 16.97f, 3f, 12f, 3f)
                curveTo(7.03f, 3f, 3f, 7.03f, 3f, 12f)
                curveTo(3f, 16.97f, 7.03f, 21f, 12f, 21f)
                close()
                moveTo(12f, 16f)
                verticalLineTo(11.5f)
                moveTo(12f, 8.2f)
                verticalLineTo(8.3f)
            }
        }
    }

    val HeartFilled: ImageVector by lazy {
        ImageVector
            .Builder(
                name = "HeartFilled",
                defaultWidth = 24.dp,
                defaultHeight = 24.dp,
                viewportWidth = 24f,
                viewportHeight = 24f,
            ).apply {
                path(fill = SolidColor(Color.Black)) {
                    moveTo(12f, 20.5f)
                    curveTo(12f, 20.5f, 3.5f, 15f, 3.5f, 9.1f)
                    curveTo(3.5f, 6.1f, 5.9f, 4f, 8.7f, 4f)
                    curveTo(10.3f, 4f, 11.4f, 4.9f, 12f, 5.9f)
                    curveTo(12.6f, 4.9f, 13.7f, 4f, 15.3f, 4f)
                    curveTo(18.1f, 4f, 20.5f, 6.1f, 20.5f, 9.1f)
                    curveTo(20.5f, 15f, 12f, 20.5f, 12f, 20.5f)
                    close()
                }
            }.build()
    }

    val Download: ImageVector by lazy {
        stroked("Download") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 4f)
                verticalLineTo(15f)
                moveTo(7.5f, 10.8f)
                lineTo(12f, 15.3f)
                lineTo(16.5f, 10.8f)
                moveTo(5f, 19.5f)
                horizontalLineTo(19f)
            }
        }
    }

    val FolderMusic: ImageVector by lazy {
        stroked("FolderMusic") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(3.5f, 7f)
                curveTo(3.5f, 5.9f, 4.4f, 5f, 5.5f, 5f)
                horizontalLineTo(9.5f)
                lineTo(11.5f, 7.5f)
                horizontalLineTo(18.5f)
                curveTo(19.6f, 7.5f, 20.5f, 8.4f, 20.5f, 9.5f)
                verticalLineTo(17.5f)
                curveTo(20.5f, 18.6f, 19.6f, 19.5f, 18.5f, 19.5f)
                horizontalLineTo(5.5f)
                curveTo(4.4f, 19.5f, 3.5f, 18.6f, 3.5f, 17.5f)
                close()
                moveTo(13.2f, 15.3f)
                verticalLineTo(10.5f)
                lineTo(16f, 11.3f)
                moveTo(13.2f, 15.3f)
                curveTo(13.2f, 16.2f, 12.4f, 16.8f, 11.5f, 16.8f)
                curveTo(10.6f, 16.8f, 10f, 16.2f, 10f, 15.3f)
                curveTo(10f, 14.4f, 10.6f, 13.8f, 11.5f, 13.8f)
                curveTo(12.4f, 13.8f, 13.2f, 14.4f, 13.2f, 15.3f)
                close()
            }
        }
    }

    val PlaylistAdd: ImageVector by lazy {
        stroked("PlaylistAdd") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 7f)
                horizontalLineTo(15f)
                moveTo(4f, 12f)
                horizontalLineTo(15f)
                moveTo(4f, 17f)
                horizontalLineTo(11f)
                moveTo(17f, 13.5f)
                verticalLineTo(19.5f)
                moveTo(14f, 16.5f)
                horizontalLineTo(20f)
            }
        }
    }

    val ImagePicker: ImageVector by lazy {
        stroked("ImagePicker") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 6f)
                curveTo(4f, 4.9f, 4.9f, 4f, 6f, 4f)
                horizontalLineTo(18f)
                curveTo(19.1f, 4f, 20f, 4.9f, 20f, 6f)
                verticalLineTo(18f)
                curveTo(20f, 19.1f, 19.1f, 20f, 18f, 20f)
                horizontalLineTo(6f)
                curveTo(4.9f, 20f, 4f, 19.1f, 4f, 18f)
                close()
                moveTo(5f, 16.5f)
                lineTo(9.5f, 12f)
                lineTo(13f, 15.5f)
                lineTo(15.5f, 13f)
                lineTo(19f, 16.5f)
            }
        }
    }

    val ChevronRight: ImageVector by lazy {
        stroked("ChevronRight") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(9f, 6f)
                lineTo(15f, 12f)
                lineTo(9f, 18f)
            }
        }
    }

    val Palette: ImageVector by lazy {
        stroked("Palette") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 3.5f)
                curveTo(7.3f, 3.5f, 3.5f, 7.1f, 3.5f, 11.7f)
                curveTo(3.5f, 16.1f, 7f, 19.5f, 11.5f, 19.5f)
                horizontalLineTo(13.2f)
                curveTo(14.5f, 19.5f, 15.3f, 18.6f, 15.3f, 17.4f)
                curveTo(15.3f, 16.8f, 15f, 16.3f, 14.7f, 15.9f)
                curveTo(14.4f, 15.5f, 14.2f, 15.1f, 14.2f, 14.6f)
                curveTo(14.2f, 13.7f, 14.9f, 13f, 15.8f, 13f)
                horizontalLineTo(17.4f)
                curveTo(19.3f, 13f, 20.5f, 11.7f, 20.5f, 9.8f)
                curveTo(20.5f, 6.2f, 16.7f, 3.5f, 12f, 3.5f)
                close()
                moveTo(7.8f, 11f)
                horizontalLineTo(7.9f)
                moveTo(9.8f, 7.8f)
                horizontalLineTo(9.9f)
                moveTo(14.2f, 7.8f)
                horizontalLineTo(14.3f)
                moveTo(16.6f, 10.2f)
                horizontalLineTo(16.7f)
            }
        }
    }

    val ThemeSystem: ImageVector by lazy {
        stroked("ThemeSystem") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 20.5f)
                curveTo(16.69f, 20.5f, 20.5f, 16.69f, 20.5f, 12f)
                curveTo(20.5f, 7.31f, 16.69f, 3.5f, 12f, 3.5f)
                curveTo(7.31f, 3.5f, 3.5f, 7.31f, 3.5f, 12f)
                curveTo(3.5f, 16.69f, 7.31f, 20.5f, 12f, 20.5f)
                close()
                moveTo(12f, 3.5f)
                verticalLineTo(20.5f)
                moveTo(12f, 8.5f)
                lineTo(16f, 12.5f)
                moveTo(12f, 13f)
                lineTo(15f, 16f)
            }
        }
    }

    val ThemeLight: ImageVector by lazy {
        stroked("ThemeLight") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 16f)
                curveTo(14.21f, 16f, 16f, 14.21f, 16f, 12f)
                curveTo(16f, 9.79f, 14.21f, 8f, 12f, 8f)
                curveTo(9.79f, 8f, 8f, 9.79f, 8f, 12f)
                curveTo(8f, 14.21f, 9.79f, 16f, 12f, 16f)
                close()
                moveTo(12f, 3f)
                verticalLineTo(5f)
                moveTo(12f, 19f)
                verticalLineTo(21f)
                moveTo(3f, 12f)
                horizontalLineTo(5f)
                moveTo(19f, 12f)
                horizontalLineTo(21f)
                moveTo(5.6f, 5.6f)
                lineTo(7f, 7f)
                moveTo(17f, 17f)
                lineTo(18.4f, 18.4f)
                moveTo(18.4f, 5.6f)
                lineTo(17f, 7f)
                moveTo(7f, 17f)
                lineTo(5.6f, 18.4f)
            }
        }
    }

    val ThemeDark: ImageVector by lazy {
        stroked("ThemeDark") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(19.5f, 14.5f)
                curveTo(18.4f, 15f, 17.2f, 15.2f, 15.9f, 15.2f)
                curveTo(11.4f, 15.2f, 7.8f, 11.6f, 7.8f, 7.1f)
                curveTo(7.8f, 5.8f, 8.1f, 4.6f, 8.6f, 3.6f)
                curveTo(5.4f, 4.7f, 3.2f, 7.8f, 3.2f, 11.4f)
                curveTo(3.2f, 16.1f, 7f, 19.9f, 11.7f, 19.9f)
                curveTo(15.3f, 19.9f, 18.4f, 17.7f, 19.5f, 14.5f)
                close()
            }
        }
    }

    val Terminal: ImageVector by lazy {
        stroked("Terminal") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 6f)
                curveTo(4f, 4.9f, 4.9f, 4f, 6f, 4f)
                horizontalLineTo(18f)
                curveTo(19.1f, 4f, 20f, 4.9f, 20f, 6f)
                verticalLineTo(18f)
                curveTo(20f, 19.1f, 19.1f, 20f, 18f, 20f)
                horizontalLineTo(6f)
                curveTo(4.9f, 20f, 4f, 19.1f, 4f, 18f)
                close()
                moveTo(8f, 10f)
                lineTo(10.5f, 12.2f)
                lineTo(8f, 14.5f)
                moveTo(12.5f, 14.5f)
                horizontalLineTo(16f)
            }
        }
    }

    val Database: ImageVector by lazy {
        stroked("Database") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4.5f, 7f)
                curveTo(4.5f, 5.1f, 7.9f, 3.8f, 12f, 3.8f)
                curveTo(16.1f, 3.8f, 19.5f, 5.1f, 19.5f, 7f)
                curveTo(19.5f, 8.9f, 16.1f, 10.2f, 12f, 10.2f)
                curveTo(7.9f, 10.2f, 4.5f, 8.9f, 4.5f, 7f)
                close()
                moveTo(4.5f, 7f)
                verticalLineTo(17f)
                curveTo(4.5f, 18.9f, 7.9f, 20.2f, 12f, 20.2f)
                curveTo(16.1f, 20.2f, 19.5f, 18.9f, 19.5f, 17f)
                verticalLineTo(7f)
                moveTo(4.5f, 12f)
                curveTo(4.5f, 13.9f, 7.9f, 15.2f, 12f, 15.2f)
                curveTo(16.1f, 15.2f, 19.5f, 13.9f, 19.5f, 12f)
            }
        }
    }

    val Bolt: ImageVector by lazy {
        stroked("Bolt") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(13f, 3f)
                lineTo(6f, 13.5f)
                horizontalLineTo(11.5f)
                lineTo(10.5f, 21f)
                lineTo(18f, 10.5f)
                horizontalLineTo(12.5f)
                close()
            }
        }
    }

    val Globe: ImageVector by lazy {
        stroked("Globe") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 20.5f)
                curveTo(16.69f, 20.5f, 20.5f, 16.69f, 20.5f, 12f)
                curveTo(20.5f, 7.31f, 16.69f, 3.5f, 12f, 3.5f)
                curveTo(7.31f, 3.5f, 3.5f, 7.31f, 3.5f, 12f)
                curveTo(3.5f, 16.69f, 7.31f, 20.5f, 12f, 20.5f)
                close()
                moveTo(3.8f, 12f)
                horizontalLineTo(20.2f)
                moveTo(12f, 3.5f)
                curveTo(14.5f, 6.1f, 15.8f, 9f, 15.8f, 12f)
                curveTo(15.8f, 15f, 14.5f, 17.9f, 12f, 20.5f)
                curveTo(9.5f, 17.9f, 8.2f, 15f, 8.2f, 12f)
                curveTo(8.2f, 9f, 9.5f, 6.1f, 12f, 3.5f)
                close()
            }
        }
    }

    val Brush: ImageVector by lazy {
        stroked("Brush") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(18.5f, 4.5f)
                curveTo(19.3f, 5.3f, 19.3f, 6.6f, 18.5f, 7.4f)
                lineTo(11.3f, 14.6f)
                lineTo(9.4f, 12.7f)
                lineTo(16.6f, 5.5f)
                curveTo(17.4f, 4.7f, 18.7f, 4.7f, 18.5f, 4.5f)
                close()
                moveTo(9.4f, 12.7f)
                curveTo(7.4f, 12.7f, 5.8f, 14.1f, 5.5f, 16f)
                curveTo(5.3f, 17.3f, 4.5f, 18.2f, 3.8f, 18.7f)
                curveTo(4.9f, 19.6f, 6.4f, 20f, 7.9f, 19.6f)
                curveTo(9.8f, 19.1f, 11.3f, 17.5f, 11.3f, 14.6f)
            }
        }
    }
}
