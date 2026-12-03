// AI 人物卡 · showRule
// result = urlRule 请求到的响应体（OpenAI 兼容接口返回的 JSON）
(function () {
  var raw = String(result);
  var out = '';
  try {
    out = JSON.parse(raw.replace(/^\uFEFF/, '')).choices[0].message.content;
  } catch (e) {}
  if (!out) {
    out = '<p>未取到结果，原始返回（前 800 字）：</p><p>' + raw.substring(0, 800) + '</p>';
  }
  return String(out).replace(/^```[a-zA-Z]*\s*/, '').replace(/\s*```\s*$/, '');
})()
