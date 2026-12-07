package com.mathhandwrite.app.ui.screens

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Calculate
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.mathhandwrite.app.model.InkColor
import com.mathhandwrite.app.model.PaperStyle
import com.mathhandwrite.app.ui.MainUiState
import java.io.File

/**
 * Tab 1 — 输入与识别.
 *
 * Everything needed to get text into the app: clipboard, gallery, camera, the
 * bundled sample, plus the paper/ink quick strip and the primary render button
 * that jumps straight to the preview tab.
 */
@Composable
fun ConvertScreen(
    state: MainUiState,
    onInputChange: (String) -> Unit,
    onLoadSample: () -> Unit,
    onClear: () -> Unit,
    onRecognizeImage: (Uri) -> Unit,
    onPaperStyleChange: (PaperStyle) -> Unit,
    onInkColorChange: (InkColor) -> Unit,
    onRenderClick: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var pendingCameraUri by remember { mutableStateOf<Uri?>(null) }

    val galleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) onRecognizeImage(uri)
    }

    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { success: Boolean ->
        val uri = pendingCameraUri
        if (success && uri != null) onRecognizeImage(uri)
        pendingCameraUri = null
    }

    // The manifest declares CAMERA, so ACTION_IMAGE_CAPTURE requires the
    // runtime grant before the system camera can write into our FileProvider URI.
    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted: Boolean ->
        if (granted) {
            val uri = createCameraTempUri(context)
            if (uri != null) {
                pendingCameraUri = uri
                cameraLauncher.launch(uri)
            }
        }
    }

    fun launchCamera() {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            val uri = createCameraTempUri(context)
            if (uri != null) {
                pendingCameraUri = uri
                cameraLauncher.launch(uri)
            }
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    val busy = state.isRendering || state.isRecognizing

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Spacer(Modifier.height(4.dp))

        // -------- Header -------------------------------------------------
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "数学手写生成器",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    text = "粘贴 AI 解答 · 拍照识题 · 一键换成手写稿",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.width(12.dp))
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.size(44.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.Calculate,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }
        }

        // -------- OCR engine badge --------------------------------------
        OcrEngineBadge(
            isAiActive = state.isAiOcrActive,
            onOpenSettings = onOpenSettings
        )

        // -------- Quick actions -----------------------------------------
        QuickActionBar(
            busy = busy,
            onPaste = {
                val clip = clipboard.getText()?.text?.trim().orEmpty()
                if (clip.isNotEmpty()) {
                    val merged = when {
                        state.inputText.isBlank() -> clip
                        state.inputText.trimEnd().endsWith(clip) -> state.inputText
                        else -> state.inputText.trimEnd() + "\n\n" + clip
                    }
                    onInputChange(merged)
                }
            },
            onPickGallery = { galleryLauncher.launch("image/*") },
            onTakePhoto = { launchCamera() },
            onLoadSample = onLoadSample,
            onClear = onClear
        )

        // -------- Editor -------------------------------------------------
        OutlinedTextField(
            value = state.inputText,
            onValueChange = onInputChange,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 240.dp, max = 420.dp),
            label = { Text("题目 / AI 解答内容") },
            placeholder = {
                Text("在此粘贴 Markdown + LaTeX 数学内容，例如：\nx=\\dfrac{-b\\pm\\sqrt{b^{2}-4ac}}{2a}")
            },
            textStyle = MaterialTheme.typography.bodyMedium.copy(
                fontFamily = FontFamily.Monospace,
                fontSize = 14.sp,
                lineHeight = 21.sp
            ),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Default),
            shape = RoundedCornerShape(16.dp),
            supportingText = {
                Text(
                    text = "支持 Markdown 标题 / 列表 + LaTeX 公式（行内用 \$ 包裹，独立成行用双 \$）",
                    style = MaterialTheme.typography.labelSmall
                )
            }
        )

        // -------- Style quick strip --------------------------------------
        StyleQuickStrip(
            selectedPaper = state.renderConfig.paperStyle,
            selectedInk = state.renderConfig.inkColor,
            onPaperStyleChange = onPaperStyleChange,
            onInkColorChange = onInkColorChange
        )

        // -------- Primary action -----------------------------------------
        Button(
            onClick = onRenderClick,
            enabled = !busy,
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp),
            shape = RoundedCornerShape(16.dp),
            contentPadding = PaddingValues(horizontal = 20.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary
            )
        ) {
            if (state.isRendering) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary
                )
                Spacer(Modifier.width(12.dp))
                Text("正在生成手写稿…", fontWeight = FontWeight.SemiBold)
            } else {
                Icon(
                    imageVector = Icons.Rounded.AutoFixHigh,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "生成手写图片",
                    style = MaterialTheme.typography.titleMedium
                )
            }
        }

        if (state.isRecognizing) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                LinearProgressIndicator(modifier = Modifier.weight(1f))
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "识别中…",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Spacer(Modifier.height(16.dp))
    }
}

// ---------------------------------------------------------------------------
// Pieces
// ---------------------------------------------------------------------------

@Composable
private fun OcrEngineBadge(
    isAiActive: Boolean,
    onOpenSettings: () -> Unit
) {
    val container = if (isAiActive) {
        MaterialTheme.colorScheme.secondaryContainer
    } else {
        MaterialTheme.colorScheme.tertiaryContainer
    }
    val onContainer = if (isAiActive) {
        MaterialTheme.colorScheme.onSecondaryContainer
    } else {
        MaterialTheme.colorScheme.onTertiaryContainer
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = container)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (isAiActive) Icons.Rounded.AutoAwesome else Icons.Rounded.CloudOff,
                contentDescription = null,
                tint = onContainer,
                modifier = Modifier.size(20.dp)
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = if (isAiActive) {
                        "当前识别引擎：AI 视觉 API"
                    } else {
                        "当前识别引擎：本地离线 ML Kit"
                    },
                    style = MaterialTheme.typography.labelLarge,
                    color = onContainer
                )
                Text(
                    text = if (isAiActive) {
                        "适合复杂公式与多行推导，输出直接是 LaTeX"
                    } else {
                        "免费、离线、速度快；复杂分式 / 积分建议切换 AI 视觉"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = onContainer.copy(alpha = 0.78f)
                )
            }
            Spacer(Modifier.width(8.dp))
            TextButton(onClick = onOpenSettings) {
                Text(
                    text = if (isAiActive) "调整" else "提升精度",
                    style = MaterialTheme.typography.labelMedium,
                    color = onContainer
                )
                Spacer(Modifier.width(2.dp))
                Icon(
                    imageVector = Icons.Rounded.Settings,
                    contentDescription = "识别设置",
                    modifier = Modifier.size(16.dp),
                    tint = onContainer
                )
            }
        }
    }
}

@Composable
private fun QuickActionBar(
    busy: Boolean,
    onPaste: () -> Unit,
    onPickGallery: () -> Unit,
    onTakePhoto: () -> Unit,
    onLoadSample: () -> Unit,
    onClear: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        QuickChip(
            label = "粘贴剪贴板",
            icon = Icons.Rounded.ContentPaste,
            enabled = !busy,
            onClick = onPaste
        )
        QuickChip(
            label = "相册识图",
            icon = Icons.Rounded.PhotoLibrary,
            enabled = !busy,
            onClick = onPickGallery
        )
        QuickChip(
            label = "拍照识图",
            icon = Icons.Rounded.PhotoCamera,
            enabled = !busy,
            onClick = onTakePhoto
        )
        QuickChip(
            label = "填入示例",
            icon = Icons.Rounded.Insights,
            enabled = !busy,
            onClick = onLoadSample
        )
        QuickChip(
            label = "清空",
            icon = Icons.Rounded.DeleteSweep,
            enabled = !busy,
            onClick = onClear
        )
    }
}

@Composable
private fun QuickChip(
    label: String,
    icon: ImageVector,
    enabled: Boolean,
    onClick: () -> Unit
) {
    AssistChip(
        onClick = onClick,
        enabled = enabled,
        label = { Text(label, style = MaterialTheme.typography.labelMedium) },
        leadingIcon = {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
        },
        shape = RoundedCornerShape(12.dp),
        colors = AssistChipDefaults.assistChipColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            labelColor = MaterialTheme.colorScheme.onSurface,
            leadingIconContentColor = MaterialTheme.colorScheme.primary,
            disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.5f)
        ),
        border = AssistChipDefaults.assistChipBorder(
            enabled = enabled,
            borderColor = MaterialTheme.colorScheme.outlineVariant
        )
    )
}

@Composable
private fun StyleQuickStrip(
    selectedPaper: PaperStyle,
    selectedInk: InkColor,
    onPaperStyleChange: (PaperStyle) -> Unit,
    onInkColorChange: (InkColor) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.EditNote,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "纸张样式",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                PaperStyle.entries.forEach { style ->
                    FilterChip(
                        selected = style == selectedPaper,
                        onClick = { onPaperStyleChange(style) },
                        label = {
                            Text(style.displayName, style = MaterialTheme.typography.labelMedium)
                        },
                        shape = RoundedCornerShape(10.dp),
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primary,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimary
                        )
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.AutoFixHigh,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "笔迹颜色",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = selectedInk.displayName,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                InkColor.entries.forEach { ink ->
                    InkDot(
                        ink = ink,
                        selected = ink == selectedInk,
                        onClick = { onInkColorChange(ink) }
                    )
                }
            }
        }
    }
}

/** Reusable ink swatch used by both the quick strip and the preview panel. */
@Composable
fun InkDot(
    ink: InkColor,
    selected: Boolean,
    onClick: () -> Unit,
    size: Dp = 34.dp
) {
    Box(
        modifier = Modifier
            .size(size)
            .background(color = Color(ink.argb), shape = CircleShape)
            .border(
                width = if (selected) 3.dp else 1.dp,
                color = if (selected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.outlineVariant
                },
                shape = CircleShape
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        if (selected) {
            Box(
                modifier = Modifier
                    .size(size / 3)
                    .background(color = Color.White.copy(alpha = 0.9f), shape = CircleShape)
            )
        }
    }
}

/**
 * Creates an empty JPEG inside `cacheDir/camera/` and hands back the FileProvider
 * URI the system camera app is allowed to write into.
 */
private fun createCameraTempUri(context: Context): Uri? = runCatching {
    val cameraDir = File(context.cacheDir, "camera").apply { if (!exists()) mkdirs() }
    val photo = File.createTempFile("capture_", ".jpg", cameraDir)
    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", photo)
}.getOrNull()
