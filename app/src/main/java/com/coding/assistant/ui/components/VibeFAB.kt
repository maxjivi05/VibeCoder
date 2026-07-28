package com.coding.assistant.ui.components

import androidx.compose.animation.core.*
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.NoteAdd
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.unit.dp
import com.coding.assistant.ui.theme.*

@Composable
fun VibeFAB(
    expanded: Boolean,
    onAddWorkspace: () -> Unit,
    onAddFiles: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val infiniteTransition = rememberInfiniteTransition(label = "fabGlow")
    val glowScale by infiniteTransition.animateFloat(
        initialValue = 0.95f,
        targetValue = 1.05f,
        animationSpec = infiniteRepeatable(
            animation = tween(1500, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "glowScale",
    )

    if (expanded) {
        LargeFloatingActionButton(
            onClick = onAddWorkspace,
            modifier = modifier.scale(glowScale),
            containerColor = NeuralSurface,
            contentColor = MatrixGreen,
            elevation = FloatingActionButtonDefaults.elevation(
                defaultElevation = 8.dp,
            ),
        ) {
            Icon(
                imageVector = Icons.Default.FolderOpen,
                contentDescription = "Open workspace folder",
                modifier = Modifier.size(28.dp),
            )
        }
    } else {
        FloatingActionButton(
            onClick = onAddFiles,
            modifier = modifier,
            containerColor = MatrixGreen,
            contentColor = NeuralBackground,
        ) {
            Icon(
                imageVector = Icons.Default.NoteAdd,
                contentDescription = "Add files",
                modifier = Modifier.size(24.dp),
            )
        }
    }
}
