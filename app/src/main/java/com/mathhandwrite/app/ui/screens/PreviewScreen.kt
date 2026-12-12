package com.mathhandwrite.app.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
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
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.Landscape
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mathhandwrite.app.model.HandwritingFont
import com.mathhandwrite.app.model.InkColor
import com.mathhandwrite.app.model.PaperStyle
import com.mathhandwrite.app.model.PhotoFilterPreset
import com.mathhandwrite.app.model.RenderConfig
import com.mathhandwrite.app.model.RenderedPage
import com.mathhandwrite.app.ui.MainUiState
import kotlin.math.roundToInt

/**
 * Tab 2 — 手写预览与导出.
 *
 * Pager of rendered pages on top, a collapsible customization panel below, and
 * a pinned action bar for saving / sharing.
 */
@Composable
fun PreviewScreen(
    state: MainUiState,
    onRandomizeHandwriting: () -> Unit,
    onImportFont: (Uri) -> Unit,
    onSaveClick: () -> Unit,
    onShareClick: () -> Unit,
    onPaperStyleChange: (PaperStyle) -> Unit,
    onInkColorChange: (InkColor) -> Unit,
    onFontChange: (HandwritingFont) -> Unit,
    onFontSizeChange: (Float) -> Unit,
    onLineSpacingChange: (Float) -> Unit,
    onJitterChange: (Float) -> Unit,
    onTextureToggle: (Boolean) -> Unit,
    onInkWarpToggle: (Boolean) -> Unit,
    onPageCurlToggle: (Boolean) -> Unit,
    onPhotoFilterPresetChange: (PhotoFilterPreset) -> Unit,
    onAutoCropToggle: (Boolean) -> Unit,
    onPerspectiveTiltChange: (Float) -> Unit,
    onShadowLightingChange: (Float) -> Unit,
    onCameraGrainChange: (Float) -> Unit,
    onRegenerateClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    var panelExpanded by remember { mutableStateOf(false) }

    val fontPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) onImportFont(uri)
    }

    val pages = state.renderedPages
    val config = state.renderConfig

    Column(modifier = modifier.fillMaxSize()) {

        // ---------------------------------------------------------------
        // Page area
        // ---------------------------------------------------------------
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
        ) {
            when {
                state.isRendering -> {
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        CircularProgressIndicator(strokeWidth = 3.dp)
                        Spacer(Modifier.height(14.dp))
                        Text(
                            text = "正在把排版写成手写稿…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                pages.isEmpty() -> {
                    EmptyPreview(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(32.dp),
                        onRegenerateClick = onRegenerateClick
                    )
                }

                else -> PagePager(pages = pages)
            }
        }

        // ---------------------------------------------------------------
        // Customization panel + bottom action bar
        // ---------------------------------------------------------------
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.surfaceContainer,
            tonalElevation = 3.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .animateContentSize()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { panelExpanded = !panelExpanded }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Tune,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "手写风格调节",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "${config.paperStyle.displayName} · ${config.inkColor.displayName} · " +
                                currentFontLabel(config, state),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Icon(
                        imageVector = if (panelExpanded) {
                            Icons.Rounded.ExpandMore
                        } else {
                            Icons.Rounded.ExpandLess
                        },
                        contentDescription = if (panelExpanded) "收起" else "展开",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                AnimatedVisibility(visible = panelExpanded) {
                    StylePanel(
                        config = config,
                        customFontLabel = state.customFontLabel,
                        onPaperStyleChange = onPaperStyleChange,
                        onInkColorChange = onInkColorChange,
                        onFontChange = onFontChange,
                        onImportFontClick = { fontPicker.launch("*/*") },
                        onFontSizeChange = onFontSizeChange,
                        onLineSpacingChange = onLineSpacingChange,
                        onJitterChange = onJitterChange,
                        onTextureToggle = onTextureToggle,
                        onInkWarpToggle = onInkWarpToggle,
                        onPageCurlToggle = onPageCurlToggle,
                        onPhotoFilterPresetChange = onPhotoFilterPresetChange,
                        onAutoCropToggle = onAutoCropToggle,
                        onPerspectiveTiltChange = onPerspectiveTiltChange,
                        onShadowLightingChange = onShadowLightingChange,
                        onCameraGrainChange = onCameraGrainChange,
                        onRandomizeHandwriting = onRandomizeHandwriting,
                        onRegenerateClick = onRegenerateClick
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = onSaveClick,
                        enabled = pages.isNotEmpty(),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        )
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.FileDownload,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("保存到相册", style = MaterialTheme.typography.labelLarge)
                    }

                    FilledTonalButton(
                        onClick = onShareClick,
                        enabled = pages.isNotEmpty(),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Share,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("分享图片", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Page display
// ---------------------------------------------------------------------------

@Composable
private fun PagePager(pages: List<RenderedPage>) {
    val pagerState = rememberPagerState(pageCount = { pages.size })

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "第 ${pagerState.currentPage + 1} / ${pages.size} 页",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = "双指缩放 · 双击复位",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
            pageSpacing = 12.dp
        ) { index ->
            ZoomablePage(
                page = pages[index],
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

@Composable
private fun ZoomablePage(
    page: RenderedPage,
    modifier: Modifier = Modifier
) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offsetX by remember { mutableFloatStateOf(0f) }
    var offsetY by remember { mutableFloatStateOf(0f) }
    val animatedScale by animateFloatAsState(targetValue = scale, label = "pageScale")

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .pointerInput(page.pageIndex) {
                detectTransformGestures { _, pan, zoom, _ ->
                    scale = (scale * zoom).coerceIn(1f, 4f)
                    if (scale > 1.02f) {
                        offsetX += pan.x
                        offsetY += pan.y
                    } else {
                        offsetX = 0f
                        offsetY = 0f
                    }
                }
            }
            .pointerInput(page.pageIndex) {
                detectTapGestures(
                    onDoubleTap = {
                        scale = 1f
                        offsetX = 0f
                        offsetY = 0f
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        Image(
            bitmap = page.bitmap.asImageBitmap(),
            contentDescription = "手写稿第 ${page.pageIndex + 1} 页",
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer {
                    scaleX = animatedScale
                    scaleY = animatedScale
                    translationX = offsetX
                    translationY = offsetY
                },
            contentScale = ContentScale.Fit
        )
    }
}

@Composable
private fun EmptyPreview(
    modifier: Modifier = Modifier,
    onRegenerateClick: () -> Unit
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.size(96.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Rounded.Landscape,
                    contentDescription = null,
                    modifier = Modifier.size(40.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        Text(
            text = "还没有生成手写稿",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "回到「输入 / 识图」页粘贴题目或识别照片，点一下「生成手写图片」即可",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(16.dp))
        OutlinedButton(onClick = onRegenerateClick) {
            Icon(
                imageVector = Icons.Rounded.Refresh,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text("重新生成")
        }
    }
}

// ---------------------------------------------------------------------------
// Customization panel body
// ---------------------------------------------------------------------------

@Composable
private fun StylePanel(
    config: RenderConfig,
    customFontLabel: String?,
    onPaperStyleChange: (PaperStyle) -> Unit,
    onInkColorChange: (InkColor) -> Unit,
    onFontChange: (HandwritingFont) -> Unit,
    onImportFontClick: () -> Unit,
    onFontSizeChange: (Float) -> Unit,
    onLineSpacingChange: (Float) -> Unit,
    onJitterChange: (Float) -> Unit,
    onTextureToggle: (Boolean) -> Unit,
    onInkWarpToggle: (Boolean) -> Unit,
    onPageCurlToggle: (Boolean) -> Unit,
    onPhotoFilterPresetChange: (PhotoFilterPreset) -> Unit,
    onAutoCropToggle: (Boolean) -> Unit,
    onPerspectiveTiltChange: (Float) -> Unit,
    onShadowLightingChange: (Float) -> Unit,
    onCameraGrainChange: (Float) -> Unit,
    onRandomizeHandwriting: () -> Unit,
    onRegenerateClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 420.dp)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SectionLabel(text = "纸张样式")
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            PaperStyle.entries.forEach { style ->
                FilterChip(
                    selected = style == config.paperStyle,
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

        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel(text = "笔迹颜色", modifier = Modifier.weight(1f))
            Text(
                text = config.inkColor.displayName,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            InkColor.entries.forEach { ink ->
                InkDot(
                    ink = ink,
                    selected = ink == config.inkColor,
                    onClick = { onInkColorChange(ink) },
                    size = 32.dp
                )
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel(text = "手写字体", modifier = Modifier.weight(1f))
            TextButton(onClick = onImportFontClick) {
                Icon(
                    imageVector = Icons.Rounded.TextFields,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text("导入自定义字体", style = MaterialTheme.typography.labelMedium)
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            HandwritingFont.entries.forEach { font ->
                val label = if (font == HandwritingFont.CUSTOM && !customFontLabel.isNullOrBlank()) {
                    "自定义：${customFontLabel.take(12)}"
                } else {
                    font.displayName
                }
                FilterChip(
                    selected = font == config.font,
                    onClick = { onFontChange(font) },
                    label = { Text(label, style = MaterialTheme.typography.labelMedium) },
                    shape = RoundedCornerShape(10.dp),
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primary,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimary
                    )
                )
            }
        }

        Text(
            text = "内置学生作业体/龙藏行书/清松硬笔 3 款真实中文手写体，英文与自定义字体自动补全中文手写字形",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        SliderRow(
            label = "字号",
            valueLabel = "${config.fontSizeSp.roundToInt()} sp",
            value = config.fontSizeSp,
            valueRange = 16f..36f,
            onValueChange = onFontSizeChange,
            onValueChangeFinished = onRegenerateClick
        )
        SliderRow(
            label = "行距",
            valueLabel = String.format("%.2f x", config.lineSpacingMultiplier),
            value = config.lineSpacingMultiplier,
            valueRange = 1.2f..2.2f,
            onValueChange = onLineSpacingChange,
            onValueChangeFinished = onRegenerateClick
        )
        SliderRow(
            label = "笔迹抖动",
            valueLabel = "${(config.jitterIntensity * 100).roundToInt()}%",
            value = config.jitterIntensity,
            valueRange = 0f..1f,
            onValueChange = onJitterChange,
            onValueChangeFinished = onRegenerateClick
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "纸张纹理",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "添加纤维与轻微阴影，更接近真实纸面",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = config.paperTextureEnabled,
                onCheckedChange = onTextureToggle
            )
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        PhotoRealismPanel(
            config = config,
            onPhotoFilterPresetChange = onPhotoFilterPresetChange,
            onAutoCropToggle = onAutoCropToggle,
            onInkWarpToggle = onInkWarpToggle,
            onPageCurlToggle = onPageCurlToggle,
            onPerspectiveTiltChange = onPerspectiveTiltChange,
            onShadowLightingChange = onShadowLightingChange,
            onCameraGrainChange = onCameraGrainChange,
            onRegenerateClick = onRegenerateClick
        )

        OutlinedButton(
            onClick = onRandomizeHandwriting,
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp),
            shape = RoundedCornerShape(12.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.AutoFixHigh,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text("随机笔迹抖动", style = MaterialTheme.typography.labelLarge)
        }

        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurface,
        fontWeight = FontWeight.SemiBold
    )
}

// ---------------------------------------------------------------------------
// Real-photo filter + page cropping
// ---------------------------------------------------------------------------

/**
 * "真实拍照滤镜与页面裁剪" group.
 *
 * Lives inside the style panel so a user can go from a clean electronic sheet
 * to a convincing phone photo of that sheet in two taps: pick a preset chip,
 * then nudge the three realism sliders. The sliders stay reachable even when
 * [PhotoFilterPreset.NONE] is selected (via the "微调细节" expander) so the
 * controls never feel like they vanished.
 */
@Composable
private fun PhotoRealismPanel(
    config: RenderConfig,
    onPhotoFilterPresetChange: (PhotoFilterPreset) -> Unit,
    onAutoCropToggle: (Boolean) -> Unit,
    onInkWarpToggle: (Boolean) -> Unit,
    onPageCurlToggle: (Boolean) -> Unit,
    onPerspectiveTiltChange: (Float) -> Unit,
    onShadowLightingChange: (Float) -> Unit,
    onCameraGrainChange: (Float) -> Unit,
    onRegenerateClick: () -> Unit
) {
    var manualExpand by remember { mutableStateOf(false) }
    val isCleanSheet = config.photoFilterPreset == PhotoFilterPreset.NONE
    val detailsVisible = !isCleanSheet || manualExpand

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Rounded.PhotoCamera,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.width(6.dp))
            SectionLabel(text = "真实拍照滤镜与页面裁剪", modifier = Modifier.weight(1f))
            if (isCleanSheet) {
                TextButton(onClick = { manualExpand = !manualExpand }) {
                    Text(
                        text = if (manualExpand) "收起细节" else "微调细节",
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            PhotoFilterPreset.entries.forEach { preset ->
                FilterChip(
                    selected = preset == config.photoFilterPreset,
                    onClick = { onPhotoFilterPresetChange(preset) },
                    label = {
                        Text(preset.displayName, style = MaterialTheme.typography.labelMedium)
                    },
                    shape = RoundedCornerShape(10.dp),
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primary,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimary
                    )
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "自动裁剪空白底部",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "裁掉最后一段内容下方的空白，成片更像拍了一张纸",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = config.autoCropToContent,
                onCheckedChange = onAutoCropToggle
            )
        }

        // ---- 超拟真物理引擎开关（v1.5.0）---------------------------------
        ToggleSettingRow(
            title = "弹性笔迹防克隆与纸背透字",
            subtitle = "每个重复字形微形变 + 墨水正片叠底渗纸 + 纸背微透字",
            checked = config.inkWarpAndBleed,
            onCheckedChange = onInkWarpToggle
        )

        ToggleSettingRow(
            title = "3D 书页微拱与镜头景深",
            subtitle = "实拍模式模拟纸张曲面拱起、边角微翘与手机镜头景深",
            checked = config.pageCurl3D,
            onCheckedChange = onPageCurlToggle
        )

        AnimatedVisibility(visible = detailsVisible) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                SliderRow(
                    label = "透视倾斜角度",
                    valueLabel = formatSignedPercent(config.perspectiveTilt),
                    value = config.perspectiveTilt,
                    valueRange = -1f..1f,
                    onValueChange = onPerspectiveTiltChange,
                    onValueChangeFinished = onRegenerateClick
                )
                SliderRow(
                    label = "桌面光影强度",
                    valueLabel = formatPercent(config.shadowLighting),
                    value = config.shadowLighting,
                    valueRange = 0f..1f,
                    onValueChange = onShadowLightingChange,
                    onValueChangeFinished = onRegenerateClick
                )
                SliderRow(
                    label = "相机噪点与折痕",
                    valueLabel = formatPercent(config.cameraGrain),
                    value = config.cameraGrain,
                    valueRange = 0f..1f,
                    onValueChange = onCameraGrainChange,
                    onValueChangeFinished = onRegenerateClick
                )
            }
        }
    }
}

/**
 * One label + subtitle + [Switch] row used by the photo-realism toggles.
 *
 * Keeps every switch in the panel visually identical: title on
 * `labelLarge`/`onSurface`, hint in `labelSmall`/`onSurfaceVariant`, switch
 * pinned right.
 */
@Composable
private fun ToggleSettingRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    modifier: Modifier = Modifier,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange
        )
    }
}

/** `0.35f` → `+35%`, `-0.25f` → `-25%`, `0f` → `0%`. */
private fun formatSignedPercent(value: Float): String {
    val percent = (value * 100).roundToInt()
    return when {
        percent > 0 -> "+$percent%"
        else -> "$percent%"
    }
}

/** `0.55f` → `55%`. */
private fun formatPercent(value: Float): String = "${(value * 100).roundToInt()}%"

@Composable
private fun SliderRow(
    label: String,
    valueLabel: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: (() -> Unit)? = null
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = valueLabel,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            valueRange = valueRange,
            colors = SliderDefaults.colors(
                thumbColor = MaterialTheme.colorScheme.primary,
                activeTrackColor = MaterialTheme.colorScheme.primary,
                inactiveTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest
            )
        )
    }
}

private fun currentFontLabel(config: RenderConfig, state: MainUiState): String =
    if (config.font == HandwritingFont.CUSTOM && !state.customFontLabel.isNullOrBlank()) {
        state.customFontLabel
    } else {
        config.font.displayName
    }
