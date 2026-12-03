// 把 urlRule.js / showRule.js 打包成可导入 legado 的字典规则 JSON
import { readFileSync, writeFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { dirname, join } from 'node:path'

const dir = dirname(fileURLToPath(import.meta.url))
let urlRule = readFileSync(join(dir, 'urlRule.js'), 'utf8').trim()
const showRule = readFileSync(join(dir, 'showRule.js'), 'utf8').trim()

// 可选环境变量覆盖，便于生成指向本地 mock 的联调版规则
const confOverride = [
  ['baseUrl', 'BASE_URL'],
  ['apiKey', 'API_KEY'],
  ['model', 'MODEL']
]
for (const [field, env] of confOverride) {
  const value = process.env[env]
  if (value) {
    urlRule = urlRule.replace(
      new RegExp(`${field}: '[^']*'`),
      `${field}: '${value}'`
    )
  }
}

const out = process.env.OUT || 'character-card.dictrule.json'
const rule = {
  name: process.env.NAME || 'AI人物卡(演示)',
  urlRule: `<js>\n${urlRule}\n</js>`,
  showRule: `@js: ${showRule}`,
  enabled: true,
  sortNumber: 0
}

writeFileSync(join(dir, out), JSON.stringify(rule, null, 2) + '\n', 'utf8')
console.log('已生成', out)
