package com.scout.notifier.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.scout.notifier.data.model.ChatMessage
import com.scout.notifier.ui.theme.ScoutAmber
import com.scout.notifier.ui.theme.ScoutBackground
import com.scout.notifier.ui.theme.ScoutBorder
import com.scout.notifier.ui.theme.ScoutBorderActive
import com.scout.notifier.ui.theme.ScoutCoral
import com.scout.notifier.ui.theme.ScoutCyan
import com.scout.notifier.ui.theme.ScoutCyanBright
import com.scout.notifier.ui.theme.ScoutCyanContainer
import com.scout.notifier.ui.theme.ScoutGreen
import com.scout.notifier.ui.theme.ScoutGreenContainer
import com.scout.notifier.ui.theme.ScoutOnCyan
import com.scout.notifier.ui.theme.ScoutSurface
import com.scout.notifier.ui.theme.ScoutSurfaceElevated
import com.scout.notifier.ui.theme.ScoutSurfaceSubtle
import com.scout.notifier.ui.theme.ScoutTextMuted
import com.scout.notifier.ui.theme.ScoutTextPrimary
import com.scout.notifier.ui.theme.ScoutTextSecondary
import com.scout.notifier.voice.VoiceEngineMode
import com.scout.notifier.voice.VoiceLanguageOption
import com.scout.notifier.voice.VoicePhase
import com.scout.notifier.voice.VoiceSessionUiState

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VoiceConversationOverlay(
    state: VoiceSessionUiState,
    onOrbTapped: () -> Unit,
    onToggleMute: () -> Unit,
    onSelectLanguage: (String) -> Unit,
    onSaveTranscriptAsWatch: () -> Unit,
    onEndSession: () -> Unit
) {
    BackHandler(onBack = onEndSession)

    var languageMenuExpanded by remember { mutableStateOf(false) }
    val selectedLanguage = remember(state.selectedLanguageCode) {
        VoiceLanguageOption.fromCode(state.selectedLanguageCode)
    }

    val canManualSaveWatch = (state.transcript.isNotEmpty() || state.liveUserCaption.isNotBlank()) &&
        !state.hasCreatedWatchInSession &&
        !state.isSavingManualWatch

    val primaryAccent = when (state.phase) {
        VoicePhase.SPEAKING -> ScoutGreen
        VoicePhase.THINKING, VoicePhase.CONNECTING -> ScoutAmber
        VoicePhase.MUTED -> ScoutTextMuted
        VoicePhase.ERROR -> ScoutCoral
        else -> ScoutCyan
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.radialGradient(
                    colors = listOf(
                        primaryAccent.copy(alpha = 0.14f),
                        ScoutSurface.copy(alpha = 0.96f),
                        ScoutBackground
                    )
                )
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {}
            )
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 20.dp, vertical = 14.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // 1. Top Header: Live Mode Pill + Language Selector + Optional Manual Save Watch
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = ScoutSurfaceElevated,
                    border = BorderStroke(1.dp, ScoutBorderActive),
                    modifier = Modifier.weight(1f, fill = false)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.GraphicEq,
                            contentDescription = null,
                            tint = primaryAccent,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (state.engineMode == VoiceEngineMode.GEMINI_LIVE_WS) {
                                "SCOUT LIVE"
                            } else {
                                "SCOUT VOICE"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = ScoutCyanBright,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                Spacer(modifier = Modifier.width(8.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box {
                        Surface(
                            onClick = { languageMenuExpanded = true },
                            shape = RoundedCornerShape(18.dp),
                            color = ScoutSurfaceElevated,
                            border = BorderStroke(1.dp, ScoutBorderActive)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = if (selectedLanguage.isStrictLock) {
                                        Icons.Rounded.Lock
                                    } else {
                                        Icons.Rounded.Language
                                    },
                                    contentDescription = "Voice language",
                                    tint = ScoutCyan,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(modifier = Modifier.width(5.dp))
                                Text(
                                    text = if (selectedLanguage.isStrictLock) {
                                        "${selectedLanguage.shortBadge} • Locked"
                                    } else {
                                        selectedLanguage.shortBadge
                                    },
                                    style = MaterialTheme.typography.labelLarge,
                                    color = ScoutTextPrimary,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(modifier = Modifier.width(2.dp))
                                Icon(
                                    imageVector = Icons.Rounded.KeyboardArrowDown,
                                    contentDescription = null,
                                    tint = ScoutTextSecondary,
                                    modifier = Modifier.size(15.dp)
                                )
                            }
                        }

                        DropdownMenu(
                            expanded = languageMenuExpanded,
                            onDismissRequest = { languageMenuExpanded = false },
                            modifier = Modifier.background(ScoutSurfaceElevated)
                        ) {
                            VoiceLanguageOption.entries.forEach { option ->
                                val isSelected = option.code == selectedLanguage.code
                                DropdownMenuItem(
                                    text = {
                                        Column {
                                            Text(
                                                text = option.label,
                                                color = if (isSelected) ScoutCyanBright else ScoutTextPrimary,
                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                                            )
                                            Text(
                                                text = option.modeSubtitle,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = ScoutTextSecondary
                                            )
                                        }
                                    },
                                    trailingIcon = if (isSelected) {
                                        {
                                            Icon(
                                                imageVector = Icons.Rounded.Check,
                                                contentDescription = null,
                                                tint = ScoutCyan,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    } else null,
                                    onClick = {
                                        languageMenuExpanded = false
                                        onSelectLanguage(option.code)
                                    }
                                )
                            }
                        }
                    }

                    if (canManualSaveWatch || state.isSavingManualWatch) {
                        Button(
                            onClick = onSaveTranscriptAsWatch,
                            enabled = !state.isSavingManualWatch,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = ScoutCyan,
                                contentColor = ScoutOnCyan
                            ),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            shape = RoundedCornerShape(18.dp),
                            modifier = Modifier.height(34.dp)
                        ) {
                            if (state.isSavingManualWatch) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.dp,
                                    color = ScoutOnCyan
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Saving...", style = MaterialTheme.typography.labelLarge)
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Save", style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                }
            }

            // 2. Centerpiece: Animated Gemini-Live Glowing Orb + Phase Headline
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(vertical = 8.dp)
            ) {
                GeminiLiveOrb(
                    phase = state.phase,
                    audioLevel = state.audioLevel,
                    accentColor = primaryAccent,
                    onClick = onOrbTapped
                )

                Spacer(modifier = Modifier.height(20.dp))

                Text(
                    text = when (state.phase) {
                        VoicePhase.CONNECTING -> "Connecting Live Audio..."
                        VoicePhase.LISTENING -> "Listening"
                        VoicePhase.THINKING -> "Working on it..."
                        VoicePhase.SPEAKING -> "Scout is speaking"
                        VoicePhase.MUTED -> "Mic Muted"
                        VoicePhase.ERROR -> "Tap Orb to Retry"
                        VoicePhase.IDLE -> "Ready"
                    },
                    style = MaterialTheme.typography.headlineSmall,
                    color = ScoutTextPrimary,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(6.dp))

                Text(
                    text = state.statusText.ifBlank {
                        "Speak naturally in Norwegian or English"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = ScoutTextSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )

                // Helpful voice ideas before first turn
                if (state.transcript.isEmpty() &&
                    state.liveUserCaption.isBlank() &&
                    state.liveModelCaption.isBlank() &&
                    state.actionChips.isEmpty()
                ) {
                    Spacer(modifier = Modifier.height(18.dp))
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (selectedLanguage == VoiceLanguageOption.NORWEGIAN) {
                            VoiceHintPill("\"Varsle meg når et nytt Resident Evil-spill annonseres\"")
                            VoiceHintPill("\"Har det kommet inn noen nye funn i dag?\"")
                            VoiceHintPill("Voice closes automatically once a new watch is added")
                        } else {
                            VoiceHintPill("\"Notify me when a new Resident Evil game is announced\"")
                            VoiceHintPill("\"Do I have any new findings today?\"")
                            VoiceHintPill("Voice closes automatically once a new watch is added")
                        }
                    }
                }
            }

            // 3. Live Action Badges + Real-Time Captions + Bottom Controls
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Tool execution chips (e.g. "Watch created: ...")
                if (state.actionChips.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp)
                    ) {
                        state.actionChips.takeLast(3).forEach { chipText ->
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = ScoutGreenContainer,
                                border = BorderStroke(1.dp, ScoutGreen.copy(alpha = 0.45f))
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.CheckCircle,
                                        contentDescription = null,
                                        tint = ScoutGreen,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = chipText,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = ScoutGreen
                                    )
                                }
                            }
                        }
                    }
                }

                // Live captions card
                val hasCaptions = state.liveUserCaption.isNotBlank() ||
                    state.liveModelCaption.isNotBlank() ||
                    state.transcript.isNotEmpty()

                if (hasCaptions) {
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = ScoutSurface.copy(alpha = 0.88f),
                        border = BorderStroke(1.dp, ScoutBorder),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 18.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 150.dp)
                                .verticalScroll(rememberScrollState())
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            state.transcript.takeLast(3).forEach { msg ->
                                val isUser = msg.role == ChatMessage.ROLE_USER
                                CaptionLine(
                                    speaker = if (isUser) "You" else "Scout",
                                    text = msg.text,
                                    accent = if (isUser) ScoutCyanBright else ScoutGreen
                                )
                            }
                            if (state.liveUserCaption.isNotBlank()) {
                                CaptionLine(
                                    speaker = "You",
                                    text = state.liveUserCaption,
                                    accent = ScoutCyanBright
                                )
                            }
                            if (state.liveModelCaption.isNotBlank() &&
                                state.transcript.lastOrNull()?.text != state.liveModelCaption
                            ) {
                                CaptionLine(
                                    speaker = "Scout",
                                    text = state.liveModelCaption,
                                    accent = ScoutGreen
                                )
                            }
                        }
                    }
                }

                // Bottom Gemini Live Action Bar (Mute + End)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Mute / Unmute Mic button
                    Surface(
                        onClick = onToggleMute,
                        shape = CircleShape,
                        color = if (state.isMuted) ScoutAmber.copy(alpha = 0.22f) else ScoutSurfaceElevated,
                        border = BorderStroke(
                            1.dp,
                            if (state.isMuted) ScoutAmber else ScoutBorderActive
                        ),
                        modifier = Modifier.size(58.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (state.isMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                                contentDescription = if (state.isMuted) "Unmute microphone" else "Mute microphone",
                                tint = if (state.isMuted) ScoutAmber else ScoutTextPrimary,
                                modifier = Modifier.size(25.dp)
                            )
                        }
                    }

                    // End Voice Session pill button
                    Button(
                        onClick = onEndSession,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ScoutCoral,
                            contentColor = ScoutOnCyan
                        ),
                        shape = RoundedCornerShape(30.dp),
                        contentPadding = PaddingValues(horizontal = 26.dp, vertical = 16.dp),
                        modifier = Modifier.height(58.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CallEnd,
                            contentDescription = "End voice session",
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "End Live",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GeminiLiveOrb(
    phase: VoicePhase,
    audioLevel: Float,
    accentColor: Color,
    onClick: () -> Unit
) {
    val infinite = rememberInfiniteTransition(label = "live_orb_idle")
    val breathing by infinite.animateFloat(
        initialValue = 0.94f,
        targetValue = 1.08f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1700, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "breathing_scale"
    )

    val smoothedAudio by animateFloatAsState(
        targetValue = audioLevel.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 90),
        label = "smoothed_audio_level"
    )

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(230.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val center = this.center
            val baseRadius = size.minDimension * 0.25f
            val dynamicBoost = smoothedAudio * (size.minDimension * 0.19f)

            // Outer ambient halo
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        accentColor.copy(alpha = 0.34f),
                        accentColor.copy(alpha = 0.08f),
                        Color.Transparent
                    ),
                    center = center,
                    radius = (baseRadius * 1.85f * breathing) + dynamicBoost
                ),
                radius = (baseRadius * 1.85f * breathing) + dynamicBoost,
                center = center
            )

            // Concentric pulse ring 1
            drawCircle(
                color = accentColor.copy(alpha = 0.30f),
                radius = (baseRadius * 1.38f * breathing) + (dynamicBoost * 0.85f),
                center = center,
                style = Stroke(width = 2.dp.toPx())
            )

            // Concentric pulse ring 2
            drawCircle(
                color = ScoutCyanBright.copy(alpha = 0.45f),
                radius = (baseRadius * 1.15f) + (dynamicBoost * 0.55f),
                center = center,
                style = Stroke(width = 3.dp.toPx())
            )

            // Core glowing orb
            drawCircle(
                brush = Brush.linearGradient(
                    colors = listOf(
                        ScoutCyanBright,
                        accentColor,
                        ScoutCyanContainer
                    )
                ),
                radius = (baseRadius * 0.96f) + (dynamicBoost * 0.25f),
                center = center
            )
        }

        Icon(
            imageVector = when (phase) {
                VoicePhase.MUTED -> Icons.Rounded.MicOff
                VoicePhase.THINKING, VoicePhase.CONNECTING -> Icons.Rounded.AutoAwesome
                VoicePhase.SPEAKING -> Icons.Rounded.GraphicEq
                else -> Icons.Rounded.Mic
            },
            contentDescription = "Tap orb",
            tint = ScoutOnCyan,
            modifier = Modifier.size(38.dp)
        )
    }
}

@Composable
private fun VoiceHintPill(text: String) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = ScoutSurfaceSubtle,
        border = BorderStroke(1.dp, ScoutBorder)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = ScoutTextSecondary,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
        )
    }
}

@Composable
private fun CaptionLine(
    speaker: String,
    text: String,
    accent: Color
) {
    Row(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "$speaker: ",
            style = MaterialTheme.typography.labelMedium,
            color = accent,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = ScoutTextPrimary,
            modifier = Modifier.weight(1f)
        )
    }
}
