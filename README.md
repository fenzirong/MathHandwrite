# MathHandwrite · 数学手写稿生成器

把 **AI 生成的数学解答**（Markdown + LaTeX）一键排版成**以假乱真的手写作业照片**，支持拍照/相册识别题目、多种纸张与笔迹风格、**真实拍照滤镜（透视倾斜 / 桌面光影 / 相机噪点）**、自动裁白，批量导出到相册或直接分享。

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
  - **字体**：学生手写作业体（推荐）/ 龙藏连笔行书 / 清松工整硬笔 / 英文手写 Caveat / **导入自定义 .ttf、.otf**，英文与自定义字体自动补全中文手写字形
  - **滑块**：字号 16–36、行距 1.2–2.2、笔迹抖动 0–100%
  - **纸张纹理**开关与「随机笔迹抖动」按钮（换 seed，每次都是不同的手写感）
- 底部固定操作：**保存到相册**（全部页面）与 **分享图片**

### 手写字体与中文自动补全（v1.5.1 换血）

v1.5.1 把原来"圆体/网感手写"的选型整个换掉：现在是 **3 款真实学生作业手写体**，外加**中文手写字形自动补全**。

| 风格 Chip | 字体文件（`app/src/main/assets/fonts/`） | 笔迹特点 | 中文覆盖 |
| --- | --- | --- | --- |
| 学生手写作业体（推荐） | `StudentHand-Regular.ttf` | 中学生作业本上的中性笔字：字面偏小、笔画均匀、行内基线轻微起伏，最像真抄的 | 原生全量 |
| 龙藏连笔行书 | `LongCang-Regular.ttf` | 连笔行书，笔势连贯、收笔有牵丝，适合写长段解答 | 原生全量 |
| 清松工整硬笔 | `JasonHandwriting-Regular.ttf` | 稿纸原子笔手写，工整规范，最像随手抄下来的作业 | 原生全量 |
| 英文手写+中文手写 | `Caveat-Regular.ttf` | 英文/数字取 Caveat，中文自动换成学生手写字形 | 自动补全 |
| 自定义字体 | 用户导入 `.ttf` / `.otf` | 用自己（或网上找的）手写字体 | 自动补全 |

- **中文自动补全（CJK 双字体回退）**：`HandwritingFont` 的每个成员都带 `cjkFallbackAsset`，且统一指向 `StudentHand-Regular.ttf`，Caveat 和自定义字体遇到缺字时自动回落到学生手写字形 —— 不会再出现"英文手写体 + 系统黑体中文"的违和混排
- **手写物理升级**：基线正弦漂移 + 左边距呼吸偏移 + 逐字旋转/位移抖动 + 笔压不透明度起伏，同一份文稿每次渲染都带一点自然误差；`RenderConfig.seed` 固定时结果依旧完全可复现
- 自定义字体导入后点一次「生成手写图片」即可看到效果，缺字自动走补全路径
- 字体选择器是横向可滚动的 Chip 行，Chip 文案直接来自 `HandwritingFont.displayName`，新增枚举成员不需要改 UI

### 真实拍照滤镜与页面裁剪（Tab 2 → 风格面板）

电子稿"太干净"是最大的破绽。这里把渲染好的页面继续处理成**手机拍下来的照片**：

| 预设 | 效果 | 默认倾斜 | 桌面光影 | 相机噪点 |
| --- | --- | --- | --- | --- |
| 纯净电子稿 | 不做任何拍照化处理 | 0% | 0% | 0% |
| 课桌实拍 | 俯拍桌面，轻微歪斜 + 强侧光 + 明显传感器噪点 | +35% | 55% | 35% |
| 自然光实拍 | 靠窗手持，反向轻微倾斜 + 柔和光 + 轻噪点 | −25% | 40% | 25% |
| 扫描增强 | 平板扫描仪质感，完全摆正 + 极弱光影 + 近乎无噪点 | 0% | 20% | 10% |
| 台灯夜读实拍 ✨ | 暖黄台灯近距离照明，强明暗对比 + 轻微高光溢出 + 更明显噪点 | +15% | 70% | 45% |

> v1.4.0 起，渲染端还叠加笔记本脊阴影、纸浆纤维、墨洇微光晕、字形长宽独立抖动、手腕位移书写簇、圆柱面翻页光与手机俯拍阴影 —— 详见文末更新日志。

- **透视倾斜角度**（−100% … +100%）：模拟相机没有完全摆正时纸面产生的梯形畸变，正负号控制倾斜方向
- **桌面光影强度**（0–100%）：叠加桌面侧向明暗渐变与纸张投影，让画面有"厚度"
- **相机噪点与折痕**（0–100%）：ISO 噪点 + 折痕高光，压掉矢量渲染的塑料感
- **自动裁剪空白底部**：仅保留到最后一个有内容的段落，成片更像"拍了一张纸"而不是"导出了一张长图"
- **弹性笔迹防克隆与纸背透字**（v1.5.0）：每个重复字形微形变 + 墨水正片叠底渗纸 + 纸背微透字
- **3D 书页微拱与镜头景深**（v1.5.0）：实拍模式模拟纸张曲面拱起、边角微翘与手机镜头景深
- 选择「纯净电子稿」时滑块默认收起，点「微调细节」仍可单独调参；任意滑块松手即自动重新渲染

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

## 更新日志

### v1.5.1 · 修复纸背景被吃掉 + 换成真实学生作业手写体

一个 bug 修复版，顺手把"看着还行但一眼假"的字体换成真正的中学生作业手写体。

#### 🩹 修复：`PorterDuff.Mode.MULTIPLY` 把纸张背景乘成透明

| 项 | 说明 |
| --- | --- |
| 🐛 现象 | 开启「弹性笔迹防克隆与纸背透字」后导出，纸面纹理、纸底色乃至横线格几乎全没了，只剩一层字浮在透明/纯黑底上 |
| 🔍 原因 | v1.5.0 用 Android 的 `PorterDuff.Mode.MULTIPLY` 把独立墨层合成到纸面。PorterDuff 的乘算按 alpha 直接相乘：墨层里没有墨的地方 alpha = 0，乘完把纸面像素一起清成透明，背景整层被吃掉 |
| ✅ 修复 | **API 29+** 改用 W3C 标准的 `BlendMode.MULTIPLY`（只混合颜色、保留目标 alpha，墨仍真实吸进纸里）；**API 26–28** 没有该枚举，退回 `SRC_OVER` 直接叠加 —— 牺牲一点"墨吃进纸纤维"的观感，换取背景不再被擦掉 |
| 🔒 回归守卫 | 新增 `InkRealismGuardTest`：源码里一旦再出现这个 PorterDuff 模式（或删掉的旧字体、丢掉的 CJK 回退），`gradle testDebugUnitTest` 直接失败 |

#### ✍️ 字体：圆体/网感手写 → 真实学生作业手写

| 变更 | 说明 |
| --- | --- |
| ➕ 新增 | `StudentHand-Regular.ttf`（**新默认**，学生手写作业体）、`LongCang-Regular.ttf`（龙藏连笔行书） |
| ➖ 移除 | `Yozai-Regular.ttf`、`XiaolaiSC-Regular.ttf` —— 圆润、笔画粗细均匀，写出来更像"手写体字体"而不是作业 |
| ♻️ 重构 | `HandwritingFont` 变为 `STUDENT_HAND` / `LONG_CANG` / `PEN_JASON` / `ENGLISH_CAVEAT` / `CUSTOM`，每项 `cjkFallbackAsset` 统一指向 `StudentHand-Regular.ttf` |
| 🌏 保留 | Caveat 与自定义字体缺中文时仍自动回落到学生手写字形，不会掉回系统黑体 |
| ✍️ 升级 | 默认笔迹抖动 `jitterIntensity` 从 `0.65` 提到 `0.72`，字距更紧、笔杆倾斜更明显 —— 行内基线更贴作业本，不再"每个字都站得笔直" |
| 🖥️ 变更 | 两条流水线的 `Verify handwriting fonts` 改为校验 `StudentHand` / `LongCang` / `JasonHandwriting` / `Caveat` 四个随包文件，旧的 Yozai / Xiaolai 引用全部清掉 |
| 🧩 变更 | `PreviewScreen` 字体 Chip 下方的说明文案同步为「内置学生作业体/龙藏行书/清松硬笔 3 款真实中文手写体」 |

### v1.5.0 · 超拟真物理引擎

这一版不再只是"贴滤镜"，而是把**墨、纸、光**当成三件独立的物理对象来算：字是写进纸纤维里的，纸是一张有厚度、有曲面的真纸，光是穿过手机镜头才落到传感器上的。两个新增开关都在 Tab 2 → 风格面板 →「真实拍照滤镜与页面裁剪」里，可以各自单独关掉。

#### 🖋️ 独立墨层 + `28×40` 弹性网格字形微形变（防克隆）

| 项 | 实现 |
| --- | --- |
| 🗂️ 墨层分离 | 文字不再直接画在纸面上，而是先渲到一张**独立的透明墨层**，再与纸面合成。墨的透明度、渗纸、纸背透字因此能跟纸张纹理各自独立地算 |
| 🕸️ `28×40` 弹性网格 | 每个字形切成 **28×40** 顶点网格，用 `Canvas.drawBitmapMesh` 施加低频弹性形变：字形内部按正弦场轻微鼓胀/收束，笔画中段与收笔处的位移不同 |
| 🚫 防克隆 | 输入里连续出现「的的的」「解解解」这类重复字时，旧版本会渲出三个完全相同、一眼就是电脑排的字形。v1.5.0 每个实例的形变相位由 `RenderConfig.seed` + 字序号独立推导 —— **没有任何两个重复字符长得一样**，而同一份文稿重渲结果依旧完全可复现 |

#### 🧻 `PorterDuff.Mode.MULTIPLY` 物理吸墨 + 纸牙微跳 + 70gsm 纸背透字

> ⚠️ v1.5.1 修正：这一节里的 `PorterDuff.Mode.MULTIPLY` 会把纸背景乘成透明，已改为 API 29+ 的 `BlendMode.MULTIPLY` + API 26–28 的 `SRC_OVER`。下面的物理吸墨思路保留，混色实现以下一节为准。

| 项 | 实现 |
| --- | --- |
| 🫧 正片叠底吸墨 | 墨层以 `PorterDuff.Mode.MULTIPLY` 合成到纸面：墨色被纸张底色真实调制，米黄纸上写黑笔不会出现"死黑字压在纸上"的贴图感，而是墨被纸吸收后自然压暗 |
| 🦷 纸牙微跳（paper tooth） | 纸面凹凸不平，笔尖在凸起处落墨实、凹陷处落墨虚。按纸纹高度图对墨层做**微米级的透明度跳变与断续**，笔画边缘出现真实的细碎断点，而不是矢量渲染那种一根连续的实心线 |
| 📄 70gsm 纸背透字 | 作业本常用 70gsm 纸，墨水会渗到背面。在纸背一侧叠加一份**左右上下镜像、大幅衰减并模糊**的墨迹残影（ghost bleed-through），翻页光打上来时能隐约看到背面写过字的痕迹 |
| 🔁 开关 | 「弹性笔迹防克隆与纸背透字」一行控制整组效果，关掉即回到 v1.4.0 的干净墨层 |

#### 📐 `24×32` 3D 圆柱曲面书页 + 边角微翘 + f/1.8 镜头景深 + CMOS 色噪

| 项 | 实现 |
| --- | --- |
| 📓 `24×32` 曲面网格 | 整页按 **24×32** 顶点网格映射到一段圆柱面上，模拟书本摊开后纸张自然鼓起：中间离镜头近，靠近装订侧与外侧逐渐后退，文字行随曲率产生真实的透视压缩 |
| 📎 边角微翘 | 四角带独立的高斯隆起，模拟纸角被翻动、压过的轻微卷翘；翘起的角会同时偏移受光方向，高光位置跟着走 |
| 🔍 f/1.8 镜头景深 | 按手机主摄 **f/1.8** 大光圈的薄透镜模型计算弥散圆：焦平面锁在纸面中心，越靠近画面边缘、离焦平面越远模糊越明显，形成手机拍文件时"中间清楚、四角发虚"的典型特征 |
| 🌈 CMOS 阴影色噪 | 暗部叠加**分通道**的色度噪点（而非均匀灰度噪点），并带 CMOS 传感器特有的阴影色偏，压掉数码合成图那种过于干净的暗部 |
| 🔁 开关 | 「3D 书页微拱与镜头景深」一行控制整组效果，关掉后保持完全平直的页面 |

> 两个新开关默认开启（`RenderConfig.inkWarpAndBleed = true`、`RenderConfig.pageCurl3D = true`）；要导出干净电子稿时在面板里关掉即可。所有物理噪声仍由 `RenderConfig.seed` 驱动，同 seed 重渲像素级一致。

### v1.4.0 · 更像真拍的一张纸 + 发版改出三个包

这一版两条线一起走：**手写与拍照的真实感再上一层**，以及**发版重新提供万能包**。

#### ✍️ 手写与拍照真实感

| 改进 | 说明 |
| --- | --- |
| 📓 笔记本脊阴影 | 沿订口内侧叠加一道随页数变化的弧形暗部，靠脊一侧的纸面被"压"出厚度，不再是均匀的一张白纸 |
| 🧻 纸浆纤维 | 微观纤维颗粒替代原来的均匀噪声：疏密不均、方向随机，放大看有真实纸浆的绒毛感 |
| 🖋️ 墨洇微光晕 | 每一笔的边界生成极淡的墨洇光晕（ink-bleed micro-halo），笔画边缘不再是矢量渲染那种刀切般的锐利 |
| 📐 字形长宽独立抖动 | 单字的 X / Y 比例**各自独立**随机缩放，破掉"整段字同一个缩放系数"的机械感——有的字偏瘦长，有的偏扁宽 |
| 🤝 手腕位移书写簇 | 连续若干字组成一个"书写簇"，簇内共享同一次手腕平移偏移，模拟人手写完一段需要挪手，笔迹整体会成段地轻微漂移 |
| 📄 圆柱面翻页光 | 页面按圆柱面做弧面明暗：中间受光、左右两侧渐暗，接近纸张被翻起后自然弯曲的受光形态 |
| 📱 手机俯拍阴影 | 模拟手机悬在纸面上方时投下的柔和近影，画面重心附近略暗、边缘回亮 |
| 💡 新增 `台灯夜读实拍` 预设 | 暖黄台灯近距离照明 + 强明暗对比 + 轻微高光溢出 + 更明显的噪点，一套参数直接出"晚上在书桌上赶作业"的成片 |

以上除新增预设外都作用于既有渲染管线，`RenderConfig.seed` 固定时结果依旧完全可复现。

#### 📦 发版：三个签名 APK

从 v1.4.0 起，GitHub Releases 同时提供 **3 个正式签名 APK**，`SHA256SUMS.txt` 一次覆盖三者：

| APK | 体积 | 适用 |
| --- | --- | --- |
| `MathHandwrite-<tag>-arm64-v8a-release.apk` | ~16 MB | **推荐**，2017 年后几乎所有安卓手机（64 位 ARM） |
| `MathHandwrite-<tag>-armeabi-v7a-release.apk` | ~15 MB | 仅老旧的 32 位设备 |
| `MathHandwrite-<tag>-all-release.apk` | 全能包 | **万能包**：内含全部 ABI（含 x86 / x86_64），真机与模拟器通吃，不确定机型时选它 |

- `app/build.gradle.kts` 里 `splits.abi.isUniversalApk = true`：两个瘦身包照旧产出，**额外**再出一个 `app-universal-release.apk`，发版流水线把它重命名为 `...-all-release.apk`
- 三个包都会被 `apksigner verify`（缺失时回退 `jarsigner -verify`）逐个校验签名，任何一个缺失都会让流水线直接失败，不会静默发出一个缺包的版本
- 三个包功能完全一致，区别只是内含的原生库架构不同；万能包体积更大，因为它同时带着模拟器用的 `.so`

### v1.3.0 · 体积大幅瘦身

这一版不加功能，只做减法：安装包从"一个塞满东西的万能包"变成**按 CPU 架构拆分的两个瘦身包**。

| 优化 | 做法 | 效果 |
| --- | --- | --- |
| 🔤 字库裁剪 | 手写字体按 **GB2312 常用字 + 数学符号** 子集重新出包（`Yozai` / `XiaolaiSC` / `JasonHandwriting` 三款中文字体，`Caveat` 只保留拉丁字符集），不再把 CJK 全字库整块塞进 `assets` | 字库体积大幅下降，仍覆盖作业里会出现的全部常用汉字，以及 `∫ ∑ √ ≠ ≤ ≥ π θ α β` 等数学符号 |
| 🧩 ABI 分包 | `splits.abi` 只保留 `arm64-v8a` 与 `armeabi-v7a`，彻底剔除 `x86` / `x86_64` 模拟器二进制 | 不再随包分发真机永远用不到的模拟器 `.so`；每次发版产出两个按架构拆分的 APK，各自体积明显小于原来的万能包 |
| 🗜️ `.so` 压缩 + 多语言精简 | `packaging.jniLibs.useLegacyPackaging = true` 让 ML Kit OCR 等原生库在 APK 内以 deflate 压缩存储；`androidResources.localeFilters` 只保留 `zh` / `zh-rCN` / `en` | 原生库的下载体积明显变小，`resources.arsc` 丢掉 Material / Play Services 带进来的上百个语言目录 |

**该下哪个包？** 2017 年之后的安卓手机（几乎所有 64 位机型，含全部骁龙 / 天玑 / 麒麟设备）请下 **`MathHandwrite-<tag>-arm64-v8a-release.apk`**；只有很老的 32 位设备才需要 `...-armeabi-v7a-release.apk`。两个包功能完全一致，区别只是内含的原生库架构不同。

### v1.2.0

**字体：从 1 款中文字体 → 3 款真实硬笔手写体**

| 变更 | 说明 |
| --- | --- |
| ➕ 新增 | 悠哉手写体 `Yozai-Regular.ttf`（新默认）、小赖硬笔手写 `XiaolaiSC-Regular.ttf`、清松中性笔手写 `JasonHandwriting-Regular.ttf` |
| ➖ 移除 | 马善政毛笔体 `MaShanZheng-Regular.ttf` —— 毛笔味太重，不像中性笔写出来的作业 |
| ♻️ 重构 | `HandwritingFont` 枚举改为 `PEN_YOZAI` / `PEN_XIAOLAI` / `PEN_JASON` / `ENGLISH_CAVEAT` / `CUSTOM`，每项带 `assetFileName` 与 `cjkFallbackAsset` |
| 🌏 新增 | 自动 CJK 双字体回退：Caveat 与自定义字体缺中文时用悠哉硬笔字形补全 |
| ✍️ 升级 | 手写物理：基线正弦漂移、左边距呼吸、逐字旋转/位移抖动、笔压不透明度起伏 |
| 🖥️ 变更 | CI 与发版流水线的 `Verify handwriting fonts` 改为校验这 4 款字体；4 个 `.ttf` 全部随仓库提交，校验命中即结束，缺失时才按上游仓库回退下载 |
| 🧩 变更 | `PreviewScreen` 字体 Chip 直接遍历 `HandwritingFont.entries`，下方新增一行说明文案 |

**为什么换字体**：马善政体是毛笔楷书，笔画粗细悬殊、提按明显，写在横线纸上一眼假；作业本上的字是圆珠笔/中性笔写的，笔画粗细基本均匀、字面更小、行内基线会轻微起伏。悠哉（YozFont 衍生）、小赖（濑户字体衍生）、清松（稿纸原子笔）都是真实手写扫描做出来的字形，配上手写物理才像真的抄的。

### v1.1.0

- 新增真实拍照滤镜与页面裁剪：透视倾斜、桌面光影、相机噪点、自动裁剪空白底部
- 拆分 Android CI（debug APK）与 Release Signed APK（R8 + 签名 + GitHub Release）两条独立流水线
- 支持系统分享进入、AI 视觉公式识别（OpenAI 兼容协议）

---

## 架构

```
app/src/main/java/com/mathhandwrite/app/
├── MainActivity.kt              # 单 Activity，3 Tab Scaffold + Snackbar，处理 ACTION_SEND
├── model/
│   ├── MathNode.kt              # 数学表达式 AST（Row/Text/Fraction/Sqrt/Script/BigOp/Matrix/Accent…）
│   └── Models.kt                # PaperStyle / InkColor / HandwritingFont / PhotoFilterPreset /
│                                # RenderConfig / InlineRun / DocumentBlock / OcrConfig / RenderedPage
├── parser/                      # Markdown + LaTeX → List<DocumentBlock>
├── renderer/                    # 排版引擎：字体加载、抖动笔迹、纸张纹理、导出与分享
├── ocr/                         # 离线 ML Kit + OpenAI 兼容视觉 API 双引擎
└── ui/
    ├── theme/Theme.kt           # MathHandwriteTheme（Material 3，明/暗）
    ├── MainViewModel.kt         # 单一 MainUiState StateFlow + 解析/渲染/识别/导出动作
    └── screens/
        ├── ConvertScreen.kt     # Tab 1 输入与识别
        ├── PreviewScreen.kt     # Tab 2 预览与导出（含真实拍照滤镜面板）
        └── SettingsScreen.kt    # Tab 3 识别设置
```

**数据流**：`输入文本 → MarkdownLatexParser.parse → List<DocumentBlock> → HandwritingRenderer.render → List<RenderedPage> → PreviewScreen / HandwritingExporter`

渲染在 `Dispatchers.Default` 执行，相册写入在 `Dispatchers.IO` 执行；`RenderConfig.seed` 保证同一份文稿每次渲染结果一致。

**技术栈**：Kotlin 2.0 · Jetpack Compose (Material 3) · Coroutines/Flow · ML Kit 中文文字识别 · OkHttp · minSdk 26 / targetSdk 35

---

## 下载 APK

仓库有两条互相独立的流水线：

| 工作流 | 文件 | 触发 | 产物 |
| --- | --- | --- | --- |
| **Android CI** | `.github/workflows/android-build.yml` | push 到 `main`/`master`、PR、手动 | `MathHandwrite-debug-apk`（debug，未混淆） |
| **Release Signed APK** | `.github/workflows/release.yml` | 推送 `v*.*.*` tag、手动 dispatch | GitHub Release 附件 + `MathHandwrite-<tag>-release-apk` |

### 方式一：从 GitHub Releases 下载签名版 APK（推荐）

1. 打开仓库右侧 **Releases**（或直接访问 `https://github.com/<owner>/<repo>/releases`）
2. 选择最新的 `vX.Y.Z` 版本
3. 在 **Assets** 里按手机架构选一个（v1.4.0 起有 3 个包）：
   - **`MathHandwrite-vX.Y.Z-arm64-v8a-release.apk`** ← 绝大多数手机选这个（64 位 ARM，~16 MB）
   - `MathHandwrite-vX.Y.Z-armeabi-v7a-release.apk` ← 仅老旧的 32 位设备（~15 MB）
   - `MathHandwrite-vX.Y.Z-all-release.apk` ← **万能包**（全部 ABI 打包在一起，模拟器 / 不确定机型时选它）
4. 传到手机安装（首次需允许"安装未知来源应用"）

Release 版是 **R8 混淆 + 资源压缩 + 正式签名 + 字库/ABI/语言精简** 的产物，体积更小、启动更快，安装后不会被 Play Protect 标记为调试包。每个 Release 同时附带 `SHA256SUMS.txt`（覆盖该版本**全部 3 个 APK**），可用 `sha256sum -c SHA256SUMS.txt` 校验完整性；流水线内部还会对每个 APK 单独跑 `apksigner verify`（缺失时回退 `jarsigner -verify`）确认签名链。

### 方式二：在 Actions 里手动触发一次自动发版

1. 进入 **Actions** → 左侧选 **Release Signed APK** → 右上 **Run workflow**
2. `tag_name` 留空 → 自动取最新的 `v*.*.*` tag，把补丁号 +1（例如最新是 `v1.1.0`，则生成 `v1.1.1` 并自动 `git tag` + `git push`），随后构建、发布
3. 想指定版本号 → 在 `tag_name` 填 `v1.2.0`
4. 跑完到 **Releases** 页面即可看到新版本

一次运行的关键步骤：

```
Checkout (fetch-depth: 0)
  → JDK 17 / Gradle 8.10.2
  → Resolve & auto-create tag      # 推导 TAG_NAME / VERSION_NAME / VERSION_CODE
  → Decode release keystore        # 有 secret 就解码，没有就生成临时 PKCS12
  → Verify handwriting fonts       # 校验 4 款内置字体（随仓库提交），缺失时才回退下载
  → gradle testDebugUnitTest
  → gradle assembleRelease -PversionName=… -PversionCode=…   # 产出 app-<abi>-release.apk ×2 + app-universal-release.apk
  → 遍历 app-*-release.apk：apksigner / jarsigner 逐个验证签名（共 3 个）+ 生成覆盖全部 3 个 APK 的 SHA256SUMS.txt
  → universal 包重命名为 MathHandwrite-<tag>-all-release.apk（另两个保留 arm64-v8a / armeabi-v7a 后缀）
  → actions/upload-artifact@v4（dist/*.apk ×3 + dist/SHA256SUMS.txt）
  → gh release create / gh release upload --clobber（3 个 APK + SHA256SUMS.txt）
```

`VERSION_NAME` 直接取自 tag（去掉前缀 `v`），`VERSION_CODE` 取 `git rev-list --count HEAD + 1`，因此**每次发版的 versionCode 严格递增**，可以直接覆盖安装升级。

### 配置自己的签名密钥（可选，强烈建议）

未配置密钥时流水线会生成**临时 keystore**，构建照样成功，但每次签名指纹都不同 —— 这样产出的 APK 之间无法互相覆盖升级。要长期发版请配置 4 个仓库 secret（**Settings → Secrets and variables → Actions**）：

| Secret | 内容 |
| --- | --- |
| `RELEASE_KEYSTORE_BASE64` | keystore 文件的 base64，见下方命令 |
| `RELEASE_KEYSTORE_PASSWORD` | store password |
| `RELEASE_KEY_ALIAS` | key alias |
| `RELEASE_KEY_PASSWORD` | key password |

生成本地 keystore 并转 base64：

```bash
keytool -genkeypair -v \
  -keystore release-keystore.jks \
  -storetype JKS \
  -alias mathhandwrite \
  -keyalg RSA -keysize 2048 -validity 10000

# macOS
base64 -i release-keystore.jks | tr -d '\n' | pbcopy
# Linux
base64 -w 0 release-keystore.jks
# Windows (PowerShell)
[Convert]::ToBase64String([IO.File]::ReadAllBytes("release-keystore.jks")) | Set-Clipboard
```

> ⚠️ `*.jks` / `*.keystore` / `release-keystore*` / `keystore.properties` / `*.p12` / `*.pfx` 已在 `.gitignore` 中屏蔽，**签名密钥不会被误提交**。请另外离线备份 keystore：一旦丢失，已发布的包将无法再升级。

### 本地构建

```bash
# 需要 JDK 17 + Android SDK 35
gradle testDebugUnitTest

# debug（ABI 分包，每个架构一个包）
gradle assembleDebug
# 产物：app/build/outputs/apk/debug/app-arm64-v8a-debug.apk
#       app/build/outputs/apk/debug/app-armeabi-v7a-debug.apk
#       app/build/outputs/apk/debug/app-universal-debug.apk

# release（默认 versionName=1.1.0 / versionCode=2，未配置 keystore 时用 debug 签名）
gradle assembleRelease
# 产物：app/build/outputs/apk/release/app-arm64-v8a-release.apk
#       app/build/outputs/apk/release/app-armeabi-v7a-release.apk
#       app/build/outputs/apk/release/app-universal-release.apk   ← isUniversalApk = true

# release（自定义版本号，走环境变量里的正式签名）
export SIGNING_KEYSTORE_PATH=/absolute/path/release-keystore.jks
export SIGNING_KEYSTORE_PASSWORD=******
export SIGNING_KEY_ALIAS=mathhandwrite
export SIGNING_KEY_PASSWORD=******
gradle assembleRelease -PversionName=1.2.0 -PversionCode=42
```

`app/build.gradle.kts` 中的版本号全部来自 Gradle 属性，缺省时回落到 `versionName = "1.1.0"` / `versionCode = 2`，所以干净的 fork 直接 `gradle assembleRelease` 也能出包（便于验证 R8 规则），适合 CI 之外的冒烟测试。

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
