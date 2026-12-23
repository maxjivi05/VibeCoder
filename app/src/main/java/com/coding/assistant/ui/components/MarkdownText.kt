package com.coding.assistant.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import com.coding.assistant.R
import com.coding.assistant.ui.theme.Accent
import com.coding.assistant.ui.theme.CardSurface
import com.coding.assistant.ui.theme.CodeStyle
import com.coding.assistant.ui.theme.ControlShape
import com.coding.assistant.ui.theme.Line
import com.coding.assistant.ui.theme.RaisedSurface
import com.coding.assistant.ui.theme.TextPrimary
import com.coding.assistant.ui.theme.TextSecondary
import com.coding.assistant.ui.theme.TextTertiary

@Composable
fun MarkdownText(text: String, modifier: Modifier = Modifier, color: Color = TextPrimary) {
    val blocks = remember(text) { Markdown.parse(text) }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        blocks.forEach { block ->
            when (block) {
                is MarkdownBlock.Paragraph -> Text(styled(block.text), style = MaterialTheme.typography.bodyMedium, color = color)
                is MarkdownBlock.Heading -> Text(
                    styled(block.text),
                    style = if (block.level <= 2) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
                    color = color,
                )
                is MarkdownBlock.Item -> Row(Modifier.padding(start = (block.depth.coerceAtMost(4) * 12).dp)) {
                    Text("${block.marker} ", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
                    Text(styled(block.text), style = MaterialTheme.typography.bodyMedium, color = color)
                }
                is MarkdownBlock.Quote -> Text(
                    styled(block.text), style = MaterialTheme.typography.bodyMedium, fontStyle = FontStyle.Italic,
                    color = TextSecondary, modifier = Modifier.padding(start = 10.dp),
                )
                is MarkdownBlock.Code -> CodeBlock(block)
                MarkdownBlock.Rule -> HorizontalDivider(color = Line)
            }
        }
    }
}

@Composable
private fun CodeBlock(block: MarkdownBlock.Code) {
    val clipboard = LocalClipboardManager.current
    Column(
        Modifier.fillMaxWidth().clip(ControlShape).background(CardSurface).border(1.dp, Line, ControlShape),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 10.dp)) {
            Text(block.language.ifEmpty { stringResource(R.string.code) }, style = MaterialTheme.typography.labelSmall, color = TextTertiary, modifier = Modifier.weight(1f))
            IconButton(onClick = { clipboard.setText(AnnotatedString(block.text)) }, modifier = Modifier.size(36.dp)) {
                Icon(
                    Icons.Default.ContentCopy, contentDescription = stringResource(R.string.copy),
                    tint = TextTertiary, modifier = Modifier.size(14.dp),
                )
            }
        }
        Text(
            block.text,
            style = CodeStyle,
            color = TextPrimary,
            softWrap = false,
            modifier = Modifier.horizontalScroll(rememberScrollState()).padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
        )
    }
}

private fun styled(text: String): AnnotatedString = buildAnnotatedString { appendStyled(text) }

private fun AnnotatedString.Builder.appendStyled(text: String) {
    Markdown.spans(text).forEach { span ->
        when (span) {
            is MarkdownSpan.Plain -> append(span.text)
            is MarkdownSpan.Bold -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { appendStyled(span.text) }
            is MarkdownSpan.Italic -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { appendStyled(span.text) }
            is MarkdownSpan.Code -> withStyle(
                SpanStyle(fontFamily = FontFamily.Monospace, fontSize = 0.9.em, background = RaisedSurface),
            ) { append(span.text) }
            is MarkdownSpan.Link -> withLink(
                LinkAnnotation.Url(span.url, TextLinkStyles(SpanStyle(color = Accent))),
            ) { append(span.text) }
        }
    }
}
