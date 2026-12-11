# KeyRoll · 时轮密钥

> 一个"实时滚动密钥"的文件加密工具：密钥每 30 秒换一档，文件内容用一条**不断自我演化**的密钥流滚动加密。
> 想要解开内容，就必须在**密钥窗口还开着**的时候，用**当前正在滚动的密钥**去解。

<p align="center">
  <img src="docs/ui-mock.png" width="380" alt="KeyRoll HUD">
</p>

<p align="center">
  <img alt="build" src="https://github.com/wangzi5151/keyroll/actions/workflows/build.yml/badge.svg">
  <img alt="release" src="https://img.shields.io/github/v/release/wangzi5151/keyroll">
  <img alt="platform" src="https://img.shields.io/badge/Android-8.0%2B%20(API%2026)-00E5FF?style=flat-square">
  <img alt="size" src="https://img.shields.io/badge/APK-100%20KB-FF2D95?style=flat-square">
  <img alt="deps" src="https://img.shields.io/badge/dependencies-zero-8B5CFF?style=flat-square">
  <img alt="license" src="https://img.shields.io/badge/license-MIT-35D6A4?style=flat-square">
</p>

---

## 它到底在滚什么

KeyRoll 把"密钥"拆成两层，两层都在动：

| 层 | 说明 | 周期 |
|---|---|---|
| **窗口层** | `WK = SHA256(MK ‖ 0x01 ‖ window)`，`window = unixTime / 30`。每 30 秒整档切换（类似 TOTP） | 30 s |
| **滚动层** | 载荷密钥 `PK = SHA256(WK ‖ 0x02 ‖ nonce)`，密文按 32 字节一块，每块 `state = SHA256(state ‖ PK ‖ counter)`，**下一块的密钥由上一块派生** | 32 B / 块 |
| **显示层** | HUD 上那串 32 位十六进制 `= SHA256(WK ‖ 0x04 ‖ second)`，每**秒**滚一次 | 1 s |

- 解密必须从第 0 块开始回放整条滚动链，不能随机访问 → 想解内容就得"从头跟着滚"。
- 容器头记录了创建时的 `window` 与 `TTL`。时效锁到期后，KeyRoll 直接拒绝解密（`E_EXPIRED`）。
- 完整性由 `HMAC-SHA256(WK, header ‖ ciphertext)` 保证：改一个字节、错一个口令，都会被拒。

> 想更严谨的密码学细节（以及哪些是"设定"、哪些是"保证"），见 [docs/CRYPTO.md](docs/CRYPTO.md)。

## 功能

- **密封文件** — 单个或批量（自动打成 zip 再封），输出 `.kroll` 容器
- **解锁文件** — 口令 + 当前窗口校验 → 还原原始文件（或还原成 zip 由你解压）
- **时效锁** — 永久 / 5 分钟 / 1 小时 / 24 小时；到期即自毁式拒解
- **密钥二维码** — 把「窗口码」用纯 Java 现场生成 QR（自写 Reed-Solomon 编码器），另一台设备可对齐同一把钥匙
- **Blackbox 日志** — 每次密封/解锁/拒解都留痕
- **全自绘 HUD** — 单 View + Canvas：透视网格、十六进制雨、扫描线、霓虹呼吸、逐字滚动乱码、频谱遥测

## 架构

```
app/src/main/java/io/keyroll/app/
├── MainActivity.java         SAF 选文件、口令流程、线程编排、对话框
├── core/
│   ├── Kdf.java              SHA-256 / HMAC / PBKDF2（手写，行为可预期）
│   ├── RollEngine.java       窗口密钥 + 滚动流密钥 + HUD 实时密钥
│   ├── Vault.java            .kroll 容器格式、加解密、zip 打包
│   ├── QrCode.java           从零实现的 QR 编码器（byte 模式 / 纠错级 M / v1–v10）
│   └── History.java          SharedPreferences 运行日志
└── ui/
    ├── NeonPanel.java        整个 HUD（背景/密钥/按钮/遥测/进度环）
    └── QrView.java           QR 渲染
```

零第三方依赖：没有 Gradle、没有 AndroidX、没有 AppCompat —— 只有一个 Activity 和一套自绘 View。

## 构建

**不需要 Gradle，也不需要 Android Studio。** 构建链是：

```
javac → d8(纯 Java) → aapt2(资源) → zip 加 dex → zipalign -p 4 → apksigner(v1+v2+v3)
```

没有 aapt2 时自动退回纯 Python 打包器（`tools/apkbuild.py`，自己生成 AXML + resources.arsc）。

```bash
export ANDROID_SDK_ROOT=/path/to/android-sdk   # 需要 platforms/android-34 + build-tools/34.0.0
./build.sh
# → build/keyroll-signed.apk
```

arm64 主机上 aapt2 跑不起来（官方 build-tools 是 x86_64 ELF），用
[lzhiyong/android-sdk-tools](https://github.com/lzhiyong/android-sdk-tools) 的静态 aarch64 构建即可。

`tools/apkbuild.py` 是兜底方案：直接生成二进制 `AndroidManifest.xml`（AXML）和 `resources.arsc`，并内置一个
ARSC **读取器**（从 `android.jar` 反查框架资源 ID，比如主题 `0x0103022e`；支持 Android 14 框架表的 sparse 压缩编码）。

> 这个兜底方案曾经害我翻车：手搓的 `resources.arsc` 能让 `apkanalyzer` 和自写校验器全票通过，
> 真机却报 `packageInfo is null`。资源表这种格式，**"看起来对"和"系统认"是两件事**。
> 现在默认走 aapt2，并且构建末尾必跑 `tools/validate_apk.py`（按 PackageParser 规则重查）。

细节见 [docs/BUILD.md](docs/BUILD.md)。

## 自测

```bash
# 核心逻辑（加解密往返、错误口令、防篡改、时效锁、PBKDF2 标准向量）
javac -d build/jvm \
  app/src/main/java/io/keyroll/app/core/{Kdf,RollEngine,Vault,QrCode}.java \
  tools/jvm/TestCore.java
java -cp build/jvm TestCore

# QR 独立校验：重新推函数图形、BCH 校验格式位、解交织、Reed-Solomon 伴随式
python3 tools/qrcheck.py
```

`TestCore` 当前 16/16 通过；`qrcheck` 输出 `QR VERDICT: VALID`（伴随式全零 + 载荷回读一致）。

## 限制（写清楚，别踩坑）

- 单文件/单批 ≤ 48 MB（整包读进内存，未做流式）
- 忘记口令 = 内容永久丢失，没有后门、没有找回
- 时效锁是**客户端策略**：挡的是"过期后继续用 App 解"，不是物理不可逆（详见 CRYPTO.md 的坦白章节）
- 只做了静态混淆层面的克制：本项目没有加壳/反调试，别拿它当军用工具

## License

MIT
