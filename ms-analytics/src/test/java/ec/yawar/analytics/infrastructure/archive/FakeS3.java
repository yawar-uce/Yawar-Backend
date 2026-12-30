package ec.yawar.analytics.infrastructure.archive;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A simulated S3 inside the test: an HTTP server on this machine that keeps objects in memory and answers PUT, GET and
 * HEAD of {@code /bucket/key} as S3 does, including its errors in XML. No network, no account and no real key.
 *
 * <p>It does not check signatures; it records the {@code Authorization} header so that a test can see the request was
 * signed, and with which made-up key.
 */
final class FakeS3 implements AutoCloseable {

    final Map<String, byte[]> objects = new ConcurrentHashMap<>();
    final List<String> requests = new CopyOnWriteArrayList<>();
    final List<String> authorizations = new CopyOnWriteArrayList<>();
    /** When it is not 0, every request is answered with this status. */
    volatile int failWith;

    private final HttpServer server;

    FakeS3() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", this::handle);
        server.start();
    }

    String endpoint() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @Override
    public void close() {
        server.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            String method = exchange.getRequestMethod();
            String path = exchange.getRequestURI().getPath();
            byte[] body = exchange.getRequestBody().readAllBytes();
            requests.add(method + " " + path);
            authorizations.add(String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")));
            if (failWith != 0) {
                answer(exchange, failWith, error(failWith == 403 ? "AccessDenied" : "InternalError"));
                return;
            }
            byte[] object = objects.get(path);
            switch (method) {
                case "PUT" -> {
                    objects.put(path, sent(exchange, body));
                    exchange.getResponseHeaders().add("ETag", "\"simulated\"");
                    answer(exchange, 200, new byte[0]);
                }
                case "GET" -> {
                    if (object == null) {
                        answer(exchange, 404, error("NoSuchKey"));
                    } else {
                        answer(exchange, 200, object);
                    }
                }
                case "HEAD" -> {
                    if (object != null) {
                        exchange.getResponseHeaders().add("Content-Length", String.valueOf(object.length));
                    }
                    exchange.sendResponseHeaders(object == null ? 404 : 200, -1);
                }
                default -> answer(exchange, 405, error("MethodNotAllowed"));
            }
        }
    }

    /**
     * The bytes of the object. S3 clients may send the body in signed pieces ({@code aws-chunked}): each piece is a
     * line with its size in hexadecimal, the bytes and a line break; a piece of size 0 ends it.
     */
    private static byte[] sent(HttpExchange exchange, byte[] body) {
        String kind = exchange.getRequestHeaders().getFirst("x-amz-content-sha256");
        if (kind == null || !kind.startsWith("STREAMING-")) {
            return body;
        }
        ByteArrayOutputStream object = new ByteArrayOutputStream();
        int at = 0;
        while (at < body.length) {
            int lineEnd = at;
            while (body[lineEnd] != '\r') {
                lineEnd++;
            }
            String line = new String(body, at, lineEnd - at, StandardCharsets.US_ASCII);
            int size = Integer.parseInt(line.split(";")[0].strip(), 16);
            if (size == 0) {
                break;
            }
            object.write(body, lineEnd + 2, size);
            at = lineEnd + 2 + size + 2;
        }
        return object.toByteArray();
    }

    private static byte[] error(String code) {
        return ("<?xml version=\"1.0\" encoding=\"UTF-8\"?><Error><Code>" + code + "</Code><Message>simulated</Message>"
                + "<RequestId>simulated</RequestId></Error>").getBytes(StandardCharsets.UTF_8);
    }

    private static void answer(HttpExchange exchange, int status, byte[] body) throws IOException {
        // The answer to a HEAD never has a body, as in S3: the status says it all.
        boolean withBody = body.length > 0 && !exchange.getRequestMethod().equals("HEAD");
        if (withBody && status != 200) {
            exchange.getResponseHeaders().add("Content-Type", "application/xml");
        }
        exchange.sendResponseHeaders(status, withBody ? body.length : -1);
        if (withBody) {
            exchange.getResponseBody().write(body);
        }
    }
}
