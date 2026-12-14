# Agent Kit · 智能体和模型设置

这套源码可以单独运行，也可以把设置页、聊天页或侧栏接入已有的 Vue 3 项目。后端使用 Java 21、Spring Boot 和 MySQL 8.4。示例无需启动映语、Redis、语音识别服务或桌面程序。

## 获取源码

已拿到压缩包的项目直接在解压后的 `agent-kit` 目录启动。维护 LearningCenter 时，在仓库根目录运行以下命令之一，可从当前版本导出新的独立源码。需要 Python 3.9 以上，目标路径必须尚不存在。

```sh
python3 agent-kit/export.py ../AgentKit
python3 agent-kit/export.py ../AgentKit.zip
```

仓库中的 `template/` 只保存独立版的入口和替换件。导出脚本从原项目选取聊天、设置、模型服务、异步任务、组件、样式和表结构，组合成完整工程。压缩包不含账户数据、密钥、媒体、依赖缓存或构建产物。

## 本机快速启动

准备 JDK 21、Maven 3.9、Node.js 22、Docker Compose v2 和 OpenSSL。以下命令适用于 macOS、Linux 和 WSL。在独立工程根目录打开两个终端。

**终端一** 生成仅供本机使用的随机凭据，启动专用 MySQL 和后端。

```sh
umask 077
if [ ! -f .env ]; then
  printf 'DB_PASSWORD=%s\nAI_ENCRYPTION_KEY=%s\nAGENT_DEMO_PASSWORD=%s\n' \
    "$(openssl rand -hex 20)" "$(openssl rand -base64 32)" "$(openssl rand -hex 20)" > .env
fi
set -a
. ./.env
set +a
docker compose up -d --wait
cd backend
mvn spring-boot:run
```

**终端二** 启动前端。

```sh
cd frontend
npm ci
npm run dev
```

1. 打开 [本机聊天页](http://127.0.0.1:5173/agent)，浏览器询问时用户名填 `1`，密码填本机 `.env` 中的 `AGENT_DEMO_PASSWORD`。若端口被占用，用 Vite 输出的地址。
2. 输入 `/time` 或「现在几点」，无需配置模型即可验证会话、工具和批准流程。刷新后仍可在左侧找到聊天。
3. 进入「模型设置」，添加 OpenAI 兼容供应商，测试连接，启用有文本能力的模型。回到顶部「刷新模型」，选择默认模型和思考强度，保存后新建对话。已有聊天可以在输入区切换模型。图片还需要视觉能力。
4. 发送普通问题，尝试附加带文字层的 PDF、DOCX、文本或图片，也可输入 `/doc 根据这些要点整理一份会议纪要……` 生成可下载的文档。在「模型用量」中查看调用记录。对话和附件会保存到数据库，模型请求会把相应内容发给所选服务，请先确认资料可以发送。

在两个终端中分别按 Ctrl+C 停止开发进程。在工程根目录执行 `docker compose down` 停止数据库并保留数据卷。下次启动继续使用同一个 `.env`。不要把该文件加入版本控制。

## 接入现有项目

| 需求 | 入口和接入方式 |
| --- | --- |
| 只用配置页 | `frontend/src/index.ts` 导出 `AgentSettings`（默认偏好、供应商、模型、绑定和用量）、`ProviderSettings` 和 `ModelUsagePanel`。独立使用供应商页时传 `:recognition="false"` 隐藏映语的语音识别设置。 |
| 嵌入完整聊天 | 参照 `frontend/src/main.ts` 注册 Pinia、路由和样式。照 `App.vue` 在挂载页面前调用 `useAgentSession().load()`，挂载 `AgentSidebar` 和 `AgentPage`。保留 `/agent/:chatId?`、`/settings/ai?view=provider`，改路径时同步调整组件内链接。 |
| 自定义聊天外观 | 可分别取用 `AgentThread`、`AgentComposer`、`AgentComposerBox`、`AgentMarkdown`、`useAgentChats` 和 `useNotices`。全局样式在 `styles/index.css` 与 `styles/touch.css`，嵌入已有站点时注意重置样式和主题变量。 |
| 接入已有后端 | `frontend/src/api/http.ts` 使用同源 `/api/v1`，开发环境代理到 127.0.0.1:8180。反向代理要放行事件流并关闭流式响应缓冲。参考 `AgentEndpoints`、`AgentChatController`、`ProviderController`、`ModelUsageController` 和 `TaskController` 的请求与响应。 |
| 添加项目工具 | 在后端注册 `ChatTool`，在 `frontend/src/features/agent/workspace.ts` 配置快捷提示和可选的业务适配器。界面不依赖映语资料库。 |

在 Vue 项目中可以按下例引入组件，路径相对于导出工程的 `frontend/src`。需要先按示例初始化会话、路由和通知区。

```vue
<script setup lang="ts">
import { AgentSettings, AgentPage } from './index'
defineProps<{ settings: boolean }>()
</script>

<template>
  <AgentSettings v-if="settings" />
  <AgentPage v-else />
</template>
```

### 加入一个工具

在 `backend/src/main/java/io/lingua/workspace/ai/` 添加 `CountCharacters.java`，重启后端后发送 `/count 你好`，应返回 2。

```java
package io.lingua.workspace.ai;

import org.springframework.stereotype.Component;

@Component
class CountCharacters implements ChatTool {
    public String name() { return "count"; }
    public String label() { return "统计字数"; }
    public boolean readOnly() { return true; }
    public String execute(long userId, String argument) {
        return "字符数 " + argument.codePointCount(0, argument.length());
    }
}
```

工具名唯一，使用小写字母开头，最多 40 个小写字母、数字或下划线，`doc` 为保留名。可实现 `matches(String request)` 识别自然语言，匹配时收到完整原句。多个工具匹配时需要明确指定命令。默认按写操作处理，批准前不会执行；只读工具在 ASK 模式下也要确认。操作实际数据时必须按传入的 `userId` 校验归属，校验参数，外部写入要处理重试和幂等。

独立版的 `ChatWorker` 只根据当前用户输入派发已注册工具，模型回复、历史消息和附件内容不能直接执行操作。普通问答走流式模型调用。映语的多步规划、资料库、字幕、学习计划、文件桥接和阅读侧栏等源码放在 `reference/` 供移植，未接入示例数据库或独立版编译。迁移这些能力时需替换相应的业务服务、数据表和客户端授权逻辑。

## 部署前要替换的部分

- `DemoSecurity` 使用单用户 HTTP Basic 登录，默认只监听回环地址。上线前接入宿主登录，保持 `Principal.getName()` 是经过认证的数字用户 ID，并提供 `GET /api/v1/auth/csrf` 的 token 和 headerName。不要信任客户端自行提交的用户 ID。
- 默认数据库地址为 `127.0.0.1:13306/agent_kit`，用户为 `agent_kit`。可用 `DB_URL`、`DB_USER`、`DB_PASSWORD` 指向另一个专用空库。Flyway 的 `V1__agent.sql` 会创建演示用户 1。接入现有库时先适配用户表、外键、偏好和任务表，并分配独立的迁移版本，避免直接在业务库运行示例脚本。
- `AI_ENCRYPTION_KEY` 是 Base64 编码的 32 字节密钥。单独保管并备份，随意替换会导致原模型凭据无法解密。若要连接本机 Ollama，可在启动后端前设置 `AI_LOCAL_OLLAMA_URL=http://127.0.0.1:11434/v1`。只对可信的私网供应商按需配置 `AI_ALLOWED_PRIVATE_HOSTS`。
- 前端生产构建运行 `npm run build`。通过 HTTPS 提供 `frontend/dist`，配置路由回退和 API 转发。示例 Vite 服务仅供本机开发。

## 回归检查

在独立工程根目录运行以下命令。后端集成测试使用 Docker 中的临时 MySQL 和模拟模型服务，无需真实供应商密钥。

```sh
(cd backend && mvn test)
(cd frontend && npm ci && npm test && npm run build)
```

维护共享源码时，每次从仓库重新导出到新目录并执行这些检查。依赖版本变化时同步更新 `agent-kit/template/frontend/package-lock.json`。新增共享服务、表或组件依赖时同步检查导出清单和迁移组合。
