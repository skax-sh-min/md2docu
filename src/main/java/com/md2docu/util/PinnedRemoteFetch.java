package com.md2docu.util;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.SSLSocketFactory;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.Arrays;
import java.util.Locale;

public final class PinnedRemoteFetch {
    private PinnedRemoteFetch() {
    }

    public static Target resolvePublic(URI uri) throws IOException {
        if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                || uri.getHost() == null || uri.getUserInfo() != null) {
            throw new IOException("공개 HTTP(S) 주소만 허용됩니다.");
        }
        InetAddress[] addresses = InetAddress.getAllByName(uri.getHost());
        if (addresses.length == 0) throw new UnknownHostException(uri.getHost());
        for (InetAddress address : addresses) {
            if (!isPublic(address)) throw new IOException("내부 네트워크 주소는 허용되지 않습니다.");
        }
        return new Target(uri, addresses[0]);
    }

    public static Response fetch(Target target, Duration timeout, long maxBytes) throws IOException {
        URI original = target.uri();
        int port = original.getPort();
        int timeoutMillis = Math.max(1, Math.toIntExact(Math.min(timeout.toMillis(), Integer.MAX_VALUE)));
        String address = target.address().getHostAddress();
        if (address.indexOf(':') >= 0) address = "[" + address + "]";
        String path = original.getRawPath() == null || original.getRawPath().isEmpty()
            ? "/" : original.getRawPath();
        URI pinned = URI.create(original.getScheme() + "://" + address
            + (port < 0 ? "" : ":" + port) + path
            + (original.getRawQuery() == null ? "" : "?" + original.getRawQuery()));
        HttpURLConnection connection = (HttpURLConnection) pinned.toURL().openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(timeoutMillis);
        connection.setReadTimeout(timeoutMillis);
        connection.setRequestProperty("Host", authority(original));
        connection.setRequestProperty("User-Agent", "md2docu/1.0");
        if (connection instanceof HttpsURLConnection https) {
            SSLSocketFactory defaultFactory = HttpsURLConnection.getDefaultSSLSocketFactory();
            HostnameVerifier verifier = HttpsURLConnection.getDefaultHostnameVerifier();
            https.setSSLSocketFactory(new PinnedSslSocketFactory(defaultFactory, original.getHost()));
            https.setHostnameVerifier((hostname, session) -> verifier.verify(original.getHost(), session));
        }
        long deadline = System.nanoTime() + timeout.toNanos();
        try {
            int status = connection.getResponseCode();
            if (connection.getContentLengthLong() > maxBytes) throw new BodyTooLargeException();
            if (status < 200 || status >= 300) {
                drainAndClose(connection);
                return new Response(status, new byte[0], connection.getContentType());
            }
            try (InputStream input = connection.getInputStream()) {
                ByteArrayOutputStream output = new ByteArrayOutputStream();
                byte[] chunk = new byte[8192];
                int count;
                while ((count = read(input, chunk, deadline)) != -1) {
                    long remaining = System.nanoTime() < deadline ? deadline - System.nanoTime() : 0;
                    connection.setReadTimeout(Math.max(1, (int) Math.min(timeoutMillis, Duration.ofNanos(remaining).toMillis())));
                    if (output.size() + (long) count > maxBytes) throw new BodyTooLargeException();
                    output.write(chunk, 0, count);
                }
                String mime = connection.getContentType();
                return new Response(status, output.toByteArray(), mime == null ? null
                    : mime.split(";", 2)[0].strip().toLowerCase(Locale.ROOT));
            }
        } finally {
            connection.disconnect();
        }
    }

    public static Target localTarget(URI uri) throws IOException {
        if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                || uri.getHost() == null) throw new IOException("올바른 HTTP(S) 주소가 아닙니다.");
        return new Target(uri, InetAddress.getByName(uri.getHost()));
    }

    private static int read(InputStream input, byte[] chunk, long deadline) throws IOException {
        if (System.nanoTime() >= deadline) throw new TimeoutException();
        int count = input.read(chunk);
        if (System.nanoTime() >= deadline) throw new TimeoutException();
        return count;
    }

    private static void drainAndClose(HttpURLConnection connection) throws IOException {
        InputStream error = connection.getErrorStream();
        if (error != null) error.close();
    }

    private static String authority(URI uri) {
        String host = uri.getHost();
        if (host.indexOf(':') >= 0) host = "[" + host + "]";
        return uri.getPort() < 0 ? host : host + ":" + uri.getPort();
    }

    private static boolean isPublic(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) return false;
        byte[] bytes = address.getAddress();
        if (bytes.length == 4) return isPublicV4(bytes);
        if (isIpv4Mapped(bytes)) return isPublicV4(Arrays.copyOfRange(bytes, 12, 16));
        return !((bytes[0] & 0xfe) == 0xfc
            || (bytes[0] & 0xff) == 0xff
            || bytes[0] == 0x20 && bytes[1] == 0x01 && (bytes[2] == 0x0d && (bytes[3] & 0xf8) == (byte) 0xb8)
            || bytes[0] == 0x20 && bytes[1] == 0x01 && bytes[2] == 0x00 && (bytes[3] & 0xff) == 0x02);
    }

    private static boolean isPublicV4(byte[] bytes) {
        int a = bytes[0] & 255;
        int b = bytes[1] & 255;
        int c = bytes[2] & 255;
        return !(a == 0 || a == 10 || a == 127 || a == 169 && b == 254
            || a == 172 && b >= 16 && b <= 31
            || a == 192 && b == 168
            || a == 100 && b >= 64 && b <= 127
            || a == 198 && b >= 18 && b <= 19
            || a >= 224
            || a == 192 && b == 0 && c >= 0 && c <= 255
            || a == 192 && b == 0 && c == 2
            || a == 192 && b == 88 && c == 99
            || a == 198 && b == 51 && c == 100
            || a == 203 && b == 0 && c == 113);
    }

    private static boolean isIpv4Mapped(byte[] bytes) {
        for (int i = 0; i < 10; i++) if (bytes[i] != 0) return false;
        return (bytes[10] == (byte) 0xff && bytes[11] == (byte) 0xff)
            || (bytes[10] == 0 && bytes[11] == 0);
    }

    public record Target(URI uri, InetAddress address) {}
    public record Response(int status, byte[] body, String contentType) {}

    public static final class BodyTooLargeException extends IOException {}
    public static final class TimeoutException extends IOException {}

    private static final class PinnedSslSocketFactory extends SSLSocketFactory {
        private final SSLSocketFactory delegate;
        private final String host;

        private PinnedSslSocketFactory(SSLSocketFactory delegate, String host) {
            this.delegate = delegate;
            this.host = host;
        }

        @Override public String[] getDefaultCipherSuites() { return delegate.getDefaultCipherSuites(); }
        @Override public String[] getSupportedCipherSuites() { return delegate.getSupportedCipherSuites(); }

        @Override
        public Socket createSocket(Socket socket, String ignored, int port, boolean autoClose) throws IOException {
            return delegate.createSocket(socket, host, port, autoClose);
        }

        @Override
        public Socket createSocket(String ignored, int port) throws IOException {
            return delegate.createSocket(new Socket(InetAddress.getByName(ignored), port), host, port, true);
        }

        @Override
        public Socket createSocket(String ignored, int port, InetAddress local, int localPort) throws IOException {
            Socket socket = new Socket();
            socket.bind(new InetSocketAddress(local, localPort));
            socket.connect(new InetSocketAddress(InetAddress.getByName(ignored), port));
            return delegate.createSocket(socket, host, port, true);
        }

        @Override
        public Socket createSocket(InetAddress address, int port) throws IOException {
            return delegate.createSocket(new Socket(address, port), host, port, true);
        }

        @Override
        public Socket createSocket(InetAddress address, int port, InetAddress local, int localPort) throws IOException {
            Socket socket = new Socket();
            socket.bind(new InetSocketAddress(local, localPort));
            socket.connect(new InetSocketAddress(address, port));
            return delegate.createSocket(socket, host, port, true);
        }
    }
}
