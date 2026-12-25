### tips: 如果你常用该项目，推荐前往 [Pre-release](https://github.com/MeiloX/MeiloX/releases/tag/prerelease) 或 [Action](https://github.com/MeiloX/MeiloX/actions) 处下载最新滚动构建并开启 Beta 版检查更新
---

## 2.0.2 更新日志

### ✨ 新功能与高频体验增强
* feat: 新增 Android Auto 车机适配，支持车载端浏览首页、探索、媒体库、历史记录目录，以及语音搜索点播与封面展示 #221 via @PandaQuQ @NEORUAA
* feat: 新增小米背屏时间轴歌词推送，支持在小米设备背屏实时显示 LRC 歌词 #219 via @leset0ng
* feat: 支持按音源自定义歌词匹配优先级（TTML / 网易云 / QQ 音乐 / 音源自带逐字与行级歌词），并支持通过已安装的 QQ 音乐插件探测歌词、消除缓存歌词加载闪烁 #210 via @Mellow-Winds @NEORUAA
* feat: 支持将本地歌曲加入歌单（匹配成功后自动同步至可编辑云端歌单，未匹配曲目保存在本机并标记「本地」），同时打开歌单时优先展示缓存预览并优化混合队列分页 #223 via @huangyix666 @NEORUAA
* feat: 播放器底部自定义操作栏新增「查看评论」按钮，并修复进入评论页时收起播放器无法直接呈现评论页的问题 #195 #197
* feat: 账号与社交界面适配动态会员标识，优化官方号消息与私信展示，自动隐藏已在官方消息中聚合的重复官方号会话 #207 #208 #209 via @Nyx-233

### 🔧 外观、媒体库与本地曲库修复
* fix: 调整「液态玻璃」弥散度后即时生效，修复弹出菜单背景采样异常，并在冷启动阶段同步配置窗口 HDR 动态范围 via @Inefy-03 @NEORUAA
* fix: 修复媒体库默认页设为「歌单」时首次点击「下载」跳回歌单的问题 #222 via @huangyix666
* fix: 修复媒体库歌曲加载时列表行高跳动的问题，并为缺失或加载失败的歌单封面显示兜底封面 #201 #213
* fix: 修复本地音乐扫描时因失效的 MediaStore 索引导致重复添加曲目的问题，并在全量扫描后自动解除已删除音频文件的残留路径 #215 #216 via @Mellow-Winds @NEORUAA
* fix: 修复下载多人合作曲目时专辑与歌手演职信息丢失的问题 #190
* fix: 支持音乐源账号、评论、私信与播客用户使用特殊 Unicode 空白昵称，内置网易云音源同步更新至 `0.1.28`（包含 Web 桌面端 NCBL 听歌记录上报与封面规范化） #211 via @Mellow-Winds @ZXEB @NEORUAA

### ⚡ 性能、底层渲染与构建维护
* perf: 优化播放器封面裁剪缓存以对齐像素网格避免重采样，同时移除本地 Glasmio 补丁改用上游 API，同步引入 Glasmio 最新渲染与交互优化（四分之一面积 8-tap Mipmap、零拷贝亮度计算、静止滑块跳过背景捕获、保留标签页返回防闪烁、惯性滚动与触控释放修复） #188 via @NEORUAA @Inefy-03 @People-11 @Lyrecoul @H33CKER @henryz78
* chore: 升级 `core-ktx` (`1.20.0`)、`activity` (`1.13.1`)、`Media3` (`1.11.2`)、`Ktor` (`3.6.3`)、`Lyrics UI` (`2.0.2`)、`QuickJS-kt` (`1.1.4`)、`KSP` (`2.3.16`)、`Zstd-JNI` (`1.6.0-3`) 等可升级依赖，并同步更新菜单动效单元测试

## Contributors
* Members: @NEORUAA @Inefy-03 @leset0ng (https://github.com/MeiloX/MeiloX/pull/219)
* @Nyx-233 in https://github.com/MeiloX/MeiloX/pull/207 https://github.com/MeiloX/MeiloX/pull/208 https://github.com/MeiloX/MeiloX/pull/209
* @Mellow-Winds made their first contribution in https://github.com/MeiloX/MeiloX/pull/211 (also https://github.com/MeiloX/MeiloX/pull/210 https://github.com/MeiloX/MeiloX/pull/215)
* @PandaQuQ made their first contribution in https://github.com/MeiloX/MeiloX/pull/221
* @huangyix666 made their first contribution in https://github.com/MeiloX/MeiloX/pull/222 (also https://github.com/MeiloX/MeiloX/pull/223)
* Bundled Source (MeiloX-Netease-Source): @ZXEB in https://github.com/MeiloX/MeiloX-Netease-Source/pull/4
* Upstream (Glasmio): @henryz78 in https://github.com/NEORUAA/Glasmio/pull/22, @People-11 in https://github.com/NEORUAA/Glasmio/pull/23 https://github.com/NEORUAA/Glasmio/pull/25, @H33CKER in https://github.com/NEORUAA/Glasmio/pull/24, @Lyrecoul in https://github.com/NEORUAA/Glasmio/pull/27 https://github.com/NEORUAA/Glasmio/pull/28 https://github.com/NEORUAA/Glasmio/pull/29

**Full Changelog**: https://github.com/MeiloX/MeiloX/compare/2.0.1...2.0.2
