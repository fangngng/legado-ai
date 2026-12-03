// 本地 mock OpenAI 兼容服务，用于手机与电脑联调（不消耗真实 token）
// 用法：node mock-openai.mjs [端口]，默认 18080
// GET /rule.json 返回 mock 版字典规则（baseUrl 指向本机），方便在 App 内直接用 URL 导入
// POST /chat/completions 同时支持：
//   1) M0 字典规则（返回 HTML 人物卡演示）
//   2) M1+ App 原生「人物」功能（返回严格 JSON 人物档案）
import http from 'node:http'
import { readFileSync, existsSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { dirname, join } from 'node:path'

const dir = dirname(fileURLToPath(import.meta.url))
const port = Number(process.argv[2] || 18080)

const CARD_DB = {
  沈青崖: {
    name: '沈青崖',
    aliases: ['沈公子'],
    identity: '洛水叶家请来送信的江湖客，实为查案人',
    personality: '冷静克制，不动声色',
    status: '初入青云宗，暗中调查三年前叶家劫案',
    relations: [
      { target: '叶红棠', type: '受托', note: '受叶家老太爷之托，明面送信实则查案' },
      { target: '顾长风', type: '初见', note: '被守山弟子拦在山门，经叶红棠解围' }
    ]
  },
  顾长风: {
    name: '顾长风',
    aliases: ['长风师兄'],
    identity: '青云宗守山弟子',
    personality: '警惕冷峻，外冷内热',
    status: '值守山门，警惕叶家旧事牵连宗门',
    relations: [
      { target: '叶红棠', type: '恩人', note: '三年前救下遭劫的叶红棠' },
      { target: '洛无咎', type: '师徒', note: '青云宗掌门门下弟子' },
      { target: '沈青崖', type: '防备', note: '对其来意存疑，最终放行' }
    ]
  },
  叶红棠: {
    name: '叶红棠',
    aliases: ['海棠小姐'],
    identity: '洛水叶家遗孤',
    personality: '外柔内韧，心有旧伤',
    status: '设宴接风沈青崖，欲借其手查明劫案真相',
    relations: [
      { target: '沈青崖', type: '请客', note: '亲自引入山门' },
      { target: '顾长风', type: '恩人', note: '三年前救命之恩' },
      { target: '洛无咎', type: '仇怨', note: '怀疑掌门与叶家劫案有关' }
    ]
  },
  洛无咎: {
    name: '洛无咎',
    aliases: [],
    identity: '青云宗掌门',
    personality: '深藏不露，行事果决',
    status: '今夜独自离山，去向不明',
    relations: [
      { target: '叶红棠', type: '旧怨', note: '叶家劫案疑似与其有关' },
      { target: '顾长风', type: '师徒', note: '掌门与守山弟子' }
    ]
  }
}

function defaultCard(name, chapterTitle) {
  return {
    name: name || '无名氏',
    aliases: [],
    identity: '（mock）书中的角色',
    personality: '（mock）示例性格',
    status: `（mock）出现在「${chapterTitle || '当前章节'}」`,
    relations: []
  }
}

http
  .createServer((req, res) => {
    if (req.method === 'GET' && req.url === '/rule.json') {
      const file = join(dir, 'character-card.mock.dictrule.json')
      if (existsSync(file)) {
        res.setHeader('Content-Type', 'application/json; charset=utf-8')
        res.end(readFileSync(file))
      } else {
        res.statusCode = 404
        res.end('请先运行: BASE_URL=http://127.0.0.1:18080 OUT=character-card.mock.dictrule.json node build.mjs')
      }
      return
    }
    let body = ''
    req.on('data', (c) => (body += c))
    req.on('end', () => {
      console.log(`[${new Date().toLocaleTimeString()}] ${req.method} ${req.url}`)
      let messages = []
      try {
        messages = JSON.parse(body).messages || []
      } catch {}
      const system = messages[0]?.content || ''
      const user = messages[1]?.content || ''
      res.setHeader('Content-Type', 'application/json; charset=utf-8')

      // M0 字典规则：返回 HTML
      const m0 = system.match(/【选中文本】\n([\s\S]*?)\n请输出人物卡片/)
      if (m0 || system.includes('【选中文本】')) {
        const picked = m0 ? m0[1] : '(未取到)'
        const content =
          '<h3>模拟人物卡</h3>'
          + '<p><b>选中文本：</b>' + picked + '</p>'
          + '<p>这是本地 mock 返回，用于验证规则链路。换成真实服务后即由大模型生成。</p>'
          + '<ul><li>身份：示例</li><li>关系：示例</li><li>状态：示例</li></ul>'
        res.end(JSON.stringify({ choices: [{ message: { content } }] }))
        return
      }

      // M1+ App 原生：返回严格 JSON 人物档案
      const name = (user.match(/选中文本：\s*(.+)/) || [])[1]?.trim() || ''
      const chapterTitle = (user.match(/「([^」]+)」/) || [])[1] || ''
      const hitKey = Object.keys(CARD_DB).find(
        (k) => name.includes(k) || (name && k.includes(name))
      )
      const card = hitKey ? CARD_DB[hitKey] : defaultCard(name, chapterTitle)
      res.end(JSON.stringify({ choices: [{ message: { content: JSON.stringify(card) } }] }))
    })
  })
  .listen(port, '0.0.0.0', () => {
    console.log(`mock OpenAI 已启动: http://127.0.0.1:${port}/chat/completions`)
  })
