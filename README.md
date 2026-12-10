# 非凡TV FeifanTV

家庭电视盒子应用（基于 [TVBox OSC](https://github.com/takagen99/osc) 深度改造），专为 **Android 5.1 的 32 位老电视**优化：遥控焦点体验、竖屏短剧全屏播放、DLNA 投屏接收、儿童观看时长管控一站齐。

> 硬件基准：TCL 老电视（Android 5.1.1 / armeabi-v7a）。新一些的电视/盒子理论上也能跑（Android 5.0+），未逐一验证。

## 功能总览

### 🎬 红果短剧频道

竖屏短剧专区，全屏沉浸播放 + 完整观剧管理。

| 功能 | 说明 |
|---|---|
| 列表浏览 | 分类筛选（真人剧/漫剧/AI剧/题材标签），遥控焦点滚动 |
| **观看历史** | 记录每部剧看到第几集、已看集数；点击直达详情续看；数据存外部公共目录，**重装/升级永不丢失** |
| **收藏** | 详情页一键收藏，收藏页直达 |
| **已看集数灰显** | 详情页选集：看过=灰色，未看=白色 |
| **续播** | 看过的剧自动显示"续播第 N 集"，点击从上次进度继续 |
| 随机刷剧 | 列表末行按 ↓ 一键随机换一批；首行按 ↑ 回顶部工具栏（搜索/历史/收藏） |
| 自动连播 | 播完一集自动下一集 |

![列表](screenshots/duanju-list.png)
![详情](screenshots/duanju-detail.png)
![播放](screenshots/duanju-play.png)
![历史](screenshots/history.png)
![收藏](screenshots/favorites.png)

### 📡 DLNA 投屏接收端

手机视频 App（B 站/腾讯/爱奇艺/快手等）里的「TV」按钮直接发现并投到电视。

- 标准 UPnP MediaRenderer：SSDP 发现 + AVTransport 控制（推送/暂停/seek/进度回报）
- 手机端进度条与电视端实时同步；GENA 事件订阅
- 播放页顶部信息条：投屏徽章 + 标题 + 进度；电视遥控 OK=暂停、左右=±30 秒
- 起播看门狗与缓冲提示，弱源不卡死

![投屏](screenshots/dlna-cast.png)

### ⏰ 儿童观看管控（整机级）

学习激励 + 整机管控，独立守护进程常驻（不依赖本 App 在前台）。

| 功能 | 说明 |
|---|---|
| 整机限时 | 看电视/任何 App 都计时（亮屏即计），到点弹全屏锁门 |
| 每日额度 | 面板设每日上限（默认 60 分钟），跨天自动重置 |
| **答题解锁** | 锁门页按 OK 进答题（口算题，难度/题量/及格线可配），过关解锁 15 分钟 |
| 家长后台 | 手机/电脑浏览器打开 `http://电视IP:9978/study/`：解锁/赠时/手动锁定/频道开关/题库管理/作业推送 |
| 学习频道豁免 | 锁定状态下学习频道与答题页可进（学习不受限） |
| 手动锁定 | 家长一键锁：当日额度清零，只能答题解锁 |
| 开机自启 | 电视开机自动进本应用（含桌面广告抑制） |

![锁门](screenshots/lock-screen.png)
![答题](screenshots/quiz-unlock.png)
![家长面板](screenshots/parent-panel.png)

### 📚 学习频道（作业推送）

家长从网页后台上传作业素材，电视端学习频道呈现：

- 图片/音频/视频多格式（mp3/wav/m4a/flac/ogg/mp4/mkv/avi/mov…）
- 图片看图缩放（上下键步进缩放，左右切图）；音视频常驻进度条
- 作业置顶（多条并存）、7 天自动清理、推送后电视端自动刷新
- 抄作业不计时：学习频道停留时间不扣观看额度

![学习频道](screenshots/study-channel.png)

### 📺 直播 / 影视

- IPTV 直播首页直出（换台体验按老电视遥控优化），EPG 节目单
- TVBox 影视源体系兼容：配置 JSON 自由接入，多源切换、搜索、投屏
- 遥控焦点细节：焦点居中滚动、防误触返回、列表边缘语义化越界

## 构建

```bash
# 环境：JDK 17 + Android SDK
./gradlew assembleArmeabiGenericNormalRelease
# 产物：app/build/outputs/apk/armeabiGenericNormal/release/
```

- **签名**：仓库不含 keystore（公开版默认走 Android debug 签名）。正式使用请在 `app/build.gradle` 自行配置 `signingConfigs`
- 32 位电视选 `armeabiGenericNormal`；64 位设备选 `arm64GenericNormal`

## 影视源配置（重要）

公开版**不内置任何影视源地址**，首次启动需自配：

1. 获取任意 TVBox 生态配置 JSON 的 URL
2. App 内 设置 → 配置地址 填入
3. IPTV：替换 `app/src/main/assets/fjdx_iptv.m3u` 为你自己的单播源后重新构建

> 本仓库为**公开演示版**：云端源调度与内置发现源已移除、默认配置地址为占位符。

## 工程结构

```
app/
  src/main/java/com/github/tvbox/osc/
    api/        源发现/解析/短剧聚合（历史/收藏）
    cast/       DLNA 投屏接收端（SSDP/SOAP/GENA/播放桥）
    study/      家长管控全家桶（守护进程/锁门/答题/作业/语音/家长后台 API）
    ui/activity 各页面（首页/短剧/播放/投屏播放/锁门/答题/学习频道…）
  src/main/res/raw/study.html   家长后台单页前端
quickjs/        Spider 源 JS 引擎
```

## 已知适配坑（给同好）

- Android 5.1 无障碍授权页被 ROM 删除：`settings put secure` 直写（安装/重启后需重授权）
- `pm install` 被 ROM 拦：走 `pm install-create/write/commit` 分段安装
- 部分升级链路会清私有目录：关键数据一律存 `/sdcard/feifanTV/` 公共目录 + 主备双文件回退
- 跨进程状态共享：SharedPreferences MODE_MULTI_PROCESS 有全量落盘竞态，配置与计时务必拆文件

## 开源声明

- 本项目基于 [TVBox OSC](https://github.com/takagen99/osc)（AGPL-3.0）深度修改，同样采用 **AGPL-3.0**（见 [LICENSE](LICENSE)）
- 仅供学习交流自用，请遵守所在地法律法规；请自行确保接入的内容源拥有合法授权
- 感谢上游 TVBox / OSC / [LeanCast](https://github.com/addozhang/leancast)（DLNA 架构参考，Apache-2.0）等开源项目
