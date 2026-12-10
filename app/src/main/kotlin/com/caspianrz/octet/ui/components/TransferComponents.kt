package com.caspianrz.octet.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.caspianrz.octet.ui.theme.ProgressHeight
import com.caspianrz.octet.ui.theme.TouchTarget
import java.text.NumberFormat
import kotlin.math.roundToInt

@Composable
fun SecondaryText(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
fun PageTitle(title: String) {
    Text(title, style = MaterialTheme.typography.headlineLarge)
}

@Composable
fun TextAction(label: String, onClick: () -> Unit, enabled: Boolean = true) {
    TextButton(onClick = onClick, enabled = enabled, modifier = Modifier.heightIn(min = TouchTarget)) {
        Text(label)
    }
}

@Composable
fun PageHeader(title: String, onBack: () -> Unit) {
    Column {
        TextAction("Back", onBack)
        PageTitle(title)
    }
}

@Composable
fun SectionDivider() {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
fun TransferProgress(progress: Float?) {
    val semantics = if (progress != null) {
        Modifier.semantics { progressBarRangeInfo = ProgressBarRangeInfo(progress, 0f..1f) }
    } else {
        Modifier
    }
    Box(
        Modifier.fillMaxWidth().padding(top = 8.dp).height(ProgressHeight)
            .background(MaterialTheme.colorScheme.outlineVariant).then(semantics),
    ) {
        if (progress != null) {
            Box(
                Modifier.fillMaxWidth(progress).height(ProgressHeight)
                    .background(MaterialTheme.colorScheme.primary),
            )
        }
    }
}

fun progressLabel(progress: Float?): String =
    progress?.let { "${(it * 100).roundToInt()}%" } ?: "Progress unknown"

fun bytes(value: Long): String {
    val units = listOf("B", "kB", "MB", "GB", "TB", "PB", "EB")
    var amount = value.toDouble()
    var unit = 0
    while (amount >= 1_000 && unit < units.lastIndex) {
        amount /= 1_000
        unit++
    }
    val number = NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1 }
    return "${number.format(amount)} ${units[unit]}"
}

fun speeds(down: Long, up: Long): String = "${bytes(down)}/s down · ${bytes(up)}/s up"
