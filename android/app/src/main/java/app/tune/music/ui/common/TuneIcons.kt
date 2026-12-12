package app.tune.music.ui.common

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/** Icons Material doesn't have. */
object TuneIcons {
    /** Your Library: two books standing and one leaning against them. [bold] for the selected tab. */
    fun library(bold: Boolean): ImageVector = if (bold) libraryBold else libraryThin

    private val libraryThin = libraryIcon(1.8f)
    private val libraryBold = libraryIcon(2.6f)

    private fun libraryIcon(width: Float) = ImageVector.Builder("Library", 24.dp, 24.dp, 24f, 24f).apply {
        path(stroke = SolidColor(Color.White), strokeLineWidth = width, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            moveTo(4f, 3.5f); lineTo(4f, 20.5f)      // book 1
            moveTo(9f, 3.5f); lineTo(9f, 20.5f)      // book 2
            // the leaning book: a slanted narrow box
            moveTo(13.2f, 4.6f); lineTo(16.6f, 3.6f); lineTo(20.6f, 19.4f); lineTo(17.2f, 20.4f); close()
        }
    }.build()
}
