package com.coding.assistant.ui.components

import com.coding.assistant.ui.theme.TextPrimary
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Movie
import java.io.File
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import com.coding.assistant.ui.theme.Accent
import com.coding.assistant.ui.theme.ControlShape
import com.coding.assistant.ui.theme.TextSecondary
import com.coding.assistant.ui.theme.TextTertiary
import java.net.URI

@Composable
fun MessageBubble(message: ChatMessage, fileOf: (String) -> File?, onOpen: (String) -> Unit, modifier: Modifier = Modifier) {
    val isUser = message.role == MessageRole.USER
    Column(modifier.fillMaxWidth(), horizontalAlignment = if (isUser) Alignment.End else Alignment.Start) {
        if (isUser) {
            Column(
                Modifier.padding(start = 48.dp).clip(UserShape).background(Accent.copy(alpha = 0.16f))
                    .border(1.dp, Accent.copy(alpha = 0.25f), UserShape).padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) { MessageBody(message, fileOf, onOpen) }
        } else {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) { MessageBody(message, fileOf, onOpen) }
        }
        MessageFooter(message)
    }
}

private val madeFile = Regex("(?m)^!\\[[^\\]\\n]*]\\((?!https?:)([^)\\n]+\\.(?:png|mp4|wav))\\)$")

private val UserShape = RoundedCornerShape(18.dp, 18.dp, 6.dp, 18.dp)

@Composable
private fun MessageBody(message: ChatMessage, fileOf: (String) -> File?, onOpen: (String) -> Unit) {
    message.mediaPaths.forEach { MessageMedia(it) }
    val made = remember(message) { if (message.role == MessageRole.ASSISTANT) madeFile.findAll(message.content).map { it.groupValues[1] }.toList() else emptyList() }
    val text = remember(message) { if (made.isEmpty()) message.content else message.content.replace(madeFile, "").trim() }
    made.forEach { MadeFile(it, fileOf, onOpen) }
    if (text.isNotBlank()) SelectionContainer { MarkdownText(text) }
    if (message.sources.isNotEmpty()) Sources(message.sources)
}

@Composable
fun StreamingBubble(text: String, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        MarkdownText(text)
        PulsingDot(Accent)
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
        Text(time, style = MaterialTheme.typography.labelSmall, color = TextTertiary, modifier = Modifier)
        IconButton(onClick = { clipboard.setText(AnnotatedString(message.content)) }, modifier = Modifier.size(36.dp)) {
            Icon(
                Icons.Default.ContentCopy, contentDescription = stringResource(R.string.copy),
                tint = TextTertiary, modifier = Modifier.size(14.dp),
            )
        }
    }
}

@Composable
private fun MadeFile(path: String, fileOf: (String) -> File?, onOpen: (String) -> Unit) {
    val image = remember(path) { fileOf(path)?.path?.takeIf { path.endsWith(".png") } }
    if (image != null) {
        MediaImage(image, 1024, ContentScale.Fit, Modifier.heightIn(max = 280.dp).clip(ControlShape).clickable { onOpen(path) })
        return
    }
    val clip = remember(path) { if (ClipTypes.isClip(path)) fileOf(path)?.takeIf { it.isFile } else null }
    if (clip != null) {
        ClipCard(clip) { onOpen(path) }
        return
    }
    AppCard(onClick = { onOpen(path) }) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            val icon = if (path.endsWith(".wav")) Icons.Default.AudioFile else if (path.endsWith(".mp4")) Icons.Default.Movie else Icons.Default.Image
            Icon(icon, contentDescription = null, tint = Accent, modifier = Modifier.size(22.dp))
            Text(path.substringAfterLast('/'), style = MaterialTheme.typography.titleSmall, color = TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun MessageMedia(path: String) {
    val name = path.substringAfterLast('/')
    if (name.substringAfterLast('.').lowercase() == "jpg") {
        MediaImage(path, 1024, ContentScale.Fit, Modifier.heightIn(max = 220.dp).clip(ControlShape))
    } else if (ClipTypes.isClip(name) && remember(path) { File(path).isFile }) {
        ClipCard(File(path))
    } else {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Default.AudioFile, contentDescription = null, tint = Accent, modifier = Modifier.size(20.dp))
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
                Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, tint = Accent, modifier = Modifier.size(14.dp))
                Text(
                    remember(url) { shortUrl(url) }, style = MaterialTheme.typography.bodySmall, color = Accent,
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
