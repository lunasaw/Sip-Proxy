package io.github.lunasaw.sip.common.conf.msg;

import gov.nist.core.net.DefaultNetworkLayer;
import gov.nist.core.net.NetworkLayer;
import gov.nist.javax.sip.SipStackImpl;

import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import java.io.IOException;
import java.io.InputStream;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;

/** RI extension for incoming TCP only. Outbound sockets, datagrams and TLS retain the RI defaults. */
public final class SipTcpNetworkLayer implements NetworkLayer {
    private final NetworkLayer delegate = DefaultNetworkLayer.SINGLETON;
    private volatile TcpInboundStream.Observer observer;

    public void setObserver(TcpInboundStream.Observer observer) {
        this.observer = observer;
    }

    @Override
    public ServerSocket createServerSocket(int port, int backlog, InetAddress address) throws IOException {
        TcpInboundStream.Observer capture = observer;
        if (capture == null) {
            return delegate.createServerSocket(port, backlog, address);
        }
        return new ServerSocket(port, backlog, address) {
            @Override
            public Socket accept() throws IOException {
                Socket peer = new Socket() {
                    private InputStream stream;

                    @Override
                    public synchronized InputStream getInputStream() throws IOException {
                        if (stream == null) {
                            stream = new TcpInboundStream(super.getInputStream(), this, capture);
                        }
                        return stream;
                    }
                };
                try {
                    implAccept(peer);
                    return peer;
                } catch (IOException | RuntimeException failure) {
                    peer.close();
                    throw failure;
                }
            }
        };
    }

    @Override
    public void setSipStack(SipStackImpl stack) {
        delegate.setSipStack(stack);
    }

    @Override
    public Socket createSocket(InetAddress address, int port) throws IOException {
        return delegate.createSocket(address, port);
    }

    @Override
    public Socket createSocket(InetAddress address, int port, InetAddress bind) throws IOException {
        return delegate.createSocket(address, port, bind);
    }

    @Override
    public Socket createSocket(InetAddress address, int port, InetAddress bind, int localPort) throws IOException {
        return delegate.createSocket(address, port, bind, localPort);
    }

    @Override
    public DatagramSocket createDatagramSocket() throws SocketException {
        return delegate.createDatagramSocket();
    }

    @Override
    public DatagramSocket createDatagramSocket(int port, InetAddress bind) throws SocketException {
        return delegate.createDatagramSocket(port, bind);
    }

    @Override
    public SSLServerSocket createSSLServerSocket(int port, int backlog, InetAddress address) throws IOException {
        return delegate.createSSLServerSocket(port, backlog, address);
    }

    @Override
    public SSLSocket createSSLSocket(InetAddress address, int port) throws IOException {
        return delegate.createSSLSocket(address, port);
    }

    @Override
    public SSLSocket createSSLSocket(InetAddress address, int port, InetAddress bind) throws IOException {
        return delegate.createSSLSocket(address, port, bind);
    }
}
