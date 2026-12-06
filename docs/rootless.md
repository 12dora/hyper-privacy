# 免 Root 模式（Shizuku）

没有 Root、也未安装 LSPosed 时，HyperPrivacy 可借助 [Shizuku](https://shizuku.rikka.app/) 提供有限的防护：对 4 个纯上报系统应用在内核防火墙层整体断网。完整的 110 条规则、第三方应用防护与系统层隐藏仍需 Root 与 LSPosed。

## 1. 作用

通过 Shizuku 以 shell 身份调用系统的内核防火墙接口（与 Root 版对纯上报系统应用断网所用的是同一条规则链），对下列系统应用整体断网。由于作用于内核层，原生与自建网络栈发起的请求同样被拦截。

| 规则 | 应用 | 默认 | 影响 |
|---|---|---|---|
| 系统分析服务 | `com.miui.analytics` | 开启 | 无，纯统计上报 |
| 系统广告服务 | `com.miui.systemAdSolution` | 开启 | 系统广告不再加载 |
| 运营商终端登记 | `com.mobiletools.systemhelper` | 开启 | 运营商终端登记失败 |
| SIM 激活上报 | `com.xiaomi.simactivate.service` | 关闭 | 基于 SIM 的快捷登录与号码认证可能失效 |

四项的取舍与 Root 版一致，详见 [防护范围与规则覆盖](privacy-surface.md)。应用本身仍不申请网络权限，与 Shizuku 之间通过 Binder 通信。

## 2. 使用步骤

1. 安装并启动 Shizuku（USB 或无线调试均可，按 Shizuku 的说明操作）。
2. 打开 HyperPrivacy，在概览页的状态卡片进入「免 Root 模式」。
3. 按提示授予 HyperPrivacy 对 Shizuku 的访问权限。
4. 打开「免 Root 防护」开关，按需调整 4 项规则。

## 3. 能力范围

### 可实现

| 能力 | 说明 |
|---|---|
| 4 个纯上报系统应用断网 | 内核防火墙，覆盖原生流量，规则与 Root 版相同 |
| 离线 SDK 识别 | 在本应用进程内解析安装包，扫描本身不需要特权；识别结果的拦截仍需 LSPosed |

### 无法实现

| 能力 | 原因 |
|---|---|
| 其余 106 条域名、接口路径、方法与标识规则 | 需在目标应用进程内拦截，必须注入代码（LSPosed） |
| 第三方应用的 SDK 拦截与按来源拦截广告 | 同上 |
| DNS、TLS SNI、HTTP、WebView 的域名与路径拦截，原生域名拦截 | 同上 |
| OAID / VAID / AAID 清零、DRM 设备号隔离、硬件指纹与传感器防护 | 同上 |
| 隐藏设置项、设备名、已安装应用与模块自身 | 需拦截系统服务进程内的查询，shell 权限做不到 |
| 禁用第三方应用内的广告组件（Blocker 式） | shell 无权修改其他应用的组件状态（`Shell cannot change component state`），仅 Shizuku 以 Root 运行时可行 |
| 禁用或挂起系统应用 | 系统拒绝对系统应用执行 |
| hosts 或全局 DNS 过滤 | hosts 需要 Root；VPN 过滤需要网络权限，本应用不申请；私有 DNS 只是系统设置 |

## 4. 未加入的功能

下列操作 shell 权限可以执行，但未加入，以免重复或收益有限。

| 操作 | 未加入的原因 |
|---|---|
| AppOps 限制（剪贴板、通话记录等） | HyperOS 的应用权限管理与行为记录已提供，无额外收益 |
| 撤销系统应用的默认授予权限 | 系统固定权限无法撤销；其余在上述应用断网后无额外收益 |
| 修改全局 / 安全设置、授予 `WRITE_SECURE_SETTINGS` | 不属于防护手段 |
| 后台流量限制 | 仅限计费网络，弱于防火墙 |
| 停用或挂起第三方应用 | 不属于隐私防护 |
| 个性化广告、用户体验计划、应用联网控制 | HyperOS 设置中已内置 |

## 5. 限制

| 限制 | 说明 |
|---|---|
| 重启后失效 | 防火墙规则仅保存在内存，重启后清除 |
| 依赖 Shizuku 运行 | Shizuku 开机自启时，开机后即自动重新应用；手动启动时，15 分钟内自动重新应用，打开 HyperPrivacy 可立即生效 |
| ADB 模式需重新启动 Shizuku | 每次重启后需重新启动 Shizuku，除非已设置其「无线调试开机启动」 |
| 与 LSPosed 模块互斥 | 模块生效时，免 Root 模式隐藏且不执行任何操作 |
| 不支持旧版 Shizuku | Shizuku 版本过旧（v11 以下）不受支持 |

## 6. 测试环境

小米 17 Ultra，HyperOS OS4.0.7，Android 17（API 37）。以 `adb shell`（uid 2000）身份逐项验证，与 Shizuku ADB 模式的权限一致；验证产生的变更均已还原。其他机型与系统版本未逐一验证。
