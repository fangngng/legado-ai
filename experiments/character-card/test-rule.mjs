// 离线验证规则连通性（不依赖 legado、不消耗 token）
// 模拟 legado 的 AnalyzeUrl 流程：跑 urlRule JS → 拆 URL 与选项 → POST mock 服务 → 跑 showRule JS
import { readFileSync } from 'node:fs'
import http from 'node:http'
import assert from 'node:assert/strict'
import { fileURLToPath } from 'node:url'
import { dirname, join } from 'node:path'

const dir = dirname(fileURLToPath(import.meta.url))
const rule = JSON.parse(readFileSync(join(dir, 'character-card.dictrule.json'), 'utf8'))

assert.ok(rule.name, '缺少 name')
assert.ok(rule.urlRule.startsWith('<js>') && rule.urlRule.endsWith('</js>'), 'urlRule 需为 <js> 块')
assert.ok(rule.showRule.startsWith('@js:'), 'showRule 需为 @js 规则')

const urlJs = rule.urlRule.slice(4, -5)
const showJs = rule.showRule.slice('@js:'.length)

let lastRequest = null
const server = http.createServer((req, res) => {
  let body = ''
  req.on('data', (c) => (body += c))
  req.on('end', () => {
    lastRequest = { method: req.method, headers: req.headers, body }
    res.setHeader('Content-Type', 'application/json; charset=utf-8')
    res.end(JSON.stringify({
      choices: [{ message: { content: '<h3>模拟人物卡</h3><ul><li>角色A</li></ul>' } }]
    }))
  })
})
await new Promise((r) => server.listen(0, '127.0.0.1', r))
const port = server.address().port

// 1. 跑 urlRule（用 eval 模拟 Rhino script.exec 的完成值语义）
function buildRequest(key) {
  return eval(urlJs)
}
const testKey = '韩立说："道友请留步"，然后\\转身'
const rawUrl = buildRequest(testKey)

// 2. 模拟 AnalyzeUrl.paramPattern = /\s*,\s*(?=\{)/ 的首个匹配
const m = rawUrl.match(/\s*,\s*(?=\{)/)
assert.ok(m, 'URL 与请求选项之间需要逗号分隔')
const urlPart = rawUrl.slice(0, m.index)
const optionJson = rawUrl.slice(m.index + m[0].length)
assert.equal(urlPart, 'https://api.deepseek.com/chat/completions')

// 3. 模拟 UrlOption 解析
const option = JSON.parse(optionJson)
assert.equal(option.method, 'POST')
assert.equal(option.headers['Content-Type'], 'application/json')
assert.ok(String(option.headers['Authorization']).startsWith('Bearer '))
const payload = JSON.parse(option.body)
assert.ok(payload.messages[0].content.includes(testKey), '选中文本应原样进入 prompt（含引号与反斜杠）')

// 4. 发起请求
const resp = await fetch(`http://127.0.0.1:${port}/chat/completions`, {
  method: option.method,
  headers: option.headers,
  body: option.body
})
assert.equal(resp.status, 200)
assert.equal(lastRequest.method, 'POST')
assert.ok(String(lastRequest.headers.authorization).startsWith('Bearer '))
const respText = await resp.text()

// 5. 跑 showRule（同上，eval 完成值语义）
function show(result) {
  return eval(showJs)
}
const html = show(respText)
assert.ok(html.includes('<h3>模拟人物卡</h3>'), 'showRule 应输出 HTML')

// 6. 代码围栏剥离
const fenced = show(JSON.stringify({
  choices: [{ message: { content: '```html\n<h3>韩立</h3>\n```' } }]
}))
assert.equal(fenced, '<h3>韩立</h3>')

// 7. 非 JSON 响应的兜底
const fallback = show('<html>502 Bad Gateway</html>')
assert.ok(fallback.includes('未取到结果'), '非 JSON 响应应兜底展示原始内容')

server.close()
console.log('OK: urlRule/showRule/JSON 结构全部通过')
