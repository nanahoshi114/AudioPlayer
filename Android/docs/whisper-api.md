# 听写接口说明

播放器支持线上听写、多模态大模型听写、自部署听写服务和两种本机离线模型。

## 听写模型

在「设置 → 听写和翻译」顶部按「本机离线 / 云端大模型 / 局域网自部署」三路径分组引导（高阶处理参数默认折叠）。每个模型分别保存地址、模型名和口令（本机模型无需地址和口令）。切换模型或翻译平台时会载入该项保存过的字段，点「保存」后才启用所选项。「清除」移除当前选中项的地址、口令或模型名，当前启用的模型或平台保持选定。进行中的任务继续用它自己的模型和口令。作品内（`LibraryWorkScreen`）多选直属音频或当前目录发起批量听写时，复用与播放页一致的只读 `SubtitleReadinessInspector` 聚合预检（不递归多版本子目录，云端需显式单次授权）后串行排入 `WhisperCenter`。

| 界面上的名字 | 地址 | 请求 | 说明 |
| --- | --- | --- | --- |
| `qwen-audio-3.1-asr` | 固定 `https://dashscope.aliyuncs.com`，界面不显示 | 阿里云官方接口 | 只填 API Key。不论时长都先上传到临时存储再轮询，模型名 `qwen-audio-3.1-asr-flash-filetrans`。超过 1GB 不上传。语言提示为日语 |
| `Google AI Studio` | 固定 `https://generativelanguage.googleapis.com`，界面不显示 | Files API 断点续传 + `streamGenerateContent`（`alt=sse`） | 填 API Key 与可选模型名（默认 `gemini-3.8-flash`，支持快速填入翻译 Key）。端侧流式 VAD 分片并支持同请求直出日中双语 |
| `Qwen3-ASR` | 用户填写，不能为空 | `GET /v1/models`，默认 `POST /v1/audio/transcriptions/jobs` 异步提交。仅该 POST 返回 `404` / `405` / `501` 时改用同步 `POST /v1/audio/transcriptions` | 优先取名称含 `qwen3-asr` 的第一项，也接受服务只列出一个自定义模型。多个模型均不匹配时停止，未列出模型时用 `Qwen/Qwen3-ASR-1.7B`。语言为日语，结果为 JSON。支持句级 `segments`、词级 `words` 与词/字级 `timestamps` / `time_stamps`（`text`、`start_time`、`end_time`，单位秒）。词/字级时间轴结合可选 `text` 与停顿断句。只有整段文字时按整首时长生成一条字幕，缺少时长和时间轴时提示「没有时间信息」 |
| `SenseVoiceSmall` | 本机运行 | 离线识别 | 使用 2024-07-17 多语种包，识别语言设为日语 |
| Parakeet 0.6B 日语（CTC） | 本机运行 | 离线识别 | 使用 NVIDIA 日语模型的 INT8 CTC 导出版本 |

`qwen-audio-3.1-asr` 和 `Google AI Studio` 是线上模型：界面不显示地址，只保存 API Key（`Google AI Studio` 另存可选模型名），不使用地址栏里留下的内容。`Qwen3-ASR` 要填地址和口令；服务不检查口令时，填任意非空内容即可。保存听写地址时不会自动补 `/v1`；`Qwen3-ASR` 只在请求时补。

`qwen-audio-3.1-asr` 上传后的轮询每 2 秒一次，总上限 30 分钟。听写任务串行执行，服务端长期不给结果时不能让一个任务永久占住队列：超时先取消正在查询任务状态的网络请求，再把任务记为失败「听写超时，请重试」，可以手动重试。超时只针对轮询，用户点「中止」仍然是取消，任务显示「已中止」，两者不混淆。

地址是局域网、本机或 `.local` 时（只可能是 `Qwen3-ASR`），Android 17 要在请求前申请 `ACCESS_LOCAL_NETWORK`。公网地址不申请。已排队或恢复轮询的任务缺少授权时会在请求前失败，可从下载页重试并授权。判定使用 `isLocalNetworkAddress`，仅解析字面 IP、不额外发起 DNS 查询。已移除模型的偏好迁移至 `qwen-audio-3.1-asr`（不生成虚假密钥，旧模型待执行任务明确失败）。`filesDir/whisper-src/` 暂存文件保持无后缀，上传按文件头设置格式，任务结束/取消/重试后仅清理无任务引用暂存（重试优先复用原文件，其次从曲目本地文件复制）；本机模型直接读取本地文件，且 JNI 解码与 `release` 不得并发。

### Qwen3-ASR 异步接口与接入要点

- Windows 网关默认地址为 `http://<Windows 局域网 IP>:18001`，可用 `GET /health` 检查服务。模型查询及听写请求均用 `Authorization: Bearer <API_KEY>`，密钥只放在请求头。
- `POST /v1/audio/transcriptions/jobs` 用 `multipart/form-data` 发送 `file`、`model`、`language=ja`、`response_format=json`、`timestamps=true`。网关返回 `202`，包含 `job_id`、`status_url`（也可从 `Location` 读取）及 `result_url`。任务地址须指向同源服务。同一文件可复用网关中已有任务。Colab 同时只处理一个任务，其他任务占用时提交返回 `503`，应用直接提示服务繁忙。
- 每 3 秒 `GET status_url`。找到任务时返回 `200`，状态为 `queued` / `pending`、`running`、`succeeded` 或 `failed`。运行阶段包括 `preparing_audio`、`allocating`、`preparing_colab`、`uploading`、`transcribing` 和 `downloading`，上传阶段可带 `uploaded_parts` 与 `total_parts`。任务失败时读取 `error.status_code` 和 `error.detail`。
- 成功后 `GET result_url`，`200` 返回字幕 JSON（静音可能返回空字幕），`202` 表示结果尚未就绪，继续查询状态。网关最多保留 16 条成功和 16 条失败任务，保留期 15 分钟。服务重启后任务记录失效，查询可能返回 `404` / `410`。只有查询状态或读取结果时，这两个无详情的错误才提示远端任务已过期。
- 常见错误包括 `400` 请求错误、`401` / `403` 鉴权失败、`413` 文件过大、`422` 参数校验失败、`429` 请求过多、`500` / `502` 网关或转写异常、`503` 服务繁忙和 `504` 服务端超时。错误体可带字符串 `detail` 或 FastAPI 的 `{loc, msg, type}` 数组。状态查询的 `429` / `502` / `503` / `504` 可退避重试。取结果遇到 HTTP 错误直接失败。

### Google AI Studio 听写与直出双语

- **独立凭证与设置入口**：后端模型标识为 `google-ai-studio`，默认模型 `gemini-3.8-flash`（`gemini-2.5-pro` / `gemini-2.5-flash` 自动解析至最新可用模型，模型名格式非法时立即提示）。听写 API Key、可选模型名及行为选项（「一次输出日中双语」默认开启、「深度思考」默认关闭、「思考强度」默认 `medium`、「放宽安全过滤」默认关闭、「简化语气词」默认开启并在帮助中强烈建议开启）保存在独立偏好键中，与翻译侧 `TranslatePlatform.GOOGLE_AI_STUDIO` 完全隔离，保存、修改或清除任一侧均不影响另一侧。有作品资料时默认自动附带作品标题、当前音轨名、标签和简介（排除声优名单），不再单独提供开关；「设置 → 听写和翻译」中各行为开关的详细说明统一收拢到卡片右上角 `?` 帮助弹窗，保持主界面简洁。选中 `Google AI Studio` 听写且翻译侧已有可用 Key 且与当前听写输入框不一致时，设置页提供「填入翻译 API Key」按钮将翻译 Key 填入听写草稿。
- **方案 1 `endpoint` 模型名复用**：`whisper_jobs.endpoint` 与字幕 `origin.endpoint` 复用规范化地址 `https://generativelanguage.googleapis.com/models/{model}`，确保不同模型名的听写任务与生成字幕各自独立命中复用。请求「生成字幕和翻译」且开启「一次输出日中双语」时，若已存在同模型地址的纯日文生成字幕（无 `revisedCues` 且非空静音），复用校验会判定为未满足双语要求并重新生成双语字幕；仅请求「生成字幕」时仍可复用。
- **端侧直传、快速解码与流式 Silero VAD 分片封装**：
  - 时长不超过单段加尾合并上限（单语 ≤ 11 分钟、双语 ≤ 7 分钟）且体积 ≤ 16 MiB 的压缩音频（`mp3` / `m4a` / `aac` / `ogg` / `opus` / `webm`；`m4a`/`mp4` 与 `webm` 须通过容器纯音频校验且 WebM 需含 `webm` DocType）直接复用原文件流式上传，不经本地重编码且不删除原文件。
  - 需切分或转码时，未压缩 WAV（16/24/32-bit PCM 与 32-bit IEEE float）走 `WavPcmSource` 纯 JVM 快速读取路径绕过 `MediaCodec`；其余格式通过非阻塞 `AudioPcmReader` 解码并重采样为 16 kHz 音频，双声道按分块相关性混合（正相关均值混合，负相关保留能量较高声道）。
  - 分片优先由 `MediaCodec` 与 `MediaMuxer` 编码为单声道 32 kbps AAC-LC M4A 写入 `cacheDir/gemini-whisper/`；初始化失败时自动回退为 16 位 PCM WAV。单个任务内复用同一 `Vad` 实例（`Vad.reset()`）并通过内存尾部缓冲试探切点：在目标时长（单语 10 分钟、双语 6 分钟）前后各 30 秒搜索窗口内基于双声道较高 Silero VAD 人声概率选择 ≥ 200 ms 停顿或最低概率区间切分，相邻段保留重叠区并将不足尾段合并，跳过接近数字静音（峰值 ≤ 8）的分段。
  - 通过容量为 1 的协程 `Channel` 边分片边上传转录，同时按 `GeminiAudioChunker` 日志记录脱敏预处理吞吐指标。
- **Files API 断点续传、2 GiB 上限与主动 `DELETE` 清理**：每段单文件上限 2 GiB（`GEMINI_WHISPER_MAX_BYTES`）。通过 `POST /upload/v1beta/files`（`X-Goog-Upload-Protocol: resumable`、`x-goog-api-key` 请求头鉴权且禁用重定向）发起并校验同源 `X-Goog-Upload-URL` 后上传音频分段，随后轮询 `GET /v1beta/files/{id}` 等待状态变为 `ACTIVE`（总超时 5 分钟）。每段结束或任务中止均在 `NonCancellable` 上下文中主动向服务端发送 `DELETE` 清理远端文件，并删除本地分段与临时工作目录。
- **SSE 流式推理、滚动剧情接力与 `propertyOrdering` JSON Schema**：调用 `POST /v1beta/models/{model}:streamGenerateContent?alt=sse` 流式接收结果，设置 `responseMimeType = "application/json"` 与含 `propertyOrdering` 的 `responseSchema`（`cues` 在前，单语字段为 `start`、`end`、`text`；双语字段为 `start`、`end`、`japanese`、`chinese`），过滤 `thought: true` 分片，并依据思考配置调整 `thinkingConfig` 与 `maxOutputTokens`（单语 16384 / 32768；双语 24576 / 49152 / 65536）。分段连续听写时除在 `<previous_subtitles>` 附带最近最多 5 条已产出字幕外，非末段还会在顶层 schema 追加可选滚动字段 `context_summary`（150～250 字，解析时清洗并限制 350 字以内，缺失或留空不判失败），经 `<story_context>` 传递给下一段延续场景、人物称呼与专有名词译法；单段直传与已知最后一段自动省略该输出字段，中间遇静音或空字幕分段时保留原有 `<previous_subtitles>` 与 `<story_context>` 不清空；有作品资料时默认自动附带作品背景（排除声优名单）用于专有名词与称呼参考。
- **一次对话直出日中双语、语气词过滤、缺译文判失败与截断重切**：请求「生成字幕和翻译」且开启「一次输出日中双语」时，在同一次请求直接产出日文与中文并同步写入原始 `cues` 与 `revisedCues`，直接标记翻译完成（`markTranslatedIfActive`），不额外调用翻译平台与自动润色，播放页发起时同步切换显示中文。默认开启「简化语气词」时，系统提示词允许跳过无实质词义的大量连续重复语气词/喘息并精简密集重复短语；关闭时则尽量忠实保留语气重复。客户端重复循环判定按标准化字符长度区分阈值（≤ 4 字短条目需连续 ≥ 12 条或出现 ≥ 16 次且占比 ≥ 50%，常规条目维持连续 ≥ 6 条或出现 ≥ 8 次且占比 ≥ 30%），触发时仅以 `GeminiAudioTranscriber` 标签记录脱敏统计日志（不含字幕正文或路径）。双语模式下若任一条目缺失非空 `chinese` 字段则重试一次，仍缺失即判任务失败（`whisper_error_missing_translation`）。若遇输出截断（`MAX_TOKENS` / `CONTINUATION`）或重复循环且分段超过 2 分钟（`MIN_BISECT_DURATION_MS`），可在中间窗口重切为两段后重试。相邻段重叠区依据文本相似度（≥ 0.65）与时间中点去重，整条保留同一片段的日文与译文。关闭双语时仅输出日文，并在请求翻译时交由配置的独立翻译平台处理。
- **进程中断标记失败不静默重跑**：进程被系统终止后重新启动时，应用立即清理 `cacheDir/gemini-whisper/` 遗留分段，并将中断的运行中 `Google AI Studio` 任务标记为失败（`SUBTITLE_INTERRUPTED`），不静默重跑已执行过的阶段；排队任务继续等待，失败任务支持手动重试。 [Google Files API](https://aistudio.google.com/api-reference/files)

## 字幕后台任务

确认时固定曲目、引擎、实际模型和服务端点。文件暂存和哈希计算后以及写入队列前复检，授权不符时不入队。只同意下载不代表同意永久入库，DLsite 单文件请求也不会自动改为完整原始包。ASMR 和 DLsite 听写、生成字幕和清理使用来源限定的内容键，重连占位地址不用于关联。

播放页按曲目身份冻结目标。准备阶段只检查可读副本、模型、翻译配置和局域网权限，不暂存或提交音频。已有可读副本可直接使用；缺少音频时须确认入库或下载（未入库且支持 `TEMP_MEDIA_ONLY` 的在线来源在 `SubtitlePrepSheet` 默认提供「仅临时缓存生成（不入库）」与「加入音频库并下载后生成」二选一；选择临时缓存时音频下载至 `cacheDir/temp_media/` 并在 24 小时后或执行「清理缓存」时回收，不写入音频库或下载列表），云端音频上传另需本次授权。离开设置后重新检查，若已切歌则再次确认原目标。JA 切分文件与原作文件缺失分别报错，不回退到其他音轨。

听写和自动翻译使用独立执行通道：同时听写一首，原文保存成功后将 `whisper_jobs.translateStatus` 置为 `QUEUED`，释放听写位置并继续下一首。自动翻译、独立翻译和润色共用一个执行位置，等待期间保持排队，取得位置后才标为 `RUNNING`。原听写任务行显示「等待翻译」或「翻译中」，相同生成字幕指纹的翻译请求统一去重。翻译或润色失败不阻塞其他音频的听写。字幕写入仍受写锁、源字幕校验和持久化发布记录保护，网络请求不持有字幕写锁。

用户发起听写、翻译或润色时，应用启动同一个 `dataSync` 前台服务。该服务覆盖本机推理、在线上传和结果轮询、翻译及润色。需要先下载音频时，字幕服务等待音频下载服务完成，文件就绪后继续听写。确认前置下载时同时申请两个服务。下载任务绑定已入库目标，未入库曲目可在已有本地副本时直接听写。听写结束后需要自动翻译时，字幕服务继续运行到翻译和润色结束。任务期间持有部分唤醒锁，全部结束后释放并移除通知。点击通知可进入「下载与任务 → 字幕任务」。

中止一项字幕任务会取消这项任务的网络请求，本机听写在当前片段推理结束后停止。Qwen3-ASR 查询请求被取消时，不计入轮询重试。等待音频时中止听写，音频下载仍会继续。系统终止进程后，尚未开工的 `QUEUED` 听写任务保留排队，重新进入前台后接手。本机听写任务可继续执行，阿里云已提交的任务先按保存的远端编号和时间继续查询。已超过 30 分钟时，最多做一次 15 秒的查询以取回已完成结果。Android 15 及以上会对应用的 `dataSync` 服务合计计时，字幕、音频和模型下载共用额度。达到系统时限时字幕服务会结束，并将未完成的任务标为超时。 [Android 前台服务时限](https://developer.android.com/develop/background-work/services/fgs/timeout)

Qwen3-ASR 任务在查询模型前写入 `RUNNING`。收到异步任务后，应用把任务编号、同源的状态及结果路径写入现有 `remoteJobId`，并记录提交时间。进程重启后，已保存远端任务的听写优先于新上传恢复轮询，原音频暂存缺失也能查询。已超过 30 分钟时，在 15 秒内最多查询一次状态，只有状态为成功才再取一次结果。上传中断或同步回退中断的任务会标为失败，可手动重试。

对已有字幕单独发起翻译、复用听写结果后仅翻译，以及手动润色，分别在读取源字幕前登记可查看和重试的任务。发布译文时先记录待写入内容，再替换文件并完成任务。下次启动先恢复已记录的发布，再把已经开工但中断的自动翻译，以及中断的独立翻译和手动润色标为失败；尚未开工的自动翻译保留 `QUEUED`，重新进入前台后接手。服务超时或销毁时，当前服务持有的排队和运行任务登记失败，原文和已发布译文保留。`QUEUED` 复用现有字符串状态列。

### 自动翻译失败后的重试

听写完成但自动翻译失败时，任务保留为 `DONE + translateStatus = FAILED`，可直接在「下载与任务 → 字幕任务」点「重试翻译」，不必重新听写。重试与手动发起翻译共用 `TranslateCenter` 的提交锁：同时需要生成字幕写入锁和提交锁时，固定先取得 `generatedWriteLock`，再取得 `submissions`，避免两个入口在锁顺序上互相等待。

重试在事务内重新核对任务仍为 `DONE + FAILED`、翻译配置有效、源字幕文件可读且与任务记录的模型、地址和指纹一致，并确认字幕尚未翻译。若同一字幕已有进行中的自动翻译或独立翻译（`hasActiveGenerated`），返回「已有翻译任务在运行」而不是重复入队；已存在持久化发布记录的任务也不能再次提交。重试只清除摘要中 `TRANSLATION` 分段，保留听写段的进度、耗时和结果，并把 `createdAt` 更新为当前时间；新一次尝试从重置后的翻译进度开始统计，任务在字幕列表中移到较新的位置。

### 任务时间与隐藏

`whisper_jobs.createdAt` 和 `translation_jobs.createdAt` 记录任务创建或最近一次重试排队的时刻。字幕任务列表把听写、独立翻译和手动润色按 `createdAt` 从新到旧混排，时间相同时再按编号排序。重试听写、重试翻译和重新入队都会刷新 `createdAt`，因此重试后的任务排到前面。

`dismissedAt` 只用于从任务列表隐藏已结束的记录，不删除数据库行和生成字幕文件。`observeVisible()` 过滤已隐藏的行，但按指纹查找任务的 `forFingerprint()` 仍会看到它们。因此同一音频再次请求生成字幕时，仍能按内容、模型和地址命中已隐藏的完成记录并复用原有字幕，不会重复生成。删除失败任务、隐藏完成记录和重试都要避开仍被 `subtitle_publications` 引用的任务；发布中的任务不能隐藏或删除。

## 本机模型

在「设置 → 听写和翻译」选择模型，点「下载模型」并选择 GitHub 或 Hugging Face。每次下载和重试默认选中 GitHub。安装后点「保存」启用。

- **SenseVoiceSmall** 使用 `2024-07-17` 多语种 INT8 版本。GitHub 下载约 155 MiB，Hugging Face 下载及安装占用约 229 MiB。文件位于 `filesDir/sense-voice/`，已有安装继续有效。 [GitHub 发布包](https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17.tar.bz2) · [Hugging Face 固定版本](https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/tree/2365baeacb507f821a0c8120fcee3d484dba7a07)
- **Parakeet 0.6B 日语（CTC）** 使用 `sherpa-onnx-nemo-parakeet-tdt_ctc-0.6b-ja-35000-int8`。GitHub 下载约 467 MiB，Hugging Face 下载及安装占用约 625 MiB。文件位于 `filesDir/parakeet-tdt-ctc-0.6b-ja/`。 [GitHub 发布包](https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-nemo-parakeet-tdt_ctc-0.6b-ja-35000-int8.tar.bz2) · [Hugging Face 固定版本](https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt_ctc-0.6b-ja-35000-int8/commit/bef18eb066808c90bd0f5df5be685767b0732de8)
- **下载和删除**。GitHub 归档边下边解，Hugging Face 逐个下载 `model.int8.onnx` 和 `tokens.txt`。校验完整性后发布模型目录。下载可取消，重试从头下载。删除前需确认，对应模型有排队任务或仍在推理时需先中止并等待当前片段结束。
- **后台下载**。用户确认来源后启动 `dataSync` 前台服务，覆盖下载、校验和安装。切换页面、按 Home 或熄屏时可继续。设置页和通知共享进度，均可取消对应模型。通知权限被拒绝时仍可在设置页操作。所有任务结束后服务退出。进程被强制停止后需手动重试。
- **推理与分段**。两个模型都用 sherpa-onnx 在 arm64 设备的 CPU 上推理。MediaExtractor 和 MediaCodec 将音频逐块解码并重采样为 16 kHz，送入识别器的单声道片段最多 28 秒。Parakeet 以 512 个采样点为单位读取 Silero 人声概率，检测状态随音频连续推进。双声道分别检测并取较高概率，约 250 毫秒确认起声，500 毫秒静音结束语音。识别前以核心语音范围判断声道，相关度达到 0.65 时平均混合，否则使用能量较高的一侧。中止在当前片段推理结束后生效。
- **Parakeet 音频交界**。自然语音段两端最多保留 200 毫秒上下文。核心段上限 26 秒，切分时回看 4 秒，优先在最长的短静音中点切开，其次选连续三个窗口的平均人声概率最低且不超过 0.35 的位置。缺少候选时，切点两侧各额外保留最多 800 毫秒供相邻识别段使用。拼接时按文字和时间匹配重叠内容，各保留一份。匹配不明确时按切点分配文字。重叠段时间戳无效或文字片段拼不回识别全文时，只重识别该段的核心范围。仍无法取得可靠时间时保留识别全文及核心起止时间。
- **Parakeet 字幕**。词片段时间换算到整首音轨后再组织字幕，允许一条字幕跨识别段。句末标点或至少 480 毫秒的空隙触发换条。超过 6 秒或 40 个非空白字符时，往回 1.5 秒优先选择最近的逗号、顿号或分号，其次选至少 240 毫秒的空隙。回退后前一条至少 1 秒且 6 个非空白字符。没有合适的断点时继续保留当前句子。原文标点随字幕保留。
- **字幕复用**。本机任务的 `endpoint` 为空。生成文件按音频指纹存放，并记录生成模型和地址。重新请求时按文件中的信息判断是否复用，旧文件沿用已完成任务记录。翻译保留生成信息，自动翻译仍使用配置的在线平台。用户在播放页选择「重新生成」时，任务保存 `forceRegenerate = true`，即使内容、模型和地址相同也跳过复用并重新听写。

Parakeet 由 NVIDIA 创建，sherpa-onnx 将其 CTC 分支导出为 ONNX 并量化为 INT8。模型采用 CC BY 4.0 许可。 [NVIDIA 原始模型及许可](https://huggingface.co/nvidia/parakeet-tdt_ctc-0.6b-ja#licence) · [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) · [sherpa-onnx 导出说明](https://k2-fsa.github.io/sherpa/onnx/pretrained_models/offline-ctc/nemo/japanese.html)

## 日文字幕校对与翻译

翻译平台限定千问 AI 平台、DeepSeek 和 Google AI Studio，地址固定、密钥与模型名按平台独立保存；平台地址、默认模型及思考参数集中于 `data/TranslatePlatforms.kt`（修改时保留平台字段差异），思考内容不写入字幕（OpenAI 兼容平台不取 `reasoning_content`，Google AI Studio 过滤 `thought: true` 分片）。Google AI Studio 使用原生 `POST /v1beta/models/{model}:generateContent`（`x-goog-api-key` 请求头鉴权且禁用重定向），默认模型 `gemini-3.8-flash`，请求省略 `temperature`、`maxOutputTokens` 含思考 token（关闭思考 16384 / 开启思考 32768）；已下线的 `gemini-2.5-pro` / `gemini-2.5-flash` 会自动解析至 `gemini-3.8-flash` / `gemini-3.5-flash-lite`，Gemini 3 / 4 不支持彻底关闭思考（关闭发 `thinkingLevel: "low"`，开启支持 `low` / `medium` / `high`），仍在服役的 `gemini-2.5-flash-lite` 等 2.5 模型使用 `thinkingBudget`（关闭为 0，开启对应 1024 / 8192 / 24576）。「设置 → 听写和翻译 → 翻译行为选项」在启用 Google AI Studio 时提供默认关闭的「放宽安全过滤」开关，开启后显式对 4 项可调分类附加 `BLOCK_NONE`（关闭时不发送阈值，沿用平台默认策略）；遇到安全拦截、`401` / `403` / `400 API_KEY_*` 鉴权失败或 `429` 限流时分别提示对应错误。

生成字幕后的自动翻译和对现有字幕发起的翻译共用处理流程。「设置 → 听写和翻译 → 翻译行为选项」提供独立的「日文校对」和「语义合并」开关（默认均关闭，仅对日文字幕生效）：

- **两者均关闭（默认）**或明确为其他语言：使用逐条行协议，每批最多 40 条，不校对原文、不合并条目。
- **仅开启「日文校对」**：每批最多 20 条，字幕 JSON 每条仅含 `id` 和 `text`，校对并逐条翻译，禁止合并（返回多条合并触发结构错误）。
- **仅开启「语义合并」**：每批最多 20 条，模型返回合并分组 `source` 与译文 `chinese`，App 按 `source` 范围确定性拼接原始日文（不改写原文）。
- **两者均开启**：每批最多 20 条，模型同时完成校对、语义合并与翻译。

有作品资料时，日文校对（含结构重试和合并调优）、自动润色和手动润色默认将作品标题、当前音轨名、标签及短／长简介作为背景传给翻译平台，最多 2000 字符，排除声优名单。背景用于统一人物名、称呼和用词，字幕内容以原文为准。逐条翻译和仅语义合并的阶段均不附带背景。翻译与润色分批发送时，第二批起会在 `<previous_subtitles>` 只读参考区块附带上一批最近最多 6 条已处理原文与译文，以保持人物称呼、代词与语气连贯，不影响原有编号输出与 `<work_context>` 前缀顺序。「设置 → 听写和翻译 → 翻译行为选项」另提供默认关闭的「简化语气词」开关，开启后会在日文校对/合并、逐条翻译与润色提示词中附加精简冗余重复语气词的约束（保留全部编号与非空译文，不改变原文语义）。

旧库作品没有简介且能确认带前缀的作品号时，使用 DLsite 公开的 `product.json` 和作品网页静默补查，无需登录凭证。取得简介后，补齐 `folders.workMeta` 中缺失的字段。每个任务最多解析一次背景，接口超时或失败时沿用已有资料；写回失败时本次仍可使用取得的简介。没有可用作品资料时照常处理字幕。

启用「语义合并」时，合并限制为软限制，按听写模型区分：`qwen-audio-3.1-asr`和 `google-ai-studio`（在线整句级长条目）每条合并最多 2 条、跨度最多 18 秒；其他模型最多 4 条、跨度最多 12 秒；合并后日文和中文各最多 80 个非空白字符，单条输出不限字数。App 按时间轴给出参考分组（不限制条间空隙——语义合并常跨长停顿，跨度上限已限制合并字幕覆盖的静音长度），并对自身时长或字数已超限的条目标记 `lock`，禁止模型将其与前后合并。字幕 JSON 每条只含 `id`、`group`、`text` 和可选 `lock`，不含时间戳。模型确属同一句的相邻条目可合并，参考分组内优先、确属同一句时也可跨相邻组；返回 `captions` 数组，`source` 编号连续且按顺序覆盖全部源条目，不能把一条原条目拆进两条输出。结构合法（JSON 可解析、编号连续全覆盖、不违规合并、启用校对时日文非空、中文非空）是硬要求；条数、跨度、字数、`lock` 为软限制，违规不拒绝交付，而是收集成可执行反馈。「自动修正合并格式」开关（仅在开启「语义合并」时显示，默认关闭）打开后软违规时附上一次返回与具体违规项，让模型只拆分违规组修正一次；关闭或修正后仍违规则直接交付字幕。启用任一项日文结构化选项时，每批最多 2 次请求（首次 + 一次后续：结构损坏盲目重试，或软违规定向调优），结构损坏重试后仍失败则任务失败，错误详情附具体结构原因和模型返回的裁剪片段（地址已清洗，最多 1500 字符）。服务请求失败时可在详情查看 HTTP 状态码。请求显式设置 `max_tokens`（思考开启时更高），返回被截断时错误信息单独标注。解析容忍任意位置代码围栏和前后杂文，提取首个配平 JSON 对象。

千问 AI 平台在执行结构化日文翻译（开启「日文校对」或「语义合并」，含合并修正请求）时，附带 OpenAI 兼容的 `response_format`（`type: "json_schema"`、`name: "subtitle_captions"`、`strict: true`；仅语义合并时省略 `japanese` 字段；开启思考时若接口返回 HTTP `400`，自动去掉 `response_format` 回退重试一次），逐条行协议翻译与润色不附带该字段。结构化日文翻译提示词约束中文译文中的引号统一使用 `「」`，若 JSON 字符串内确需保留半角双引号 `"` 须转义为 `\"`。

全部批次完成并校验后保存。生成字幕文件保留 `origin`、可选 `language` 和原始 `cues`，在 `revisedCues` 中保存显示用的双语结果。现有字幕的 `extra-*.json` 翻译覆盖记录原字幕文字与时间轴的 `sourceFingerprint`，匹配时才应用。旧字幕继续可读。合并条目记录 `sourceCount`；润色不再按合并条目字数硬拒绝（字数为软限制）。自动润色在保存前执行，失败时使用初译。手动润色只更新中文。

双语生成字幕支持在播放页字幕全文「更多」菜单及「已下载文件 → 字幕」预览弹窗中单独删除某一种语言（存在待发布记录或进行中任务时拒绝操作）：

- **单独删除中文字幕**：移除 `revisedCues` 并恢复原始听写 `cues`，将对应已完成 `whisper_jobs` 的 `translateStatus`、`translatedAt` 及摘要中的 `TRANSLATION` 分段重置，同时清理非活跃 `translation_jobs`，保留听写结果并允许重新翻译；外挂/B 站字幕带翻译覆盖时仅删除 `extra-*.json` 覆盖文件与非活跃翻译任务，不动原字幕。
- **单独删除原文字幕**（仅听写生成字幕）：从 `displayCues` 提取译文写入 `cues`、清除 `revisedCues` 并写入 `"language": "zh-Hans"`，保留 `origin` 与听写 `DONE` 状态；加载后不再显示翻译入口也不触发自动翻译，如需原文可重新生成字幕。


## 任务进度与摘要

`AppGraph.taskProgress` 为进程级共享实例，按 `TaskKey(kind, id, child)` 管理内存进度。任务开始生成尝试标识，传输回调另带阶段标识；旧尝试和旧阶段回调不能更新当前统计。阶段变化立即发布，字节、耗时和处理量由单一 1 秒采样器发布，无排队或运行任务时停止采样。现有 DB 字节和本机听写进度回写保留，不增加逐秒统计写库。

播放页按当前队列条目的入库曲目编号、远端音轨身份、本地路径及已加载字幕的音频指纹观察听写任务。只有字幕所属队列条目一致时才使用指纹。观察 `content:` 音频时仅推导暂存路径，匹配过程不会写入任务或复制文件。

千问文件听写依次报告上传凭证、上传、提交、远端 `PENDING` / `RUNNING` / `UNKNOWN`、取结果和保存；恢复 `remoteJobId` 时跳过上传，只统计本进程恢复后的运行段。沿用 2 秒轮询和 30 分钟超时。

Qwen3-ASR 显示模型查询、向网关上传、提交、远端排队或当前运行阶段、取结果和保存。远端上传阶段以有效的 `uploaded_parts` / `total_parts` 显示进度，阶段切换后清除分块计数，保留手机向网关上传的字节数和耗时。轮询遇到网络断开或可重试状态码时，显示远端状态未知，并按 3、5、8、10 秒退避重试。取结果时只有网络错误会退避重试。两种 GET 共用从提交时刻起算的 30 分钟预算。异步提交和同步回退都使用一次性上传请求体，并关闭重定向和连接失败自动重试。上传计数只统计文件请求体。可重放的上传（如云端临时存储上传）在重定向重发时仍会复位逻辑位置与速率窗口，并继续累计实际发送的字节。

本机回调携带 `OfflineTranscriptionProgress(processedMs, totalMs, detail)`，以输入时间轴推进，SenseVoice 静音检测期间仍上报，Parakeet 双声道每个输入块只计算一次。未知总时长不显示百分比或 ETA。翻译按输入条数计算，日文开启校对或语义合并时 20 条、其余情况 40 条一批；结构重试和定向修正不重复增加完成量，当前批次计时包含后续请求。润色按有译文条目重新分批，每批 40 条；自动润色失败在摘要中标记保留初译。

数据库 20 在三张任务表增加可空 `progressSummary`，以 kotlinx.serialization 保存分段 JSON。数据库 22→23 为 `downloads`、`whisper_jobs` 和 `translation_jobs` 增加可空 `dismissedAt`，并为听写和独立翻译任务增加可空 `createdAt`；迁移不设置 SQL `DEFAULT`。数据库 23→24 新增 `track_subtitles` 曲目字幕绑定表（`trackId` 唯一外键级联删除，`fileId` 可空外键级联删除，包含 `kind`、`fileId`、`uri`、`treeUri`、`displayName`、`offsetMs`、`updatedAt`），为 `translation_jobs` 增加可空 `targetKind`、`outputFilename`，为 `whisper_jobs` 增加可空 `forceRegenerate`；三个新增可空列同样不设置 SQL `DEFAULT`，新装与升级结构一致。听写段和自动翻译段合并保存，B 站字幕为下载任务独立子段；重试听写会清空整个摘要，重试自动翻译只清除 `TRANSLATION` 分段并保留听写段的进度、耗时和结果。检查点仅在阶段和终态写入，历史 NULL 不补算耗时。启动时先恢复字幕发布，再登记中断翻译的结果；已恢复发布的摘要与最终成功或保存失败一致。摘要不保存凭证、临时媒体地址和每秒时间线。

非生成字幕的翻译及手动润色覆盖写入 `filesDir/subtitles/` 下的 `extra-*.json`，文件名按曲目身份确定（`track:`、`url:`、`path:`、`queue:` 或 B 站 `bili:`），不同来源与曲目互不覆盖。覆盖文件保存原字幕文字和时间轴的 `sourceFingerprint`，仅当当前字幕与记录一致时应用；生成字幕文件则保留 `origin` 与 `revisedCues`。

## 字幕加载与交互约束

- `SubtitleSelection.displayMode` 支持原文、译文和双语；译文为空或与原文相同时不重复。字号与行距分别由 `readerFontScale` 和 `readerLineSpacing` 提供。
- `CurrentSubtitles.nudgeOffset/resetOffset` 以未偏移的显示字幕为基准，按内容键及绑定目标摘要、生成指纹或自动字幕指纹隔离写入。独立偏移优先，旧绑定偏移只作回退；归零保存显式 0。调轴不重新下载字幕。
- 桌面窗口及通知共享 `SubtitleDisplayPreferences.desktop`；`showUnlockHint` 表示已启用并锁定，应用内可直接调 `unlockDesktop()`。

- 字幕加载优先按已入库曲目的 `track_subtitles` 手动绑定读取（支持作品文件、外部持久授权 URI、应用内导入副本、强制生成字幕或明确关闭），无绑定时自动匹配生成字幕、作品跨目录同源字幕及受「作品跨来源借用字幕」（`crossSourceFallback`，默认开启）控制的其他来源字幕，并支持毫秒级时间轴微调（`offsetMs`）与强制重新生成（`forceRegenerate`）；未入库曲目不支持手动关联。
- Japanese ASMR 在线音轨、整作和各切分章节用各自的稳定地址匹配翻译覆盖文件及去重翻译任务。整作和切分章节也用稳定地址匹配听写。旧版整作翻译任务重试时，源指纹一致则把旧曲目文件名迁移为稳定地址文件名。发布或删除覆盖文件时同步清理同一源指纹的旧曲目译文。听写读取已发布的本地副本。切分章节缺失时提示重新切分或下载整作，整作音频缺失时提示重新下载整作。
- 字幕按钮仅在字幕就绪、无当前句子且结果不是「没有听出人声」时显示；句间空隙不触发按钮显示。
- 字幕全文列表点击句子后跳转至句子起始时间并保留列表页；播放页当前句用于打开全文列表；顶栏菜单支持切换/选择字幕、重新生成、解除手动关联及仅删除生成字幕。
- 字幕阅读器支持曲内关键词检索高亮与跳转至通用 `SubtitleSearchSheet`（仅检索本地/离线与已生成字幕，结果已含偏移），长按字幕行可快速收藏本句、开启 A-B 区间循环或进入多句片段选择。
