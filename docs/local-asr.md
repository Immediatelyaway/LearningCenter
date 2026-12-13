# 本地字幕识别

## 启用

识别服务由 Docker Compose 运行在部署机器上。默认使用约 60 MB 的多语言量化 Whisper Base 权重，通过 CPU 推理。前端无需 API Key。上传到学习平台的视频仍遵循原来的存储配置，识别时服务端提取音频，只把待识别的音频发送给同一部署内的 Whisper 容器。

从项目根目录执行。首次启动前创建 `deploy/.env` 并设置数据库密码。具体步骤见 [README](../README.md)。

```bash
export WHISPER_IMAGE="$(./scripts/whisper-image.sh)"
export WHISPER_MODEL_FILE="$(./scripts/download-whisper-model.sh)"

docker compose --env-file deploy/.env \
  -f deploy/compose.yaml -f deploy/compose.asr.yaml \
  up -d --build --wait
```

下载脚本校验上游公布的 SHA-256。默认权重存在于项目的 `models/` 目录，可以把目录路径传入脚本，或为 `WHISPER_MODEL_FILE` 提供其他可读的绝对路径。仓库排除模型权重。镜像脚本根据 Docker 运行架构选择固定的 CPU 镜像摘要，支持 ARM64 和 AMD64。可用 `WHISPER_THREADS` 控制 CPU 推理线程数，默认 4。

工作台的识别入口会显示本地引擎。原文时间戳由模型推理生成。准确率取决于录音质量、语言、口音和专业词汇，导入字幕与人工编辑流程仍可用。

## 运行方式

Whisper 容器使用独立内部网络和只读权重，公开 Web 端口仍由 Nginx 提供。Spring Boot 在该内部网络上调用 `http://whisper:8080/inference`。在已有受信部署中，也可以直接给后端设置 `ASR_WHISPER_URL` 为对应完整接口地址，并设置 `ASR_WHISPER_MODEL` 显示名称。

模型与运行时来源见上游文档。[whisper.cpp](https://github.com/ggml-org/whisper.cpp) · [Base Q5 权重与 SHA-256](https://huggingface.co/ggerganov/whisper.cpp/blob/main/ggml-base-q5_1.bin)

## 运行自检

本机 Docker ARM64 环境已用合成语音验证。5.0 秒英文语音的推理 HTTP 耗时约 2.03 秒，生成含秒级起止时间的字幕。6.0 秒中文语音耗时约 2.71 秒，生成了字幕并出现一处近音误识。以上为两个短样本的自检结果。

## 在学习工作台复验

准备一段含清晰短句、长度约 5–10 秒的 MP4。用自己录制的片段即可。测试会创建临时账户，上传样片，并检查识别成功后的字幕文本是否包含指定短语。

```bash
cd frontend
npm ci
npx playwright install chromium

PLAYWRIGHT_BASE_URL=http://127.0.0.1:8080 \
REAL_ASR_E2E_VIDEO=/absolute/path/lesson.mp4 \
REAL_ASR_E2E_EXPECT='english language lesson' \
  npm run test:e2e -- --grep 'Whisper transcribes'
```

将 Web 地址、视频绝对路径和英文短语替换为实际测试数据。识别用例要求 Whisper 容器已启动。

## 画面识别与模型校对

Compose 后端镜像包含 Tesseract 及 English、简体中文语言包。可在「字幕识别」选择「画面文字识别」，识别烧录在指定画面区域内的字幕。默认扫描画面底部约三分之一，每 0.5 秒取一帧。也可改为中部或顶部，以及每秒 1、2 或 4 帧。连续一致的文字合为一条。弱对比、复杂背景和很短的字幕需要人工核对。单独启动 JAR 时安装 FFmpeg、Tesseract 和对应语言包，再设置 `ASR_OCR_ENABLED=true`。可用 `ASR_TESSERACT_BIN` 指定可执行文件。

「智能校对」在本地 Whisper 输出后调用已配置的文本模型。模型逐条返回校对后的原文，保留字幕时间轴。需要译文时可再选择翻译模型。校对和翻译失败时，可在任务中心重试，已经生成的字幕保存在同一轨道中。

## 供应商语音模型

在「AI 供应商」添加 OpenAI 兼容服务，添加带「语音识别」能力的模型。在「用途绑定」选为默认语音模型，再到「识别设置」将首选语音引擎设为「供应商语音模型」。视频工作台也可为单次任务选择模型。供应商须支持分段时间戳的 `verbose_json`，例如 OpenAI 的 `whisper-1`。实际使用该模式时，所选范围的音频会发给供应商。[OpenAI 转录接口](https://developers.openai.com/api/reference/resources/audio/subresources/transcriptions/methods/create/)

测试目标可选择「带时间戳音频」，后端用一秒静音检查接口返回格式。端到端模拟服务在 `frontend/tests/e2e/fixtures/timed-asr-provider.mjs`，启动后监听 18181。将 `TIMED_ASR_FIXTURE_URL` 指向后端可访问且明确允许的隔离测试地址，包括路径 `/v1`，即可运行供应商识别用例。该服务只用于测试。
