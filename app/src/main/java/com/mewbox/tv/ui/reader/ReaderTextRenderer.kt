package com.mewbox.tv.ui.reader

import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.mewbox.tv.bean.TtsSentence
import com.mewbox.tv.ui.theme.ReaderColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@Composable
internal fun ReaderInlineImage(
    imagePath: String,
    modifier: Modifier = Modifier,
) {
    val file = remember(imagePath) { File(imagePath) }
    AsyncImage(
        model = file,
        contentDescription = null,
        contentScale = ContentScale.Fit,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(max = 520.dp)
            .clip(RoundedCornerShape(8.dp)),
    )
}

internal fun buildHighlightedParagraph(
    rawParagraph: String,
    isFirstSlice: Boolean,
    sliceStartInRaw: Int,
    sliceEndInRaw: Int,
    paragraphIndex: Int,
    activeSentence: TtsSentence?,
    readerColors: ReaderColors,
): AnnotatedString {
    val prefix = if (isFirstSlice) ReaderPaginator.PARAGRAPH_INDENT else ""
    val fullDisplay = prefix + rawParagraph
    if (activeSentence == null || activeSentence.paragraphIndex != paragraphIndex) {
        return AnnotatedString(fullDisplay)
    }
    val overlapStart = maxOf(activeSentence.startInParagraph, sliceStartInRaw)
    val overlapEnd = minOf(activeSentence.endInParagraph, sliceEndInRaw)
    if (overlapStart >= overlapEnd) {
        return AnnotatedString(fullDisplay)
    }
    val hlStart = (overlapStart - sliceStartInRaw + prefix.length).coerceIn(0, fullDisplay.length)
    val hlEnd = (overlapEnd - sliceStartInRaw + prefix.length).coerceIn(hlStart, fullDisplay.length)
    return buildAnnotatedString {
        append(fullDisplay)
        addStyle(
            style = SpanStyle(
                background = readerColors.highlightBg,
                color = readerColors.highlightText,
            ),
            start = hlStart,
            end = hlEnd,
        )
    }
}

@Composable
internal fun ReaderFooter(
    chapterTitle: String,
    chapterIndex: Int,
    totalChapters: Int,
    readerColors: ReaderColors,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val formatter = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    var timeText by remember { mutableStateOf(formatter.format(Date())) }
    val batteryPercent = remember(context) {
        runCatching {
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
            if (level >= 0 && scale > 0) (level * 100f / scale).roundToInt() else -1
        }.getOrDefault(-1)
    }

    LaunchedEffect(formatter) {
        while (isActive) {
            timeText = formatter.format(Date())
            delay(15_000L)
        }
    }

    val progressPct = if (totalChapters > 0) {
        ((chapterIndex + 1) * 100f / totalChapters.toFloat()).roundToInt()
    } else {
        0
    }

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = chapterTitle,
            fontSize = 11.sp,
            color = readerColors.secondaryText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = buildString {
                append("$progressPct%")
                append(" · ")
                append(timeText)
                if (batteryPercent >= 0) {
                    append(" · $batteryPercent%")
                }
            },
            fontSize = 11.sp,
            color = readerColors.secondaryText,
        )
    }
}
