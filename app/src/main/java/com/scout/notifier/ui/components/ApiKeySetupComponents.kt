package com.scout.notifier.ui.components

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.scout.notifier.BuildConfig
import com.scout.notifier.ui.ApiKeyOnboardingState
import com.scout.notifier.ui.ScoutViewModel
import com.scout.notifier.ui.theme.ScoutAmber
import com.scout.notifier.ui.theme.ScoutAmberContainer
import com.scout.notifier.ui.theme.ScoutBorder
import com.scout.notifier.ui.theme.ScoutBorderActive
import com.scout.notifier.ui.theme.ScoutCoral
import com.scout.notifier.ui.theme.ScoutCoralContainer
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

@Composable
fun ApiKeyOnboardingDialog(
    viewModel: ScoutViewModel,
    hasApiKey: Boolean,
    onboardingState: ApiKeyOnboardingState,
    onDismiss: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .imePadding()
                .padding(start = 14.dp, end = 14.dp, top = 16.dp, bottom = 28.dp),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = ScoutSurface,
                border = BorderStroke(1.dp, ScoutBorderActive),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .verticalScroll(rememberScrollState())
                        .padding(18.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "SCOUT v${BuildConfig.VERSION_NAME} • SETUP",
                                style = MaterialTheme.typography.labelSmall,
                                color = ScoutCyan
                            )
                            Text(
                                text = "Connect Gemini API",
                                style = MaterialTheme.typography.headlineSmall,
                                color = ScoutTextPrimary
                            )
                        }
                        IconButton(
                            onClick = onDismiss,
                            enabled = !onboardingState.isVerifying,
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Close",
                                tint = ScoutTextSecondary
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    ApiKeySetupContent(
                        viewModel = viewModel,
                        hasApiKey = hasApiKey,
                        onboardingState = onboardingState,
                        defaultShowInstructions = true
                    )
                }
            }
        }
    }
}

@Composable
fun ApiKeySetupContent(
    viewModel: ScoutViewModel,
    hasApiKey: Boolean,
    onboardingState: ApiKeyOnboardingState,
    defaultShowInstructions: Boolean = true
) {
    val context = LocalContext.current

    var apiKeyDraft by rememberSaveable { mutableStateOf(viewModel.readCurrentApiKey()) }
    var showApiKey by rememberSaveable { mutableStateOf(false) }
    var showGuide by rememberSaveable { mutableStateOf(defaultShowInstructions || !hasApiKey) }

    // Keep text field synced whenever auto-import (clipboard, share, file, deep link) updates the key
    LaunchedEffect(onboardingState.keySyncVersion) {
        apiKeyDraft = viewModel.readCurrentApiKey()
    }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            viewModel.importApiKeyFromFileUri(uri)
        }
    }

    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.Security,
                    contentDescription = null,
                    tint = ScoutCyan,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Gemini API Key",
                    style = MaterialTheme.typography.titleSmall,
                    color = ScoutTextPrimary
                )
            }

            Surface(
                shape = RoundedCornerShape(10.dp),
                color = if (hasApiKey) ScoutGreenContainer else ScoutAmberContainer
            ) {
                Text(
                    text = if (hasApiKey) "ACTIVE" else "REQUIRED",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (hasApiKey) ScoutGreen else ScoutAmber,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "Stored locally on-device with AES-256 encryption. Sign in with your Google/Gmail account in Google AI Studio below and Scout will auto-import your key when you copy & switch back.",
            style = MaterialTheme.typography.bodySmall,
            color = ScoutTextSecondary
        )

        Spacer(modifier = Modifier.height(14.dp))

        // Primary Automatic Flow CTA: Open Google AI Studio (uses existing Gmail login in Chrome) + auto-capture on return
        Button(
            onClick = { viewModel.startGoogleAiStudioFlow(context) },
            enabled = !onboardingState.isVerifying,
            colors = ButtonDefaults.buttonColors(
                containerColor = ScoutCyan,
                contentColor = ScoutOnCyan
            ),
            shape = RoundedCornerShape(14.dp),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 13.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(
                imageVector = Icons.Rounded.AutoFixHigh,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "Sign in & Get Key (Google AI Studio)",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.width(6.dp))
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                contentDescription = null,
                modifier = Modifier.size(15.dp)
            )
        }

        // Live Auto-Capture / Verification Banner (with 1-tap OEM fallback button!)
        if (onboardingState.awaitingAiStudioReturn || onboardingState.isVerifying || !onboardingState.statusMessage.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(12.dp))
            val bannerBg = when {
                onboardingState.isStatusError -> ScoutCoralContainer
                onboardingState.awaitingAiStudioReturn || onboardingState.isVerifying -> ScoutCyanContainer
                else -> ScoutGreenContainer
            }
            val bannerText = when {
                onboardingState.isStatusError -> ScoutCoral
                onboardingState.awaitingAiStudioReturn || onboardingState.isVerifying -> ScoutCyanBright
                else -> ScoutGreen
            }
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = bannerBg,
                border = BorderStroke(1.dp, bannerText.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (onboardingState.isVerifying) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = ScoutCyan
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                        } else if (!onboardingState.isStatusError && !onboardingState.awaitingAiStudioReturn) {
                            Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = ScoutGreen,
                                modifier = Modifier.size(17.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                        }
                        Text(
                            text = onboardingState.statusMessage
                                ?: "Waiting for copied key from Google AI Studio...",
                            style = MaterialTheme.typography.bodySmall,
                            color = bannerText
                        )
                    }

                    if (onboardingState.awaitingAiStudioReturn && !onboardingState.isVerifying) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Button(
                            onClick = { viewModel.importApiKeyFromClipboardManual() },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = ScoutCyan,
                                contentColor = ScoutOnCyan
                            ),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ContentPaste,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "I Copied the Key — Import Now",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }

        // Quick Import Row: Clipboard & .env/.txt File
        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = { viewModel.importApiKeyFromClipboardManual() },
                enabled = !onboardingState.isVerifying,
                border = BorderStroke(1.dp, ScoutBorderActive),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Rounded.ContentPaste,
                    contentDescription = null,
                    tint = ScoutCyanBright,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Paste Clipboard",
                    style = MaterialTheme.typography.labelLarge,
                    color = ScoutCyanBright
                )
            }

            OutlinedButton(
                onClick = { filePickerLauncher.launch("*/*") },
                enabled = !onboardingState.isVerifying,
                border = BorderStroke(1.dp, ScoutBorder),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Rounded.UploadFile,
                    contentDescription = null,
                    tint = ScoutTextPrimary,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Import .env / File",
                    style = MaterialTheme.typography.labelLarge,
                    color = ScoutTextPrimary
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Step-by-Step Instructions Accordion (Expanded by default when setting up)
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = ScoutSurfaceSubtle,
            border = BorderStroke(1.dp, ScoutBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showGuide = !showGuide }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.HelpOutline,
                            contentDescription = null,
                            tint = ScoutCyan,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Step-by-Step Instructions (Auto & Manual)",
                            style = MaterialTheme.typography.labelLarge,
                            color = ScoutTextPrimary
                        )
                    }
                    Icon(
                        imageVector = if (showGuide) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = if (showGuide) "Hide guide" else "Show guide",
                        tint = ScoutTextSecondary
                    )
                }

                AnimatedVisibility(visible = showGuide) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        HorizontalDivider(color = ScoutBorder)

                        GuideStepItem(
                            badge = "AUTO",
                            title = "1. Sign in via Google AI Studio (~20 sec)",
                            body = "Tap 'Sign in & Get Key' above. Chrome opens aistudio.google.com/app/apikey using your Gmail account. Tap 'Create API key' → copy the full 'AQ....' key, then switch back to Scout — Scout automatically reads, verifies, and saves it."
                        )

                        GuideStepItem(
                            badge = "SHARE",
                            title = "2. Share Directly from Gmail or Notes",
                            body = "If you saved your 'AQ....' key in Gmail/Keep/Notes, highlight or share the text → tap 'Scout' in Android's Share menu."
                        )

                        GuideStepItem(
                            badge = "MANUAL",
                            title = "3. Manual Paste or File Import",
                            body = "Visit aistudio.google.com/app/apikey in any browser, sign in with Gmail, copy the full unmasked 'AQ....' authorization key (legacy 'AIza...' keys also work), and paste it below or import a .txt/.env file."
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Manual Entry / Inspection Field (no client-side prefix restriction)
        OutlinedTextField(
            value = apiKeyDraft,
            onValueChange = { apiKeyDraft = it },
            label = { Text("Gemini Auth / API Key (AQ.Ab8...)") },
            placeholder = { Text("Paste AQ.Ab8RN6... key here", color = ScoutTextMuted) },
            singleLine = true,
            visualTransformation = if (showApiKey) {
                VisualTransformation.None
            } else {
                PasswordVisualTransformation()
            },
            trailingIcon = {
                IconButton(onClick = { showApiKey = !showApiKey }) {
                    Icon(
                        imageVector = if (showApiKey) {
                            Icons.Rounded.VisibilityOff
                        } else {
                            Icons.Rounded.Visibility
                        },
                        contentDescription = if (showApiKey) "Hide key" else "Show key",
                        tint = ScoutTextSecondary
                    )
                }
            },
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = ScoutCyan,
                unfocusedBorderColor = ScoutBorder,
                focusedLabelColor = ScoutCyan,
                focusedTextColor = ScoutTextPrimary,
                unfocusedTextColor = ScoutTextPrimary
            ),
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (hasApiKey || apiKeyDraft.isNotBlank()) {
                TextButton(
                    enabled = !onboardingState.isVerifying,
                    onClick = {
                        apiKeyDraft = ""
                        viewModel.saveApiKey("")
                    }
                ) {
                    Text("Clear", color = ScoutTextSecondary)
                }
                Spacer(modifier = Modifier.width(8.dp))
            }

            Button(
                onClick = { viewModel.saveApiKey(apiKeyDraft) },
                enabled = apiKeyDraft.isNotBlank() && !onboardingState.isVerifying,
                colors = ButtonDefaults.buttonColors(
                    containerColor = ScoutSurfaceElevated,
                    contentColor = ScoutCyanBright
                ),
                border = BorderStroke(1.dp, ScoutBorderActive),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text("Save & Verify Key")
            }
        }
    }
}

@Composable
private fun GuideStepItem(
    badge: String,
    title: String,
    body: String
) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = ScoutCyanContainer
            ) {
                Text(
                    text = badge,
                    style = MaterialTheme.typography.labelSmall,
                    color = ScoutCyanBright,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                color = ScoutTextPrimary
            )
        }
        Text(
            text = body,
            style = MaterialTheme.typography.bodySmall,
            color = ScoutTextSecondary
        )
    }
}
