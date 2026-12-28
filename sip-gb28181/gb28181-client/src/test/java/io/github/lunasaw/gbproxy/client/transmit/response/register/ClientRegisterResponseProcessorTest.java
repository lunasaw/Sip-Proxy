package io.github.lunasaw.gbproxy.client.transmit.response.register;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import javax.sip.ClientTransaction;
import javax.sip.ResponseEvent;
import javax.sip.header.*;
import javax.sip.message.Request;
import javax.sip.message.Response;

import gov.nist.javax.sip.SipProviderImpl;
import gov.nist.javax.sip.header.HeaderFactoryImpl;
import gov.nist.javax.sip.message.SIPResponse;
import io.github.lunasaw.gbproxy.client.eventbus.event.ClientRegisterChallengeEvent;
import io.github.lunasaw.gbproxy.client.eventbus.event.ClientRegisterFailureEvent;
import io.github.lunasaw.gbproxy.client.eventbus.event.ClientRegisterSuccessEvent;
import io.github.lunasaw.sip.common.entity.FromDevice;
import io.github.lunasaw.sip.common.entity.ToDevice;
import io.github.lunasaw.sip.common.layer.SipLayer;
import io.github.lunasaw.sip.common.service.ClientDeviceSupplier;
import io.github.lunasaw.sip.common.transmit.request.RegisterRequestBuilder;
import io.github.lunasaw.sip.common.transmit.request.MessageRequestBuilder;
import io.github.lunasaw.sip.common.transmit.strategy.impl.RegisterRequestStrategy;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

class ClientRegisterResponseProcessorTest {
    private final FromDevice from = FromDevice.getInstance("local", "192.0.2.3", 19061);
    private final ToDevice to = ToDevice.getInstance("upper", "192.0.2.4", 5060);
    private final List<ClientTransaction> sent = new ArrayList<>();
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final ClientDeviceSupplier supplier = mock(ClientDeviceSupplier.class);
    private final ClientRegisterResponseProcessor processor = new ClientRegisterResponseProcessor();

    ClientRegisterResponseProcessorTest() {
        to.setPassword("fixture");
        to.setTransport("TCP");
        processor.setPublisher(events);
        processor.setDeviceSupplier(supplier);
    }

    private WWWAuthenticateHeader challenge() throws Exception {
        var www = new HeaderFactoryImpl().createWWWAuthenticateHeader("Digest");
        www.setRealm("test.invalid");
        www.setNonce("test-nonce");
        return www;
    }

    private ResponseEvent unauthorized(ClientTransaction tx, boolean includeChallenge) throws Exception {
        var response = new SIPResponse();
        response.setStatusCode(Response.UNAUTHORIZED);
        for (String name : List.of(CallIdHeader.NAME, CSeqHeader.NAME, ToHeader.NAME, FromHeader.NAME)) {
            response.setHeader((Header) tx.getRequest().getHeader(name).clone());
        }
        if (includeChallenge) response.setHeader(challenge());
        return new ResponseEvent(this, tx, null, response);
    }

    private ClientTransaction capture(Request request) throws Exception {
        var tx = mock(ClientTransaction.class);
        var data = new AtomicReference<>();
        when(tx.getRequest()).thenReturn(request);
        doAnswer(i -> { data.set(i.getArgument(0)); return null; }).when(tx).setApplicationData(any());
        when(tx.getApplicationData()).thenAnswer(i -> data.get());
        doAnswer(i -> { sent.add(tx); return null; }).when(tx).sendRequest();
        return tx;
    }

    @Test
    void authenticatedRegisterUsesLocalPrincipalAndUdpRequestsSymmetricResponse() throws Exception {
        to.setTransport("UDP");
        var request = new RegisterRequestBuilder().buildRegisterRequestWithAuth(from, to, "call", 900, challenge());
        assertEquals("local", ((AuthorizationHeader) request.getHeader(AuthorizationHeader.NAME)).getUsername());
        assertTrue(request.getHeader(ViaHeader.NAME).toString().contains(";rport"));
    }

    @Test
    void messageRequestsSymmetricResponseOnlyOverUdp() {
        var builder = new MessageRequestBuilder();
        for (String transport : List.of("UDP", "TCP")) {
            to.setTransport(transport);
            Request request = builder.buildMessageRequest(from, to, "<Notify/>", "heartbeat");
            assertEquals("UDP".equals(transport), request.getHeader(ViaHeader.NAME).toString().contains(";rport"));
        }
    }

    @Test
    void registrationUsesTheConfiguredLoginAndCanCompleteSuccessfully() throws Exception {
        from.setAuthenticationUsername("login");
        try (var layer = mockStatic(SipLayer.class)) {
            var provider = mock(SipProviderImpl.class);
            layer.when(() -> SipLayer.getTcpSipProvider(from.getIp(), from.getPort())).thenReturn(provider);
            when(provider.getNewClientTransaction(any())).thenAnswer(i -> capture(i.getArgument(0)));
            new RegisterRequestStrategy(600).sendRequest(from, to, null, "register", null, null);
            var event = unauthorized(sent.get(0), true);
            var challenge = (WWWAuthenticateHeader) event.getResponse().getHeader(WWWAuthenticateHeader.NAME);
            challenge.setQop("auth");
            from.setAuthenticationUsername("changed");
            processor.process(event);
            assertEquals(2, sent.size());
            var retry = sent.get(1).getRequest();
            var auth = (AuthorizationHeader) retry.getHeader(AuthorizationHeader.NAME);
            assertEquals("login", auth.getUsername());
            assertEquals("auth", auth.getQop());
            assertEquals(retry.getRequestURI(), auth.getURI());
            assertTrue(retry.getHeader(FromHeader.NAME).toString().contains("local@"));
            assertEquals(600, ((ExpiresHeader) retry.getHeader(ExpiresHeader.NAME)).getExpires());
            var success = unauthorized(sent.get(1), false);
            success.getResponse().setStatusCode(Response.OK);
            processor.process(success);
            verify(events).publishEvent(isA(ClientRegisterSuccessEvent.class));
            verify(events, never()).publishEvent(isA(ClientRegisterFailureEvent.class));
        }
    }

    @Test
    void lateMismatchedAndMalformedChallengesCannotTriggerRegistration() throws Exception {
        try (var layer = mockStatic(SipLayer.class)) {
            var provider = mock(SipProviderImpl.class);
            layer.when(() -> SipLayer.getTcpSipProvider(from.getIp(), from.getPort())).thenReturn(provider);
            when(provider.getNewClientTransaction(any())).thenAnswer(i -> capture(i.getArgument(0)));
            new RegisterRequestStrategy(600).sendRequest(from, to, null, "register", null, null);
            var tx = sent.get(0);
            var mismatch = unauthorized(tx, true);
            processor.process(new ResponseEvent(this, null, null, mismatch.getResponse()));
            mismatch.getResponse().setHeader(new HeaderFactoryImpl().createCallIdHeader("other"));
            processor.process(mismatch);
            var wrongSeq = unauthorized(tx, true);
            wrongSeq.getResponse().setHeader(new HeaderFactoryImpl().createCSeqHeader(99999L, Request.REGISTER));
            processor.process(wrongSeq);
            verifyNoInteractions(events, supplier);
            processor.process(unauthorized(tx, false));
            assertEquals(1, sent.size());
            verify(events).publishEvent(isA(ClientRegisterFailureEvent.class));
            verify(events, never()).publishEvent(isA(ClientRegisterChallengeEvent.class));
        }
    }

    @Test
    void oneChallengePerTransactionIncludingDeregister() throws Exception {
        try (var layer = mockStatic(SipLayer.class)) {
            var provider = mock(SipProviderImpl.class);
            layer.when(() -> SipLayer.getTcpSipProvider(from.getIp(), from.getPort())).thenReturn(provider);
            when(provider.getNewClientTransaction(any())).thenAnswer(i -> capture(i.getArgument(0)));
            new RegisterRequestStrategy(0).sendRequest(from, to, null, "first", null, null);
            assertEquals(1, sent.size());
            var initial = sent.get(0).getRequest();
            var challenge = unauthorized(sent.get(0), true);
            to.setTransport("UDP");
            from.setUserId("changed");
            processor.process(challenge);
            processor.process(challenge);
            assertEquals(2, sent.size());
            var retry = sent.get(1).getRequest();
            assertNull(initial.getHeader(AuthorizationHeader.NAME));
            assertEquals("local", ((AuthorizationHeader) retry.getHeader(AuthorizationHeader.NAME)).getUsername());
            assertEquals(initial.getRequestURI(), retry.getRequestURI());
            for (String name : List.of(CallIdHeader.NAME, FromHeader.NAME, ToHeader.NAME, ContactHeader.NAME, ExpiresHeader.NAME)) {
                assertEquals(initial.getHeader(name).toString(), retry.getHeader(name).toString());
            }
            assertEquals(0, ((ExpiresHeader) retry.getHeader(ExpiresHeader.NAME)).getExpires());
            assertEquals(((CSeqHeader) initial.getHeader(CSeqHeader.NAME)).getSeqNumber() + 1,
                ((CSeqHeader) retry.getHeader(CSeqHeader.NAME)).getSeqNumber());
            var via = (ViaHeader) retry.getHeader(ViaHeader.NAME);
            assertEquals("TCP", via.getTransport());
            assertNotEquals(((ViaHeader) initial.getHeader(ViaHeader.NAME)).getBranch(), via.getBranch());
            processor.process(unauthorized(sent.get(1), true));
            assertEquals(2, sent.size());
            verify(events).publishEvent(isA(ClientRegisterChallengeEvent.class));
            verify(events).publishEvent(isA(ClientRegisterFailureEvent.class));
            verifyNoInteractions(supplier);
        }
    }
}
