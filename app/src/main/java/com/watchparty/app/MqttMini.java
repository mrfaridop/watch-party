package com.watchparty.app;

import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import javax.net.ssl.SNIHostName;
import javax.net.ssl.SNIServerName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Tiny MQTT 3.1.1 client (QoS 0, clean session) used for room presence, chat
 * and watch-party sync.
 *
 * <p>Ported from DuoCall's proven {@code MqttMini}. A public MQTT broker is used
 * so the app needs no account, no card and no backend. The broker keeps a
 * retained "online" presence per client and publishes a Last-Will "offline"
 * message when the TCP session dies.</p>
 *
 * <p>Robustness notes:</p>
 * <ul>
 *   <li>Resolves <b>every</b> address for the broker and prefers IPv4. Broken
 *       IPv6 on many home/mobile networks was causing connect timeouts and a
 *       permanent "Reconnecting…" loop.</li>
 *   <li>Falls back from plain MQTT on {@code 1883} to MQTT-over-TLS on
 *       {@code 8883} on the <b>same broker host</b>, so both phones still meet
 *       even on networks that block port 1883.</li>
 *   <li>The keepalive thread is bound to its own socket, so a stale pinger can
 *       no longer close a freshly reconnected socket.</li>
 * </ul>
 */
public final class MqttMini {

    public interface Listener {
        /** Called on the connection thread after CONNACK success. */
        void onConnected();

        /** A PUBLISH arrived (payload is UTF-8 JSON). */
        void onMessage(String topic, String payload, boolean retained);

        /** Connection dropped; a reconnect will be attempted automatically. */
        void onDisconnected(String reason);
    }

    private static final String TAG = "MqttMini";

    private static final int CONNECT_TIMEOUT_MS = 8000;
    private static final int PING_INTERVAL_MS = 10000;
    private static final int KEEPALIVE_SEC = 30;
    /** If nothing arrives for this long, drop and reconnect. */
    private static final long DEAD_AFTER_MS = 45000L;

    /** MQTT-over-TLS listener used as a fallback when plain 1883 is blocked. */
    private static final int TLS_PORT = 8883;

    private final String[] hosts;
    private final int port;
    private final String clientId;
    private final String willTopic;
    private final String willPayload;
    private final Listener listener;
    private final boolean websocket;
    private final String wsPath;

    private volatile boolean running;
    private volatile boolean connected;
    private volatile Socket socket;
    private volatile OutputStream out;
    private volatile long lastInboundAt;
    private volatile String lastReason = "";
    private volatile long connectedAt = 0L;
    private volatile int attempt = 0;
    private volatile String brokerHost = "";
    private volatile boolean usingTls = false;

    private Thread thread;
    private int packetId = 1;

    public MqttMini(String[] hosts, int port, String clientId,
                    String willTopic, String willPayload, Listener listener) {
        this(hosts, port, clientId, willTopic, willPayload, listener, false, "/mqtt");
    }

    /**
     * @param websocket when true the socket is upgraded to a WebSocket and MQTT
     *                  is tunnelled over WSS. This is the transport that works
     *                  on mobile networks which block ports 1883/8883.
     */
    public MqttMini(String[] hosts, int port, String clientId,
                    String willTopic, String willPayload, Listener listener,
                    boolean websocket, String wsPath) {
        this.hosts = hosts;
        this.port = port;
        this.clientId = clientId;
        this.willTopic = willTopic;
        this.willPayload = willPayload;
        this.listener = listener;
        this.websocket = websocket;
        this.wsPath = (wsPath == null || wsPath.isEmpty()) ? "/mqtt" : wsPath;
    }

    public void start() {
        synchronized (this) {
            if (running) return;
            running = true;
            thread = new Thread(this::run, "watchparty-mqtt");
            thread.setDaemon(true);
            thread.start();
        }
    }

    /**
     * Stop for good. The socket is closed WITHOUT an MQTT DISCONNECT packet on
     * purpose: that makes the broker publish our Last-Will "offline" message.
     */
    public void stop() {
        running = false;
        Socket s = socket;
        socket = null;
        if (s != null) closeQuietly(s);
        Thread t = thread;
        if (t != null) t.interrupt();
        thread = null;
        connected = false;
    }

    public boolean isConnected() {
        return connected;
    }

    public String brokerHost() {
        return brokerHost;
    }

    public String lastReason() {
        return lastReason;
    }

    public long connectedSince() {
        return connectedAt;
    }

    /** Publish a QoS-0 message. Ignored while disconnected. */
    public boolean publish(String topic, String payload, boolean retain) {
        if (!connected) return false;
        try {
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            writeString(body, topic);
            byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
            body.write(bytes, 0, bytes.length);
            ByteArrayOutputStream pkt = new ByteArrayOutputStream();
            pkt.write(retain ? 0x31 : 0x30);
            writeVarint(pkt, body.size());
            pkt.write(body.toByteArray(), 0, body.size());
            sendPacket(pkt.toByteArray());
            return true;
        } catch (Throwable t) {
            lastReason = "publish " + t.getMessage();
            return false;
        }
    }

    /** Subscribe with QoS 0. */
    public boolean subscribe(String filter) {
        if (!connected) return false;
        try {
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            int pid;
            synchronized (this) {
                pid = packetId++;
                if (packetId > 65000) packetId = 1;
            }
            body.write((pid >> 8) & 0xFF);
            body.write(pid & 0xFF);
            writeString(body, filter);
            body.write(0);
            ByteArrayOutputStream pkt = new ByteArrayOutputStream();
            pkt.write(0x82);
            writeVarint(pkt, body.size());
            pkt.write(body.toByteArray(), 0, body.size());
            sendPacket(pkt.toByteArray());
            return true;
        } catch (Throwable t) {
            lastReason = "subscribe " + t.getMessage();
            return false;
        }
    }

    private void run() {
        long backoff = 1000L;
        while (running) {
            Socket connectedSocket = null;
            String host = hosts[Math.abs(attempt / 2) % hosts.length];
            // Plain endpoints alternate 1883 <-> 8883. WebSocket endpoints always
            // use TLS on their own port (8084 / 8884 / 8081).
            boolean tls;
            int connectPort;
            if (websocket) {
                tls = true;
                connectPort = port;
            } else {
                tls = (attempt % 2) == 1;
                connectPort = tls ? TLS_PORT : port;
            }
            attempt++;
            brokerHost = host;
            try {
                List<InetAddress> addresses = resolveOrdered(host);
                if (addresses.isEmpty()) {
                    throw new IOException("DNS failed for " + host);
                }
                IOException lastConnectError = null;
                for (InetAddress addr : addresses) {
                    Socket raw = null;
                    try {
                        raw = new Socket();
                        connectedSocket = raw;
                        socket = raw;
                        raw.connect(new InetSocketAddress(addr, connectPort), CONNECT_TIMEOUT_MS);
                        raw.setSoTimeout(CONNECT_TIMEOUT_MS);

                        Socket s = tls ? wrapTls(raw, host, connectPort) : raw;
                        connectedSocket = s;
                        socket = s;
                        usingTls = tls;
                        s.setTcpNoDelay(true);
                        s.setKeepAlive(true);
                        s.setSoTimeout(0);

                        InputStream in;
                        if (websocket) {
                            MqttWebSocket ws = MqttWebSocket.connect(s, host, connectPort, wsPath);
                            in = ws.input();
                            out = ws.output();
                        } else {
                            in = s.getInputStream();
                            out = s.getOutputStream();
                        }
                        connected = false;
                        lastInboundAt = System.currentTimeMillis();
                        sendPacket(buildConnect());

                        Thread pinger = startPinger(s);
                        try {
                            readLoop(in);
                        } finally {
                            if (pinger != null) pinger.interrupt();
                        }
                        lastConnectError = null;
                        break; // readLoop returned: connection ended normally
                    } catch (IOException ioe) {
                        lastConnectError = ioe;
                        closeQuietly(connectedSocket);
                        connectedSocket = null;
                        socket = null;
                        out = null;
                        // Try the next resolved address (e.g. IPv6 -> IPv4).
                    }
                }
                if (lastConnectError != null) throw lastConnectError;
            } catch (Throwable t) {
                lastReason = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
                if (lastReason == null || lastReason.isEmpty()) lastReason = "connect failed";
            } finally {
                boolean wasConnected = connected;
                connected = false;
                // Detach before closing so the pinger for this socket exits.
                socket = null;
                out = null;
                closeQuietly(connectedSocket);
                if (running) {
                    String ep = websocket
                            ? (":" + port + "/wss" + wsPath)
                            : (usingTls ? ":8883/tls" : ":1883");
                    Log.w(TAG, "disconnected from " + brokerHost + ep
                            + " reason=" + lastReason + " backoff=" + backoff + "ms");
                    try {
                        listener.onDisconnected(lastReason);
                    } catch (Throwable ignored) {
                    }
                    sleep(wasConnected ? 1000L : backoff);
                    backoff = Math.min(backoff * 2L, 30000L);
                }
            }
        }
    }

    /** Resolve all addresses and put IPv4 first (broken IPv6 is common). */
    private static List<InetAddress> resolveOrdered(String host) {
        List<InetAddress> out = new ArrayList<>();
        try {
            InetAddress[] all = InetAddress.getAllByName(host);
            for (InetAddress a : all) {
                if (a instanceof Inet4Address) out.add(a);
            }
            for (InetAddress a : all) {
                if (!(a instanceof Inet4Address)) out.add(a);
            }
        } catch (Throwable t) {
            Log.w(TAG, "DNS resolve failed for " + host + ": " + t.getMessage());
        }
        return out;
    }

    private static Socket wrapTls(Socket raw, String host, int tlsPort) throws IOException {
        try {
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, null, null);
            SSLSocketFactory factory = ctx.getSocketFactory();
            SSLSocket ssl = (SSLSocket) factory.createSocket(raw, host, tlsPort, true);
            try {
                SSLParameters params = ssl.getSSLParameters();
                params.setServerNames(Collections.<SNIServerName>singletonList(new SNIHostName(host)));
                ssl.setSSLParameters(params);
            } catch (Throwable ignored) {
            }
            ssl.startHandshake();
            return ssl;
        } catch (IOException ioe) {
            throw ioe;
        } catch (Throwable t) {
            throw new IOException("TLS handshake failed: " + t.getMessage(), t);
        }
    }

    private Thread startPinger(Socket connSocket) {
        Thread t = new Thread(() -> {
            while (running) {
                sleep(PING_INTERVAL_MS);
                if (!running) return;
                // This pinger belongs to one connection only. If we've since
                // reconnected, retire quietly instead of closing the new socket.
                if (socket != connSocket) return;
                long now = System.currentTimeMillis();
                if (now - lastInboundAt > DEAD_AFTER_MS) {
                    lastReason = "keepalive timeout";
                    if (socket == connSocket) closeQuietly(connSocket);
                    return;
                }
                if (connected) {
                    try {
                        sendPacket(new byte[] {(byte) 0xC0, 0x00});
                    } catch (Throwable e) {
                        if (socket == connSocket) closeQuietly(connSocket);
                        return;
                    }
                }
            }
        }, "watchparty-mqtt-ping");
        t.setDaemon(true);
        t.start();
        return t;
    }

    private void readLoop(InputStream in) throws IOException {
        while (running) {
            int header = in.read();
            if (header < 0) {
                throw new EOFException("broker closed");
            }
            int remLen = readVarint(in);
            byte[] body = new byte[remLen];
            int off = 0;
            while (off < remLen) {
                int n = in.read(body, off, remLen - off);
                if (n < 0) throw new EOFException("truncated packet");
                off += n;
            }
            lastInboundAt = System.currentTimeMillis();
            int type = (header >> 4) & 0x0F;

            if (type == 2) { // CONNACK
                int rc = body.length > 1 ? (body[1] & 0xFF) : 255;
                if (rc != 0) {
                    throw new IOException("CONNACK rc=" + rc);
                }
                connected = true;
                connectedAt = System.currentTimeMillis();
                lastReason = "";
                try {
                    listener.onConnected();
                } catch (Throwable ignored) {
                }
            } else if (type == 3) { // PUBLISH
                int qos = (header >> 1) & 0x03;
                boolean retain = (header & 0x01) != 0;
                int pos = 0;
                if (body.length < 2) continue;
                int tlen = ((body[0] & 0xFF) << 8) | (body[1] & 0xFF);
                pos = 2;
                if (pos + tlen > body.length) continue;
                String topic = new String(body, pos, tlen, StandardCharsets.UTF_8);
                pos += tlen;
                if (qos > 0) pos += 2; // packet id
                if (pos > body.length) continue;
                String payload = new String(body, pos, body.length - pos, StandardCharsets.UTF_8);
                try {
                    listener.onMessage(topic, payload, retain);
                } catch (Throwable ignored) {
                }
            }
            // SUBACK (9), PINGRESP (13) and anything else are ignored.
        }
    }

    private byte[] buildConnect() {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        writeString(body, "MQTT");
        body.write(4); // protocol level 3.1.1
        int flags = 0x02; // clean session
        if (willTopic != null) {
            flags |= 0x04; // will flag
            flags |= 0x20; // will retain
        }
        body.write(flags);
        body.write((KEEPALIVE_SEC >> 8) & 0xFF);
        body.write(KEEPALIVE_SEC & 0xFF);
        writeString(body, clientId);
        if (willTopic != null) {
            writeString(body, willTopic);
            writeString(body, willPayload == null ? "" : willPayload);
        }
        ByteArrayOutputStream pkt = new ByteArrayOutputStream();
        pkt.write(0x10);
        writeVarint(pkt, body.size());
        pkt.write(body.toByteArray(), 0, body.size());
        return pkt.toByteArray();
    }

    private void sendPacket(byte[] pkt) throws IOException {
        OutputStream o = out;
        if (o == null) throw new IOException("not connected");
        synchronized (this) {
            o.write(pkt);
            o.flush();
        }
    }

    private static void writeString(ByteArrayOutputStream out, String s) {
        byte[] b = (s == null ? "" : s).getBytes(StandardCharsets.UTF_8);
        out.write((b.length >> 8) & 0xFF);
        out.write(b.length & 0xFF);
        out.write(b, 0, b.length);
    }

    private static void writeVarint(ByteArrayOutputStream out, int value) {
        int n = value;
        do {
            int b = n % 128;
            n /= 128;
            if (n > 0) b |= 0x80;
            out.write(b);
        } while (n > 0);
    }

    private static int readVarint(InputStream in) throws IOException {
        int multiplier = 1;
        int value = 0;
        int b;
        do {
            b = in.read();
            if (b < 0) throw new EOFException("bad varint");
            value += (b & 0x7F) * multiplier;
            multiplier *= 128;
            if (multiplier > 128 * 128 * 128) throw new IOException("varint too long");
        } while ((b & 0x80) != 0);
        return value;
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }

    private static void closeQuietly(Socket s) {
        if (s == null) return;
        try {
            s.close();
        } catch (Throwable ignored) {
        }
    }

    /** Short random suffix so two devices never share a client id. */
    public static String randomSuffix() {
        return Long.toString(new Random().nextLong() & 0xFFFFFFL, 36);
    }
}
