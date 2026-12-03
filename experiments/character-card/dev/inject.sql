
DELETE FROM dictRules WHERE name = 'AI人物卡(演示)';
INSERT INTO dictRules (name, urlRule, showRule, enabled, sortNumber)
VALUES ('AI人物卡(演示)', '<js>
// AI 人物卡 · urlRule
// 在 legado 字典规则中执行（Rhino ES6）。修改 conf 后运行 node build.mjs 重新生成 JSON。
// 注意：Rhino 顶层脚本不支持 return，必须用 IIFE 包裹。
(function () {
  var conf = {
    baseUrl: ''http://127.0.0.1:18080'', // OpenAI 兼容服务地址，不含 /chat/completions
    apiKey: ''mock'',
    model: ''deepseek-chat'',
    temperature: 0.3
  };

  // key = 用户在正文中选中的文本
  var prompt = ''你是一名小说阅读人物关系助手，用户在阅读小说时选中了一段文本。\n''
    + ''【选中文本】\n'' + key + ''\n''
    + ''请输出人物卡片，要求：\n''
    + ''1. 识别文本中的人物。若只有人名没有情节，输出该人物的常见设定，并在开头注明“仅基于人名，未结合本书上下文”。\n''
    + ''2. 若文本包含情节，基于情节推断人物身份、与其他人的关系、当前处境（状态），各用一句话，并简短引用原文依据。\n''
    + ''3. 只输出 HTML 片段：禁止 Markdown 代码块，禁止 html、body、style、script、class。\n''
    + ''4. 只允许使用这些标签：h3 p b ul li br。总字数不超过 300。'';

  var payload = {
    model: conf.model,
    temperature: conf.temperature,
    stream: false,
    messages: [{ role: ''user'', content: prompt }]
  };

  // 返回「URL + 请求选项」：legado 的 AnalyzeUrl 据此发起 POST
  return conf.baseUrl + ''/chat/completions,'' + JSON.stringify({
    method: ''POST'',
    headers: {
      ''Content-Type'': ''application/json'',
      ''Authorization'': ''Bearer '' + conf.apiKey
    },
    body: JSON.stringify(payload)
  });
})()
</js>', '@js: // AI 人物卡 · showRule
// result = urlRule 请求到的响应体（OpenAI 兼容接口返回的 JSON）
(function () {
  var raw = String(result);
  var out = '''';
  try {
    out = JSON.parse(raw.replace(/^\uFEFF/, '''')).choices[0].message.content;
  } catch (e) {}
  if (!out) {
    out = ''<p>未取到结果，原始返回（前 800 字）：</p><p>'' + raw.substring(0, 800) + ''</p>'';
  }
  return String(out).replace(/^```[a-zA-Z]*\s*/, '''').replace(/\s*```\s*$/, '''');
})()', 1, 0);

DELETE FROM books WHERE bookUrl = '/data/data/io.legado.app.debug/files/sample-book.txt';
INSERT INTO books (
  bookUrl, tocUrl, origin, originName, name, author, charset, type,
  latestChapterTitle, latestChapterTime, totalChapterNum,
  durChapterTitle, durChapterIndex, durChapterPos, wordCount, canUpdate, "order"
) VALUES (
  '/data/data/io.legado.app.debug/files/sample-book.txt', '', 'loc_book', 'sample-book.txt', '人物卡联调样书', '本地测试', 'UTF-8', 264,
  '第一章 山门来信', 1796138252127, 1,
  '第一章 山门来信', 0, 0, '1千字', 0, -1
);

DELETE FROM chapters WHERE bookUrl = '/data/data/io.legado.app.debug/files/sample-book.txt';
INSERT INTO chapters (url, title, isVolume, baseUrl, bookUrl, "index", isVip, isPay, start, "end")
VALUES ('local-chapter-0', '第一章 山门来信', 0, '', '/data/data/io.legado.app.debug/files/sample-book.txt', 0, 0, 0, 0, 1845);
