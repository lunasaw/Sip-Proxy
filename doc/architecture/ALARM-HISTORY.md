# 历史报警查询扩展 sip-proxy-1

本扩展只在双方显式选择 `AlarmHistory` 时使用。原有 `deviceAlarmQuery`、订阅、`onAlarmQuery`、`onAlarmNotify` 以及网关命令 `gb28181.Query.AlarmQuery` 保持原有路径。请勿向仅实现 GB/T 28181 的设备默认下发本扩展，失败时也不要把查询改投为实时报警。

## 为什么分开

[GB/T 28181—2016](../protocol/2016/GB28181-2016.pdf) 的 PDF 第 47、66、70 页分别给出订阅流程、报警查询和通知应答。[GB/T 28181—2022](../protocol/2022/GBT-28181-2022.pdf) 的 PDF 第 89、93、97 页分别为 A.2.4.6 报警订阅请求、A.2.5.3 报警通知、A.2.6.3 报警通知应答。后者 `Result` 用于通知回执。上述条款没有为独立历史报警检索规定列表、空集或分批。本文给出的字段、顺序和限制只约束该可选扩展。

## 接线

上级应用使用已注册的设备作为 SIP 目的地，XML 的 DeviceID 可以是设备或其通道。在应用允许的目标范围内选用新 SN。

```java
var query = new AlarmHistory.Query("701", "34020000001310000007",
        Instant.parse("2026-12-19T00:00:00Z"), Instant.parse("2026-12-20T00:00:00Z"),
        1, 4, "5", 2);
var ticket = serverCommandSender.deviceAlarmHistoryQuery("34020000001320000007", query);
ticket.result().whenComplete((result, failure) -> {
    if (failure != null) reportFailure(failure);
    else consumeHistory(result.items());
});
```

- `AlarmHistory` 位于 `io.github.lunasaw.gb28181.common.history`。示例中的两个消费函数由应用实现。`ticket.callId()` 只关联请求事务。应答按发送设备和 SN 匹配，同时核对 XML 目标、窗口、筛选条件、页数、顺序及唯一事件号。每个发送器最多保留 256 个进行中的请求，进行中与最近结束的请求合计上限 4096。30 秒未收齐会异常完成，结束后 32 秒内拒绝同设备重复 SN。
- 上级也可覆盖 `DeviceResponseListener.onAlarmHistoryResponse(deviceId, result)`。仅完整集合发布一次 `ServerQueryResponseEvent`，不会发布 `ServerNotifyEvent`。如同时消费回调和完成阶段，在应用中去重。超时或事务失败从完成阶段取得。
- 下级覆盖唯一 `QueryListener.onAlarmHistoryQuery(platformId, query)`，先检查上级权限、目标归属和数据是否完整，再返回本机 `List<AlarmHistory.Item>` 快照。只向该查询暴露有权读取的本机记录。同步准入时返回 null 或沿用默认实现会得到 501。返回空列表表示已确认的空集。越权抛 `SecurityException`，保留期不覆盖等不可答场景抛 `IllegalStateException`。接入方仍须在设备供应器和传输配置中约束来源、身份与授权。
- SDK 先验证输入与数据再确认查询事务。每页独立 MESSAGE，前页获得 2xx 才尝试下一页，发送预算为 25 秒。任何一页失败或缺失，上级都不会得到完整结果。SIP 200 只确认本次事务。格式、方言、数量或范围错误返回 400，无权返回 403，暂时不可答返回 480，孤立或过期应答返回 481。无法路由到本扩展的报文沿用通用 SIP 路由行为。

## 线格式

严格按下列顺序构造 XML，正文以 ASCII 子集表达，时间戳为 UTC，最多 9 位小数。双端均用 MESSAGE 携带 `Application/MANSCDP+xml`，根节点与 CmdType 一起决定路由。XML 请求和每页均限制为 4096 个字符，拒绝 DTD、扩展属性、嵌套标量、缺失和重复字段。

```xml
<Query>
  <CmdType>AlarmHistory</CmdType><Dialect>sip-proxy-1</Dialect><SN>701</SN>
  <DeviceID>34020000001310000007</DeviceID>
  <StartAlarmTime>2026-12-19T00:00:00Z</StartAlarmTime><EndAlarmTime>2026-12-20T00:00:00Z</EndAlarmTime>
  <StartAlarmPriority>1</StartAlarmPriority><EndAlarmPriority>4</EndAlarmPriority>
  <AlarmMethod>5</AlarmMethod><AlarmType>2</AlarmType>
</Query>
```

- SN 为 1 至 10 位正整数，不带前导零。设备和通道编码均为 20 位数字。窗口左闭右开，长度大于零且至多 31 天。优先级上下界均包含在内，取 1 至 4。方式 0 表示全部，其他为 1 至 7 的单值或不重复的斜杠组合。类型 0 表示不限，具体类型只与单一方式 2、5 或 6 配对，对应取值上限依次为 5、13 或 2。
- 按 AlarmTime 再按正整数 EventID 升序排列，每次最多 256 条，每页两条，最后一页可只有一条。超过上限需缩小时间窗，禁止截取后伪称完整。EventID 标识一次状态变化，同次查询内唯一。State 取 active 或 cleared。页号从 1 开始，SumNum 是总记录数，Num 是本页条数。同一页重复到达且内容一致时，进行中的查询保持幂等，冲突页被拒绝。
- 已知空集的唯一合法形式为一页，SumNum 为 0、Page 为 1、AlarmList 的 Num 为 0，内部无 Item。完整非空示例如下。

```xml
<Response>
  <CmdType>AlarmHistory</CmdType><Dialect>sip-proxy-1</Dialect><SN>701</SN>
  <DeviceID>34020000001310000007</DeviceID><SumNum>1</SumNum><Page>1</Page>
  <AlarmList Num="1">
    <Item>
      <EventID>1</EventID><DeviceID>34020000001310000007</DeviceID>
      <AlarmTime>2026-12-19T00:00:01Z</AlarmTime>
      <AlarmPriority>1</AlarmPriority><AlarmMethod>5</AlarmMethod><AlarmType>2</AlarmType><State>active</State>
    </Item>
  </AlarmList>
</Response>
```

## 独立 Mock 契约检查

使用 Java 17，在仓库根执行。仅运行内存数据、模拟策略与监听器，不启动应用、不连接设备。

```sh
mvn -ntp -pl :gb28181-client,:gb28181-server -am \
  -Dtest=AlarmHistoryTest,AlarmHistoryRequestsTest,AlarmHistoryListenerTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

检查三个模块下 `target/surefire-reports/TEST-*AlarmHistory*.xml`。common 4 项、client 2 项、server 3 项，其中两端各有一个同名的监听器测试。核对实际执行数、失败和跳过，未选中的依赖模块无需执行测试。Mock 无法证明真实 SIP 事务、网络乱序、平台入库或订阅通知隔离效果。
