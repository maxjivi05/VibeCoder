package com.coding.assistant.ui.components

import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.coding.assistant.ui.theme.*

/**
 * Interactive side-by-side Git-style diff viewer as a ModalBottomSheet.
 * Forces the agent to present code modifications for user approval
 * before writing to disk when Auto mode is disabled.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiffSheet(
    visible: Boolean,
    diffHunks: List<DiffHunk>,
    onApprove: () -> Unit,
    onReject: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = false,
    )

    if (visible) {
        ModalBottomSheet(
            onDismissRequest = onDismiss,
            sheetState = sheetState,
            containerColor = NeuralSurface,
            dragHandle = { BottomSheetDefaults.DragHandle(color = TextTertiary) },
            modifier = modifier,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 32.dp),
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Difference,
                            contentDescription = null,
                            tint = TerminalAmber,
                            modifier = Modifier.size(24.dp),
                        )
                        Text(
                            text = "Review Code Changes",
                            style = MaterialTheme.typography.titleLarge,
                            color = TextPrimary,
                        )
                    }

                    Text(
                        text = "${diffHunks.sumOf { it.hunks.size }} lines changed",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary,
                    )
                }

                Spacer(Modifier.height(4.dp))
                Text(
                    text = "The agent wants to modify files. Review and approve each change:",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextTertiary,
                )

                Spacer(Modifier.height(12.dp))
                HorizontalDivider(color = CardBorder, thickness = 0.5.dp)
                Spacer(Modifier.height(12.dp))

                // Diff content — scrollable
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    diffHunks.forEach { hunk ->
                        item(key = "header_${hunk.filePath}") {
                            FileDiffHeader(hunk.filePath)
                        }

                        itemsIndexed(
                            items = hunk.hunks,
                            key = { index, _ -> "${hunk.filePath}_line_$index" },
                        ) { _, line ->
                            DiffLineRow(line)
                        }
                    }
                }

                Spacer(Modifier.height(20.dp))

                // Action buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    OutlinedButton(
                        onClick = onReject,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = PulsingRed,
                        ),
                        border = ButtonDefaults.outlinedButtonBorder.copy(
                            brush = androidx.compose.ui.graphics.SolidColor(PulsingRed.copy(alpha = 0.4f)),
                        ),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Reject Changes")
                    }

                    Button(
                        onClick = onApprove,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MatrixGreen,
                            contentColor = NeuralBackground,
                        ),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Apply Edit")
                    }
                }
            }
        }
    }
}

@Composable
private fun FileDiffHeader(filePath: String) {
    Surface(
        color = NeuralSurfaceVariant,
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Default.Description,
                contentDescription = null,
                tint = ElectricBlue,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = filePath,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = ElectricBlue,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun DiffLineRow(line: DiffLine) {
    val bgColor = when (line.type) {
        DiffLineType.ADDITION -> MatrixGreen.copy(alpha = 0.08f)
        DiffLineType.DELETION -> PulsingRed.copy(alpha = 0.08f)
        DiffLineType.HEADER -> ElectricBlue.copy(alpha = 0.06f)
        DiffLineType.UNCHANGED -> Color.Transparent
    }

    val textColor = when (line.type) {
        DiffLineType.ADDITION -> MatrixGreen
        DiffLineType.DELETION -> PulsingRed
        DiffLineType.HEADER -> ElectricBlue
        DiffLineType.UNCHANGED -> TextPrimary
    }

    val prefix = when (line.type) {
        DiffLineType.ADDITION -> "+"
        DiffLineType.DELETION -> "-"
        DiffLineType.HEADER -> "@@"
        DiffLineType.UNCHANGED -> " "
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(bgColor)
            .padding(horizontal = 8.dp, vertical = 1.dp),
    ) {
        // Line numbers
        Text(
            text = line.oldLineNumber?.toString()?.padStart(4) ?: "    ",
            style = MaterialTheme.typography.labelSmall,
            color = TextTertiary,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.width(32.dp),
        )
        Text(
            text = line.newLineNumber?.toString()?.padStart(4) ?: "    ",
            style = MaterialTheme.typography.labelSmall,
            color = TextTertiary,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.width(32.dp),
        )

        // Prefix + content
        Text(
            text = "$prefix ${line.content}",
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            color = textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}
