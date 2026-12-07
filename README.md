# MathHandwrite · 数学手写稿生成器

把 **AI 生成的数学解答**（Markdown + LaTeX）一键排版成**以假乱真的手写作业照片**，支持拍照/相册识别题目、多种纸张与笔迹风格、批量导出到相册或直接分享。

> 适用场景：把 DeepSeek / ChatGPT / Gemini 的解题过程变成"自己手写"的作业；整理错题本；给讲义做手写风格插图。

---

## 功能

### 输入与识别（Tab 1）

- **粘贴剪贴板**：从任意 AI 对话里复制整段解答，一键填入
- **相册识图 / 拍照识图**：对题目截图或纸质作业拍照，自动识别成 LaTeX
- **填入示例**：内置一道含二次函数、求根公式、配方法与定积分的完整例题，首次启动即可预览
- **识别引擎徽标**：随时看到当前用的是「本地离线 ML Kit」还是「AI 视觉 API」，一键跳转设置
- 等宽字体编辑器，中文、Markdown、LaTeX 混排；纸张样式 Chip + 笔迹颜色圆点快速切换

### 手写预览与导出（Tab 2）

- 逐页横向翻阅，页眉显示「第 N / M 页」，双指缩放、双击复位
- 可折叠风格面板：
  - **纸张**：纯白纸 / 横线作业纸 / 数学方格纸 / 试卷答题纸 / 护眼米黄纸
  - **笔迹**：黑色中性笔 / 蓝色圆珠笔 / 蓝黑钢笔 / 2B 铅笔
  - **字体**：手写中文(马善政) / 手写英文(Caveat) / 系统衬线体 / **导入自定义 .ttf、.otf**
  - **滑块**：字号 16–36、行距 1.2–2.2、笔迹抖动 0–100%
  - **纸张纹理**开关与「随机笔迹抖动」按钮（换 seed，每次都是不同的手写感）
- 底部固定操作：**保存到相册**（全部页面）与 **分享图片**

### 识别设置（Tab 3）

- `OFFLINE_MLKIT`：完全离线、免费、速度快，适合印刷体
- `AI_VISION_API`：兼容 OpenAI 协议的视觉大模型，复杂分式 / 根号 / 积分 / 多层上下标更准
  - 预设：通义千问 VL、OpenAI、硅基流动 Qwen2.5-VL、OpenRouter、自定义
  - 可填 Base URL / API Key（密码遮罩 + 显示切换）/ Model Name
- 内置中文使用技巧（如何向 AI 要 LaTeX、如何截图识别）

### 其他

- 支持系统分享进入：其他 App 选中文字「分享 → MathHandwrite」直接排版；分享图片则直接进入识别
- Material 3，墨蓝 + 暖纸配色，完整深色模式

---

## 架构

```
app/src/main/java/com/mathhandwrite/app/
├── MainActivity.kt              # 单 Activity，3 Tab Scaffold + Snackbar，处理 ACTION_SEND
├── model/
│   ├── MathNode.kt              # 数学表达式 AST（Row/Text/Fraction/Sqrt/Script/BigOp/Matrix/Accent…）
│   └── Models.kt                # PaperStyle / InkColor / HandwritingFont / RenderConfig /
│                                # InlineRun / DocumentBlock / OcrConfig / RenderedPage
├── parser/                      # Markdown + LaTeX → List<DocumentBlock>
├── renderer/                    # 排版引擎：字体加载、抖动笔迹、纸张纹理、导出与分享
├── ocr/                         # 离线 ML Kit + OpenAI 兼容视觉 API 双引擎
└── ui/
    ├── theme/Theme.kt           # MathHandwriteTheme（Material 3，明/暗）
    ├── MainViewModel.kt         # 单一 MainUiState StateFlow + 解析/渲染/识别/导出动作
    └── screens/
        ├── ConvertScreen.kt     # Tab 1 输入与识别
        ├── PreviewScreen.kt     # Tab 2 预览与导出
        └── SettingsScreen.kt    # Tab 3 识别设置
```

**数据流**：`输入文本 → MarkdownLatexParser.parse → List<DocumentBlock> → HandwritingRenderer.render → List<RenderedPage> → PreviewScreen / HandwritingExporter`

渲染在 `Dispatchers.Default` 执行，相册写入在 `Dispatchers.IO` 执行；`RenderConfig.seed` 保证同一份文稿每次渲染结果一致。

**技术栈**：Kotlin 2.0 · Jetpack Compose (Material 3) · Coroutines/Flow · ML Kit 中文文字识别 · OkHttp · minSdk 26 / targetSdk 35

---

## 下载 APK（GitHub Actions）

本仓库配置了 `.github/workflows/android-build.yml`，push 到 `main`/`master`、发起 PR，或在 Actions 页面手动 **Run workflow** 都会自动构建。

1. 打开仓库的 **Actions** 标签页
2. 左侧选择 **Android CI**，点进最近一次成功的运行
3. 页面底部 **Artifacts** 区域下载 **`MathHandwrite-debug-apk`**
4. 解压得到 `app-debug.apk`，传到手机安装（需允许"安装未知来源应用"）

工作流会先检查 `app/src/main/assets/fonts/` 下的 `MaShanZheng-Regular.ttf` 与 `Caveat-Regular.ttf`，缺失时自动从 Google Fonts 仓库下载，然后执行 `gradle testDebugUnitTest` 与 `gradle assembleDebug`。

### 本地构建

```bash
# 需要 JDK 17 + Android SDK 35
gradle testDebugUnitTest
gradle assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk
```

---

## 识别设置指南

### 方案 A：本地离线（默认，零配置）

开箱即用。使用 ML Kit 中文文字识别，完全离线、不产生费用。对清晰的印刷体题目效果好；遇到分式、根号、积分、多重上下标时容易丢结构。

### 方案 B：AI 视觉 API（复杂公式推荐）

1. 进入「设置」→ 选择 **AI 视觉公式识别**
2. 选一个预设（推荐**硅基流动 Qwen2.5-VL**，有免费额度；或用已有的 OpenAI / 通义千问 Key）
3. 填入 **API Key**，Base URL 与 Model Name 会随预设自动填好，也可手动改
4. 点 **保存设置**（密钥只存在本机 SharedPreferences）
5. 回到「输入/识图」，用「相册识图」或「拍照识图」即可

> Base URL 需兼容 OpenAI `/chat/completions` 协议，末尾不要带斜杠。
> 预设对照：通义千问 `https://dashscope.aliyuncs.com/compatible-mode/v1` · 硅基流动 `https://api.siliconflow.cn/v1` · OpenAI `https://api.openai.com/v1` · OpenRouter `https://openrouter.ai/api/v1`

### 让 AI 输出可用的 LaTeX

提问时加上这句：

> 请用 Markdown + LaTeX 输出这道题的完整解题步骤，公式用美元符号包裹（行内单美元符、独立成行双美元符），不要用图片。

行内公式用 `$...$`，独立成行用 `$$...$$`，标题用 `#`，列表用 `-`。

---

## 权限说明

| 权限 | 用途 |
| --- | --- |
| `INTERNET` | 仅在选择 AI 视觉 API 时上传图片识别 |
| `CAMERA` | 拍照识题 |
| `READ_MEDIA_IMAGES` / `READ_EXTERNAL_STORAGE` | 从相册选图 |
| `WRITE_EXTERNAL_STORAGE`（≤ API 28） | 旧系统保存图片到相册 |

Android 10+ 通过 MediaStore 写入 `Pictures/MathHandwrite/`，无需存储权限。
