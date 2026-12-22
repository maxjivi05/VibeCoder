package com.coding.assistant.ui.components

import android.text.format.DateUtils
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.coding.assistant.R
import com.coding.assistant.ai.ChatMessage
import com.coding.assistant.ai.MessageRole
import com.coding.assistant.ui.theme.ElectricBlue
import com.coding.assistant.ui.theme.MatrixGreen
import com.coding.assistant.ui.theme.NeuralSurfaceVariant
import com.coding.assistant.ui.theme.TextSecondary
import com.coding.assistant.ui.theme.TextTertiary
import java.net.URI

@Composable
fun MessageBubble(message: ChatMessage, modifier: Modifier = Modifier) {
    val isUser = message.role == MessageRole.USER
    Column(modifier.fillMaxWidth(), horizontalAlignment = if (isUser) Alignment.End else Alignment.Start) {
        Surface(
            shape = RoundedCornerShape(12.dp, 12.dp, if (isUser) 4.dp else 12.dp, if (isUser) 12.dp else 4.dp),
            color = if (isUser) MatrixGreen.copy(alpha = 0.14f) else NeuralSurfaceVariant,
            modifier = if (isUser) Modifier.padding(start = 40.dp) else Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                message.mediaPaths.forEach { MessageMedia(it) }
                if (message.content.isNotBlank()) SelectionContainer { MarkdownText(message.content) }
                if (message.sources.isNotEmpty()) Sources(message.sources)
            }
        }
        MessageFooter(message)
    }
}

@Composable
fun StreamingBubble(text: String, modifier: Modifier = Modifier) {
    Surface(
        shape = RoundedCornerShape(12.dp, 12.dp, 12.dp, 4.dp),
        color = NeuralSurfaceVariant,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            MarkdownText(text)
            PulsingDot(MatrixGreen)
        }
    }
}

@Composable
private fun MessageFooter(message: ChatMessage) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val time = remember(message.timestamp) {
        val day = if (DateUtils.isToday(message.timestamp)) 0 else DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_ALL
        DateUtils.formatDateTime(context, message.timestamp, DateUtils.FORMAT_SHOW_TIME or day)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(time, style = MaterialTheme.typography.labelSmall, color = TextTertiary, modifier = Modifier.padding(start = 8.dp))
        IconButton(onClick = { clipboard.setText(AnnotatedString(message.content)) }, modifier = Modifier.size(36.dp)) {
            Icon(
                Icons.Default.ContentCopy, contentDescription = stringResource(R.string.copy),
                tint = TextTertiary, modifier = Modifier.size(14.dp),
            )
        }
    }
}

@Composable
private fun MessageMedia(path: String) {
    val name = path.substringAfterLast('/')
    if (name.substringAfterLast('.').lowercase() == "jpg") {
        MediaImage(path, 1024, ContentScale.Fit, Modifier.heightIn(max = 220.dp).clip(RoundedCornerShape(8.dp)))
    } else {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Default.AudioFile, contentDescription = null, tint = MatrixGreen, modifier = Modifier.size(20.dp))
            Text(name, style = MaterialTheme.typography.bodySmall, color = TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun Sources(urls: List<String>) {
    val opener = LocalUriHandler.current
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(stringResource(R.string.sources), style = MaterialTheme.typography.labelSmall, color = TextTertiary)
        urls.forEach { url ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable { runCatching { opener.openUri(url) } }
                    .padding(vertical = 8.dp, horizontal = 4.dp),
            ) {
                Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, tint = ElectricBlue, modifier = Modifier.size(14.dp))
                Text(
                    remember(url) { shortUrl(url) }, style = MaterialTheme.typography.bodySmall, color = ElectricBlue,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private fun shortUrl(url: String): String = runCatching {
    val uri = URI(url)
    uri.host.removePrefix("www.") + uri.path.orEmpty().trimEnd('/')
}.getOrDefault(url)
