# SIP 与 GB28181 启动说明

Voglander 和设备模拟器在各自 JVM 内加载 SIP 库。正常使用两端时，直接启动[后端](https://github.com/lunasaw/voglander/blob/dev/STARTUP.md)与[模拟器](https://github.com/lunasaw/device-simulator/blob/dev/STARTUP.md)，本仓库无需启动常驻进程。以下命令从 `sip-proxy` 仓库根目录执行。

## 修改 SDK 后供本机使用

准备 JDK 17、Maven 3.9+。本仓库 [pom.xml](pom.xml) 的版本为 `1.8.14`。在空缓存或独立开发环境中执行以下命令会安装当前源码到本机 Maven 仓库，不发布远端制品。

```bash
java -version
mvn -version
mvn -B -pl sip-common,sip-gb28181/gb28181-client,sip-gb28181/gb28181-server,sip-gateway/sip-gateway-bom,sip-gateway/sip-gateway-spring-boot-starter \
  -am -DskipTests -Dgpg.skip=true -Dmaven.javadoc.skip=true install
```

构建成功后，在消费方仓库执行 `mvn -B dependency:tree -Dincludes=io.github.lunasaw:sip-common`，检查解析的版本，再重新编译并重启消费方。使用自定义 `-Dmaven.repo.local` 时，安装和消费必须指向同一路径。

| 消费方 | 当前版本 | 本机端口归属 |
| --- | --- | --- |
| Voglander | `1.8.14` | 后端启动参数约定服务端 `19060`、客户端 `19061` |
| device-simulator | `1.8.12` | 外部上级目标为 `19060`，设备自身在本地监听范围分配端口 |

安装 `1.8.14` 不会替换模拟器锁定的 `1.8.12`。同版本本地安装可能覆盖缓存中的同坐标文件，重现特定验收版本时先核对提交和本地仓库。另见[模块说明](sip-gateway/README.md)和[协议索引](doc/README.md)。

## 可选的独立 SIP 试验程序

只有单独研究 SIP 收发时才需要这个进程。先确认本机 `5060`、`5061` 空闲，使用隔离的本机环境。

```bash
mvn -B -pl sip-test/gb28181-test -am -DskipTests -Dgpg.skip=true package
java -jar sip-test/gb28181-test/target/gb28181-test-1.8.14.jar \
  --sip.server.ip=127.0.0.1 --sip.server.listen-ip=127.0.0.1 --sip.server.port=5060 \
  --sip.client.listen-ip=127.0.0.1 --sip.client.port=5061 --server.address=127.0.0.1 --server.port=0
```

入口为 [TestApplication](sip-test/gb28181-test/src/main/java/io/github/lunasaw/gbproxy/test/TestApplication.java)。确认启动日志中没有端口绑定失败，再检查 SIP 监听。此程序使用[试验配置](sip-test/gb28181-test/src/main/resources/application.yml)，不读取 Voglander 的站点账号、设备和任务。Ctrl+C 停止。
