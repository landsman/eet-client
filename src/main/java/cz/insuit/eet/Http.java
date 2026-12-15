package cz.insuit.eet;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import org.jspecify.annotations.Nullable;

/**
 * HTTP/1.1 through HttpURLConnection, the client every JDK from 8 on has. An idle connection is kept for its
 * keep-alive and a new one resolves the name again, which production's two data centres behind DNS rely on.
 */
final class Http {

    // One instance: the JDK keeps an idle HTTPS connection for reuse only under the same factory.
    private static final SSLSocketFactory TLS = defaultTls();
    // The JDK checks the name against the certificate first and asks a verifier only when that failed.
    private static final HostnameVerifier NO_EXCEPTIONS = (host, session) -> false;

    // Far above any real EET or CA answer (a few kB); a broken service or a proxy must not run the JVM out of memory.
    static final int MAX_ANSWER_BYTES = 1_000_000;

    private Http() {}

    /** A connection that gives up connecting, and then waiting on each read, after {@code timeout}. */
    static HttpURLConnection open(URI uri, String method, Duration timeout) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) uri.toURL().openConnection();
        if (connection instanceof HttpsURLConnection) {
            // Not HttpsURLConnection's JVM-wide defaults, which a host app may have set to trust anything for some
            // other integration. HttpClient ignored them too.
            HttpsURLConnection https = (HttpsURLConnection) connection;
            https.setSSLSocketFactory(TLS);
            https.setHostnameVerifier(NO_EXCEPTIONS);
        }
        connection.setRequestMethod(method);
        // A redirect is an unexpected answer, not somewhere to send a signed request or a token.
        connection.setInstanceFollowRedirects(false);
        int millis = (int) Math.min(timeout.toMillis(), Integer.MAX_VALUE);
        connection.setConnectTimeout(millis);
        connection.setReadTimeout(millis);
        return connection;
    }

    /** As {@link #send}, then {@link #read}. */
    static byte[] exchange(HttpURLConnection connection, byte @Nullable [] body) throws IOException {
        send(connection, body);
        return read(connection);
    }

    /** Sends {@code body}, or none when null, and returns the status once it and the headers are in, not the body. */
    static int send(HttpURLConnection connection, byte @Nullable [] body) throws IOException {
        if (body != null) {
            connection.setDoOutput(true);
            // Streamed, not buffered, which also stops the JDK from sending a POST twice on a stale connection.
            connection.setFixedLengthStreamingMode(body.length);
            try (OutputStream out = connection.getOutputStream()) {
                out.write(body);
            }
        }
        return connection.getResponseCode();
    }

    /**
     * Reads the answer whatever its status: an error's body is evidence too. Read to the end, so the connection can
     * serve the next request. An answer past {@link #MAX_ANSWER_BYTES} bytes fails the read, so it cannot fill the heap.
     */
    static byte[] read(HttpURLConnection connection) throws IOException {
        InputStream in = connection.getResponseCode() < 400 ? connection.getInputStream() : connection.getErrorStream();
        if (in == null) return new byte[0];
        try (InputStream stream = in) {
            // A declared length over the cap is refused before a byte is read.
            if (connection.getContentLengthLong() > MAX_ANSWER_BYTES) throw tooBig(connection);
            ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
            byte[] buffer = new byte[8192];
            for (int n; (n = stream.read(buffer)) != -1; ) {
                if (out.size() + n > MAX_ANSWER_BYTES) throw tooBig(connection);
                out.write(buffer, 0, n);
            }
            return out.toByteArray();
        }
    }

    // Closes the socket, so the JDK does not try to drain the rest of an answer nobody will read.
    private static IOException tooBig(HttpURLConnection connection) {
        connection.disconnect();
        return new IOException("the answer is over " + MAX_ANSWER_BYTES / 1_000_000 + " MB");
    }

    private static SSLSocketFactory defaultTls() {
        try {
            return SSLContext.getDefault().getSocketFactory();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("this JVM has no default TLS context", e);
        }
    }
}
