package com.coding.assistant.ui.components

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.coding.assistant.ui.theme.*
import com.coding.assistant.voice.AudioCaptureService

@Composable
fun VoiceInputButton(
    onAudioFileReady: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var isRecording by remember { mutableStateOf(false) }
    val audioLevel by AudioCaptureService.audioLevel.collectAsState()

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            AudioCaptureService.startCapture(context)
        }
    }

    val infiniteTransition = rememberInfiniteTransition(label = "waveform")
    val wavePhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(2000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "wavePhase",
    )

    IconButton(
        onClick = {
            if (isRecording) {
                AudioCaptureService.stopCapture(context)
                isRecording = false
            } else {
                val hasMicPermission = ContextCompat.checkSelfPermission(
                    context, Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED

                if (hasMicPermission) {
                    AudioCaptureService.startCapture(context)
                    isRecording = true
                } else {
                    permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
            }
        },
        modifier = modifier,
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(56.dp),
        ) {
            // Waveform visualization ring
            if (isRecording) {
                Canvas(modifier = Modifier.size(56.dp)) {
                    val cx = size.width / 2
                    val cy = size.height / 2
                    val baseRadius = size.minDimension / 2 - 4.dp.toPx()

                    val wavePath = Path()
                    val segments = 8
                    for (i in 0..segments) {
                        val angle = Math.toRadians(
                            (i * 360.0 / segments) + wavePhase
                        )
                        val amplitude = audioLevel.coerceIn(0.05f, 1.0f) * baseRadius * 0.4f
                        val r = baseRadius - amplitude * kotlin.math.sin(angle * 3).toFloat()

                        val x = cx + r * kotlin.math.cos(angle).toFloat()
                        val y = cy + r * kotlin.math.sin(angle).toFloat()

                        if (i == 0) wavePath.moveTo(x, y)
                        else wavePath.lineTo(x, y)
                    }
                    wavePath.close()

                    drawPath(
                        wavePath,
                        brush = Brush.sweepGradient(
                            center = Offset(cx, cy),
                            colors = listOf(VoiceWaveformStart, VoiceWaveformEnd, VoiceWaveformStart),
                        ),
                        style = Stroke(width = 2.dp.toPx()),
                    )
                }
            }

            // Button circle
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(
                        if (isRecording) PulsingRed.copy(alpha = 0.2f)
                        else NeuralSurfaceVariant
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (isRecording) Icons.Default.Stop
                                  else Icons.Default.Mic,
                    contentDescription = if (isRecording) "Stop recording"
                                         else "Start voice input",
                    tint = if (isRecording) PulsingRed else MatrixGreen,
                    modifier = Modifier.size(24.dp),
                )
            }
        }
    }
}
