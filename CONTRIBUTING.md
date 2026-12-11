# 贡献指南

欢迎提 issue 和 PR。先说三条规矩：

1. **不直接推 main/master**：所有改动走分支 + PR，等维护者审完再合。
2. **改密码学核心（`core/`）必须带测试**：`tools/jvm/TestCore.java` 里加回归用例，跑过再提 PR。
3. **别加第三方依赖**：本项目刻意保持零依赖；新功能先用标准库实现，实在绕不过去先开 issue 讨论。

## 本地构建与测试

不需要 Gradle，也不需要 Android Studio。构建链是 `javac → d8 → aapt2 → zipalign → apksigner`（见 `docs/BUILD.md`）。

```bash
# 核心逻辑测试（需要 JDK 17+）
mkdir -p build/jvm
javac -encoding UTF-8 -d build/jvm \
  app/src/main/java/io/keyroll/app/core/{Kdf,RollEngine,Vault,QrCode}.java \
  tools/jvm/TestCore.java
java -cp build/jvm TestCore

# QR 独立校验（需要上面先跑完 TestCore，它会生成 build/qr.*）
python3 tools/qrcheck.py

# 打 APK（需要 Android SDK：platforms/android-34 + build-tools/34.0.0）
export ANDROID_SDK_ROOT=/path/to/android-sdk
./build.sh
# → build/keyroll-signed.apk
```

本机没有 Android SDK 时，`./build.sh` 会自动退回纯 Python 打包器（`tools/apkbuild.py`），
构建末尾必跑 `tools/validate_apk.py` 校验。

## 提 PR 的格式

- 标题一句话说清改了什么。
- 正文写：为什么改、改了哪些文件、测试怎么跑的（贴 TestCore / qrcheck 的结果）。
- 只改一件事：修 bug、加功能、改文档分开提。

## 报告问题

开 issue 时请写清：版本号（或 commit）、复现步骤、期望结果、实际结果。安全问题请走 `SECURITY.md`，不要开公开 issue。
