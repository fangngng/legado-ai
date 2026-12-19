# 这是开源阅读原版的最后一个版本
这里做一个备份和补档

## 本分支新增功能：AI 人物关系与地图推演

在原版基础上新增「人物关系」与「地图推演」能力，接入任意 OpenAI 兼容的 chat/completions 接口（如火山方舟、DeepSeek、自建服务）：

- **正文人名标注**：正文中已建档人物（本名/字号/别名）自动加实线下划线，点击直接打开人物卡（缓存命中秒开）；未建档的人名（含已分析人物关系里的未建档关联人物）自动加波浪下划线，点击立即开始分析，分析完成后人物卡自动入库、下划线变为实线。
- **划词查人物**：阅读时选中人名（可把「人物」加入自定义选择菜单/浮动条），弹出人物卡，展示身份、职务、性格、当前状态与关系网；关系中的人名可点击，连续跳转到对应人物卡。
- **人物志**：阅读菜单人物入口，列出全书已梳理人物（按关系数排序），支持搜索，点击查看详情。
- **智能梳理**：两阶段分析——本地先按姓氏/词频抽取候选人名，再由大模型校验并补全关系；只分析已读章节，天然防剧透；流式输出实时显示接收进度。
- **关系图谱**：按国家/政权与家族/势力分簇的力导向布局，关系按语义配色（家族/敌对/师承/盟友/阵营）；支持**关系分类下拉筛选**（综合（默认隐藏敌对）/ 阵营 / 家族 / 敌对 / 师承 / 盟友），切换分类后重新组织图谱、不显示其他分类的关系；全览只保留簇内关系与每个节点的最强跨阵营主线，节点按度数保持屏幕尺寸，放大到 1.3× 后显示全部关系线与关系类型标签；双指缩放、拖动平移、双击切换全览/放大，点击节点打开人物卡。
- **地图推演**：人物志 → 地图，AI 概括最近 10 章涉及地图的行动（行军、攻城、对峙等），自动解析地名后注入 [fftdsh.com/map](https://fftdsh.com/map/) 三维沙盘，展示战事图层、路线与时间线；按书缓存结果，重复查看零请求。
- **AI 分析提速与后台续跑**：SSE 流式输出并实时显示「已接收 N 字」；精简输出控制耗时；全量分析用同一份大语料顺带分析 2～5 名其他重要人物并自动建档/补全；关闭弹层后分析仍在后台继续，完成后自动更新人物卡并刷新正文下划线。
- **检索优先分析**：先在全书记忆中检索人物出现位置再组织语料；`status` 仅总结近 200 章处境，履历（resume）覆盖从出场到当前的完整经历；已分析人物仅在进度落后时做增量更新，只送新增章节，履历由代码续接不丢旧内容。
- **缓存优先**：人物卡与梳理进度落库缓存，重复查看零请求；人物卡支持编辑、分享、删除与重新分析。

使用前在「我的 → AI 设置」或「其它设置 → AI 设置」填写 baseUrl、模型名与 API Key；火山方舟等默认开启思考的接口会自动关闭思考以大幅提速。

> 最新 Release：[v3.26.122000](https://github.com/fangngng/legado-ai/releases/tag/v3.26.122000)（包含以上全部改动，支持旧版本数据库自动迁移）

### 界面截图

| 正文人名下划线 | 人物卡 |
| --- | --- |
| <img src="docs/screenshots/reading-name-links.png" width="260"> | <img src="docs/screenshots/character-card.png" width="260"> |
| 已建档人物实线下划线，点击直达人物卡；未建档人名波浪下划线，点击即开始分析 | 人物卡展示身份、状态、履历与可点击的关系人名 |

| 人物志 | 关系图谱（全览） |
| --- | --- |
| <img src="docs/screenshots/character-roster.png" width="260"> | <img src="docs/screenshots/graph-overview.png" width="260"> |
| 按关系数排序，支持搜索与智能梳理 | 按政权/势力分簇，支持关系分类下拉筛选；全览仅显示主要关系线 |

| 关系图谱（放大） | 关系图谱（敌对分类） |
| --- | --- |
| <img src="docs/screenshots/graph-zoom.png" width="260"> | <img src="docs/screenshots/graph-hostile.png" width="260"> |
| 放大后显示全部关系线与关系类型标签 | 切换到「敌对」分类，仅显示敌对/政敌等冲突关系 |

<img src="docs/screenshots/ai-streaming.png" width="260">

流式分析进度：正在分析…已接收 N 字（关闭弹层后仍在后台继续分析并自动更新人物）

# [English](English.md) [中文](README.md)

[![icon_android](https://github.com/gedoor/gedoor.github.io/blob/master/static/img/legado/icon_android.png)](https://play.google.com/store/apps/details?id=io.legado.play.release)
<a href="https://jb.gg/OpenSourceSupport" target="_blank">
<img width="24" height="24" src="https://resources.jetbrains.com/storage/products/company/brand/logos/jb_beam.svg?_gl=1*135yekd*_ga*OTY4Mjg4NDYzLjE2Mzk0NTE3MzQ.*_ga_9J976DJZ68*MTY2OTE2MzM5Ny4xMy4wLjE2NjkxNjMzOTcuNjAuMC4w&_ga=2.257292110.451256242.1669085120-968288463.1639451734" alt="idea"/>
</a>

<div align="center">
<img width="125" height="125" src="https://github.com/gedoor/legado/raw/master/app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" alt="legado"/>  
  
Legado / 开源阅读
<br>
<a href="https://gedoor.github.io" target="_blank">gedoor.github.io</a> / <a href="https://www.legado.top/" target="_blank">legado.top</a>
<br>
Legado is a free and open source novel reader for Android.
</div>

[![](https://img.shields.io/badge/-Contents:-696969.svg)](#contents) [![](https://img.shields.io/badge/-Function-F5F5F5.svg)](#Function-主要功能-) [![](https://img.shields.io/badge/-Community-F5F5F5.svg)](#Community-交流社区-) [![](https://img.shields.io/badge/-API-F5F5F5.svg)](#API-) [![](https://img.shields.io/badge/-Other-F5F5F5.svg)](#Other-其他-) [![](https://img.shields.io/badge/-Grateful-F5F5F5.svg)](#Grateful-感谢-) [![](https://img.shields.io/badge/-Interface-F5F5F5.svg)](#Interface-界面-)

>新用户？
>
>软件不提供内容，需要您自己手动添加，例如导入书源等。
>看看 [官方帮助文档](https://www.yuque.com/legado/wiki)，也许里面就有你要的答案。

# Function-主要功能 [![](https://img.shields.io/badge/-Function-F5F5F5.svg)](#Function-主要功能-)
[English](English.md)

<details><summary>中文</summary>
1.自定义书源，自己设置规则，抓取网页数据，规则简单易懂，软件内有规则说明。<br>
2.列表书架，网格书架自由切换。<br>
3.书源规则支持搜索及发现，所有找书看书功能全部自定义，找书更方便。<br>
4.订阅内容,可以订阅想看的任何内容,看你想看<br>
5.支持替换净化，去除广告替换内容很方便。<br>
6.支持本地TXT、EPUB阅读，手动浏览，智能扫描。<br>
7.支持高度自定义阅读界面，切换字体、颜色、背景、行距、段距、加粗、简繁转换等。<br>
8.支持多种翻页模式，覆盖、仿真、滑动、滚动等。<br>
9.软件开源，持续优化，无广告。
</details>

<a href="#readme">
    <img src="https://img.shields.io/badge/-返回顶部-orange.svg" alt="#" align="right">
</a>

# Community-交流社区 [![](https://img.shields.io/badge/-Community-F5F5F5.svg)](#Community-交流社区-)

#### Telegram
[![Telegram-group](https://img.shields.io/badge/Telegram-%E7%BE%A4%E7%BB%84-blue)](https://t.me/yueduguanfang) [![Telegram-channel](https://img.shields.io/badge/Telegram-%E9%A2%91%E9%81%93-blue)](https://t.me/legado_channels)

#### Discord
[![Discord](https://img.shields.io/discord/560731361414086666?color=%235865f2&label=Discord)](https://discord.gg/VtUfRyzRXn)

#### Other
https://www.yuque.com/legado/wiki/community

<a href="#readme">
    <img src="https://img.shields.io/badge/-返回顶部-orange.svg" alt="#" align="right">
</a>

# API [![](https://img.shields.io/badge/-API-F5F5F5.svg)](#API-)
* 阅读3.0 提供了2种方式的API：`Web方式`和`Content Provider方式`。您可以在[这里](api.md)根据需要自行调用。 
* 可通过url唤起阅读进行一键导入,url格式: legado://import/{path}?src={url}
* path类型: bookSource,rssSource,replaceRule,textTocRule,httpTTS,theme,readConfig,dictRule,[addToBookshelf](/app/src/main/java/io/legado/app/ui/association/AddToBookshelfDialog.kt)
* path类型解释: 书源,订阅源,替换规则,本地txt小说目录规则,在线朗读引擎,主题,阅读排版,添加到书架

<a href="#readme">
    <img src="https://img.shields.io/badge/-返回顶部-orange.svg" alt="#" align="right">
</a>

# Other-其他 [![](https://img.shields.io/badge/-Other-F5F5F5.svg)](#Other-其他-)
##### 免责声明
https://gedoor.github.io/Disclaimer

##### 阅读3.0
* [书源规则](https://mgz0227.github.io/The-tutorial-of-Legado/)
* [更新日志](/app/src/main/assets/updateLog.md)
* [帮助文档](/app/src/main/assets/web/help/md/appHelp.md)
* [web端书架](https://github.com/gedoor/legado_web_bookshelf)
* [web端源编辑](https://github.com/gedoor/legado_web_source_editor)

<a href="#readme">
    <img src="https://img.shields.io/badge/-返回顶部-orange.svg" alt="#" align="right">
</a>

# Grateful-感谢 [![](https://img.shields.io/badge/-Grateful-F5F5F5.svg)](#Grateful-感谢-)
> * org.jsoup:jsoup
> * cn.wanghaomiao:JsoupXpath
> * com.jayway.jsonpath:json-path
> * com.github.gedoor:rhino-android
> * com.squareup.okhttp3:okhttp
> * com.github.bumptech.glide:glide
> * org.nanohttpd:nanohttpd
> * org.nanohttpd:nanohttpd-websocket
> * cn.bingoogolapple:bga-qrcode-zxing
> * com.jaredrummler:colorpicker
> * org.apache.commons:commons-text
> * io.noties.markwon:core
> * io.noties.markwon:image-glide
> * com.hankcs:hanlp
> * com.positiondev.epublib:epublib-core
<a href="#readme">
    <img src="https://img.shields.io/badge/-返回顶部-orange.svg" alt="#" align="right">
</a>

# Interface-界面 [![](https://img.shields.io/badge/-Interface-F5F5F5.svg)](#Interface-界面-)
<img src="https://github.com/gedoor/gedoor.github.io/blob/master/static/img/legado/%E9%98%85%E8%AF%BB%E7%AE%80%E4%BB%8B1.jpg" width="270"><img src="https://github.com/gedoor/gedoor.github.io/blob/master/static/img/legado/%E9%98%85%E8%AF%BB%E7%AE%80%E4%BB%8B2.jpg" width="270"><img src="https://github.com/gedoor/gedoor.github.io/blob/master/static/img/legado/%E9%98%85%E8%AF%BB%E7%AE%80%E4%BB%8B3.jpg" width="270">
<img src="https://github.com/gedoor/gedoor.github.io/blob/master/static/img/legado/%E9%98%85%E8%AF%BB%E7%AE%80%E4%BB%8B4.jpg" width="270"><img src="https://github.com/gedoor/gedoor.github.io/blob/master/static/img/legado/%E9%98%85%E8%AF%BB%E7%AE%80%E4%BB%8B5.jpg" width="270"><img src="https://github.com/gedoor/gedoor.github.io/blob/master/static/img/legado/%E9%98%85%E8%AF%BB%E7%AE%80%E4%BB%8B6.jpg" width="270">

<a href="#readme">
    <img src="https://img.shields.io/badge/-返回顶部-orange.svg" alt="#" align="right">
</a>
