---
name: sip-proxy
description: 用于 Sip-Proxy 的 SIP 基础栈、GB28181 国标、网关、会话生命周期及 SDK 消费者交接。
---

# SIP 和 GB28181 专业流程

结合[公共协作流程](../contract-collaboration/SKILL.md)，从[协议索引](../../../doc/README.md)和[网关边界](../../../sip-gateway/README.md)确认影响。命令在仓库根执行。

## 新环境依赖与基线

配合 `$voglander-workflow` 的公共预检，在本仓全新环境中按需补齐以下本仓专属依赖：

- **构建与校验**：JDK 17+、Maven 3.9+、Bash；仅涉及 `sip-gateway` HTTP 接口或 JSON Mock 评审时按 `$voglander-workflow` 补齐 `apifox-cli@2.2.12` 与鉴权。
- **离线基线命令**：分层纯度检查 `bash scripts/check-sip-common-purity.sh`、`bash scripts/check-gateway-core-purity.sh`、`bash scripts/check-business-no-base-parser.sh`；文档校验 `bash scripts/check-sdk-javadoc.sh`；按受影响模块执行 `mvn -B -pl <module> -am test`（内存/替身驱动，不启动外部平台、模拟器或真机）。

## 先确定契约

- 列明上级或设备端、请求和响应方向、国标年份、传输方式和适用方言。区分 `sip-common` 的通用处理、`sip-gb28181` 的国标语义、`sip-gateway` 的命令与回调。协议行为以对应版本规范、当前实现及去标识样例共同核对。
- 冻结请求方法、URI、必需头、正文编码、XML 或 SDP、响应码、超时及重传。明确 Call-ID、CSeq、标签和业务序号如何关联。订阅、播放、对讲及释放要说明状态迁移和迟到事件的归属。网关 HTTP 与 JSON Mock 先在 Apifox 评审。
- 公开 Java 方法、依赖坐标或默认值有变化时，分别列出平台与模拟器的旧版行为、兼容方案和待升级模块。协议实现留在 SDK 内，不要求消费者复制协议栈。

## 独立开发和验收

使用 Java 17 与 Maven。以固定脱敏报文和可控时钟、传输替身驱动候选处理器，验证真实编码、解析、响应、事件顺序和清理。按影响覆盖注册与注销、目录分页、重复请求、拒绝、超时、迟到回调、新旧会话隔离。无需启动 Voglander、模拟器或真实 SIP 设备。

- 分层检查按影响运行 `bash scripts/check-sip-common-purity.sh`、`bash scripts/check-gateway-core-purity.sh` 和 `bash scripts/check-business-no-base-parser.sh`。
- 对讲响应示例使用 `mvn -B -pl sip-gateway/gateway-gb28181 -am -Dtest=TalkInviteResponseTest -Dsurefire.failIfNoSpecifiedTests=false test`。核对目标模块本轮 Surefire XML 中实际执行的方法与数量。其他行为按受影响模块选择对应用例，不能用对讲测试替代。
- 开发与独立 QA 分别核候选、协议样例摘要和实际用例。交接给平台和模拟器时附上对应模块、精确版本、触发报文、预期事件及失败回读。区分信令建立、媒体收包和解码。功能回放不做视觉验收。

合入前核对[构建检查](../../../.github/workflows/maven-build.yml)和[发布触发条件](../../../.github/workflows/maven-publish.yml)。未发布的候选不得作为消费者已可下载版本。

## 构建与发布

PR 和 `master` 推送只运行 CI。PR 用 `bash scripts/check-sdk-javadoc.sh` 本地校验文档。核对发布授权、提交、版本与 CI 结果后，从 GitHub Actions 选择 `master`，手动运行 `CD - Publish Sip-Proxy`。Central 决定版本并在需要时回写，GitHub Packages 与 Javadoc 使用同一发布提交。合入不会自动升版或发包。
