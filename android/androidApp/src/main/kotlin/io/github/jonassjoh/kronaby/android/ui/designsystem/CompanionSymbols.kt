package io.github.jonassjoh.kronaby.android.ui.designsystem

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.jonassjoh.kronaby.android.ui.diagnostics.gestureLabel
import io.github.jonassjoh.kronaby.core.protocol.WatchGesture

internal enum class CompanionSymbol { BACK, MENU, PLUS, CHEVRON, CHEVRON_DOWN, CLOSE, CHECK, MINUS }

@Composable
internal fun CompanionIcon(symbol: CompanionSymbol, modifier: Modifier = Modifier) {
    val ink = MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(modifier.size(20.dp)) {
        val w = size.width
        val h = size.height
        val stroke = 1.2.dp.toPx()
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) {
            drawLine(ink, Offset(w * x1, h * y1), Offset(w * x2, h * y2), stroke)
        }
        when (symbol) {
            CompanionSymbol.BACK -> {
                line(.6f, .2f, .3f, .5f)
                line(.3f, .5f, .6f, .8f)
            }

            CompanionSymbol.CHEVRON -> {
                line(.4f, .25f, .65f, .5f)
                line(.65f, .5f, .4f, .75f)
            }

            CompanionSymbol.CHEVRON_DOWN -> {
                line(.25f, .4f, .5f, .65f)
                line(.5f, .65f, .75f, .4f)
            }

            CompanionSymbol.MENU -> repeat(3) { line(.15f, .25f + it * .25f, .85f, .25f + it * .25f) }

            CompanionSymbol.PLUS -> {
                line(.2f, .5f, .8f, .5f)
                line(.5f, .2f, .5f, .8f)
            }

            CompanionSymbol.MINUS -> line(.2f, .5f, .8f, .5f)

            CompanionSymbol.CHECK -> {
                line(.2f, .5f, .42f, .72f)
                line(.42f, .72f, .82f, .3f)
            }

            CompanionSymbol.CLOSE -> {
                line(.25f, .25f, .75f, .75f)
                line(.25f, .75f, .75f, .25f)
            }
        }
    }
}

@Composable
internal fun GestureMark(gesture: WatchGesture) {
    val label = gestureLabel(gesture)
    val ink = MaterialTheme.colorScheme.outline
    val (count, held) = when (gesture) {
        WatchGesture.PRESS -> 1 to false
        WatchGesture.DOUBLE_PRESS -> 2 to false
        WatchGesture.TRIPLE_PRESS -> 3 to false
        WatchGesture.QUADRUPLE_PRESS -> 4 to false
        WatchGesture.DOUBLE_LONG_PRESS -> 2 to true
        WatchGesture.TRIPLE_LONG_PRESS -> 3 to true
        WatchGesture.QUADRUPLE_LONG_PRESS -> 4 to true
        else -> 1 to true
    }
    Canvas(Modifier.size(width = 52.dp, height = 18.dp).semantics { contentDescription = label }) {
        val dot = 5.dp.toPx()
        val gap = 5.dp.toPx()
        val dash = if (gesture == WatchGesture.ULTRA_LONG_PRESS) 18.dp.toPx() else 12.dp.toPx()
        val total = (count - 1) * (dot + gap) + if (held) dash else dot
        var x = size.width - total
        repeat(count) { index ->
            val width = if (held && index == count - 1) dash else dot
            drawRoundRect(ink, Offset(x, (size.height - dot) / 2), Size(width, dot), CornerRadius(dot / 2))
            x += width + gap
        }
    }
}
