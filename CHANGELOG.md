# 更新记录

## 未发布

### 修掉的问题

- **截断的 `.kroll` 容器不再导致崩溃。** `Vault.peek` 以前只校验头部存在，没要求 32 字节 tag 必须完整；空载荷容器被截断后 `decrypt` 会抛 `ArrayIndexOutOfBoundsException` 而不是 `VaultException`。现在缺 tag 直接报 `E_CORRUPT`。
- **解密现在校验载荷长度。** 以前 `decrypt` 只按文件总长度算密文长度，头部记录的 `payloadLen` 没人对；截断载荷或尾部多出垃圾字节都会被悄悄接受（或报成口令错）。现在长度对不上就报 `E_CORRUPT`。
- **超长文件名在加密时就拒绝。** 文件名超过 65535 字节时，容器头的 2 字节长度字段会静默溢出，生成一个打不开的容器。现在 `encrypt` 直接抛 `IllegalArgumentException`。

### 工程

- 删掉 `RollEngine.random()`：从没被调用过，还用的是 `new Random()`（非密码学安全），留着只会误导人。随机数统一走 `SecureRandom`。
- `TestCore` 从 11 个检查加到 16 个，新增：空文件往返、空容器截断 tag、截断载荷、尾部垃圾、超长文件名。

## 1.0

- 首个 release：实时滚动密钥加密（30 秒窗口 + 32 字节块链式滚动）、时效锁、QR 窗口码、Blackbox 日志、全自绘 HUD。
