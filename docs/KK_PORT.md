# Android 4.4 上的液态玻璃 —— 实现与踩坑记录

目标机：**OPPO A31** / Android 4.4.4（API19）/ armeabi-v7a / 480×854（hdpi，约 320×569dp）
/ 骁龙 410 四核 1.2GHz / 1GB RAM。

原工程 `android/` 是 **minSdk 33**，界面完全建立在 `QWEA0/Liquid-Glass-Android` 之上
（RenderNode + AGSL RuntimeShader 逐帧折射真实背景），4.4 上连装都不让装。
`android-kk/` 是它的 API19 分支：功能、三页结构、交互全保留，材质层换成
**普通 Canvas + GPU 位图绘制**，不依赖任何 API21+ 能力。

最终效果：一块能看见背后景物的通透玻璃，带一道边光；关掉液态玻璃则退化为 iOS7 那种厚磨砂。

---

## 一、先认清差距

| 原实现 | 依赖 | 4.4 有吗 |
|---|---|---|
| `LiquidGlassView`（AGSL 单 pass 透镜） | RuntimeShader（API33） | ✗ |
| `ScrollEdgeBlurView`（渐进模糊条） | RenderEffect（API31） | ✗ |
| 卡片阴影 | elevation / Outline（API21） | ✗ |
| 翻页动态模糊 | RenderEffect（API31） | ✗ |
| 缓动曲线 | PathInterpolator（API21） | ✗ |
| 图标 | VectorDrawable（API21） | ✗ |
| 状态栏图标反色 | WindowInsetsController（API30） | ✗ |
| 通知渠道 | NotificationChannel（API26） | ✗ |
| 系统栏配色 | Window.setStatusBarColor（API21） | ✗ |
| `Switch` 轨道染色 / 隐藏文字 | setTrackTintList / setShowText（API21） | ✗ |
| 滚动监听 | View.setOnScrollChangeListener（API23） | ✗ |
| 字体字距 | TextView.setLetterSpacing（API21） | ✗ |
| `findViewById` 泛型 | API26 | ✗ |
| TLS1.2 | 默认启用是 API20+ | ✗ |
| Let's Encrypt 根证书 | 4.4 内置根是 2014 年的 | ✗ |

结论：**不是改个 minSdk 就能跑**，材质、图标、TLS、通知、布局全都要另写一套。

---

## 二、玻璃怎么做

### 2.1 核心思路

GPU 那条路（逐帧折射真实背景）在 4.4 上彻底不通，于是把「着色器」拆成**几次位图贴图**：

```
采样源（启动时算一次） → 每个玻璃控件按屏幕坐标取样 → 圆角裁剪 → 一道边光
```

每张卡每帧只有 **2 次绘制**：一次 `drawBitmap`、一次描边。

### 2.2 采样源：两张预模糊的壁纸

启动时把壁纸降采样到 1/2，做**线性光空间**的盒式模糊（见 3.3），出两张：

| 用途 | 缩放 | 半径 / 遍数 | 效果 |
|---|---|---|---|
| `bodyBitmap()` 厚磨砂 | 1/2 | r=3 × 3 遍 | 关掉液态玻璃时用（iOS7 风） |
| `edgeBitmap()` 轻磨砂 | 1/2 | r=1 × 1 遍 | 开液态玻璃时用（能认出景物） |

**通透 ≠ 不模糊。** 把半径调到 r=1 再往上砍，玻璃就彻底消失、只剩一圈白线（踩过）。
必须保留可感知的模糊量，同时用 alpha 控制透光率。

### 2.3 绘制：按屏幕坐标取样

```java
getLocationOnScreen(loc);
float kx = body.getWidth() / (float) screenWidth;   // 位图 → 屏幕
srcRect.set(loc[0]*kx, loc[1]*ky, (loc[0]+w)*kx, (loc[1]+h)*ky);
canvas.clipPath(圆角矩形);
canvas.drawBitmap(bitmap, srcRect, dstRect, paint);  // dstRect = 控件本地 0,0,w,h
```

取**屏幕坐标**而不是控件本地坐标，好处是控件平移/滚动/翻页时，玻璃里的景自动跟着走
（代价见 3.7：必须自己 invalidate）。

### 2.4 边光

沿边框画一条 1.6dp 的渐变描边，左上最亮 → 中段近乎透明 → 右下再起一点：

```java
new LinearGradient(0, 0, w*0.8f, h,
    new int[]{0xE6FFFFFF, 0x1FFFFFFF, 0x8CFFFFFF},
    new float[]{0f, 0.52f, 1f}, CLAMP)
```

玻璃的"边"就靠这一条线交代。**不要再加第二圈内反光、也不要描边冒充投影**——
那会变成两圈同心轮廓线，看着像 bug（见 3.6）。

### 2.5 两种模式

| 设置 | 采样源 | alpha | 额外 |
|---|---|---|---|
| 液态玻璃 **开** | 轻模糊 | 190 | 边光 |
| 液态玻璃 **关** | 厚模糊 | 238 | 奶白 0x70FFFFFF + 1px 细线（iOS7 风） |

---

## 三、踩过的坑（现象 → 根因 → 修法）

### 3.1 逐像素折射：数学对，机器扛不住

**现象**：第一版按圆角矩形 SDF 逐像素求法线、把采样点沿法线外推，视觉上确实像透镜，但一拖动就卡死。
**根因**：一张卡 1.4 万像素、5 张卡一帧 7 万像素，Dalvik 上每帧几毫秒起步。
**修法**：整条链路删掉，改成位图贴图。
**教训**：CPU 上做全屏逐像素效果，在 1GB/骁龙410 上不成立。

### 3.2 BitmapShader 缩放取样：规则横条纹

**现象**：玻璃上出现一条条横向错位的条纹。
**排查**：把同一套模糊算法用 Python 复现，输出干净 → 不是算法问题。
**根因**：`BitmapShader + setLocalMatrix + 缩放` 在 Adreno 306 上出错；同一帧里同一个
shader 被反复改矩阵更严重。
**修法**：全部改回 `clipPath + drawBitmap(bitmap, srcRect, dstRect)`。
**教训**：**API19 上不要用 BitmapShader 做缩放取样。**

### 3.3 玻璃发黑：模糊在 sRGB 空间做平均

**现象**：玻璃比壁纸明显暗一块，像深色塑料。
**根因**：sRGB 是非线性的（gamma≈2.2），亮部（阳光、亮叶）和暗部直接平均，感知上会被压暗。
**修法**：`sRGB → 线性光 → 模糊 → 转回 sRGB`（256 项 / 4096 项查表），再补 5% 亮度。
**教训**：任何模糊/缩放类运算，先想清楚在哪个色彩空间做。

### 3.4 半透明层叠 → alpha 累加 → 塑料边

**现象**：用几条半透明环带做折射，边缘变成一圈实心。
**根因**：不重叠才对；叠在一起 alpha 累加，越靠边越不透明。
**修法**：环带用 `Path`（外框减内框，EVEN_ODD）切出互不重叠的区域。

### 3.5 离散环带折射 → 跑道式横带

**现象**：卡片上沿出现一条条横带，像跑道。
**根因**：3 条环带各用不同取景倍率（1.22 / 1.12 / 1.05），交界处必然跳一下。
**修法**：4.4 上做不了连续过渡（逐像素太慢、shader 出条纹），**放弃环带折射**，
玻璃做成一块均匀的磨砂 + 一道边光。
**教训**：离散近似要么足够密，要么别做。

### 3.6 描边冒充投影 → 两圈同心轮廓线

**现象**：玻璃外面出现两圈"色块"轮廓。
**根因**：4.4 没有 elevation，我用 3 条不同宽度的描边假装阴影；描边是线不是面，读起来就是轮廓。
**修法**：整个删掉。真要投影得用**填充**圆角矩形叠低 alpha，不能用 stroke。

### 3.7 拖动时玻璃像贴纸

**现象**：一滚动，玻璃里的景跟着卡片一起平移，像贴上去的图片。
**根因**：玻璃按屏幕坐标取样，但滚动时父容器只是**平移**，Android 会缓存复用子 View 的
显示列表、**不再执行 onDraw**。
**修法**：`onScrollChanged` 里每帧 `GlassKit.invalidateGroup(col)`。
**教训**：**按屏幕坐标取样的自绘 View，父容器移动时不会自动重画，必须自己 invalidate。**

### 3.8 白底白字

**现象**：玻璃是亮的，字还是白的，几乎看不清。
**根因**：字色按**壁纸**平均亮度判定，但玻璃里叠了 +5% 提亮、关掉玻璃还有 44% 奶白，
实际背景比壁纸亮得多。
**修法**：按「玻璃等效亮度」判定（`lum*1.05` / `lum*0.55+0.45`），阈值 190；
单卡区域判定阈值 0.70。另外给浅色字加一层淡投影（`setShadowLayer`），压在亮部也不糊。

### 3.9 字体颜色手动开关"改了没反应"

**现象**：设置里选「深色」，丸子是绿的、prefs 也存对了，但文字仍是白的。
**根因**：`Look` 里 `text()/sub()/accent()/danger()…` **全部直接读私有字段 `light`**，
只有 `isLight()` 里处理了手动模式 → 手动设置只影响了玻璃和底栏，文字颜色压根没走这条路。
**修法**：所有取色方法统一 `return isLight() ? …`。
**教训**：**开关类功能改完先打值验证链路**（`Log.i("LOOK", forced/isLight/TEXT)`），
别只看 UI 状态——UI 对、数据对，不代表用它的那一层接上了。

### 3.10 底栏字色和卡片不统一

**根因**：`TabBarView` 是 Canvas 自绘，颜色自己按"每个格子的壁纸亮度"算，和卡片的 `Look` 主题是两套逻辑。
**修法**：底栏也读 `Look.isLight()`，全局一套判定。

### 3.11 VectorDrawable 在 4.4 上是空的

`<vector>` 是 API21 才有的。`tools/vector2png.py` 把 `res/drawable/ic_*.xml` 的
pathData 自己光栅化成 96×96 PNG：解析 M/L/H/V/A/Z、nonzero 填充、圆头描边、4× 超采样。
纯标准库实现，没有外部依赖。

### 3.12 TLS：MQTT 连不上

**现象**：`SSL handshake aborted … tlsv1 alert protocol version`。
**根因**：4.4 的 SSLSocket 默认只启用 TLS1.0，服务器要求 1.2；且内置根证书是 2014 年的，
没有 Let's Encrypt 的 ISRG Root X1。
**修法**：`Tls.java` 建连后强制 `setEnabledProtocols(TLSv1.2/1.1/1.0)`；
把 ISRG Root X1/X2、DigiCert Global Root G2 打进 `assets/certs/`，
做「系统信任库优先、不认再查内置根」的组合校验。

### 3.13 ntfy 回落通道谈不下来

**现象**：`sslv3 alert handshake failure`。
**根因**：ntfy.sh 的 nginx 只放行 GCM/CHACHA 套件，4.4 的 OpenSSL 只到 AES-CBC。
**修法**：https 失败一次后整体退到 80 端口明文（这条通道本来就只在校园网封 8883 时才用）。

### 3.14 浮层在小屏上撑出屏幕

320×569dp 上，定时浮层（两个滚轮 + 标题 + 按钮）比一屏还高，被裁掉。
**修法**：浮层内容套一层限高 78% 的 `ScrollView`；滚轮行高 44dp→34dp；卡片内边距 18→15dp。

### 3.15 翻页动态模糊没效果

**现象**：开关打开了，看不出来。
**根因**：拖影层夹在"壁纸和内容之间"，被不透明的卡片全挡住。
**修法**：挪到内容**之上**。4.4 没有 RenderEffect，改成启动时把壁纸**横向**糊成 4 档，
翻页按速度挑一档淡入（alpha 0.45），落位立刻撤掉。

---

## 四、性能账

| 版本 | 每帧成本 | 实际表现 |
|---|---|---|
| 逐像素 SDF 折射 | 5 卡 × 1.4 万像素 | 拖动直接卡死 |
| clipPath + 4 层环带 + 3 层描边投影 | ~9 次绘制/卡 | 能跑，但边缘出现跑道/双圈 |
| **最终版：clipPath + 1 次贴图 + 1 道边光** | **2 次绘制/卡** | 连续滚动约 20% 单核，跟手 |

测量方法（4.4 的 top 不支持 `-o`）：

```bash
adb shell "top -n 1 -m 5 -s cpu"      # 滚动时采样
adb shell "dumpsys gfxinfo com.campus.plug"   # 4.4 只有视图层级，没有帧耗时
```

---

## 五、构建与调试

### 5.1 构建

```powershell
cd android-kk
powershell -ExecutionPolicy Bypass -File build_apk_kk.ps1
adb install -r ESP32Control-kk.apk
```

- 编译/资源链接都用 **官方 platforms/android-19/android.jar**（`android-19_r04.zip`），
  这样任何 API21+ 调用会**直接编译报错**，而不是等真机崩。
- `d8 --min-api 19`，`apksigner --min-sdk-version 19` 生成 v1 JAR 签名（4.4 只认这个）。
- 复用 `keystore/esp32ctl.keystore`，可与原版同签名覆盖安装。

### 5.2 调试手法

```bash
ADB=.../platform-tools/adb.exe

# 截图（Git Bash 会把 /sdcard 转成 Windows 路径，必须加 MSYS_NO_PATHCONV）
MSYS_NO_PATHCONV=1 $ADB shell "screencap -p /sdcard/x.png"
MSYS_NO_PATHCONV=1 $ADB pull /sdcard/x.png x.png

# 控件真实坐标（比目测点屏幕可靠得多）
MSYS_NO_PATHCONV=1 $ADB shell "uiautomator dump /sdcard/ui.xml"
grep -o 'text="深色"[^>]*bounds="[^"]*"' ui.xml

# 链路验证：开关类改动先打值，别只看 UI
MSYS_NO_PATHCONV=1 $ADB logcat -d -v brief -s LOOK:V

# 屏幕别自动息屏（否则截图全是黑的）
MSYS_NO_PATHCONV=1 $ADB shell "settings put system screen_off_timeout 1800000"
```

---

## 六、已知限制

1. **没有实时模糊**：玻璃后面是启动时算好的糊壁纸，不是此刻屏幕上的内容。
   卡片叠卡片时，上层玻璃不会把下层卡片糊掉（原库会）。
2. **没有逐像素折射/色散**：边缘只有一道边光，没有真正的光线弯折。
3. **TLS 依赖内置根证书**：换服务端证书链要同步更新 `assets/certs/`。
4. 4.4 的状态栏图标只能是白色，浅色壁纸靠顶部内容自行处理可读性。
5. 翻页动态模糊只是"整屏糊壁纸淡入"，不是真的运动模糊。

---

## 七、如果还要往前推

- **更通透**：调 `BODY_ALPHA`（190）和 `edgeBitmap` 的模糊半径，两者要一起调——
  只降 alpha 会让玻璃消失，只降模糊会让它变成色块。
- **要折射**：唯一可行的是把卡片渲染成位图后做**一次**位移贴图并缓存，
  只在尺寸/主题变化时重算；滚动时用平移近似。代价是拖动时玻璃里的景会有几十像素偏差。
- **要投影**：用**填充**圆角矩形叠 2~3 次低 alpha（0x0A 一档），不要用描边。
