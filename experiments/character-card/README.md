# AI 人物卡 · M0 字典规则演示

不改 legado 原生代码，用一条字典规则跑通「正文划词 → AI 人物卡片」的完整交互。
正式版（书籍上下文、阅读进度、关系图谱）将由原生模块实现（M1+），见根目录可行性分析与实施计划。

## 文件说明

| 文件 | 作用 |
|---|---|
| `urlRule.js` | 规则 URL 脚本：拼出 OpenAI 兼容的 POST 请求（改这里填 API Key） |
| `showRule.js` | 结果提取脚本：从返回 JSON 中取出 `choices[0].message.content` 并清洗 |
| `build.mjs` | 打包生成可导入的 `character-card.dictrule.json` |
| `character-card.dictrule.json` | 生成物，直接导入 legado 使用 |
| `mock-openai.mjs` | 本地 mock 服务，手机联调不消耗 token；`GET /rule.json` 可取 mock 版规则 |
| `test-rule.mjs` | 离线自检：模拟 legado 的 AnalyzeUrl 流程验证整条链路 |
| `dev/` | 真机联调辅助：样书、SQL 生成器、`device-setup.sh` 一键注入并打开阅读页 |

## 快速开始

1. 编辑 `urlRule.js` 顶部的 `conf`：

   ```js
   var conf = {
     baseUrl: 'https://api.deepseek.com', // 不含 /chat/completions
     apiKey: 'sk-REPLACE_ME',
     model: 'deepseek-chat',
     temperature: 0.3
   };
   ```

2. 生成规则文件：

   ```
   node build.mjs
   ```

3. 导入 legado：`我的 → 字典规则 → 右上角菜单 → 导入`，选择 `character-card.dictrule.json`
   （也支持粘贴 JSON 文本或填写文件 URL）。

4. 阅读时选中人名或含人名的整句 → 弹出菜单点「字典」（默认在前 5 项内）→ 切到「AI人物卡(演示)」Tab。

## 本地联调（推荐，零成本验证链路）

```
node mock-openai.mjs 18080
```

把 `conf.baseUrl` 改为 `http://电脑局域网IP:18080`，重新 `node build.mjs` 并导入。
选中任意文字，卡片会回显 mock 收到的选中文本，证明整条链路通畅；换回真实服务即由大模型生成。

## 真机一键联调（debug 包）

设备已连 adb、debug 包已构建时，在仓库根目录执行：

```
BASE_URL=http://127.0.0.1:18080 API_KEY=mock OUT=character-card.mock.dictrule.json node build.mjs
node dev/gen-sql.mjs
bash dev/device-setup.sh
```

会完成：安装 debug 包（`io.legado.app.debug`，与原版并存）→ 预置隐私协议 →
首启建库 → 注入 mock 规则与一本样书（`dev/sample-book.txt`，内容原创）→
`adb reverse tcp:18080` → 直接打开阅读页。长按选中人名 → 菜单「字典」→ 首 Tab 自动请求 mock。

## 离线自检

```
node test-rule.mjs
```

模拟 legado 的解析流程：执行 urlRule JS → 按首个 `,{` 拆分 URL 与请求选项 → 校验 POST
头与请求体（含引号、反斜杠等特殊字符）→ 请求 mock → 执行 showRule 提取 HTML（含代码围栏
剥离与非 JSON 兜底）。改完脚本建议先跑一遍。

## 常见 OpenAI 兼容服务

| 服务 | baseUrl 示例 | model 示例 |
|---|---|---|
| DeepSeek | `https://api.deepseek.com` | `deepseek-chat` |
| 通义千问 | `https://dashscope.aliyuncs.com/compatible-mode/v1` | `qwen-plus` |
| Kimi | `https://api.moonshot.cn/v1` | `moonshot-v1-8k` |
| Ollama（本机） | `http://192.168.x.x:11434/v1` | `qwen2.5:7b` |
| vLLM 等自建 | `http://ip:port/v1` | 部署的模型名 |

## 已知限制

- 字典规则拿不到书籍、章节与阅读进度，「当前状态 / 关系」只能基于选中的文字推断，
  这是演示版的最大短板，正式版由 M1 原生模块解决。
- 每次划词直接调用 LLM，无缓存、无流式，默认超时 60s。
- 非流式请求；返回内容由 `Html.fromHtml` 渲染，故 prompt 限定只用简单标签。
- API Key 以明文存在规则里，请勿分享该 JSON；建议为演示单独申请低额度 Key。
