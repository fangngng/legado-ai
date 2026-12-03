#!/bin/bash
# 一键把 mock 版字典规则 + 测试书注入 debug 包并在真机上打开阅读页
# 前置：app 已构建（app/build/outputs/apk/.../*.apk）、adb 已连接、mock 服务已启动
set -e

ADB=/d/service/android/sdk/platform-tools/adb.exe
SQLITE=/d/service/android/sdk/platform-tools/sqlite3.exe
PKG=io.legado.app.debug
ROOT=/d/work/ai/legado/legado
DEV=$ROOT/experiments/character-card/dev
BOOK_URL="/data/data/$PKG/files/sample-book.txt"

APK=$(ls "$ROOT"/app/build/outputs/apk/app/debug/*.apk | head -1)
echo "APK: $APK"

$ADB install -r "$APK"

# 预置隐私协议已同意，避免首启弹窗阻塞
cat > /tmp/local.xml <<'EOF'
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <boolean name="privacyPolicyOk" value="true" />
</map>
EOF
$ADB push /tmp/local.xml /data/local/tmp/local.xml >/dev/null
$ADB shell run-as $PKG mkdir -p shared_prefs
$ADB shell run-as $PKG cp /data/local/tmp/local.xml shared_prefs/local.xml

# 预置 AI 配置（指向本机 mock；M1+ 原生功能使用）
cat > /tmp/ai-prefs.xml <<'EOF'
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <string name="aiApiBaseUrl">http://127.0.0.1:18080/v1</string>
    <string name="aiApiKey">mock</string>
    <string name="aiModel">deepseek-chat</string>
</map>
EOF
$ADB push /tmp/ai-prefs.xml /data/local/tmp/ai-prefs.xml >/dev/null
$ADB shell run-as $PKG cp /data/local/tmp/ai-prefs.xml shared_prefs/io.legado.app.debug_preferences.xml

# 首次启动创建数据库
$ADB shell am start -n $PKG/io.legado.app.ui.main.MainActivity
sleep 12
$ADB shell am force-stop $PKG
$ADB shell run-as $PKG ls databases/legado.db

# 放入测试书
$ADB push "$DEV/sample-book.txt" /data/local/tmp/sample-book.txt >/dev/null
$ADB shell run-as $PKG mkdir -p files
$ADB shell run-as $PKG cp /data/local/tmp/sample-book.txt files/sample-book.txt

# 拉库 -> 注入 -> 推回
$ADB exec-out run-as $PKG cat databases/legado.db > /tmp/legado.db
ls -la /tmp/legado.db
$SQLITE /tmp/legado.db < "$DEV/inject.sql"
$SQLITE /tmp/legado.db "select name from dictRules; select name,durChapterIndex from books; select title,start,\"end\" from chapters;"
$ADB push /tmp/legado.db /data/local/tmp/legado.db >/dev/null
$ADB shell run-as $PKG cp /data/local/tmp/legado.db databases/legado.db
$ADB shell run-as $PKG rm -f databases/legado.db-wal databases/legado.db-shm

# mock 反向端口 + 打开阅读页
$ADB reverse tcp:18080 tcp:18080
$ADB shell am start -n $PKG/io.legado.app.ui.book.read.ReadBookActivity --es bookUrl "$BOOK_URL"
sleep 4
echo OK
