# 日序表盘库 · 华为手环 8

在日序打开「档案 → 华为手环 → 设备 → 表盘」。选「在线表盘」下载，再点「安装到手环」。下载过的款式保存在「我的表盘」，离线可用。「检查更新」只更新目录，确认下载和安装后手环才会变化。

下表的链接始终指向主分支上的文件。旧版日序也能点「选择本地 .hwt 表盘」使用下载的完整文件。

| 下载完整 HWT | 特点 |
| --- | --- |
| [雪雾工厂](https://raw.githubusercontent.com/codezyu/dayplan/main/watchfaces/Band-Frostworks.hwt) | 在日序 0.8.8 及以上安装时，按活动目标生成桥灯、厂房、塔窗及塔顶灯效。 |
| [辉光池](https://raw.githubusercontent.com/codezyu/dayplan/main/watchfaces/Band-GlowPool.hwt) | 07:00 正常，12:00 预警，18:30 过载，21:00 失控。 |
| [终末地](https://raw.githubusercontent.com/codezyu/dayplan/main/watchfaces/Band-Frontier.hwt) | 数字时钟与活动数据 |
| [雪豹](https://raw.githubusercontent.com/codezyu/dayplan/main/watchfaces/Band-SnowLeopard.hwt) | 在日序中可更换照片 |
| [日照金山](https://raw.githubusercontent.com/codezyu/dayplan/main/watchfaces/Band-Summit.hwt) | 在日序中可更换照片 |
| [光谱](https://raw.githubusercontent.com/codezyu/dayplan/main/watchfaces/Band-Spectrum.hwt) | 彩色数字表盘 |

社区款「神奈川冲浪里」从作者的 [Kanagawa Band 8 v12](https://github.com/menezesx2k26-byte/lab-band8-kanagawa-watchface/releases/tag/v12) 下载。日序目录只引用公开地址和校验值。也可以在「从链接下载」中粘贴其他 HWHD07 的 HTTPS 文件地址或 GitHub 文件页。

## 雪雾工厂

1. 在「档案 → 生活偏好」设置每日活动消耗目标。打开「我的表盘 → 雪雾工厂 → 预览表盘」，也可以单独设定表盘目标。点「跟随日序」可恢复跟随活动目标。
2. 切换低、中、高、达标查看不同阶段。表盘以手环显示的实际消耗控制灯光。传送桥先亮，随后是厂房和塔窗，达到目标才亮塔顶。手机不需要保持连接。
3. 点「安装到手环」。修改目标后要重新安装才会改变手环上的灯光。安装不会调整步数目标或达标提醒。

之前下载的原款可以直接使用。只有「雪雾工厂 500」时点「下载可调目标版」。已下载的文件和已安装的表盘都会保留。其他应用直接发送 HWT，或在日序中不设目标时，沿用华为的[设备热量比例](https://developer.huawei.com/consumer/cn/doc/content/value-type-0000001529974532/)。

## 独立更新

在仓库根目录操作，使用原始 194 × 368 的 HWHD07 包。

1. 将新文件命名为 `watchfaces/Band-英文标识.hwt`。更新已有表盘时沿用原标识，提升包内版本号。普通新款会自动加入目录，不需要修改 Kotlin 枚举。特殊预览和照片模板的额外文件见 [catalog.json](catalog.json)。
2. 运行 `python tools/watchfaces.py` 提取包内图标、版本和文件摘要，再运行 `python tools/watchfaces.py --check`。按[发版清单](../docs/release-checklist.md)核对预览、下载和安装。
3. 一次提交该目录内的目录文件、图标和完整 HWT。仅更新此目录不会触发 Android 构建或占用 GitHub Latest。客户端校验完整文件和附加预览，再一次性替换手机上的版本。

辉光池可用 `node tools/glow-pool.cjs ../huawei-watchface-editor ../band` 重新排定。它读取 [Band 的制表工具](https://github.com/codezyu/band/blob/9f4e591bac31284900c16c366a24cd5de2d4aa1c/tools/endfield.cjs)与原始场景，依赖 [Huawei Watchface Editor](https://github.com/404foundOwO/huawei-watchface-editor/tree/b7de0c6dea454f281a6b92c78bb94d77ed912b4c) 和 `@napi-rs/canvas`。脚本回读二进制，分别按两种时制检查 1,440 个分钟。生成后重新运行目录工具。

自定义灯效在手机上读取原始模板并按目标生成。更换原始画面、图层或图片表时，同步更新 [Frostworks](../band/src/main/java/com/codezyu/band/data/Frostworks.kt) 中的模板标识、坐标和分层测试。
