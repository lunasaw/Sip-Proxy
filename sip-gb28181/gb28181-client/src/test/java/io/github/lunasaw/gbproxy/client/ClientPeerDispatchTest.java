package io.github.lunasaw.gbproxy.client;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import javax.sip.RequestEvent;
import javax.sip.ServerTransaction;
import javax.sip.message.Request;

import gov.nist.javax.sip.address.AddressFactoryImpl;
import gov.nist.javax.sip.header.HeaderFactoryImpl;
import gov.nist.javax.sip.message.SIPRequest;
import io.github.lunasaw.gbproxy.client.eventbus.event.ClientQueryEvent;
import io.github.lunasaw.gbproxy.client.eventbus.event.ClientSubscribeEvent;
import io.github.lunasaw.gbproxy.client.transmit.request.message.ClientMessageRequestProcessor;
import io.github.lunasaw.gbproxy.client.transmit.request.message.handler.query.DeviceInfoQueryMessageClientHandler;
import io.github.lunasaw.gbproxy.client.transmit.request.subscribe.SubscribeRegistry;
import io.github.lunasaw.gbproxy.client.transmit.request.subscribe.SubscribeRequestProcessor;
import io.github.lunasaw.gbproxy.client.transmit.request.subscribe.catalog.SubscribeCatalogQueryMessageHandler;
import io.github.lunasaw.sip.common.entity.Device;
import io.github.lunasaw.sip.common.entity.FromDevice;
import io.github.lunasaw.sip.common.entity.ToDevice;
import io.github.lunasaw.sip.common.service.ClientDeviceSupplier;
import io.github.lunasaw.sip.common.transmit.ResponseCmd;
import io.github.lunasaw.sip.common.transmit.event.message.MessageHandler;
import io.github.lunasaw.sip.common.transmit.event.request.SipRequestProcessorAbstract;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

class ClientPeerDispatchTest {
    private final FromDevice global = FromDevice.getInstance("global", "127.0.0.1", 5061);
    private final FromDevice local = FromDevice.getInstance("local", "192.0.2.2", 19061);
    private final ToDevice peer = ToDevice.getInstance("upper", "192.0.2.1", 5060);
    private final ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
    private boolean accepted = true;
    private final ClientDeviceSupplier supplier = new ClientDeviceSupplier() {
        public Device getDevice(String id) { return peer.getUserId().equals(id) ? peer : null; }
        public void setClientFromDevice(FromDevice from) { throw new AssertionError("must not switch shared identity"); }
        public FromDevice getClientFromDevice() { return global; }
        public FromDevice getClientFromDevice(String id) { return peer.getUserId().equals(id) ? local : global; }
        public boolean checkDevice(RequestEvent event) { return accepted; }
    };

    private RequestEvent inbound(String method, String command, String target) throws Exception {
        var address = new AddressFactoryImpl();
        var headers = new HeaderFactoryImpl();
        var request = new SIPRequest();
        request.setMethod(method);
        request.setRequestURI(address.createSipURI(target, "192.0.2.2"));
        request.setHeader(headers.createFromHeader(address.createAddress("sip:upper@192.0.2.1"), "tag"));
        request.setHeader(headers.createToHeader(address.createAddress("sip:" + target + "@192.0.2.2"), null));
        request.setHeader(headers.createCallIdHeader("call"));
        request.setHeader(headers.createCSeqHeader(1L, method));
        request.setHeader(headers.createExpiresHeader(3600));
        request.setHeader(headers.createEventHeader(command));
        request.setContent(("<Query><CmdType>" + command + "</CmdType><SN>7</SN><DeviceID>" + target
            + "</DeviceID></Query>").getBytes(StandardCharsets.UTF_8), headers.createContentTypeHeader("Application","MANSCDP+xml"));
        return new RequestEvent(this, null, null, request);
    }

    private void dispatch(MessageHandler handler, SipRequestProcessorAbstract processor, RequestEvent event,
                          ServerTransaction tx) {
        ReflectionTestUtils.setField(handler, "clientDeviceSupplier", supplier);
        ReflectionTestUtils.setField(processor, "clientDeviceSupplier", supplier);
        var registry = SipRequestProcessorAbstract.MESSAGE_HANDLER_CMD_MAP;
        String root = handler.getRootType();
        Map<String, MessageHandler> oldMap = registry.get(root);
        String key = handler.getMethod() + "_" + handler.getCmdType();
        MessageHandler old = oldMap == null ? null : oldMap.get(key);
        try {
            SipRequestProcessorAbstract.addHandler(handler);
            processor.process(event, tx);
        } finally {
            if (old == null) registry.get(root).remove(key); else registry.get(root).put(key, old);
            if (oldMap == null && registry.get(root).isEmpty()) registry.remove(root);
        }
    }

    @Test
    void queryUsesScopedIdentityAndOriginalTransaction() throws Exception {
        var event = inbound(Request.MESSAGE, "DeviceInfo", "local");
        var tx = mock(ServerTransaction.class);
        var handler = new DeviceInfoQueryMessageClientHandler(publisher);
        try (var response = mockStatic(ResponseCmd.class)) {
            dispatch(handler, new ClientMessageRequestProcessor(), event, tx);
            response.verify(() -> ResponseCmd.sendResponse(200, "OK", event, tx));
            verify(publisher).publishEvent(isA(ClientQueryEvent.class));
            assertSame(local, handler.getDeviceSession(event).getFromDevice());
            assertSame(global, supplier.getClientFromDevice());
        }
    }

    @Test
    void subscriptionForScopedIdentityReachesListener() throws Exception {
        var handler = new SubscribeCatalogQueryMessageHandler(publisher);
        var event = inbound(Request.SUBSCRIBE, "Catalog", "local");
        try (var response = mockStatic(ResponseCmd.class)) {
            var ok = mock(ResponseCmd.SipResponseBuilder.class, RETURNS_SELF);
            response.when(() -> ResponseCmd.response(200)).thenReturn(ok);
            dispatch(handler, new SubscribeRequestProcessor(), event, mock(ServerTransaction.class));
            verify(ok).send();
            verify(publisher).publishEvent(isA(ClientSubscribeEvent.class));
            assertSame(local, handler.getDeviceSession(event).getFromDevice());
        } finally {
            SubscribeRegistry.remove("local");
        }
    }

    @Test
    void tcpAnswerUsesComplementaryConnectionRoleAndPreservesMediaType() {
        var session = io.github.lunasaw.gb28181.common.entity.enums.InviteSessionNameEnum.PLAY_BACK;
        for (var setup : new String[]{"active", "passive"}) {
            String answer = io.github.lunasaw.gbproxy.client.entity.InviteResponseEntity.getAckBody(
                session, "local", "192.0.2.1", 30002, 23, 45, "1000000001", setup).toString();
            assertTrue(answer.contains("m=video 30002 TCP/RTP/AVP 96"));
            assertTrue(answer.contains("a=setup:" + ("active".equals(setup) ? "passive" : "active")));
            assertTrue(answer.contains("a=connection:new"));
            assertTrue(answer.contains("t=23 45"));
        }
    }

    @Test
    void deniedIdentityCannotFallBackToDefaultClient() throws Exception {
        accepted = false;
        var event = inbound(Request.MESSAGE, "DeviceInfo", "global");
        try (var response = mockStatic(ResponseCmd.class)) {
            dispatch(new DeviceInfoQueryMessageClientHandler(publisher), new ClientMessageRequestProcessor(), event,
                mock(ServerTransaction.class));
            verifyNoInteractions(publisher);
            response.verifyNoInteractions();
        }
    }
}
