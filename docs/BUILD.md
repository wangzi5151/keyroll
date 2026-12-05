# 构建说明（不用 aapt / 不用 Gradle）

KeyRoll 的构建链刻意绕开了 Android 官方构建工具链。原因很实际：目标机器是 aarch64，Google 只发布 x86_64 的 `aapt2/zipalign`，而 Gradle + AGP 又要额外下几百 MB 依赖。于是整条链压成四步：

```
javac  →  d8 (纯 Java，随 build-tools 的 lib/d8.jar 发布)
       →  tools/apkbuild.py  (生成 AXML + resources.arsc + zip)
       →  apksigner (纯 Java，lib/apksigner.jar)
```

## 依赖

- JDK 17
- `android-sdk/platforms/android-34/android.jar`
- `android-sdk/build-tools/34.0.0/`（只用 `lib/d8.jar`、`lib/apksigner.jar`、`d8` 脚本）
- python3（标准库即可）

环境变量 `ANDROID_SDK_ROOT` 指向 SDK 根目录。

## 用法

```bash
export ANDROID_SDK_ROOT=/workspace/android-sdk
./build.sh
```

产物：`build/keyroll-signed.apk`（首次构建会自动生成调试签名 `build/keyroll.jks`，口令 `keyroll2024`）。

## apkbuild.py 做了什么

1. **AXML 写入器**：把 `<manifest>` 元素树写成二进制 XML。
   要点：属性名字符串必须排在字符串池最前面，且与 `RES_XML_RESOURCE_MAP` 的条目一一对齐；`ResXMLTree_node` 的 16 字节头里就包含 `lineNumber/comment`，再多塞 8 字节就会让后续 chunk 全部错位。
2. **ARSC 写入器**：全局字符串池 + `ResTable_package`（`0x120` 头：8B chunk 头 + 4B id + 256B UTF-16 包名 + 5×u32 偏移）+ 每种资源一个 `ResTable_typeSpec` 与一个 `ResTable_type`（84 字节头，含 64 字节 config）。
3. **ARSC 读取器**：解析 `android.jar` 里的 `resources.arsc` 反查框架资源 ID，例如
   `Theme.Material.NoActionBar = 0x0103022e`、`sym_def_app_icon = 0x01080093`。
   读取器支持 Android 14 框架表使用的 **sparse（`flags&1`）与 offset16（`flags&2`）压缩编码**，否则只能读到一半条目。
4. **打包与签名**：`zipfile` 写入 `AndroidManifest.xml / resources.arsc / res/** / classes.dex`，再调用 `apksigner`（v2+v3）。

## 踩过的坑（省得你再踩）

| 现象 | 原因 |
|---|---|
| `apkanalyzer: Unknown chunk type: -1` | AXML 里 start/end element 的 chunk 头多写了 8 字节（`line/comment` 属于 16 字节节点头） |
| 资源解析全乱 | `ResTable_package` 头按 6 个 u32 打包，实际是 5 个（`typeIdOffset` 之后没有字段），整体后移 4 字节 |
| 图标不显示 | `mipmap` 条目必须是 `Res_value{TYPE_STRING, "res/mipmap/ic_launcher.png"}`，随便塞字节数组是读不出来的 |
| `aapt2: cannot execute` | 机器是 aarch64，官方 build-tools 是 x86_64 ELF —— 这正是本项目不用 aapt2 的原因 |

## 校验方法

```bash
A=$ANDROID_SDK_ROOT/cmdline-tools/latest/bin/apkanalyzer
$A apk summary   build/keyroll-signed.apk
$A manifest print build/keyroll-signed.apk
$A dex packages  build/keyroll-signed.apk | head
java -jar $ANDROID_SDK_ROOT/build-tools/34.0.0/lib/apksigner.jar verify -v build/keyroll-signed.apk
```
