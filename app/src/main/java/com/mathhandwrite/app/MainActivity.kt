package com.mathhandwrite.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Draw
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mathhandwrite.app.ui.MainViewModel
import com.mathhandwrite.app.ui.screens.ConvertScreen
import com.mathhandwrite.app.ui.screens.PreviewScreen
import com.mathhandwrite.app.ui.screens.SettingsScreen
import com.mathhandwrite.app.ui.theme.MathHandwriteTheme

/**
 * Single-activity host: a 3-tab Material 3 scaffold over [MainViewModel].
 *
 * Also acts as a share target — other apps can send selected text or a formula
 * screenshot straight into the editor / recognizer.
 */
class MainActivity : ComponentActivity() {

    /** Bumped by [onNewIntent] so the composable re-processes a fresh share. */
    private var intentEpoch by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            // Re-read the intent on every composition so a bumped epoch (see
            // onNewIntent) is picked up by the share handler below.
            val incoming = intent
            val epoch = intentEpoch
            MathHandwriteTheme {
                MathHandwriteApp(sharedIntent = incoming, shareEpoch = epoch)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intentEpoch += 1
    }
}

private enum class MainTab(
    val label: String,
    val icon: ImageVector
) {
    CONVERT("输入/识图", Icons.Rounded.EditNote),
    PREVIEW("手写预览", Icons.Rounded.Draw),
    SETTINGS("设置", Icons.Rounded.Tune)
}

@Composable
private fun MathHandwriteApp(
    sharedIntent: Intent?,
    shareEpoch: Int
) {
    val viewModel: MainViewModel = viewModel()
    val state by viewModel.uiState.collectAsState()

    var selectedTab by rememberSaveable { mutableIntStateOf(MainTab.CONVERT.ordinal) }
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current

    // ---- Snackbar plumbing -----------------------------------------------
    LaunchedEffect(state.statusMessage) {
        val message = viewModel.consumeStatusMessage() ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message = message, duration = SnackbarDuration.Short)
    }
    LaunchedEffect(state.errorMessage) {
        val message = viewModel.consumeErrorMessage() ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message = message, duration = SnackbarDuration.Long)
    }

    // ---- Incoming share intent -------------------------------------------
    LaunchedEffect(sharedIntent, shareEpoch) {
        val intent = sharedIntent ?: return@LaunchedEffect
        if (intent.action != Intent.ACTION_SEND) return@LaunchedEffect
        val type = intent.type.orEmpty()
        when {
            type.startsWith("text/") -> {
                val text = intent.getStringExtra(Intent.EXTRA_TEXT)
                if (!text.isNullOrBlank()) {
                    viewModel.updateInputText(text)
                    viewModel.renderNow()
                    selectedTab = MainTab.PREVIEW.ordinal
                    viewModel.showMessage("已接收外部文本，正在生成手写稿")
                }
            }

            type.startsWith("image/") -> {
                val uri = getStreamUri(intent)
                if (uri != null) {
                    selectedTab = MainTab.CONVERT.ordinal
                    viewModel.recognizeImage(uri)
                    viewModel.showMessage("已接收图片，正在识别公式")
                } else {
                    viewModel.showError("收到的图片无法读取")
                }
            }
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.padding(horizontal = 16.dp)
            )
        },
        bottomBar = {
            NavigationBar(
                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                tonalElevation = 3.dp
            ) {
                MainTab.entries.forEachIndexed { index, tab ->
                    NavigationBarItem(
                        selected = selectedTab == index,
                        onClick = { selectedTab = index },
                        icon = { Icon(imageVector = tab.icon, contentDescription = tab.label) },
                        label = {
                            Text(
                                text = tab.label,
                                style = MaterialTheme.typography.labelMedium
                            )
                        },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            selectedTextColor = MaterialTheme.colorScheme.onSurface,
                            indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    )
                }
            }
        }
    ) { innerPadding ->
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            color = MaterialTheme.colorScheme.background
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                when (selectedTab) {
                    MainTab.CONVERT.ordinal -> ConvertScreen(
                        state = state,
                        onInputChange = viewModel::updateInputText,
                        onLoadSample = viewModel::loadSampleMath,
                        onClear = viewModel::clearInput,
                        onRecognizeImage = viewModel::recognizeImage,
                        onPaperStyleChange = { style ->
                            viewModel.applyStyleChangeAndRender { it.copy(paperStyle = style) }
                        },
                        onInkColorChange = { ink ->
                            viewModel.applyStyleChangeAndRender { it.copy(inkColor = ink) }
                        },
                        onRenderClick = {
                            viewModel.renderNow()
                            selectedTab = MainTab.PREVIEW.ordinal
                        },
                        onOpenSettings = { selectedTab = MainTab.SETTINGS.ordinal }
                    )

                    MainTab.PREVIEW.ordinal -> PreviewScreen(
                        state = state,
                        onRandomizeHandwriting = viewModel::randomizeHandwriting,
                        onImportFont = viewModel::importCustomFont,
                        onSaveClick = viewModel::saveToGallery,
                        onShareClick = {
                            val shareIntent = viewModel.createShareIntent()
                            if (shareIntent != null) {
                                context.startActivity(
                                    Intent.createChooser(shareIntent, "分享手写稿")
                                )
                            }
                        },
                        onPaperStyleChange = { style ->
                            viewModel.applyStyleChangeAndRender { it.copy(paperStyle = style) }
                        },
                        onInkColorChange = { ink ->
                            viewModel.applyStyleChangeAndRender { it.copy(inkColor = ink) }
                        },
                        onFontChange = { font ->
                            viewModel.applyStyleChangeAndRender { it.copy(font = font) }
                        },
                        onFontSizeChange = { size ->
                            viewModel.updateRenderConfig { it.copy(fontSizeSp = size) }
                        },
                        onLineSpacingChange = { spacing ->
                            viewModel.updateRenderConfig { it.copy(lineSpacingMultiplier = spacing) }
                        },
                        onJitterChange = { jitter ->
                            viewModel.updateRenderConfig { it.copy(jitterIntensity = jitter) }
                        },
                        onTextureToggle = { enabled ->
                            viewModel.applyStyleChangeAndRender {
                                it.copy(paperTextureEnabled = enabled)
                            }
                        },
                        onInkWarpToggle = { enabled ->
                            viewModel.applyStyleChangeAndRender {
                                it.copy(inkWarpAndBleed = enabled)
                            }
                        },
                        onPageCurlToggle = { enabled ->
                            viewModel.applyStyleChangeAndRender {
                                it.copy(pageCurl3D = enabled)
                            }
                        },
                        onPhotoFilterPresetChange = viewModel::selectPhotoFilterPreset,
                        onAutoCropToggle = viewModel::setAutoCropToContent,
                        onPerspectiveTiltChange = { tilt ->
                            viewModel.updateRenderConfig { it.copy(perspectiveTilt = tilt) }
                        },
                        onShadowLightingChange = { lighting ->
                            viewModel.updateRenderConfig { it.copy(shadowLighting = lighting) }
                        },
                        onCameraGrainChange = { grain ->
                            viewModel.updateRenderConfig { it.copy(cameraGrain = grain) }
                        },
                        onRegenerateClick = viewModel::renderNow
                    )

                    else -> SettingsScreen(
                        savedConfig = state.ocrConfig,
                        onSave = viewModel::saveOcrConfig
                    )
                }
            }
        }
    }
}

/** Extracts the shared image URI, tolerating clipData-only deliveries. */
private fun getStreamUri(intent: Intent): Uri? {
    @Suppress("DEPRECATION")
    val direct = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
    if (direct != null) return direct
    val clip = intent.clipData ?: return null
    if (clip.itemCount == 0) return null
    return clip.getItemAt(0).uri
}
