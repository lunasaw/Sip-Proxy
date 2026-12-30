package io.github.lunasaw.sip.common.layer;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TooManyListenersException;
import java.util.concurrent.ConcurrentHashMap;

import javax.sip.*;

import com.google.common.collect.Lists;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.ObjectUtils;

import gov.nist.javax.sip.SipProviderImpl;
import gov.nist.javax.sip.SipStackImpl;
import io.github.lunasaw.sip.common.conf.DefaultProperties;
import io.github.lunasaw.sip.common.conf.msg.StringMsgParserFactory;
import io.github.lunasaw.sip.common.conf.msg.SipTcpNetworkLayer;
import io.github.lunasaw.sip.common.conf.msg.TcpInboundStream;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;

/**
 * SIP协议层封装
 * 提供SIP协议栈的初始化和监听点管理
 *
 * @author luna
 */
@Setter
@Slf4j
@Component
public class SipLayer implements InitializingBean {

    private static final SipProviderRegistry tcpProviders = new SipProviderRegistry();
    private static final SipProviderRegistry udpProviders = new SipProviderRegistry();

    // 多个 Spring 上下文共享发送端。只有实际创建监听点的实例能释放它。
    @RequiredArgsConstructor
    private static final class Endpoint {
        final SipLayer owner;
        final String ip;
        final int port;
        final SipStackImpl stack;
    }

    private static final Map<String, Endpoint> listeningPoints = new ConcurrentHashMap<>();

    // 记录SipStack实例，避免重复创建
    private static final Map<String, SipStackImpl>    sipStackMap       = new ConcurrentHashMap<>();

    // 标记是否正在关闭
    private static volatile boolean isShuttingDown = false;

    @Getter
    private static final List<String>                 monitorIpList     = Lists.newArrayList("0.0.0.0");

    @Getter
    private SipListener sipListener;

    @Autowired(required = false)
    private TcpInboundStream.Observer tcpObserver;


    public static SipProviderImpl getUdpSipProvider(String ip) {
        return getUdpSipProvider(ip, -1);
    }

    /** Select the UDP listener for an outbound request with a locally generated Via. */
    public static SipProviderImpl getUdpSipProvider(String ip, int port) {
        return udpProviders.find(ip, port);
    }

    public static SipProviderImpl getUdpSipProvider() {
        SipProviderImpl first = udpProviders.first();
        if (first == null) throw new RuntimeException("ListeningPoint Not Exist");
        return first;
    }

    public static SipProviderImpl getTcpSipProvider() {
        var providers = tcpProviders.snapshot();
        return providers.size() == 1 ? providers.values().iterator().next() : null;
    }

    public static SipProviderImpl getTcpSipProvider(String ip) {
        return getTcpSipProvider(ip, -1);
    }

    /** Select the TCP listener for an outbound request with a locally generated Via. */
    public static SipProviderImpl getTcpSipProvider(String ip, int port) {
        return tcpProviders.find(ip, port);
    }

    /**
     * 按注册监听点校验 TCP 与 UDP 是否绑定同一地址端口，避免混用同一 SIP 栈的不同本地端点。
     * @param tcp TCP 发送端
     * @param udp UDP 发送端
     * @param port 本地监听端口
     * @return 两端均登记在同一地址端口时为 true
     */
    public static boolean sameListeningEndpoint(SipProviderImpl tcp, SipProviderImpl udp, int port) {
        String address = tcpProviders.boundAddress(tcp, port);
        return address != null && address.equals(udpProviders.boundAddress(udp, port));
    }

    public static String getMonitorIp() {
        return monitorIpList.get(0);
    }

    public static boolean isShuttingDown() {
        return isShuttingDown;
    }

    public static Map<String, SipProviderImpl> getTcpSipProviderMap() {
        return tcpProviders.snapshot();
    }

    public static Map<String, SipProviderImpl> getUdpSipProviderMap() {
        return udpProviders.snapshot();
    }

    /**
     * 生成监听点唯一标识
     */
    private String getListeningPointKey(String monitorIp, int port) {
        return monitorIp + ":" + port;
    }

    /**
     * 检查监听点是否已存在
     */
    private boolean isListeningPointExists(String monitorIp, int port) {
        String key = getListeningPointKey(monitorIp, port);
        return listeningPoints.containsKey(key);
    }

    /**
     * 添加监听点（简化版本）
     */
    public void addListeningPoint(String monitorIp, int port) {
        addListeningPoint(monitorIp, port, sipListener, true);
    }

    /**
     * 添加监听点（带日志控制）
     */
    public void addListeningPoint(String monitorIp, int port, Boolean enableLog) {
        addListeningPoint(monitorIp, port, sipListener, enableLog);
    }

    /**
     * 添加监听点（完整版本）
     * 优化：避免重复创建相同IP和端口的监听点
     */
    public void addListeningPoint(String monitorIp, int port, SipListener listener, Boolean enableLog) {
        // 注册表是静态的，检查、绑定和关闭须跨实例互斥。
        synchronized (listeningPoints) {
            bind(monitorIp, port, listener, enableLog);
        }
    }

    private void bind(String monitorIp, int port, SipListener listener, Boolean enableLog) {
        // 检查是否已存在相同的监听点
        if (isListeningPointExists(monitorIp, port)) {
            log.info("[SIP SERVER] 监听点 {}:{} 已存在，跳过创建", monitorIp, port);
            return;
        }

        SipStackImpl sipStack = getOrCreateSipStack(monitorIp, enableLog);
        if (sipStack == null) {
            return;
        }
        // RI 每个栈仅允许一个监听器。在创建 socket 前拒绝冲突，避免留下未登记的端口。
        SipListener current = sipStack.getSipListener();
        if (current != null && current != listener) {
            log.warn("[SIP SERVER] {}:{} 所在协议栈已绑定其他监听器", monitorIp, port);
            return;
        }

        boolean tcpSuccess = createTcpListeningPoint(sipStack, monitorIp, port, listener);
        boolean udpSuccess = createUdpListeningPoint(sipStack, monitorIp, port, listener);

        // 只有当TCP或UDP至少有一个成功时，才标记为已创建
        if (tcpSuccess || udpSuccess) {
            listeningPoints.put(getListeningPointKey(monitorIp, port), new Endpoint(this, monitorIp, port, sipStack));
            isShuttingDown = false;
            if (!monitorIpList.contains(monitorIp)) {
                monitorIpList.add(monitorIp);
            }
        } else if (!isStackInUse(sipStack)) {
            stopStack(sipStack);
        }
    }

    /**
     * 获取或创建SipStack实例
     */
    private SipStackImpl getOrCreateSipStack(String monitorIp, Boolean enableLog) {
        String stackKey = monitorIp + "_" + (enableLog ? "log" : "nolog");

        if (sipStackMap.containsKey(stackKey)) {
            return sipStackMap.get(stackKey);
        }

        try {
            Properties properties = DefaultProperties.getProperties("SIP-PROXY", monitorIp, enableLog);
            if (tcpObserver != null && !properties.containsKey("javax.net.ssl.keyStore")) {
                properties.putIfAbsent("gov.nist.javax.sip.NETWORK_LAYER", SipTcpNetworkLayer.class.getName());
            }
            SipFactory sipFactory = SipFactory.getInstance();
            sipFactory.setPathName("gov.nist");
            SipStackImpl sipStack = (SipStackImpl)sipFactory.createSipStack(properties);
            if (!isStackInUse(sipStack)) {
                if (sipStack.getNetworkLayer() instanceof SipTcpNetworkLayer) {
                    ((SipTcpNetworkLayer) sipStack.getNetworkLayer()).setObserver(tcpObserver);
                }
                sipStack.setMessageParserFactory(new StringMsgParserFactory());
            }

            sipStackMap.put(stackKey, sipStack);
            log.info("[SIP SERVER] 登记SipStack实例: {}", stackKey);
            return sipStack;
        } catch (PeerUnavailableException e) {
            log.error("[SIP SERVER] SIP服务启动失败，监听地址{}失败,请检查ip是否正确", monitorIp, e);
            return null;
        }
    }

    /**
     * 创建TCP监听点
     */
    private boolean createTcpListeningPoint(SipStackImpl sipStack, String monitorIp, int port, SipListener listener) {
        try {
            ListeningPoint tcpListeningPoint = sipStack.createListeningPoint(monitorIp, port, "TCP");
            SipProviderImpl tcpSipProvider = (SipProviderImpl)sipStack.createSipProvider(tcpListeningPoint);

            tcpSipProvider.setDialogErrorsAutomaticallyHandled();
            tcpSipProvider.addSipListener(listener);
            tcpProviders.add(monitorIp, port, tcpSipProvider, listener);
            log.info("[SIP SERVER] tcp://{}:{} 启动成功", monitorIp, port);
            return true;
        } catch (TransportNotSupportedException
            | TooManyListenersException
            | ObjectInUseException
            | InvalidArgumentException e) {
            log.error("[SIP SERVER] tcp://{}:{} SIP服务启动失败,请检查端口是否被占用或者ip是否正确", monitorIp, port, e);
            return false;
        }
    }

    /**
     * 创建UDP监听点
     */
    private boolean createUdpListeningPoint(SipStackImpl sipStack, String monitorIp, int port, SipListener listener) {
        try {
            ListeningPoint udpListeningPoint = sipStack.createListeningPoint(monitorIp, port, "UDP");
            SipProviderImpl udpSipProvider = (SipProviderImpl)sipStack.createSipProvider(udpListeningPoint);
            udpSipProvider.addSipListener(listener);

            udpProviders.add(monitorIp, port, udpSipProvider, listener);
            log.info("[SIP SERVER] udp://{}:{} 启动成功", monitorIp, port);
            return true;
        } catch (TransportNotSupportedException
            | TooManyListenersException
            | ObjectInUseException
            | InvalidArgumentException e) {
            log.error("[SIP SERVER] udp://{}:{} SIP服务启动失败,请检查端口是否被占用或者ip是否正确", monitorIp, port, e);
            return false;
        }
    }

    /**
     * 清理当前实例创建的指定IP和端口的监听点
     */
    public void removeListeningPoint(String monitorIp, int port) {
        synchronized (listeningPoints) {
            String key = getListeningPointKey(monitorIp, port);
            removeOwnedPoint(listeningPoints.get(key));
        }
    }

    /**
     * 清理当前实例创建的所有监听点，保留其他上下文的端口。
     */
    public void clearAllListeningPoints() {
        synchronized (listeningPoints) {
            for (Endpoint point : new ArrayList<>(listeningPoints.values())) {
                removeOwnedPoint(point);
            }
        }
    }

    private void removeOwnedPoint(Endpoint point) {
        if (point == null || point.owner != this) {
            return;
        }
        listeningPoints.remove(getListeningPointKey(point.ip, point.port));
        isShuttingDown = listeningPoints.isEmpty();
        boolean shared = isStackInUse(point.stack);
        tcpProviders.remove(point.ip, point.port, shared);
        udpProviders.remove(point.ip, point.port, shared);
        if (!tcpProviders.contains(point.ip) && !udpProviders.contains(point.ip) && !"0.0.0.0".equals(point.ip)) {
            monitorIpList.remove(point.ip);
        }
        if (!shared) {
            stopStack(point.stack);
        }
    }

    private static boolean isStackInUse(SipStackImpl stack) {
        return listeningPoints.values().stream().anyMatch(point -> point.stack == stack);
    }

    private static void stopStack(SipStackImpl stack) {
        // RI 按 IP 复用同一实例，日志配置不同的多个 key 也可能指向它。
        sipStackMap.values().removeIf(cached -> cached == stack);
        try {
            stack.stop();
        } catch (RuntimeException ex) {
            log.warn("[SIP SERVER] SIP 协议栈关闭异常", ex);
        }
    }

    /**
     * 获取当前活跃的监听点数量
     */
    public int getActiveListeningPointsCount() {
        return listeningPoints.size();
    }

    /**
     * 检查指定IP和端口是否有活跃的监听点
     */
    public boolean hasActiveListeningPoint(String monitorIp, int port) {
        return isListeningPointExists(monitorIp, port);
    }

    public String getLocalIp(String deviceLocalIp) {
        if (!ObjectUtils.isEmpty(deviceLocalIp)) {
            return deviceLocalIp;
        }
        return getUdpSipProvider().getListeningPoint().getIPAddress();
    }

    @Override
    public void afterPropertiesSet() {

    }

    @PreDestroy
    public void destroy() {
        log.debug("[SIP SERVER] 开始关闭SIP服务");
        try {
            clearAllListeningPoints();
            log.debug("[SIP SERVER] SIP服务关闭完成");
        } catch (Exception e) {
            log.debug("[SIP SERVER] SIP服务关闭异常: {}", e.getMessage());
        }
    }
}
