-- M2/M3 联调：预注入人物卡（模拟"读到哪分析到哪"的历史积累）
-- 用于验证：缓存命中（打开人物卡秒出 + 显示"缓存"）、关系图谱多节点与边
DELETE FROM characterCards WHERE bookUrl = '/data/data/io.legado.app.debug/files/sample-book.txt';

INSERT INTO characterCards (bookUrl, name, aliases, identity, personality, status, relationsJson, spoilerChapterIndex, spoilerChapterTitle, updatedAt) VALUES
('/data/data/io.legado.app.debug/files/sample-book.txt', '沈青崖', '["沈公子"]', '洛水叶家请来的送信人', '冷静克制，不动声色', '初入青云宗，暗中调查叶家劫案', '[{"target":"叶红棠","type":"受托","note":"受叶家老太爷之托送信"},{"target":"顾长风","type":"初见","note":"被守山弟子拦在山门"}]', 0, '第一章 山门来信', 1796138252127),
('/data/data/io.legado.app.debug/files/sample-book.txt', '顾长风', '["长风师兄"]', '青云宗守山弟子', '警惕冷峻，外冷内热', '值守山门，警惕叶家旧事牵连宗门', '[{"target":"叶红棠","type":"恩人","note":"三年前救下遭劫的叶红棠"},{"target":"洛无咎","type":"师徒","note":"掌门门下弟子"},{"target":"沈青崖","type":"防备","note":"对其来意存疑"}]', 0, '第一章 山门来信', 1796138252128),
('/data/data/io.legado.app.debug/files/sample-book.txt', '叶红棠', '["海棠小姐"]', '洛水叶家遗孤', '外柔内韧，心有旧伤', '设宴接风沈青崖，欲查明劫案真相', '[{"target":"沈青崖","type":"请客","note":"亲自引入山门"},{"target":"顾长风","type":"恩人","note":"三年前救命之恩"},{"target":"洛无咎","type":"仇怨","note":"怀疑掌门与叶家劫案有关"}]', 0, '第一章 山门来信', 1796138252129),
('/data/data/io.legado.app.debug/files/sample-book.txt', '洛无咎', '[]', '青云宗掌门', '深藏不露，行事果决', '今夜独自离山，去向不明', '[{"target":"叶红棠","type":"旧怨","note":"叶家劫案疑似与其有关"},{"target":"顾长风","type":"师徒","note":"掌门与守山弟子"}]', 0, '第一章 山门来信', 1796138252130);
