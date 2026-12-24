package com.scout.notifier.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Sell
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.scout.notifier.R
import com.scout.notifier.data.model.ChatMessage
import com.scout.notifier.ui.HomeSection
import com.scout.notifier.ui.SpotlightSessionState
import com.scout.notifier.ui.theme.ScoutBackground
import com.scout.notifier.ui.theme.ScoutBorder
import com.scout.notifier.ui.theme.ScoutBorderActive
import com.scout.notifier.ui.theme.ScoutCoral
import com.scout.notifier.ui.theme.ScoutCoralContainer
import com.scout.notifier.ui.theme.ScoutCyan
import com.scout.notifier.ui.theme.ScoutCyanBright
import com.scout.notifier.ui.theme.ScoutCyanContainer
import com.scout.notifier.ui.theme.ScoutInputBackground
import com.scout.notifier.ui.theme.ScoutOnCyan
import com.scout.notifier.ui.theme.ScoutSurface
import com.scout.notifier.ui.theme.ScoutSurfaceElevated
import com.scout.notifier.ui.theme.ScoutSurfaceSubtle
import com.scout.notifier.ui.theme.ScoutTextMuted
import com.scout.notifier.ui.theme.ScoutTextPrimary
import com.scout.notifier.ui.theme.ScoutTextSecondary

@Composable
fun SpotlightDock(
    state: SpotlightSessionState,
    currentSection: HomeSection,
    activeWatchCount: Int,
    unreadFindingsCount: Int,
    onInputChanged: (String) -> Unit,
    onSendTurn: () -> Unit,
    onSaveDone: () -> Unit,
    onDismissSession: () -> Unit,
    onTogglePresetDaily: () -> Unit,
    onTogglePresetConfirmedOnly: () -> Unit,
    onApplySuggestion: (String) -> Unit,
    onStartVoiceConversation: () -> Unit,
    onToggleSectionFooter: () -> Unit,
    modifier: Modifier = Modifier
) {
    val hasSaveableContent = state.messages.isNotEmpty() || state.draftInput.isNotBlank()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        ScoutBackground.copy(alpha = 0.0f),
                        ScoutBackground.copy(alpha = 0.94f),
                        ScoutBackground
                    )
                )
            )
            .windowInsetsPadding(
                WindowInsets.safeDrawing.only(
                    WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal
                )
            )
            .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 22.dp)
    ) {
        // Expandable Multi-Turn Spotlight Conversation Card
        AnimatedVisibility(
            visible = state.isExpanded || state.messages.isNotEmpty(),
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            SpotlightConversationSheet(
                state = state,
                hasSaveableContent = hasSaveableContent,
                onSaveDone = onSaveDone,
                onDismiss = onDismissSession,
                modifier = Modifier.padding(bottom = 10.dp)
            )
        }

        // Quick preset & template chips row when conversation is not yet expanded
        if (!state.isExpanded && state.messages.isEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                PresetChip(
                    label = "Live Voice",
                    selected = true,
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.GraphicEq,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                            tint = ScoutCyanBright
                        )
                    },
                    onClick = onStartVoiceConversation
                )
                PresetChip(
                    label = "Check daily",
                    selected = state.presetDaily,
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                            tint = if (state.presetDaily) ScoutCyan else ScoutTextSecondary
                        )
                    },
                    onClick = onTogglePresetDaily
                )
                PresetChip(
                    label = "Confirmed only",
                    selected = state.presetConfirmedOnly,
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                            tint = if (state.presetConfirmedOnly) ScoutCyan else ScoutTextSecondary
                        )
                    },
                    onClick = onTogglePresetConfirmedOnly
                )
                PresetChip(
                    label = "Breaking news",
                    selected = false,
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Bolt,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                            tint = ScoutAmberTint
                        )
                    },
                    onClick = {
                        onApplySuggestion("Notify me when ")
                    }
                )
                PresetChip(
                    label = "Marketplace URL",
                    selected = false,
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Sell,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                            tint = ScoutCyanBright
                        )
                    },
                    onClick = {
                        onApplySuggestion("Watch marketplace URL https:// for ")
                    }
                )
            }
        }

        // Glowing Spotlight Input Pill
        val inputShape = RoundedCornerShape(28.dp)
        val isBusy = state.isSendingTurn || state.isCompilingAndSaving
        val canSubmitTurn = state.draftInput.isNotBlank() && !isBusy

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(inputShape)
                .background(ScoutInputBackground)
                .border(
                    width = 1.25.dp,
                    brush = Brush.horizontalGradient(
                        colors = listOf(
                            ScoutBorderActive,
                            ScoutCyan.copy(alpha = 0.65f),
                            ScoutBorderActive
                        )
                    ),
                    shape = inputShape
                )
                .padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                painter = painterResource(id = R.drawable.ic_brand_lighthouse),
                contentDescription = null,
                tint = Color.Unspecified,
                modifier = Modifier.size(22.dp)
            )

            Spacer(modifier = Modifier.width(10.dp))

            Box(
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 6.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                if (state.draftInput.isEmpty()) {
                    Text(
                        text = if (state.messages.isEmpty()) {
                            "What should I keep an eye on?..."
                        } else {
                            "Add details, or tap Save Watch..."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = ScoutTextMuted
                    )
                }

                BasicTextField(
                    value = state.draftInput,
                    onValueChange = onInputChanged,
                    enabled = !isBusy,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = ScoutTextPrimary),
                    cursorBrush = SolidColor(ScoutCyan),
                    maxLines = 3,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Sentences,
                        imeAction = ImeAction.Send
                    ),
                    keyboardActions = KeyboardActions(
                        onSend = { if (canSubmitTurn) onSendTurn() }
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            // Quick Save button directly inside the bar when typing a single-turn instruction
            if (state.messages.isEmpty() && state.draftInput.trim().length >= 6 && !isBusy) {
                TextButton(
                    onClick = onSaveDone,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.padding(end = 4.dp)
                ) {
                    Text(
                        text = "Save",
                        style = MaterialTheme.typography.labelLarge,
                        color = ScoutCyan
                    )
                }
            }

            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(
                        when {
                            canSubmitTurn -> ScoutCyan
                            state.draftInput.isEmpty() && !isBusy -> ScoutCyanContainer
                            else -> ScoutSurfaceElevated
                        }
                    )
                    .border(
                        width = if (state.draftInput.isEmpty() && !isBusy) 1.dp else 0.dp,
                        color = if (state.draftInput.isEmpty() && !isBusy) ScoutBorderActive else Color.Transparent,
                        shape = CircleShape
                    )
                    .clickable(enabled = canSubmitTurn || (state.draftInput.isEmpty() && !isBusy)) {
                        if (canSubmitTurn) {
                            onSendTurn()
                        } else {
                            onStartVoiceConversation()
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                if (state.isSendingTurn) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = ScoutCyan
                    )
                } else if (state.draftInput.isEmpty()) {
                    Icon(
                        imageVector = Icons.Rounded.GraphicEq,
                        contentDescription = "Start Live Voice conversation",
                        tint = ScoutCyanBright,
                        modifier = Modifier.size(20.dp)
                    )
                } else {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                        contentDescription = "Send",
                        tint = if (canSubmitTurn) ScoutOnCyan else ScoutTextMuted,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        // Bottom caption matching design_refs ("Watching N topics • Tap to view active watches")
        val footerText = if (currentSection == HomeSection.FINDINGS) {
            val noun = if (activeWatchCount == 1) "1 topic" else "$activeWatchCount topics"
            "Watching $noun • Tap to view active watches"
        } else {
            val badge = if (unreadFindingsCount > 0) "$unreadFindingsCount unread" else "Inbox"
            "Updates & Findings ($badge) • Tap to switch"
        }

        Text(
            text = footerText,
            style = MaterialTheme.typography.bodySmall,
            color = ScoutTextMuted,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .clickable { onToggleSectionFooter() }
                .padding(top = 8.dp, bottom = 2.dp)
        )
    }
}

@Composable
private fun SpotlightConversationSheet(
    state: SpotlightSessionState,
    hasSaveableContent: Boolean,
    onSaveDone: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = ScoutSurface,
        border = BorderStroke(1.dp, ScoutBorderActive)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = ScoutCyan,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "New Scout Watch",
                        style = MaterialTheme.typography.titleSmall,
                        color = ScoutTextPrimary
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        onClick = onSaveDone,
                        enabled = hasSaveableContent && !state.isCompilingAndSaving,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ScoutCyan,
                            contentColor = ScoutOnCyan
                        ),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.height(32.dp)
                    ) {
                        if (state.isCompilingAndSaving) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = ScoutOnCyan
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Compiling...", style = MaterialTheme.typography.labelLarge)
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text("Save Watch", style = MaterialTheme.typography.labelLarge)
                        }
                    }

                    Spacer(modifier = Modifier.width(4.dp))

                    IconButton(
                        onClick = onDismiss,
                        enabled = !state.isCompilingAndSaving,
                        modifier = Modifier.size(30.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Cancel",
                            tint = ScoutTextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            if (state.messages.isEmpty()) {
                Text(
                    text = "Describe what you want to monitor — a movie announcement, software release, or marketplace search URL with price/spec criteria. Tap Save Watch anytime.",
                    style = MaterialTheme.typography.bodySmall,
                    color = ScoutTextSecondary
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 210.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    state.messages.forEach { msg ->
                        val isUser = msg.role == ChatMessage.ROLE_USER
                        Box(
                            modifier = Modifier.fillMaxWidth(),
                            contentAlignment = if (isUser) Alignment.CenterEnd else Alignment.CenterStart
                        ) {
                            Surface(
                                shape = RoundedCornerShape(
                                    topStart = 14.dp,
                                    topEnd = 14.dp,
                                    bottomStart = if (isUser) 14.dp else 4.dp,
                                    bottomEnd = if (isUser) 4.dp else 14.dp
                                ),
                                color = if (isUser) ScoutCyanContainer else ScoutSurfaceSubtle,
                                border = BorderStroke(
                                    1.dp,
                                    if (isUser) ScoutBorderActive else ScoutBorder
                                )
                            ) {
                                Text(
                                    text = msg.text,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = ScoutTextPrimary,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                )
                            }
                        }
                    }

                    if (state.isSendingTurn) {
                        Text(
                            text = "Scout is reviewing your criteria...",
                            style = MaterialTheme.typography.bodySmall,
                            color = ScoutCyanBright,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }

            if (!state.errorMessage.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(8.dp))
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = ScoutCoralContainer
                ) {
                    Text(
                        text = state.errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = ScoutCoral,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun PresetChip(
    label: String,
    selected: Boolean,
    leadingIcon: @Composable () -> Unit,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        color = if (selected) ScoutCyanContainer else ScoutSurface,
        border = BorderStroke(
            width = 1.dp,
            color = if (selected) ScoutBorderActive else ScoutBorder
        )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            leadingIcon()
            Spacer(modifier = Modifier.width(5.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = if (selected) ScoutCyanBright else ScoutTextSecondary
            )
        }
    }
}

private val ScoutAmberTint = Color(0xFFFBBF24)
