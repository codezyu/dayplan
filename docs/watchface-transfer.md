# 华为手环 8 表盘安装

从「档案 → 华为手环 → 设备 → 表盘」进入[表盘库](../watchfaces)。下载、链接导入和本地文件都会先预览，点「安装到手环」才传输。进度条表示手机已发送的比例，补发时保留原进度。手环返回完成结果后还要核对新表盘编号。确认后可直接使用。中断后可先刷新手环列表，展开「传输详情」才显示协议诊断。

雪雾工厂默认采用日序的每日活动消耗目标，可在安装前修改表盘上的数字，重新安装生效。本人设置的数字和手环实时消耗分开显示。灯光仍按设备的原生热量比例变化。华为将[手环 8](https://consumer.huawei.com/cn/support/content/zh-cn00749518/)归于[仅步数目标可自定义的旧三环](https://consumer.huawei.com/cn/support/content/zh-cn15969350/)。日序不改写设备系统目标。

辉光池由手环本地的时辰、小时个位和分钟十位选图。11 点至 13 点以及 17 点至 19 点通过下层选图精确到 12:00 和 18:30。其余时间直接用时辰。手机不需要驻留或定时切换。

## 文件和适配

[华为的分辨率和版本说明](https://developer.huawei.com/consumer/cn/doc/content/resolution-version-0000001252603441/)将 194 × 368 屏幕对应到 HWHD07。[制作校验](https://developer.huawei.com/consumer/cn/doc/content/constraints-0000001580893701/)中，这一规格的资源包上限为 0.8 MB，完整 HWT 上限为 1.3 MB。实际可用空间和能存几个表盘取决于设备当前状态，单靠数量无法判断。见[华为安装排障说明](https://consumer.huawei.com/cn/support/content/zh-cn15838102/)。

下表是[首批在线文件](../watchfaces)使用原有背景时的大小。手机保留 HWT、说明和预览图，手环接收其中的表盘资源。

| 表盘 | HWT 字节数 | 发送字节数 |
| --- | ---: | ---: |
| 雪雾工厂 | 253239 | 246741 |
| 辉光池 | 458990 | 543547 |
| 终末地 | 227732 | 195822 |
| 雪豹 | 319258 | 157215 |
| 日照金山 | 266006 | 150667 |
| 光谱 | 130499 | 127438 |

应用从手环读取的是表盘列表和标识，未导出原厂预置表盘的文件。官方表盘请参考[运动健康的表盘管理](https://consumer.huawei.com/cn/support/content/zh-cn15982091/)。华为还提供[设计师上表测试说明](https://developer.huawei.com/consumer/cn/doc/content/watch-face-test-0000001252363479/)。

如需对照，可从社区项目 [Kanagawa Band 8 v12](https://github.com/menezesx2k26-byte/lab-band8-kanagawa-watchface/releases/tag/v12) 下载 `Kanagawa_Band8_v12.hwt`。它是独立作者的作品，未随日序分发。回放核对过的 HWT 为 136961 字节，SHA-256 为 `f4bf856b0914c9b73895cda5fd15bc01767edb7289421b0dbe07733158c80360`。

## 传输和验证

- 日序沿用 [Gadgetbridge](https://codeberg.org/Freeyourgadget/Gadgetbridge) 的文件传输格式。设备在 28/05 中指定起点和长度，日序按照协商的单元大小分包。可对照 [OpenWatch 上传流程](https://github.com/Hale-MTU/OpenWatch/blob/6891c2867375479d0d55eeea8e393c7cd1e1b171/devices/huawei/protocol/src/main/kotlin/tech/mmarca/openwatch/devices/huawei/HuaweiFileUpload.kt)。这些是开源实现的行为，华为的上表说明没有公开私有蓝牙时序。
- 手机会按蓝牙实际可写长度继续拆分。Android 14 起系统可能协商 517 字节的 MTU，发送端仍要尊重外设限制。参见 [Android 的 MTU 说明](https://developer.android.com/about/versions/14/behavior-changes-all#mtu-set-to-517)和[写入接口](https://developer.android.com/reference/android/bluetooth/BluetoothGatt#writeCharacteristic(android.bluetooth.BluetoothGattCharacteristic,%20byte%5B%5D,%20int))。
- 发送期间收到同一范围的重复请求，不重置分包序号。下一段先到就继续下一段。如果重复请求仍未得到后续确认，会处理一次已收到的补发要求。没有补发要求时，单凭超时不会重发。手环要求修正位置或停止时，在当前单元完成后处理。等待回复与发送耗时分开计算。
- 手机写完一个数据包只表明本机发送流程结束。收到 28/07 并回读新表盘编号后，日序才报告成功。遇到超时可展开「传输详情」查看请求范围、单元大小、蓝牙写入方式和补发次数。详情不包含设备地址、配对密钥或健康记录。
- [回放测试](../band/src/androidTest/java/com/codezyu/band/WatchfaceTransferTest.kt)覆盖相同请求、改变起点、长时间补发、设备中止和不回复。测试用 49152、65536 和 77824 字节模拟「雪雾工厂」19%、26%、31% 的手机进度。这些是复现用的边界，截图无法还原设备实际请求。回放验证传输字节和应答处理，具体固件能否安装仍以真机结果为准。
