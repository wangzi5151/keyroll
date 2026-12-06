# 构建说明

KeyRoll 的构建链有两条，默认走官方 aapt2：

```
javac → d8 → aapt2 compile/link → zip 加 classes.dex → zipalign -p 4 → apksigner(v1+v2+v3)
```

aapt2 不可用时自动退回纯 Python 打包器（`tools/apkbuild.py`，自己生成 AXML + ARSC）。

## 依赖

- JDK 17
- `$ANDROID_SDK_ROOT/platforms/android-34/android.jar`
- `$ANDROID_SDK_ROOT/build-tools/34.0.0/`（`d8`、`lib/apksigner.jar`）
- **aapt2 + zipalign**：x86_64 主机直接用 build-tools 里的；**arm64 主机**用
  [lzhiyong/android-sdk-tools](https://github.com/lzhiyong/android-sdk-tools) 的静态构建
  （`android-sdk-tools-static-aarch64.zip`），解压到 `/workspace/android-tools-arm64`
  或通过 `AAPT2=... ZIPALIGN=... ./build.sh` 指定
- python3（标准库）

## 用法

```bash
export ANDROID_SDK_ROOT=/path/to/android-sdk
./build.sh
```

产物 `build/keyroll-signed.apk`；首次构建会生成调试签名 `build/keyroll.jks`（口令 `keyroll2024`）。

构建脚本最后会自动跑两项检查：`apksigner verify` 和 `tools/validate_apk.py`。

## ⚠️ 真机装不上的那次教训

第一版我用纯 Python 生成 `resources.arsc`，`apkanalyzer`、自写校验器、`apksigner verify` 全部通过，
但真机（MIUI）安装直接报：

```
解析软件包时出现问题 (33) / packageInfo is null
```

即 `PackageParser` 返回 null。查下来是资源表本身的问题——`resources.arsc` 是二进制格式里检查最严的一块，
"看起来对"和"系统认"是两件事。现在的做法：

1. **资源表交给 aapt2**（哪怕要多花 17MB 去下一份 arm64 静态构建）
2. 如果非要用 Python 打包器，至少要满足 Android 11+ 的硬性要求：
   `resources.arsc` **STORED（不压缩）+ 4 字节对齐**（`tools/apkbuild.py` 里的 `write_zip`
   用 `0xD935` padding extra-field 实现对齐）
3. 构建末尾跑 `tools/validate_apk.py`，它按 PackageParser / ResTable / ResXMLTree 的规则重查：
   chunk 越界、字符串索引越界、entry 值类型、arsc 包名与 manifest 一致、drawable 指向的文件是否存在。

## tools/apkbuild.py（兜底打包器）做了什么

1. **AXML 写入器**：元素树 → 二进制 XML。要点：属性名字符串必须排在字符串池最前，与
   `RES_XML_RESOURCE_MAP` 一一对齐；`ResXMLTree_node` 的 16 字节头里已含 `lineNumber/comment`，
   再多写 8 字节会让后续 chunk 全部错位。
2. **ARSC 写入器**：全局字符串池 + `ResTable_package`（`0x120` 头：8B chunk 头 + 4B id +
   256B UTF-16 包名 + 5×u32 偏移）+ 每类型一组 `ResTable_typeSpec` / `ResTable_type`（84 字节头，含 64 字节 config）。
3. **ARSC 读取器**：解析 `android.jar` 的 `resources.arsc` 反查框架资源 ID，例如
   `Theme.Material.NoActionBar = 0x0103022e`、`sym_def_app_icon = 0x01080093`；支持 Android 14 框架表的
   **sparse（`flags&1`）/ offset16（`flags&2`）** 压缩编码。
4. **zip 写入器**：手写 local file header / central directory，支持 STORED + 对齐。

## 踩坑记录

| 现象 | 原因 |
|---|---|
| `apkanalyzer: Unknown chunk type: -1` | AXML 里 start/end element 的 chunk 头多写了 8 字节（`line/comment` 属于 16 字节节点头） |
| 资源解析全乱 | `ResTable_package` 头按 6 个 u32 打包，实际是 5 个，整体后移 4 字节 |
| 真机 `packageInfo is null` | `resources.arsc` 被 deflate 压缩（Android 11+ 要求 STORED + 4 字节对齐）；手搓资源表本身也不被接受 |
| 图标不显示 | `mipmap` 条目必须是 `Res_value{TYPE_STRING, "res/mipmap/ic_launcher.png"}` |
| `aapt2: cannot execute` | 主机是 aarch64，官方 build-tools 是 x86_64 ELF → 换 lzhiyong 的静态 arm64 构建 |
| `build.sh` 明明有 aapt2 却走了 Python 分支 | `set -o pipefail` + `... | head -1` 触发 SIGPIPE，探测函数返回失败 |

## 校验命令

```bash
A=$ANDROID_SDK_ROOT/cmdline-tools/latest/bin/apkanalyzer
$A apk summary        build/keyroll-signed.apk
$A manifest print     build/keyroll-signed.apk
$A dex packages       build/keyroll-signed.apk | head
$AAPT2 dump badging   build/keyroll-signed.apk
java -jar $ANDROID_SDK_ROOT/build-tools/34.0.0/lib/apksigner.jar verify -v --min-sdk-version 21 \
     build/keyroll-signed.apk
python3 tools/validate_apk.py build/keyroll-signed.apk
```
