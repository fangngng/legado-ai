// 生成注入用的 SQL：字典规则 + 测试书（books/chapters），供 sqlite3 执行
// 用法：node gen-sql.mjs
import { readFileSync, writeFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { dirname, join } from 'node:path'

const devDir = dirname(fileURLToPath(import.meta.url))
const rootDir = join(devDir, '..')

const BOOK_URL = '/data/data/io.legado.app.debug/files/sample-book.txt'
const txt = readFileSync(join(devDir, 'sample-book.txt'))
const byteLen = txt.length
const rule = JSON.parse(
  readFileSync(join(rootDir, 'character-card.mock.dictrule.json'), 'utf8')
)

const esc = (s) => String(s).replaceAll("'", "''")

const sql = `
DELETE FROM dictRules WHERE name = '${esc(rule.name)}';
INSERT INTO dictRules (name, urlRule, showRule, enabled, sortNumber)
VALUES ('${esc(rule.name)}', '${esc(rule.urlRule)}', '${esc(rule.showRule)}', 1, 0);

DELETE FROM books WHERE bookUrl = '${esc(BOOK_URL)}';
INSERT INTO books (
  bookUrl, tocUrl, origin, originName, name, author, charset, type,
  latestChapterTitle, latestChapterTime, totalChapterNum,
  durChapterTitle, durChapterIndex, durChapterPos, wordCount, canUpdate, "order"
) VALUES (
  '${esc(BOOK_URL)}', '', 'loc_book', 'sample-book.txt', '人物卡联调样书', '本地测试', 'UTF-8', 264,
  '第一章 山门来信', ${Date.now()}, 1,
  '第一章 山门来信', 0, 0, '1千字', 0, -1
);

DELETE FROM chapters WHERE bookUrl = '${esc(BOOK_URL)}';
INSERT INTO chapters (url, title, isVolume, baseUrl, bookUrl, "index", isVip, isPay, start, "end")
VALUES ('local-chapter-0', '第一章 山门来信', 0, '', '${esc(BOOK_URL)}', 0, 0, 0, 0, ${byteLen});
`

writeFileSync(join(devDir, 'inject.sql'), sql, 'utf8')
console.log(`已生成 inject.sql（书 ${byteLen} 字节，规则「${rule.name}」）`)
