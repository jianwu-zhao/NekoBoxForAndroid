# NekoBox (YG fork) libcore 升级评估

日期：2026-12-26
结论：**当前 1.12.x 内核已经包含 XHTTP、VLESS Encryption（ML-KEM）、AnyTLS、Snell、SSR、mKCP**，
应用层 UI 也已暴露 XHTTP（mode/extra）与 VLESS Encryption、ECH、uTLS 指纹、Reality。
因此「升级 libcore 拿 XHTTP / VLESS Encryption」这个目标**已经达成，无需升级**。
真正缺失的是上游 1.13/1.14 的新特性（TLS `curve_preferences` 后量子混合、Hysteria2 BBR/QUIC
指纹、OpenVPN/OpenConnect、sing-box API dashboard、DNS 优化缓存与 evaluate、TUN DNS mode、
mDNS、Chrome Root Store、kTLS、ICMP 等），以及根治 CI 的脚本补丁。

## 1. 现状核对（源码证据）

| 项目 | 位置 | 现状 |
|---|---|---|
| libcore 固定的 sing-box | `buildScript/lib/core/get_source_env.sh` | `starifly/sing-box` 提交 `0b7a2fc2f2c3`（1.12.x 线，2026-08-21） |
| libcore 固定的 libneko | 同上 | `starifly/libneko` `6a85c185d624`（2025-11-15） |
| XHTTP 传输 | sing-box `transport/v2rayxhttp/*`（12 个文件） | 已在 1.12.x fork 中，`transport/v2ray/transport.go` 有 `C.V2RayTransportTypeXHTTP` |
| VLESS Encryption | `protocol/vless/encryption/{client,server,common,xor}.go` | 已在 fork 中，`option/vless.go` 有 `Encryption` 字段 |
| 应用层 XHTTP | `StandardV2RayBean.java` 的 `xhttpMode/xhttpExtra`；`V2RayFmt.kt`；`standard_v2ray_preferences.xml` | 已支持 |
| 应用层 VLESS Encryption | `StandardV2RayBean.vlessEncryption`、`V2RayFmt.kt`（ML-KEM-768 注释、vlessEncryption 读写）、`standard_v2ray_preferences.xml` 的 `vlessEncryption` | 已支持 |
| 应用层 ECH/uTLS/Reality | 同上 XML | 已支持 |
| fork 相对上游 1.12.19 的自定义改动 | `git diff d9d2f2b..0b7a2fc` | 132 文件，+16255 / -335 |
| 上游 1.12.19 → 1.14.11 差异 | GitHub compare | 1122 commits |

## 2. 为什么不能直接换上游 1.14.11

1. **Neko 自定义模块在上游 1.14 已不存在**（实测 1.14.11 目录）：
   - `protocol/shadowsocksr`、`transport/v2raykcp`、`transport/v2rayxhttp`、
     `protocol/vless/encryption`、`nekoutils`、`experimental/libbox/platform`（libbox/platform 在上游 1.14.11 也已不存在）
   - libcore 直接 import 了 `experimental/libbox/platform`、`nekoutils`、这些协议；
     换 1.14 要么移植这 ~1.3 万行 fork 补丁，要么重写 libcore 适配层。
2. **API 签名变化**：
   - `box.New` 仍是 `New(options Options)`，但 `box.Context(ctx, inbound, outbound, endpoint, dns, service, certificate)` 多了
     `certificateProviderRegistry`（libcore/box.go:87 需补第 6 个注册表）。
   - `libbox/platform.Interface` 上游 1.14 已无，需要自建 platform 适配。
   - `option.Options` 新增 `Certificate/CertificateProviders/HTTPClients/NetworkNamespaces` 等字段。
3. **Go 版本**：上游 1.14.11 要求 Go 1.25.5；当前 libcore go.mod 是 `go 1.24.7 / toolchain go1.24.9`，CI 用
   `go-version: ^1.25`，可以满足，但本地无 Go 工具链（手机 proot 只能靠 Actions 验证，迭代很慢）。
4. **验证成本**：Actions 一次 `Build OSS APK` 约 10 分钟；移植 132 个文件的 fork 补丁 + 适配 API，
   预计需要多轮 CI 才能收敛。

## 3. 可行路线（按性价比排序）

### 路线 A：保持 1.12.x，按需回移上游单点特性（推荐先做）
- **A1. TLS `curve_preferences` + X25519MLKEM768 后量子混合**（上移自 1.14.11）
  - 改动：`option/tls.go` 加字段与 `CurvePreference` 类型；`common/tls/std_client.go`、
    `std_server.go`、`reality_server.go` 应用曲线列表；app 侧 `OutboundTLSOptions` 生成加字段、
    UI 加选项（可先做全局默认或高级项）。
  - 影响面小（3-4 个 Go 文件 + 1 个 Kotlin 生成器），可单独 CI 验证。
- **A2. CI 正规化（已完成，无需 workflow scope）**：
  - `gradlew` 启动时检测当前 JDK，>=24 或未设置时自动定位 JDK 17（`JAVA_HOME_17_X64`、
    `/usr/lib/jvm/*17*`、hostedtoolcache 17），不再依赖 `gradle.sh` 写 `gradle.properties`；
  - gomobile 改从 `jianwu-zhao/gomobile` 的 `master2` 分支安装（其 go.mod 已删掉 Go 1.25
    不再接受的 `godebug gotypesalias=0`），`libcore/init.sh` 的 sed 补丁已移除；
  - 仍可选：给 `.github/workflows/*.yml` 加 `setup-java` / 固定 Go 版本，这需要带 `workflow`
    scope 的令牌或网页操作。
- **A3. 其他低成本上游特性**：Chrome Root Store 选项、kTLS、绑定地址参数等，视需求再做。

### 路线 B：整体升级到 1.14.x（工程量大，不推荐短期做）
- 新建 `sing-box` 分支基于 `v1.14.11`，把 fork 的 132 个文件补丁（xhttp/vless 加密/snell/ssr/kcp/nekoutils 等）
  逐个 cherry-pick 或重写；重写 `libcore/platform_box.go` 适配 `platform.Interface` 删除后的接口；
  更新 `libcore/go.mod` 依赖与 API 调用；补齐 CI Go 1.25.5。
- 预计 132 文件里与上游 1122 commits 冲突的概率很高（xhttp/加密/option/v2ray_transport 上游重构过），
  需要 2-3 周人工量，且存在回归风险（节点协议全部要重测）。

### 路线 C：换用其他维护中的内核（如 Mihomo/clash-meta 或官方 sing-box + 插件化）
- 会把 NekoBox 的协议字段、很多自有能力改写，等于重做客户端，不划算。

## 4. 建议

1. **不要**整体升级 libcore——当前 1.12.x 内核的 XHTTP/VLESS Encryption 已经在用，升级到 1.14
   收益主要是些边缘特性，但移植成本极高。
2. 先做 **路线 A1**（后量子曲线偏好）+ **A2**（CI 正规化）。
3. 确实要 1.14 的 OpenVPN/Hysteria2 Realm/DNS evaluate/API dashboard 时，再启动路线 B，
   先在独立分支做，安装包保留 1.12 版本作为回退。
