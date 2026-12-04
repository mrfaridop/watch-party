package com.watchparty.app;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.security.MessageDigest;
import java.security.SecureRandom;

/**
 * Minimal RFC 6455 WebSocket client used to carry MQTT over WSS (port 8084 /
 * 8884 / 8081). Mobile carriers frequently block the plain MQTT ports
 * (1883/8883) while allowing TLS on other ports, so this gives the app another
 * way to reach the public brokers. It only needs what MQTT uses: one binary
 * frame per write, and a byte-stream view of incoming binary frames.
 *
 * <p>No third-party libraries: handshake + framing are implemented here with
 * the JDK only, which keeps the APK self-contained.</p>
 */
final class MqttWebSocket {

    private static final String WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
    private static final int MAX_FRAME = 16 * 1024 * 1024;

    private final WsInputStream in;
    private final WsOutputStream out;

    private MqttWebSocket(Socket socket) throws IOException {
        WsOutputStream o = new WsOutputStream(socket.getOutputStream());
        this.out = o;
        this.in = new WsInputStream(socket.getInputStream(), o);
    }

    InputStream input() {
        return in;
    }

    OutputStream output() {
        return out;
    }

    /**
     * Perform the HTTP Upgrade handshake on an already-connected socket.
     *
     * @param socket plain or TLS socket
     * @param host   broker host name (for the Host header)
     * @param port   connect port (for the Host header)
     * @param path   usually "/mqtt"
     */
    static MqttWebSocket connect(Socket socket, String host, int port, String path) throws IOException {
        byte[] nonce = new byte[16];
        new SecureRandom().nextBytes(nonce);
        String key = base64(nonce);

        String request = "GET " + path + " HTTP/1.1\r\n"
                + "Host: " + host + ":" + port + "\r\n"
                + "Upgrade: websocket\r\n"
                + "Connection: Upgrade\r\n"
                + "Sec-WebSocket-Key: " + key + "\r\n"
                + "Sec-WebSocket-Version: 13\r\n"
                + "Sec-WebSocket-Protocol: mqtt\r\n"
                + "\r\n";
        OutputStream rawOut = socket.getOutputStream();
        rawOut.write(request.getBytes("UTF-8"));
        rawOut.flush();

        InputStream rawIn = socket.getInputStream();
        ByteArrayOutputStream header = new ByteArrayOutputStream();
        while (true) {
            int b = rawIn.read();
            if (b < 0) throw new EOFException("ws handshake: connection closed");
            header.write(b);
            int n = header.size();
            if (n > 16384) throw new IOException("ws handshake: header too large");
            if (n >= 4) {
                byte[] h = header.toByteArray();
                if (h[n - 4] == '\r' && h[n - 3] == '\n' && h[n - 2] == '\r' && h[n - 1] == '\n') {
                    break;
                }
            }
        }
        String response = new String(header.toByteArray(), "UTF-8");
        String statusLine = response.split("\r\n", 2)[0];
        if (!statusLine.contains(" 101 ")) {
            throw new IOException("ws handshake rejected: " + statusLine);
        }

        String expectedAccept = base64(sha1((key + WS_GUID).getBytes("UTF-8")));
        boolean acceptOk = false;
        for (String line : response.split("\r\n")) {
            int idx = line.indexOf(':');
            if (idx <= 0) continue;
            String name = line.substring(0, idx).trim();
            String value = line.substring(idx + 1).trim();
            if (name.equalsIgnoreCase("Sec-WebSocket-Accept")) {
                acceptOk = value.equals(expectedAccept);
            }
        }
        if (!acceptOk) {
            throw new IOException("ws handshake: bad accept token");
        }
        return new MqttWebSocket(socket);
    }

    // ------------------------------------------------------------------
    // Outgoing: each flush() becomes one masked binary frame.
    // ------------------------------------------------------------------
    private static final class WsOutputStream extends OutputStream {
        private final OutputStream raw;
        private final SecureRandom random = new SecureRandom();
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();

        WsOutputStream(OutputStream raw) {
            this.raw = raw;
        }

        @Override
        public synchronized void write(int b) {
            buffer.write(b);
        }

        @Override
        public synchronized void write(byte[] b, int off, int len) {
            buffer.write(b, off, len);
        }

        @Override
        public synchronized void flush() throws IOException {
            if (buffer.size() == 0) return;
            byte[] payload = buffer.toByteArray();
            buffer.reset();
            sendFrame(0x2, payload);
        }

        /** Send one complete, masked WebSocket frame. */
        synchronized void sendFrame(int opcode, byte[] payload) throws IOException {
            ByteArrayOutputStream frame = new ByteArrayOutputStream(payload.length + 14);
            frame.write(0x80 | (opcode & 0x0F)); // FIN + opcode
            int len = payload.length;
            if (len < 126) {
                frame.write(0x80 | len); // MASK + length
            } else if (len < 65536) {
                frame.write(0x80 | 126);
                frame.write((len >> 8) & 0xFF);
                frame.write(len & 0xFF);
            } else {
                frame.write(0x80 | 127);
                long l = len;
                for (int i = 7; i >= 0; i--) frame.write((int) ((l >> (8 * i)) & 0xFF));
            }
            byte[] mask = new byte[4];
            random.nextBytes(mask);
            frame.write(mask, 0, 4);
            for (int i = 0; i < len; i++) {
                frame.write(payload[i] ^ mask[i & 3]);
            }
            raw.write(frame.toByteArray());
            raw.flush();
        }
    }

    // ------------------------------------------------------------------
    // Incoming: expose binary payload bytes as a normal InputStream.
    // Control frames (ping/pong/close) are handled transparently.
    // ------------------------------------------------------------------
    private static final class WsInputStream extends InputStream {
        private final InputStream raw;
        private final WsOutputStream out;
        private byte[] pending = new byte[0];
        private int pos = 0;
        private int len = 0;

        WsInputStream(InputStream raw, WsOutputStream out) {
            this.raw = raw;
            this.out = out;
        }

        @Override
        public int read() throws IOException {
            if (!ensure()) return -1;
            return pending[pos++] & 0xFF;
        }

        @Override
        public int read(byte[] b, int off, int length) throws IOException {
            if (length == 0) return 0;
            if (!ensure()) return -1;
            int n = Math.min(length, len - pos);
            System.arraycopy(pending, pos, b, off, n);
            pos += n;
            return n;
        }

        private boolean ensure() throws IOException {
            while (pos >= len) {
                if (!readFrame()) return false;
            }
            return true;
        }

        private boolean readFrame() throws IOException {
            while (true) {
                int b0 = readByte();
                int b1 = readByte();
                int opcode = b0 & 0x0F;
                boolean masked = (b1 & 0x80) != 0;
                long payloadLen = b1 & 0x7F;
                if (payloadLen == 126) {
                    payloadLen = ((long) readByte() << 8) | readByte();
                } else if (payloadLen == 127) {
                    payloadLen = 0;
                    for (int i = 0; i < 8; i++) {
                        payloadLen = (payloadLen << 8) | readByte();
                    }
                }
                if (payloadLen < 0 || payloadLen > MAX_FRAME) {
                    throw new IOException("ws frame too large: " + payloadLen);
                }
                byte[] mask = null;
                if (masked) {
                    mask = new byte[4];
                    readFully(mask);
                }
                byte[] payload = new byte[(int) payloadLen];
                readFully(payload);
                if (mask != null) {
                    for (int i = 0; i < payload.length; i++) {
                        payload[i] ^= mask[i & 3];
                    }
                }
                switch (opcode) {
                    case 0x8: // close
                        try {
                            out.sendFrame(0x8, new byte[0]);
                        } catch (Throwable ignored) {
                        }
                        return false;
                    case 0x9: // ping -> pong
                        try {
                            out.sendFrame(0xA, payload);
                        } catch (Throwable ignored) {
                        }
                        continue;
                    case 0xA: // pong
                        continue;
                    case 0x0: // continuation
                    case 0x1: // text (MQTT uses binary, but be tolerant)
                    case 0x2: // binary
                        if (payload.length == 0) continue;
                        pending = payload;
                        pos = 0;
                        len = payload.length;
                        return true;
                    default:
                        // Unknown opcode: ignore and keep reading.
                        continue;
                }
            }
        }

        private int readByte() throws IOException {
            int b = raw.read();
            if (b < 0) throw new EOFException("ws: connection closed");
            return b;
        }

        private void readFully(byte[] dst) throws IOException {
            int off = 0;
            while (off < dst.length) {
                int n = raw.read(dst, off, dst.length - off);
                if (n < 0) throw new EOFException("ws: truncated frame");
                off += n;
            }
        }
    }

    // ------------------------------------------------------------------
    // Tiny JDK-only helpers (avoid java.util.Base64 on old Android).
    // ------------------------------------------------------------------
    private static byte[] sha1(byte[] data) throws IOException {
        try {
            return MessageDigest.getInstance("SHA-1").digest(data);
        } catch (Exception e) {
            throw new IOException("SHA-1 unavailable", e);
        }
    }

    private static String base64(byte[] data) {
        final String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        StringBuilder sb = new StringBuilder((data.length + 2) / 3 * 4);
        int i = 0;
        while (i + 2 < data.length) {
            int n = ((data[i] & 0xFF) << 16) | ((data[i + 1] & 0xFF) << 8) | (data[i + 2] & 0xFF);
            sb.append(alphabet.charAt((n >> 18) & 63));
            sb.append(alphabet.charAt((n >> 12) & 63));
            sb.append(alphabet.charAt((n >> 6) & 63));
            sb.append(alphabet.charAt(n & 63));
            i += 3;
        }
        int rem = data.length - i;
        if (rem == 1) {
            int n = (data[i] & 0xFF) << 16;
            sb.append(alphabet.charAt((n >> 18) & 63));
            sb.append(alphabet.charAt((n >> 12) & 63));
            sb.append("==");
        } else if (rem == 2) {
            int n = ((data[i] & 0xFF) << 16) | ((data[i + 1] & 0xFF) << 8);
            sb.append(alphabet.charAt((n >> 18) & 63));
            sb.append(alphabet.charAt((n >> 12) & 63));
            sb.append(alphabet.charAt((n >> 6) & 63));
            sb.append('=');
        }
        return sb.toString();
    }
}
