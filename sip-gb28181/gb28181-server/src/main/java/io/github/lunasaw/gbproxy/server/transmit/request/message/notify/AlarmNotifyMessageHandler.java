package io.github.lunasaw.gbproxy.server.transmit.request.message.notify;

import io.github.lunasaw.gbproxy.server.api.ingress.GbAlarmReceipt;
import io.github.lunasaw.gbproxy.server.transmit.event.ServerNotifyEvent;
import io.github.lunasaw.gb28181.common.entity.notify.DeviceAlarmNotify;
import io.github.lunasaw.gbproxy.server.transmit.request.message.MessageServerHandlerAbstract;
import io.github.lunasaw.sip.common.entity.Device;
import io.github.lunasaw.sip.common.entity.DeviceSession;
import io.github.lunasaw.sip.common.service.ServerDeviceSupplier;
import io.github.lunasaw.sip.common.utils.XmlUtils;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import javax.sip.RequestEvent;
import java.util.Objects;

/**
 * 处理设备告警信息
 *
 * @author luna
 * @date 2023/10/19
 */
@Component
@Slf4j
@Getter
@Setter
public class AlarmNotifyMessageHandler extends MessageServerHandlerAbstract {

    public static final String CMD_TYPE = "Alarm";

    public AlarmNotifyMessageHandler(ApplicationEventPublisher publisher, ServerDeviceSupplier serverDeviceSupplier) {
        super(publisher, serverDeviceSupplier);
    }

    @Override
    public String getRootType() {
        return NOTIFY;
    }

    @Override
    public void handForEvt(RequestEvent event) {
        publish(event, getXmlStr(), null);
    }

    @Override
    public void handleWithXml(RequestEvent event, String xml, Object context) {
        publish(event, xml, context instanceof GbAlarmReceipt receipt ? receipt : null);
    }

    private void publish(RequestEvent event, String xml, GbAlarmReceipt receipt) {
        if (!serverDeviceSupplier.checkDevice(event)) {
            return;
        }
        DeviceSession deviceSession = getDeviceSession(event);
        String userId = deviceSession.getUserId();
        // 设备查询
        Device toDevice = serverDeviceSupplier.getDevice(userId);
        if (toDevice == null) {
            // 未注册的设备不做处理
            return;
        }

        DeviceAlarmNotify alarm = (DeviceAlarmNotify) XmlUtils.parseObj(xml, DeviceAlarmNotify.class);
        if (receipt != null && !matches(receipt, userId, alarm)) {
            receipt = null;
        }
        publisher.publishEvent(new ServerNotifyEvent(this, alarm.deviceId, alarm, receipt));
    }

    private static boolean matches(GbAlarmReceipt receipt, String sender, DeviceAlarmNotify alarm) {
        return (receipt.session() == null || Objects.equals(receipt.session().senderId(), sender))
                && CMD_TYPE.equals(alarm.getCmdType())
                && Objects.equals(receipt.deviceId(), alarm.getDeviceId())
                && Objects.equals(receipt.sn(), alarm.getSn())
                && Objects.equals(receipt.alarmMethod(), alarm.getAlarmMethod())
                && Objects.equals(receipt.alarmType(), alarm.getInfo() == null ? null : alarm.getInfo().getAlarmType())
                && Objects.equals(receipt.alarmTime(), alarm.getAlarmTime())
                && Objects.equals(receipt.alarmPriority(), alarm.getAlarmPriority());
    }

    @Override
    public String getCmdType() {
        return CMD_TYPE;
    }
}
