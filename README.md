# SmartControl

ESP32-S3 智能插座控制 + 教务公告推送。固件（Arduino/ESP-IDF 风格 C++）与原生 Android App（手工构建，无 Gradle）并存。

---

## 目录结构

```
SmartControl/
├── firmware/
│   └── ESP_program_end/          # Arduino sketch（.ino 与文件夹同名，勿改名）
│       ├── ESP_program_end.ino    # 主程序：模式机、指令分发、QQ 回执
│       ├── config.h               # 全部可调参数（WiFi、MQTT、教务、插座、引脚）
│       ├── mqttchan.*  ntfy.*     # 主通道 MQTT / 回落通道 ntfy
│       ├── campusnet.*            # 校园网认证（含验证码 OCR）
│       ├── push.*  mail.*  newscfg.*  attachment.*   # 公告抓取、邮件、附件
│       ├── schedule.*  plugtimer.*  plug.*  runmode.*  storage.*
│       ├── build.bat              # arduino-cli 编译
│       ├── flash.bat              # esptool 分地址烧录（★ 必须用它，别用 arduino-cli upload）
│       └── partitions.csv         # 自定义分区表（app0@0x50000）
├── android/                      # Android App 工程（纯 Java，无 Gradle）
│   ├── src/com/campus/plug/         # 源码
│   ├── res/  assets/              # 资源与内置壁纸
│   ├── libs/                     # liquidglass-classes.jar + kotlin-stdlib
│   ├── vendor/                   # 液态玻璃库原始 AAR + 解包出的 res/jni（构建必需，勿删）
│   ├── keystore/esp32ctl.keystore # 签名密钥（★ 勿删，否则无法覆盖安装）
│   ├── AndroidManifest.xml
│   └── build_apk.ps1             # 一键构建 APK
├── android-kk/                   # ★ Android 4.4（API19）分支，见 docs/KK_PORT.md
│   ├── src/                      # 同一套源码 + com/example/liquidglass 的 CPU/GPU 玻璃实现
│   ├── res/                      # vector 图标已光栅化成 PNG（4.4 不认 <vector>）
│   ├── assets/certs/             # 4.4 缺的根证书（Let's Encrypt / DigiCert G2）
│   ├── tools/vector2png.py       # 图标光栅化脚本
│   └── build_apk_kk.ps1          # 用 platforms/android-19 编译，v1 签名
├── docs/
│   ├── ANDROID_DEV_GUIDE.md       # ★ 安卓开发实战手册（手工构建/液态玻璃/手势分页/踩坑）
│   └── KK_PORT.md                 # ★ 4.4 移植与「老机器上的液态玻璃」方案
└── dist/
    ├── ESP32Control.apk           # 当前发布包（v1.8）
    └── ESP32Control-kk.apk        # Android 4.4 版（v1.8-kk）
```

---

## 快速开始

### 编译固件

```bat
cd firmware\ESP_program_end
build.bat
```

产物在 `build\ESP_program_end.ino.bin`（`build\` 是编译缓存，可随时删除重建）。

### 烧录固件（ESP32-S3-N16R8）

```bat
cd firmware\ESP_program_end
flash.bat
```

> ★ 必须用 `flash.bat`（esptool 分地址写：bootloader@0x0 / partitions@0x8000 / otadata@0x49000 / **app@0x50000**）。
> 用 `arduino-cli upload` 会按旧地址 0x10000 写入，直接把设备写砖。波特率固定 115200。

### 构建 App

```powershell
cd android
powershell -ExecutionPolicy Bypass -File build_apk.ps1
```

产物 `android\ESP32Control.apk`。依赖：便携 JDK17 + Android SDK 36（build-tools 36.0.0），脚本里路径可用变量调整。

### 安装到手机

国产 ROM 通过 USB 安装需在手机上点「允许」，或直接把 APK 拷过去手动安装。

```powershell
adb install -r --no-incremental ESP32Control.apk
```

---

## 技术栈速览

| 层 | 实现 |
|---|---|
| 固件 | ESP32-S3（16MB Flash + OPI PSRAM），Arduino 框架 + 自定义分区表，BLE 按需初始化、深睡省电 |
| 传输 | MQTT（`broker.emqx.io`）优先，ntfy.sh:443 自动回落；设备状态带 `ch` 字段供 App 选路 |
| App UI | 纯 Java View 体系，无 Gradle；**液态玻璃**用 `QWEA0/Liquid-Glass-Android`（AGSL 单 pass 透镜） |
| 交互 | 三页横滑（单一 `pageOffset` 连续位移模型）、玻璃水滴跟手底栏、果冻按压、翻页动态模糊 |
| 配色 | 壁纸亮度网格 + 局部区域测光 → 每个组件独立选黑/白字 |
| 推送 | 教学管理公告（含附件）→ 邮件 / QQ / App 通知 |

---

## 关键约定（改代码前必读）

1. **`keystore/esp32ctl.keystore` 不能丢**：丢了以后新包签名不同，只能先卸载旧版（数据全丢）。
2. **`android/vendor/lg/res` 与 `vendor/lg/jni` 不能删**：手工构建靠它们合编库资源、打包 native 库。
3. **不要给 `android/build/` 或 `firmware/ESP_program_end/build/` 做版本管理**，都是可再生的缓存。
4. **改固件分区/地址时同步 `flash.bat`**，否则烧录地址错位。
5. UI 改动前先读 `docs/ANDROID_DEV_GUIDE.md` 的第 3、4、6 节（玻璃刷新时机、动画抽搐、View 陷阱），能省掉大量返工。

---

## 变更记录

| 版本 | 内容 |
|---|---|
| v1.8-kk | Android 4.4 分支：液态玻璃改为「预模糊壁纸 + 屏幕坐标取样 + 边光」，每卡每帧 2 次绘制；新增字体颜色三档；翻页动态模糊改为横向拖影位图；TLS 补丁与内置根证书 |
| v1.8 | 设置页可调玻璃雾度/翻页模糊开关与强度；开关玻璃珠；定时加号玻璃化；传输通道详情收进二级菜单 |
| v1.7 | 玻璃水滴底栏（跟手联动）；按钮玻璃叠玻璃；果冻按压；智能卡片独立测光配色 |
| v1.6 | 弃用 CLEAR 材质（其固定 16% 压暗导致亮壁纸发灰），改 REGULAR + 关自适应染色 |
| v1.5 | 全量迁移到成熟液态玻璃库，删除自研预模糊贴片实现 |
| v1.2-1.4 | 双通道 MQTT/ntfy、QQ 回执开关、指令 1 秒挂起、翻页连续位移模型 |
