package in.weenja.bttvremote.tv;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.Base64;
import java.util.Locale;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * A small WebSocket client (RFC 6455) for the LG TV: ws:// over a Socket, wss:// over an SSLSocket. Text messages
 * only; pings are answered. The TV's certificate is self-signed and changes with its firmware, so any certificate
 * is taken (like the iPhone app): the client key from the prompt on the TV is the trust, and the link stays on the
 * local network.
 *
 * Writes are synchronized and may come from any thread except Android's main thread. One thread reads.
 */
final class WebSocket implements Closeable {

    static final String GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
    private static final int MAX_MESSAGE = 4 << 20;
    private static final int OP_CONT = 0, OP_TEXT = 1, OP_BINARY = 2, OP_CLOSE = 8, OP_PING = 9, OP_PONG = 10;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final Socket socket;
    private final InputStream in;
    private final OutputStream out;
    private final Object writeLock = new Object();
    private volatile boolean closed;

    private WebSocket(Socket socket, InputStream in, OutputStream out) {
        this.socket = socket;
        this.in = in;
        this.out = out;
    }

    /** The parts of a ws:// or wss:// URL. */
    static final class Url {
        final boolean secure;
        final String host;
        final int port;
        final String path;

        Url(boolean secure, String host, int port, String path) {
            this.secure = secure;
            this.host = host;
            this.port = port;
            this.path = path;
        }

        static Url parse(String url) throws IOException {
            String rest;
            boolean secure;
            String lower = url.toLowerCase(Locale.US);
            if (lower.startsWith("wss://")) {
                secure = true;
                rest = url.substring(6);
            } else if (lower.startsWith("ws://")) {
                secure = false;
                rest = url.substring(5);
            } else {
                throw new IOException("not a WebSocket URL: " + url);
            }
            int slash = rest.indexOf('/');
            String authority = slash < 0 ? rest : rest.substring(0, slash);
            String path = slash < 0 ? "/" : rest.substring(slash);
            int colon = authority.lastIndexOf(':');
            String host = authority;
            int port = secure ? 443 : 80;
            if (colon > 0 && authority.indexOf(']') < colon) {
                host = authority.substring(0, colon);
                try {
                    port = Integer.parseInt(authority.substring(colon + 1));
                } catch (NumberFormatException e) {
                    throw new IOException("bad port in " + url);
                }
            }
            if (host.startsWith("[") && host.endsWith("]")) host = host.substring(1, host.length() - 1);
            if (host.isEmpty()) throw new IOException("no host in " + url);
            return new Url(secure, host, port, path);
        }
    }

    /** Connects (TCP, TLS for wss) and does the upgrade, each step within timeoutMs. Reads then wait forever. */
    static WebSocket open(String url, int timeoutMs) throws IOException {
        Url u = Url.parse(url);
        Socket raw = new Socket();
        Socket s = raw;
        try {
            raw.connect(new InetSocketAddress(u.host, u.port), timeoutMs);
            raw.setTcpNoDelay(true);
            raw.setSoTimeout(timeoutMs);
            if (u.secure) {
                SSLSocket tls = (SSLSocket) trustAll().getSocketFactory().createSocket(raw, u.host, u.port, true);
                tls.setSoTimeout(timeoutMs);
                tls.startHandshake();
                s = tls;
            }
            InputStream in = new BufferedInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();
            String key = Base64.getEncoder().encodeToString(random(16));
            String host = u.host.contains(":") ? "[" + u.host + "]" : u.host;
            String request = "GET " + u.path + " HTTP/1.1\r\n"
                    + "Host: " + host + ":" + u.port + "\r\n"
                    + "Upgrade: websocket\r\n"
                    + "Connection: Upgrade\r\n"
                    + "Sec-WebSocket-Key: " + key + "\r\n"
                    + "Sec-WebSocket-Version: 13\r\n\r\n";
            out.write(request.getBytes(StandardCharsets.US_ASCII));
            out.flush();
            checkUpgrade(readHead(in), key);
            s.setSoTimeout(0);
            return new WebSocket(s, in, out);
        } catch (IOException | RuntimeException e) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
            if (s != raw) {
                try {
                    raw.close();
                } catch (IOException ignored) {
                }
            }
            if (e instanceof IOException) throw (IOException) e;
            throw new IOException(e.toString(), e);
        }
    }

    /** The HTTP response head, up to the empty line. */
    private static String readHead(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int matched = 0;
        while (matched < 4) {
            int c = in.read();
            if (c < 0) throw new EOFException("closed during the WebSocket upgrade");
            b.write(c);
            if (b.size() > 16384) throw new IOException("WebSocket upgrade answer too long");
            matched = (c == '\r' && (matched == 0 || matched == 2)) || (c == '\n' && (matched == 1 || matched == 3))
                    ? matched + 1 : (c == '\r' ? 1 : 0);
        }
        return b.toString("ISO-8859-1");
    }

    /** 101, and the accept hash when the server sends one (lenient: some TV firmware may leave it out). */
    static void checkUpgrade(String head, String key) throws IOException {
        String[] lines = head.split("\r\n");
        String[] status = lines[0].split(" ");
        if (status.length < 2 || !status[1].equals("101")) {
            throw new IOException("the TV refused the WebSocket (" + lines[0].trim() + ")");
        }
        for (String line : lines) {
            int colon = line.indexOf(':');
            if (colon < 0) continue;
            if (line.substring(0, colon).trim().equalsIgnoreCase("Sec-WebSocket-Accept")
                    && !line.substring(colon + 1).trim().equals(accept(key))) {
                throw new IOException("bad WebSocket accept hash");
            }
        }
    }

    /** base64(SHA-1(key + GUID)). */
    static String accept(String key) {
        try {
            byte[] sha = MessageDigest.getInstance("SHA-1").digest((key + GUID).getBytes(StandardCharsets.US_ASCII));
            return Base64.getEncoder().encodeToString(sha);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] random(int n) {
        byte[] b = new byte[n];
        RANDOM.nextBytes(b);
        return b;
    }

    /** Any certificate: see the class comment. */
    private static SSLContext trustAll() throws IOException {
        try {
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, new TrustManager[]{new X509TrustManager() {
                @Override
                public void checkClientTrusted(X509Certificate[] chain, String authType) {
                }

                @Override
                public void checkServerTrusted(X509Certificate[] chain, String authType) {
                }

                @Override
                public X509Certificate[] getAcceptedIssuers() {
                    return new X509Certificate[0];
                }
            }}, null);
            return ctx;
        } catch (GeneralSecurityException e) {
            throw new IOException("TLS: " + e.getMessage(), e);
        }
    }

    /** No bytes for this long: reads throw SocketTimeoutException. 0 = wait forever. */
    void setReadTimeout(int ms) {
        try {
            socket.setSoTimeout(ms);
        } catch (IOException ignored) {
            // closed: the next read says so
        }
    }

    boolean isClosed() {
        return closed;
    }

    // ---- reading ----

    /** The next text message (fragments joined). Pings get a pong; binary messages are skipped. */
    String readText() throws IOException {
        ByteArrayOutputStream message = new ByteArrayOutputStream();
        int messageOp = -1;
        while (true) {
            int b0 = readByte();
            int b1 = readByte();
            boolean fin = (b0 & 0x80) != 0;
            int op = b0 & 0x0F;
            long n = b1 & 0x7F;
            if (n == 126) n = (readByte() << 8) | readByte();
            else if (n == 127) {
                n = 0;
                for (int i = 0; i < 8; i++) n = (n << 8) | readByte();
            }
            if (n < 0 || n > MAX_MESSAGE) throw new IOException("WebSocket frame too long");
            byte[] mask = (b1 & 0x80) != 0 ? readFully(4) : null;
            byte[] payload = readFully((int) n);
            if (mask != null) for (int i = 0; i < payload.length; i++) payload[i] ^= mask[i & 3];
            switch (op) {
                case OP_PING:
                    sendFrame(OP_PONG, payload);
                    continue;
                case OP_PONG:
                    continue;
                case OP_CLOSE:
                    close();
                    throw new EOFException("the TV closed the link");
                case OP_TEXT:
                case OP_BINARY:
                    message.reset();
                    messageOp = op;
                    break;
                case OP_CONT:
                    if (messageOp < 0) throw new IOException("WebSocket continuation without a start");
                    break;
                default:
                    throw new IOException("WebSocket opcode " + op);
            }
            message.write(payload, 0, payload.length);
            if (message.size() > MAX_MESSAGE) throw new IOException("WebSocket message too long");
            if (!fin) continue;
            if (messageOp == OP_TEXT) return message.toString("UTF-8");
            messageOp = -1;   // binary: not used by the TV
        }
    }

    private int readByte() throws IOException {
        int c = in.read();
        if (c < 0) throw new EOFException("the TV closed the link");
        return c;
    }

    private byte[] readFully(int n) throws IOException {
        byte[] b = new byte[n];
        int off = 0;
        while (off < n) {
            int r = in.read(b, off, n - off);
            if (r < 0) throw new EOFException("the TV closed the link");
            off += r;
        }
        return b;
    }

    // ---- writing ----

    /** One text message. False when the link is closed or the write failed (then it is closed). */
    boolean sendText(String text) {
        return sendFrame(OP_TEXT, text.getBytes(StandardCharsets.UTF_8));
    }

    private boolean sendFrame(int op, byte[] payload) {
        if (closed) return false;
        byte[] frame = frame(op, payload, random(4));
        try {
            synchronized (writeLock) {
                out.write(frame);
                out.flush();
            }
            return true;
        } catch (IOException e) {
            close();
            return false;
        }
    }

    /** A final client frame: masked, as RFC 6455 asks of clients. */
    static byte[] frame(int op, byte[] payload, byte[] mask) {
        int n = payload.length;
        int head = n < 126 ? 2 : n < 65536 ? 4 : 10;
        byte[] f = new byte[head + 4 + n];
        f[0] = (byte) (0x80 | op);
        if (n < 126) {
            f[1] = (byte) (0x80 | n);
        } else if (n < 65536) {
            f[1] = (byte) (0x80 | 126);
            f[2] = (byte) (n >> 8);
            f[3] = (byte) n;
        } else {
            f[1] = (byte) (0x80 | 127);
            for (int i = 0; i < 8; i++) f[2 + i] = (byte) (i < 4 ? 0 : n >> (8 * (7 - i)));
        }
        System.arraycopy(mask, 0, f, head, 4);
        for (int i = 0; i < n; i++) f[head + 4 + i] = (byte) (payload[i] ^ mask[i & 3]);
        return f;
    }

    /** Closes the socket (no close frame: this may run on any thread, and the TV does not need one). */
    @Override
    public void close() {
        closed = true;
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }
}
