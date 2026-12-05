# 密码学设计说明

这份文档把 KeyRoll 的每个字节摊开讲，并且明确区分**密码学保证**和**产品设定**。

## 1. 密钥派生

```
MK  = PBKDF2-HMAC-SHA256(passphrase, salt, 120000, 32)
WK  = SHA256(MK ‖ 0x01 ‖ window_u64)          // 时间窗口密钥，30 秒一档
PK  = SHA256(WK ‖ 0x02 ‖ nonce_16)            // 每个容器独立的载荷密钥
```

- `salt` 每个容器独立随机 16 字节；`nonce` 同样独立随机。
- PBKDF2 是自己实现的（`Kdf.pbkdf2`），避免不同 ROM 上 `SecretKeyFactory` 行为差异；已用 RFC 6070 风格的 SHA-256 向量验证：
  `P="password", S="salt", c=2, dkLen=32 → ae4d0c95af6b46d32d0adff928f06dd02a303f8ef3c251dfd6e2d85a95474c43`
- HUD 显示的"实时密钥"用的是**会话盐**（`keyroll-session-v1`）派生的 `MK`，所以它每秒钟都在滚，用来做人工核对 / 二维码对齐。文件载荷另有随机盐，互不复用。

## 2. 滚动流密码

```
state_0 = SHA256(PK ‖ 0x03 ‖ nonce)
state_i = SHA256(state_{i-1} ‖ PK ‖ counter_i)     // counter 逐块递增
keystream_i = state_i                               // 32 字节
C = P ⊕ keystream
```

性质：

- **链式**：第 i 块的密钥依赖第 i-1 块的结果，天然只能顺序加解密（这正是"必须跟着滚"的来源）。
- **无重用**：每块 counter 不同，即使同一容器同一窗口重复加密也会得到不同流。
- 这是"hash-chain 流密码"，不是 AES-GCM。它的强度取决于 SHA-256 的 PRF 性质；工程上够用，但**没有 AEAD 级别的可证明安全性**。要上生产请换成 ChaCha20-Poly1305。

## 3. 容器格式 `.kroll`

| offset | size | 字段 |
|---|---|---|
| 0 | 8 | magic `KEYROLL1` |
| 8 | 1 | version = 1 |
| 9 | 1 | flags（bit0 有口令，bit1 带时效锁） |
| 10 | 2 | reserved |
| 12 | 4 | PBKDF2 iterations |
| 16 | 8 | window（创建时的窗口号） |
| 24 | 8 | created（unix 秒） |
| 32 | 8 | ttl（秒，0 = 永久） |
| 40 | 16 | salt |
| 56 | 16 | nonce |
| 72 | 2 | nameLen |
| 74 | n | 原始文件名（UTF-8） |
| 74+n | 8 | payloadLen |
| 82+n | 32 | **tag** = HMAC-SHA256(WK, header ‖ ciphertext) |
| … | m | ciphertext |

解密顺序：解析头 → 判时效 → 派生 `MK/WK` → 校验 tag（常数时间比较）→ 回放滚动链解密。

- 口令错 / 容器被改 → tag 不匹配 → `E_BADPASS`（不区分二者，避免 oracle）。
- 时效到 → `E_EXPIRED`，在派生之前就拒绝，不浪费算力。

## 4. 坦白章节：什么是"设定"，什么是"保证"

**密码学保证**

- 没有口令 ⇒ 解不出内容（PBKDF2 120k 轮 + 随机盐）。
- 密文被修改一个 bit ⇒ 校验失败，不会输出错误明文。
- 滚动链意味着无法只解密文件中间某一段。

**产品设定（不是密码学保证）**

- **时效锁是客户端策略。** 容器头里存了 `window`，所以理论上拿到口令的人改掉 App 的判断就能解。真要做"时间到就物理不可解"，必须依赖可信时间源或第三方托管窗口密钥——离线 App 做不到，任何声称能做到的同类工具都在骗你。
- **HUD 的实时密钥不等于文件载荷密钥**（两者盐不同）。它的作用是可核对的"心跳"和跨设备对齐码。
- 48 MB 上限、单线程、无加壳：这些是工程取舍。

## 5. 二维码

`QrCode.java` 是从零写的编码器：byte 模式、纠错级 M、版本 1–10、自动选掩码（4 条 penalty 规则）、BCH(15,5) 格式位、Reed-Solomon 分块交织。

验证不是"看着像"：`tools/qrcheck.py` 用一套**独立实现**重新推导函数图形、读格式位做 BCH 校验、解交织、再跑 Reed-Solomon 伴随式（必须全零），最后回读载荷比对。当前输出：

```
format bits=0x45F9 level=0 mask=4 bch_ok=True
RS syndromes: ALL ZERO (valid)
payload roundtrip: MATCH
QR VERDICT: VALID
```
