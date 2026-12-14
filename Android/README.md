# 音频播放器（Android）

应用名「音频播放器」，包名 `com.nanahoshi.audioplayer`，面向 Android 的多来源音频播放器；支持本机文件、asmr.one、DLsite 已购内容、Japanese ASMR、B 站及 YouTube 独立音轨，内置离/在线日文听写、中文翻译与离线缓存。

播放上下文按可见曲目重建，保留重复项；单曲插播与试听不替换正式队列。音频库可按独立的进度设置提供最近未听完作品。生成字幕前只读检查音频、模型与授权，确认后才执行所需的入库、下载和听写。下载和永久入库分别授权；上传前若听写服务地址或模型变化，需重新确认。

支持通过系统分享纯文本（`ACTION_SEND`）或音频库内粘贴链接 / RJ 号进入三态导入预览。音频库与作品页共享「可离线播放 / 有字幕」筛选并遵守 `LocalAudio.hasStoredCopy` 跳过播报；B 站分 P 播放遵循离线筛选，稍后听与下载只处理所选分 P。「下载与离线中心」聚合进行中任务、已下载文件与存储缓存（严守 `filesDir` 与 `cacheDir` 清理隔离），作品内支持非递归批量听写预检与模型三路径设置引导。在线搜索支持综合、作品、B 站与 YouTube 4 页签，搜索历史默认关闭，仅收录显式提交且通过隐私检查的关键词；详见 [UI 与音频库文档](docs/ui-and-library.md#phase-2c)。

预编译 APK 见 [GitHub Releases](https://github.com/nanahoshi114/AudioPlayer/releases)（Android 发布标签以 `android-` 开头）。

## 前置环境与技术栈

| 项目 | 要求 / 版本 |
| --- | --- |
| 应用版本 | `versionName = "1.6"` / `versionCode = 7`（Release APK 由 Android Studio 签名输出至 `app/release/app-release.apk`） |
| Android SDK | `compileSdk 37` / `targetSdk 37` / `minSdk 24`（Android 7.0+） |
| 目标 ABI | 仅 `arm64-v8a`（`app/build.gradle.kts` 配置 `ndk.abiFilters += "arm64-v8a"`，内含 `sherpa-onnx` 与 `onnxruntime`） |
| 构建工具 | Gradle `9.6.0`、AGP `9.4.1`、Kotlin `2.2.10`、Gradle Daemon JDK `25`（编译目标 Java 11） |
| 核心依赖 | Jetpack Compose（BOM `2026.02.01`）、Room `2.8.5`（Schema v27）、Media3 `1.10.1`、OkHttp `4.12.0`、Coil `2.7.0` |
| 依赖镜像 | `settings.gradle.kts` 默认优先使用阿里云 Maven 镜像 |

## Quick Start

使用 Android Studio 打开 `Android/` 目录即可直接运行到 `arm64-v8a` 设备或模拟器；命令行请在 `Android/` 目录下执行（工程默认开启 configuration cache，命令行需附 `--no-configuration-cache`）：

```sh
cd Android
export GRADLE_USER_HOME="$HOME/.gradle"

# 1. 编译 Kotlin（快速校验）
./gradlew :app:compileDebugKotlin --no-configuration-cache

# 2. 构建 Debug APK（输出至 app/build/outputs/apk/debug/）
./gradlew :app:assembleDebug --no-configuration-cache

# 3. 运行 JVM 单元测试（158 个测试类）
./gradlew :app:testDebugUnitTest --no-configuration-cache
```

从仓库根目录执行可用 `Android/gradlew -p Android <task> --no-configuration-cache`。

一条命令编译并安装到实机（安装后自动启动应用）：

```sh
cd Android
./install.sh            # 仅连接一台设备时
./install.sh <序列号>   # 多台设备时指定，也可设置环境变量 ANDROID_SERIAL
```

### 必填配置

- **构建期**：仅需配置标准 Android SDK 路径（`ANDROID_HOME` 或 `Android/local.properties` 中的 `sdk.dir`），无自定义构建期环境变量或硬编码密钥。
- **运行期**：无强制项；各平台登录凭证与听写/翻译 API Key 均在 App 内按需填写并加密存储。

## Phase 2A / 2B 播放、库管理与个人资产

- **数据与播放核心**：Room v27 增加书签、系统集合、作品内隐藏项和默认关闭的搜索历史，迁移与隐私约束见 [数据说明](docs/data-and-downloads.md)。播放服务接管定时、单次曲末及章节边界（含 JA 在线/未拆分章节边界回退与无章节反馈），支持按作品记忆倍速、循环和 PCM 16 位双声道处理；字幕支持原文、译文、双语同屏、字号/行距及按来源保存的内联调轴。
- **Compose UI 能力**：
  - 播放页与字幕阅读器（B01–B10 / F12）：统一「更多」菜单与返回所属作品/视频/目录、高危管理分层、响应式内联/紧凑弹窗调轴、桌面字幕开关与锁定时常驻解锁入口、B 站分 P 字幕徽标与绑定、长按字幕快捷书签、`MainShell` 底栏与 `MiniPlayer` 解耦（二级浏览页保留独立迷你播放条）。
  - 音频库、列表与个人资产（B11–B19 / F18）：作品默认收听目录与祖先面包屑、搜索分组卡片内联命中直达、`PlaylistPickDialog` 新建并加入与空歌单直接加歌、底栏「列表」短标签与系统集合/双区管理、`MineScreen` 只读个人资产中心 + 独立 `AccountSettingsScreen`、DLsite 已购状态筛选与批量缓存进度、B 站收藏分 P 进度与临时试听、作品内非破坏性隐藏/恢复与混选范围计划，详见 [UI 与音频库文档](docs/ui-and-library.md#g2)。

## Phase 3A（播控体验与字幕效率）

播放服务与界面已完整落地 `C01 / C02 / C03 / C05 / C11`（沿用 Room v27）：支持 A–B 区间循环（快捷栏、进度条高亮标记与调音弹层）、离线字幕曲内/作品/全库检索高亮跳转、字幕单句/多句片段收藏与纯文本脱敏导出、睡眠定时睡前锚点快速回溯（横幅与定时弹窗）及播放页封面区专属下滑收起手势。字幕库检索排除隐藏曲目；末句没有结束时间时按曲长保存，曲长未知则保存为时间点。接口与隐私边界见[播放与音频库说明](docs/ui-and-library.md#phase-3a)。

## Phase 3B（响度增强、暂停回退、多来源恢复与综合搜索）

在沿用 Room v27、零数据库迁移的前提下，已完整落地 `C04 / C06 / C07 / C08`：

- **响度增强（C04）与暂停回退（C06）**：在播放页 `AudioTuningSheet` 与「设置 → 播放调优」提供持久开关与参数选择（响度增强默认关闭、`0..+12 dB`，仅作用于音轨音效不修改系统音量；暂停回退默认关闭、`3 / 5 / 8 / 10 秒`，仅对 ≥ 3 分钟曲目暂停 ≥ 5 秒后生效，不触发于试听模式且不越过 A-B 起点），`PlayerQuickBar` 调音胶囊同步高亮生效状态。
- **可信多来源失败恢复（C07）**：播放失败横幅按优先级提供本地副本直切、其他来源候选（显式弹窗确认来源、作品/曲目、时长差与跨版本提示，绝不静默切换）及所属作品跳转。
- **综合多来源搜索（C08）**：在线搜索顶部扩展为 4 页签（`综合 / 作品 / B 站 / YouTube`），「综合」页支持 `"all"` 范围搜索历史、三分区独立加载/重试与前 5 条预览（B 站多 P 必选分 P 不盲播 P1、YouTube 沿用零凭证播放），各区「查看全部」以单次可消费交接跳转至对应目标页签；详见[播放与音频库说明](docs/ui-and-library.md#phase-3b)。

## Phase 3C（白名单迁移包与临时听写缓存）

在沿用 Room v27、零数据库迁移的前提下，已完整落地 `C09 / C10`：

- **白名单数据导出与导入迁移（C09）**：「设置 → 数据与迁移」支持通过系统 SAF 导出 / 导入 `audioplayer-backup`（Schema v1，上限 16 MB）JSON 迁移包，仅包含自建播放列表、收听进度、书签、字幕偏移、作品偏好、喜欢/稍后听与隐藏条目，严禁导出账号凭证、Cookie、API Key、剪贴板、本地音频或临时媒体地址；最近播放与搜索历史默认不导出、导入预览中亦默认不勾选，合并按时间戳防旧覆盖新并汇报未入库跳过曲目数；详见[数据说明](docs/data-and-downloads.md#phase-3c)。
- **未入库曲目临时音频听写（C10）**：在线未入库曲目（YouTube / B 站 / asmr.one / 支持分曲的 DLsite）在 `SubtitlePrepSheet` 默认提供「仅临时缓存生成（不入库）」与「加入音频库并下载后生成」二选一；临时音频仅存于 `cacheDir/temp_media/`（24 小时自动过期、单池上限 150 MB 且服从缓存上限、执行中字幕任务受保护），「清理缓存」页面同步展示临时听写缓存分项占用且绝不触碰 `filesDir`；详见[听写接口说明](docs/whisper-api.md#字幕后台任务)。

## 核心使用示例

以「在线作品入库 → 离线下载 → 离线听写与翻译」主链路为例：

1. **导入内容**：在「音频库」右下角导入本机文件/目录，或在「在线搜索」将作品/视频加入音频库根目录；也可在外部复制 `RJ` 编号、`BV` / YouTube / Japanese ASMR 链接后切回前台，通过剪贴板预览一键入库。
2. **离线下载**：在线内容须先入库，再从音频库单条「更多」、多选「下载所选」、库内作品页或 B 站分 P 页发起后台下载（在线曲目存在有效本地副本时优先读取本地）。
3. **生成与绑定字幕**：在「我的 → 设置 → 听写和翻译」选择听写模型（如本机离线 `SenseVoiceSmall` / `Parakeet`）并保存；播放页可一键「生成字幕 / 生成字幕和翻译」或原地切换封面与嵌入式字幕阅读器，也可在曲目/作品页批量关联 `.lrc/.srt/.vtt`。

## 支持来源与文档索引

| 来源 / 模块 | 能力摘要 | 登录 / 凭证要求 | 详细文档 |
| --- | --- | --- | --- |
| 本地音频/目录 | SAF 导入保留目录结构；支持将本地目录关联或识别为作品 | 无需登录 | — |
| asmr.one | 作品搜索/语言/排序、文件树、剪贴板 RJ、下载格式冲突确认、多语言收录关联 | 无需登录 | [docs/asmr-one-api.md](docs/asmr-one-api.md) |
| DLsite | `maniax`/`girls` 多站点与语言/AI 排除搜索、商品详情（格式容量/短长简介/预告兜底/试听）、多语言与译者子项跳转、已购增量同步与缓存、Play 短时凭证缓存及完整原始包（ZIP/RAR/分卷）下载解压 | WebView 登录 / 粘贴 Cookie（试听免登） | [docs/dlsite-api.md](docs/dlsite-api.md) |
| Japanese ASMR | 按 RJ 核对收录、篇目音轨/HLS/章节、应用内验证、整作下载（Buzzheavier/MEGA）、单文件离线章节跳转（含旧版篇目整作下载）与无损章节切分（WAV/M4A/MP3） | 无需登录（按需应用内网页验证） | [docs/japaneseasmr-api.md](docs/japaneseasmr-api.md) |
| B 站 | 视频/UP 主搜索、分 P 分开/统一导入、收藏夹、合集/系列在线列表、自带字幕缓存 | 扫码（自动续期）/ Cookie（字幕需登录） | [docs/bilibili-api.md](docs/bilibili-api.md) |
| YouTube | 搜索与播放列表、独立 `audio/mp4` 音轨（WebView 签名）、分段断点下载 | 粘贴 Cookie（私人列表 LL/WL，无 PO Token） | [docs/youtube-api.md](docs/youtube-api.md) |
| 听写与翻译 | 5 种 ASR 模型（云端/多模态/自部署/本机离线）+ 3 个翻译平台、后台队列、校对/合并/润色 | 本机模型免密钥；在线模型/翻译填 API Key | [docs/whisper-api.md](docs/whisper-api.md) |
| 关于与检查更新 | 手动查询 `android-*` GitHub Releases 并交由外部浏览器下载 APK | 匿名请求 | [docs/update-api.md](docs/update-api.md) |

## 核心目录与架构

源码位于 `Android/app/src/main/java/com/nanahoshi/audioplayer/`：

- **根级入口**（`AppGraph.kt`、`AppNavHost.kt`、`AppRoutes.kt`、`MainShell.kt`）：`Application.onCreate` 手动依赖装配、四底栏（音频库/列表〔收藏与列表〕/在线搜索/我的，设置作为独立二级页由「我的」顶栏齿轮图标与底部「应用与设置」卡片进入）路由与全局弹层。
- **`ui/`**：Jetpack Compose 页面与组件（音频库/作品页、播放列表、在线搜索、播放页、下载与任务、设置、剪贴板导入与主题）。
- **`playback/`**：Media3 `PlaybackService`（`mediaPlayback` 前台服务）、混合队列事务、试听隔离与队列替换撤销、收听进度检查点、在线流解析及字幕加载与桌面字幕。
- **`data/`**（含 `data/db/`）：仓储、加密凭证、后台任务服务（音频下载、字幕任务、模型下载 3 个 `dataSync` 前台服务）、Japanese ASMR 章节切分及 Room v27 本地库（显式迁移）。数据库不参与系统云备份和换机传输，本地歌单也不会自动迁移。
- **`asmr/`、`dlsite/`、`japaneseasmr/`、`bilibili/`、`youtube/`**：各在线来源的网络客户端、解析器、签名脚本与鉴权逻辑。

## 进阶配置、测试与限制

<details>
<summary>听写模型与翻译平台配置速查</summary>

| 类别 | 名称 | 地址 / 模型 | 必填项与约束 |
| --- | --- | --- | --- |
| 听写（云端） | `qwen-audio-3.1-asr` | 固定 `https://dashscope.aliyuncs.com`（`qwen-audio-3.1-asr-flash-filetrans`） | 仅填 API Key；文件上限 1 GB，轮询上限 30 分钟 |
| 听写（云端多模态） | `Google AI Studio` | 固定 `https://generativelanguage.googleapis.com`（默认 `gemini-3.8-flash`） | 必填 API Key、可选模型名（支持快速填入翻译 Key）；端侧 VAD 分片与 SSE 流式听写，默认自动附带作品背景，支持同请求直出日中双语、思考强度、放宽安全过滤与简化语气词（默认开启） |
| 听写（自部署） | `Qwen3-ASR` | 用户填写基址，请求时补 `/v1` | 必填地址与 API Key。Android 17 访问局域网、本机或 `.local` 需授予 `ACCESS_LOCAL_NETWORK`。后台任务缺少授权时立即提示，可从下载页授权后重试。默认一次性上传并异步轮询（30 分钟），保存远端任务后可跨进程恢复。提交返回 `404` / `405` / `501` 时使用同步接口 |
| 听写（本机） | `SenseVoiceSmall` | 本机离线 INT8（`int8-2024-07-17`） | 免密钥；GitHub 约 155 MiB / HF 约 229 MiB（`arm64-v8a`） |
| 听写（本机） | `Parakeet 0.6B 日语（CTC）` | 本机离线 INT8（`35000-int8`） | 免密钥；GitHub 约 467 MiB / HF 约 625 MiB（`arm64-v8a`） |
| 翻译 | 千问 AI 平台 | 固定 `https://maas.qianwenaiapi.com/compatible-mode/v1`（默认 `qwen3.8-flash`） | 必填 API Key；模型名与深度思考（低/中/高）按需配置 |
| 翻译 | DeepSeek | 固定 `https://api.deepseek.com`（默认 `deepseek-flash`） | 必填 API Key；模型名与深度思考（高/最高）按需配置 |
| 翻译 | Google AI Studio | 固定 `https://generativelanguage.googleapis.com`（原生 `generateContent`，默认 `gemini-3.8-flash`） | 必填 API Key；模型名、深度思考（低/中/高，Gemini 3/4 关闭时按低档运行）与「放宽安全过滤」按需配置 |

`Google AI Studio` 多模态听写在「设置 → 听写和翻译」独立保存口令、模型名与行为开关，支持端侧流式 Silero VAD 分片、SSE 流式听写与同请求直出日中双语（无需额外调用翻译平台）。详见 [Gemini 听写流程](docs/whisper-api.md#google-ai-studio-听写与直出双语)。

日文校对和字幕润色自动附带可用的作品背景。软限制及任务重试机制详见 [docs/whisper-api.md](docs/whisper-api.md)。

</details>

<details>
<summary>运行期进阶设置与本地文件管理要点</summary>

- **播放与播控交互**：播放页采用边缘到边缘光晕与沉浸顶栏，点击字幕区或底栏字幕按钮可原地切换封面视图与嵌入式字幕阅读器（短屏和横屏也固定显示底部进度条、播控键与动作栏）；睡眠定时弹窗在倒计时生效时直接显示剩余时间与取消按钮。迷你播放条可点击或上滑打开播放页，也支持左右滑动切歌。系统减少动效开启时关闭封面共享过渡。
- **播放列表与搜索筛选**：播放列表统一托管自建列表（`playlist/{id}`）与本地收藏的 B 站合集／系列（`bilibili/collection/saved/{playlistId}`，在线预览使用 `bilibili/collection?ref={ref}`）；列表确认来源后才开放详情跳转。音频库、B 站与 YouTube 浏览采用全胶囊搜索栏配合可折叠筛选条。B 站 UP 主主页折叠后仍显示返回入口，分 P 多选时仅显示所选项的批量操作。
- **存储与并发**：「设置 → 存储」提供「下载管理」（音频 / 字幕分段，也可从「我的」底部「应用与设置」卡片直达）、「同时下载任务数」（1–5，默认 3）与「清理缓存」（仅清理 `cacheDir`，默认上限 200 MB，不删除 `filesDir` 中的已下载音频与字幕）。
- **DLsite 在线作品详情**：退出登录或切换账号后，返回同一作品会重新加载已购状态、Play 文件树及译者的已购标记。重新登录验证失败或取消时，已有会话可继续播放和下载。已购列表同步失败时，错误提示与重试入口在滚动中保持可见。
- **Japanese ASMR 章节切分**：末章不足 500 毫秒时并入上一章，预览与章节列表可一起滚动。批量下载跳过已切分曲目，包括与 DLsite 完整包一起下载的情况。重切复用曲目时，回收已不再使用的旧音频副本并保留字幕关联。
- **删除副本与字幕保留**：所有来源删除本地音频副本时均保留在线曲目；若音频带有生成字幕会询问是否一并删除（B 站视频自带字幕随音轨删除）。仅删除生成字幕不影响手动字幕绑定。
- **队列中的本地副本**：Japanese ASMR 单曲、切分章节和 B 站音轨的本地副本在应用外被删除后，仍指向该文件的队列项会在播放器读取失败时进入恢复流程。应用内重切或删除章节副本会自动刷新队列，包含未关联库内曲目的章节。
- **字幕优先级与悬浮窗**：加载优先级为「手动关联（含 ±0.5s 微调） > 本机/作品同源及跨来源借用（默认开启） > 远端或 B 站字幕」；桌面字幕需授予 `SYSTEM_ALERT_WINDOW`。
- **本地目录关联**：普通目录关联为作品时，优先匹配已购 DLsite，其次匹配 asmr.one；本地目录可少于作品文件，但不可多出作品外文件。

</details>

<details>
<summary>构建提示、模拟器测试与已知限制</summary>

- **构建告警**：本机若使用 JDK 25，Kotlin 会提示回退到 JVM 24 目标，属正常提示而非错误。
- **模拟器仪器测试**：本机可配合 headless `arm64-v8a` 模拟器运行 Room、迁移等 53 个仪器测试类（`class` 参数一次仅支持单个测试类；Compose UI 测试因旧版 Espresso 反射调用 `InputManager.getInstance()` 限制不可用）：

```sh
cd Android
export GRADLE_USER_HOME="$HOME/.gradle"
./gradlew :app:connectedDebugAndroidTest --no-configuration-cache \
  -Pandroid.testInstrumentationRunnerArguments.class=com.nanahoshi.audioplayer.data.StoredCatalogOverlayAndroidTest
```

- **外观与存储边界**：
  - 「设置 → 外观」支持主题模式（跟随系统 / 浅色 / 深色）与主题色（系统取色 / 封面取色 / 预设色）。
  - 顶栏下载入口打开的「下载与任务」区分「音频 / 字幕任务」分段；进程被系统终止后，排队中的 Japanese ASMR 整作下载与未开工的听写/自动翻译会在下次打开应用时接手。
- **已知平台限制**：
  - 下载入口统一在音频库及库内详情（仅已入库的 Japanese ASMR 篇目在在线详情行额外提供快捷下载）。
  - YouTube 仅选用独立 `audio/mp4` 音轨，不支持带视频兜底、WebM/Opus 或 PO Token。
  - DLsite 完整原始包支持 ZIP/RAR/分卷（不执行自解压程序），RAR 字典上限 64 MiB，解压需同时预留压缩包与解压结果的双重空间。

</details>
