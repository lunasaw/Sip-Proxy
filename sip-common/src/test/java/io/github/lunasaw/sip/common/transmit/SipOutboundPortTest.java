package io.github.lunasaw.sip.common.transmit;

import gov.nist.javax.sip.SipProviderImpl;
import gov.nist.javax.sip.SipStackImpl;
import io.github.lunasaw.sip.common.layer.SipLayer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import javax.sip.ClientTransaction;
import javax.sip.ListeningPoint;
import javax.sip.SipFactory;
import javax.sip.SipListener;
import javax.sip.header.UserAgentHeader;
import javax.sip.header.ViaHeader;
import javax.sip.message.Request;
import javax.sip.message.Response;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class SipOutboundPortTest {
    private static final String WILDCARD = "0.0.0.0";
    private static final String LOCAL = "127.0.0.1";
    private final SipLayer layer = new SipLayer();
    private final SipListener listener = mock(SipListener.class);
    private final SipStackImpl stack = mock(SipStackImpl.class);
    private MockedStatic<SipFactory> factories;

    @BeforeEach
    void stubNetwork() throws Exception {
        SipFactory factory = mock(SipFactory.class);
        when(factory.createSipStack(any(Properties.class))).thenReturn(stack);
        factories = mockStatic(SipFactory.class);
        factories.when(SipFactory::getInstance).thenReturn(factory);
    }

    @AfterEach
    void cleanup() {
        try {
            layer.clearAllListeningPoints();
        } finally {
            factories.close();
        }
    }

    private SipProviderImpl bind(String ip, int port, String transport) throws Exception {
        SipProviderImpl selected = null;
        for (String type : new String[]{"UDP", "TCP"}) {
            ListeningPoint point = mock(ListeningPoint.class);
            SipProviderImpl provider = mock(SipProviderImpl.class);
            when(stack.createListeningPoint(ip, port, type)).thenReturn(point);
            when(stack.createSipProvider(point)).thenReturn(provider);
            if (type.equals(transport)) selected = provider;
        }
        layer.addListeningPoint(ip, port, listener, false);
        return selected;
    }

    private Request request(int port, String transport) {
        Request message = mock(Request.class);
        ViaHeader via = mock(ViaHeader.class);
        when(via.getPort()).thenReturn(port);
        when(via.getTransport()).thenReturn(transport);
        when(message.getHeader(ViaHeader.NAME)).thenReturn(via);
        UserAgentHeader agent = mock(UserAgentHeader.class);
        when(message.getHeader(UserAgentHeader.NAME)).thenReturn(agent);
        return message;
    }

    @Test
    void routesBothWildcardPortsByRequestVia() throws Exception {
        var server = bind(WILDCARD, 19060, "UDP");
        var client = bind(WILDCARD, 19061, "UDP");
        Request query = request(19060, "UDP");
        Request upstream = request(19061, "UDP");
        SipMessageTransmitter.transmitMessage(LOCAL, query);
        SipMessageTransmitter.transmitMessage(LOCAL, upstream);
        verify(server).sendRequest(query);
        verify(client).sendRequest(upstream);
        verify(client, never()).sendRequest(query);
    }

    @Test
    void statefulAndPreregisterUseMatchingTransportAndPort() throws Exception {
        var udp = bind(WILDCARD, 19060, "UDP");
        var tcp = bind(LOCAL, 19062, "TCP");
        bind(WILDCARD, 19061, "UDP");
        bind(LOCAL, 19063, "TCP");
        Request invite = request(19060, "UDP");
        Request subscribe = request(19062, "TCP");
        ClientTransaction tx = mock(ClientTransaction.class);
        when(udp.getNewClientTransaction(invite)).thenReturn(tx);
        when(tcp.getNewClientTransaction(subscribe)).thenReturn(tx);
        SipMessageTransmitter.transmitStateful(LOCAL, invite);
        SipMessageTransmitter.transmitStatefulPreRegister(LOCAL, subscribe, "test", (id, dialog) -> {});
        verify(tx, times(2)).sendRequest();
    }

    @Test
    void removalDoesNotDropSiblingOrStealResponseVia() throws Exception {
        var server = bind(WILDCARD, 19060, "UDP");
        var client = bind(WILDCARD, 19061, "UDP");
        Response response = mock(Response.class);
        ViaHeader remote = mock(ViaHeader.class);
        when(remote.getPort()).thenReturn(19060);
        when(remote.getTransport()).thenReturn("UDP");
        when(response.getHeader(ViaHeader.NAME)).thenReturn(remote);
        UserAgentHeader agent = mock(UserAgentHeader.class);
        when(response.getHeader(UserAgentHeader.NAME)).thenReturn(agent);
        SipMessageTransmitter.transmitMessage(LOCAL, response);
        verify(client).sendResponse(response);
        layer.removeListeningPoint(WILDCARD, 19061);
        assertThat(SipLayer.getUdpSipProvider(LOCAL)).isSameAs(server);
        verify(client).removeSipListener(listener);
        verify(server, never()).removeSipListener(listener);
        Request translated = request(29000, "UDP");
        SipMessageTransmitter.transmitMessage(LOCAL, translated);
        verify(server).sendRequest(translated);
    }
}
