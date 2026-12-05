package com.lagradost.cloudstream4.compose.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream4.player.ExternalPlayerLaunchState
import com.lagradost.cloudstream4.player.MediaItem

/**
 * Compose Multiplatform External Player Control Dashboard.
 * Cleanly separates external process launching from embedded playback controls.
 */
@Composable
fun DesktopPlayerView(
    mediaItem: MediaItem?,
    launchState: ExternalPlayerLaunchState,
    selectedPlayerName: String,
    statusMessage: String? = null,
    onLaunchClick: () -> Unit,
    onStopClick: () -> Unit,
    onCopyUrlClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = Color(0xFF14171E)
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            // Header Row: Player and Status Badge
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "External Player Launcher",
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White
                    )
                    Text(
                        text = "Target Player: $selectedPlayerName",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                // Status Badge
                val (badgeColor, badgeTextColor, badgeLabel) = when (launchState) {
                    ExternalPlayerLaunchState.IDLE -> Triple(Color(0xFF262C3A), Color.LightGray, "Ready")
                    ExternalPlayerLaunchState.PREPARING -> Triple(Color(0xFF5E4319), Color(0xFFFFD580), "Preparing...")
                    ExternalPlayerLaunchState.LAUNCHING -> Triple(Color(0xFF5A4D15), Color(0xFFFFF07A), "Launching...")
                    ExternalPlayerLaunchState.LAUNCHED -> Triple(Color(0xFF1B4D2B), Color(0xFF85E39E), "Process Running")
                    ExternalPlayerLaunchState.ERROR -> Triple(Color(0xFF5A1C1C), Color(0xFFFF8A8A), "Launch Error")
                }

                Surface(
                    color = badgeColor,
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (launchState == ExternalPlayerLaunchState.PREPARING || launchState == ExternalPlayerLaunchState.LAUNCHING) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(12.dp),
                                color = badgeTextColor,
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                        }
                        Text(
                            text = badgeLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = badgeTextColor
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Media Info Card
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(8.dp),
                color = Color(0xFF0F1116)
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        text = mediaItem?.title ?: "No Media Loaded",
                        style = MaterialTheme.typography.titleSmall,
                        color = Color.White
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = mediaItem?.url ?: "Waiting for stream selection...",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.Gray,
                        maxLines = 1
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        Text(
                            text = "Headers: ${mediaItem?.headers?.size ?: 0}",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.LightGray
                        )
                        Text(
                            text = "Subtitles: ${mediaItem?.subtitles?.size ?: 0}",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.LightGray
                        )
                    }
                }
            }

            if (!statusMessage.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = statusMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (launchState == ExternalPlayerLaunchState.ERROR) MaterialTheme.colorScheme.error else Color.LightGray
                )
            }

            Spacer(modifier = Modifier.height(20.dp))

            // Action Buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Button(
                    onClick = onLaunchClick,
                    enabled = mediaItem != null && launchState != ExternalPlayerLaunchState.LAUNCHING && launchState != ExternalPlayerLaunchState.PREPARING,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                    modifier = Modifier.weight(1f).height(46.dp)
                ) {
                    Text(if (launchState == ExternalPlayerLaunchState.LAUNCHED) "Relaunch in $selectedPlayerName" else "Launch in $selectedPlayerName")
                }

                if (launchState == ExternalPlayerLaunchState.LAUNCHED) {
                    Button(
                        onClick = onStopClick,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF5A1C1C)),
                        modifier = Modifier.height(46.dp)
                    ) {
                        Text("Stop Player")
                    }
                }

                OutlinedButton(
                    onClick = onCopyUrlClick,
                    enabled = mediaItem != null,
                    modifier = Modifier.height(46.dp)
                ) {
                    Text("Copy URL")
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            Text(
                text = "External Player Mode: Video rendering and playback controls are handled by your external player window. CloudStream does not embed video.",
                style = MaterialTheme.typography.labelSmall,
                color = Color.Gray
            )
        }
    }
}
