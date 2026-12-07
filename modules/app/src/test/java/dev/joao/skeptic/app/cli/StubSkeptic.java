package dev.joao.skeptic.app.cli;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.json.JsonMapper;

/**
 * A scripted stand-in for the app's HTTP API, as {@code contracts/openapi.yaml} describes it, on a random loopback
 * port. It records every request and, like the real {@code SessionTokenFilter}, answers 403 to any POST other than
 * {@code /api/session} without the token it issued. Event streams are scripted per job as a queue of connections,
 * each a list of raw SSE frames: a connection that runs out of frames without {@code end} closes early.
 */
final class StubSkeptic implements AutoCloseable {

    static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Pattern JOB = Pattern.compile("^/api/jobs/([^/]+)(/cancel|/events)?$");
    private static final Pattern PR = Pattern.compile("^/api/prs/([0-9]+)$");

    /** One request as the stub saw it. */
    record Request(
            String method,
            String uri,
            Optional<String> session,
            Optional<String> lastEventId,
            Optional<String> host,
            String body) {}

    /** A scripted answer. */
    record Answer(int status, String contentType, String body, Map<String, String> headers) {
        static Answer json(int status, String body) {
            return new Answer(status, "application/json", body, Map.of());
        }

        static Answer problem(int status, String detail) {
            return problem(status, detail, null);
        }

        /** A problem detail with the contract's stable {@code code}, when not null. */
        static Answer problem(int status, String detail, @Nullable String code) {
            Map<String, Object> problem = new LinkedHashMap<>();
            if (code != null) {
                problem.put("code", code);
            }
            problem.put("type", "about:blank");
            problem.put("title", status == 400 ? "Bad Request" : "Error");
            problem.put("status", status);
            problem.put("detail", detail);
            return new Answer(status, "application/problem+json", JSON.writeValueAsString(problem), Map.of());
        }
    }

    final String token = "stub-session-token-" + "x".repeat(40);

    private final HttpServer server;
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private final Map<String, Answer> enqueue = new ConcurrentHashMap<>();
    private final Map<String, Deque<List<String>>> streams = new ConcurrentHashMap<>();
    private final Map<String, String> jobs = new ConcurrentHashMap<>();
    private final Map<Integer, String> prs = new ConcurrentHashMap<>();
    private final Map<String, Answer> cancels = new ConcurrentHashMap<>();
    private final Map<String, String> redirects = new ConcurrentHashMap<>();
    private final Map<String, Deque<Answer>> refusedStreams = new ConcurrentHashMap<>();
    private volatile Answer preflight = Answer.problem(404, "Not found");
    private volatile Answer session;
    private volatile Answer meta = Answer.json(200, """
            {"name":"skeptic","version":"1.2.3","features":{"review":true,"overlay":false}}""");
    private volatile String jobList = "[]";

    StubSkeptic() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", this::handle);
        server.start();
        session = Answer.json(200, "{\"token\":\"" + token + "\",\"expiresAt\":\"2026-12-08T00:00:00Z\"}");
        enqueue.put("REVIEW", Answer.problem(400, "No handler for REVIEW jobs yet", "NO_HANDLER"));
    }

    int port() {
        return server.getAddress().getPort();
    }

    List<Request> requests() {
        return List.copyOf(requests);
    }

    List<Request> requests(String method, String uriPrefix) {
        return requests.stream()
                .filter(r -> r.method().equals(method) && r.uri().startsWith(uriPrefix))
                .toList();
    }

    StubSkeptic session(Answer answer) {
        session = answer;
        return this;
    }

    StubSkeptic meta(Answer answer) {
        meta = answer;
        return this;
    }

    /** The answer to {@code POST /api/jobs} for this job type. */
    StubSkeptic onEnqueue(String type, Answer answer) {
        enqueue.put(type, answer);
        return this;
    }

    /** {@code GET /api/jobs/{id}}, and the job a stream ends with when it has no scripted connection left. */
    StubSkeptic job(String id, String json) {
        jobs.put(id, json);
        return this;
    }

    /** The next connection to {@code /api/jobs/{id}/events} gets these frames, then the stream closes. */
    StubSkeptic stream(String id, String... frames) {
        streams.computeIfAbsent(id, k -> new ArrayDeque<>()).add(List.of(frames));
        return this;
    }

    /** The next connection to {@code /api/jobs/{id}/events} gets this answer in place of a stream. */
    StubSkeptic refuseStream(String id, Answer answer) {
        refusedStreams.computeIfAbsent(id, k -> new ArrayDeque<>()).add(answer);
        return this;
    }

    /** The answer to {@code POST /api/preflight}: 404 by default, as on an app that doesn't serve it. */
    StubSkeptic preflight(Answer answer) {
        preflight = answer;
        return this;
    }

    StubSkeptic pr(int n, String json) {
        prs.put(n, json);
        return this;
    }

    StubSkeptic jobList(String json) {
        jobList = json;
        return this;
    }

    StubSkeptic onCancel(String id, Answer answer) {
        cancels.put(id, answer);
        return this;
    }

    StubSkeptic redirect(String path, String location) {
        redirects.put(path, location);
        return this;
    }

    // ------------------------------------------------------------------ builders for contract JSON

    static String job(String id, String type, int pr, String status) {
        return job(id, type, pr, status, null);
    }

    static String job(String id, String type, int pr, String status, @Nullable String error) {
        Map<String, Object> job = new LinkedHashMap<>();
        job.put("id", id);
        job.put("type", type);
        job.put("pr", pr);
        job.put("status", status);
        job.put("priority", "user");
        job.put("attempt", 1);
        job.put("createdAt", "2026-12-07T10:00:00Z");
        if (error != null) {
            job.put("error", error);
        }
        return JSON.writeValueAsString(job);
    }

    static String event(String job, long sequence, String type, String summary) {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("job", job);
        event.put("sequence", sequence);
        event.put("at", "2026-12-07T10:00:0" + (sequence % 10) + "Z");
        event.put("type", type);
        event.put("summary", summary);
        return JSON.writeValueAsString(event);
    }

    /** A {@code job-event} frame as Spring's {@code SseEmitter} writes it. */
    static String eventFrame(String job, long sequence, String type, String summary) {
        return "id:" + sequence + "\nevent:job-event\ndata:" + event(job, sequence, type, summary) + "\n\n";
    }

    static String statusFrame(String jobJson) {
        return "event:job\ndata:" + jobJson + "\n\n";
    }

    static String endFrame(String jobJson) {
        return "event:end\ndata:" + jobJson + "\n\n";
    }

    static String pr(int n, String head, @Nullable String reviewFilePath) {
        Map<String, Object> pr = new LinkedHashMap<>();
        pr.put("number", n);
        pr.put("title", "PR " + n);
        pr.put("author", "someone");
        pr.put("url", "https://github.com/example/repo/pull/" + n);
        pr.put("state", "OPEN");
        pr.put("reviewState", "none");
        pr.put("head", head);
        pr.put("baseRef", "master");
        pr.put("heads", List.of());
        pr.put("stackParents", List.of());
        pr.put("linearIds", List.of());
        if (reviewFilePath != null) {
            pr.put("reviewFilePath", reviewFilePath);
        }
        return JSON.writeValueAsString(pr);
    }

    // ------------------------------------------------------------------ serving

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            String method = exchange.getRequestMethod();
            String uri = exchange.getRequestURI().getRawPath()
                    + (exchange.getRequestURI().getRawQuery() == null
                            ? ""
                            : "?" + exchange.getRequestURI().getRawQuery());
            String path = exchange.getRequestURI().getRawPath();
            String body = new String(exchange.getRequestBody().readAllBytes(), UTF_8);
            requests.add(new Request(
                    method,
                    uri,
                    Optional.ofNullable(exchange.getRequestHeaders().getFirst("X-Skeptic-Session")),
                    Optional.ofNullable(exchange.getRequestHeaders().getFirst("Last-Event-ID")),
                    Optional.ofNullable(exchange.getRequestHeaders().getFirst("Host")),
                    body));

            String location = redirects.get(path);
            if (location != null) {
                exchange.getResponseHeaders().add("Location", location);
                exchange.sendResponseHeaders(302, -1);
                return;
            }
            if (method.equals("POST") && !path.equals("/api/session")) {
                String sent = exchange.getRequestHeaders().getFirst("X-Skeptic-Session");
                if (!token.equals(sent)) {
                    exchange.sendResponseHeaders(403, -1);
                    return;
                }
            }
            send(exchange, route(exchange, method, path, body));
        }
    }

    private @Nullable Answer route(HttpExchange exchange, String method, String path, String body) throws IOException {
        if (path.equals("/api/session") && method.equals("POST")) {
            return session;
        }
        if (path.equals("/api/meta") && method.equals("GET")) {
            return meta;
        }
        if (path.equals("/api/preflight") && method.equals("POST")) {
            return preflight;
        }
        if (path.equals("/api/jobs")) {
            if (method.equals("GET")) {
                return Answer.json(200, jobList);
            }
            String type = JSON.readTree(body).path("type").asString("");
            Answer answer = enqueue.get(type);
            return answer != null ? answer : Answer.problem(400, "No handler for " + type + " jobs yet", "NO_HANDLER");
        }
        Matcher job = JOB.matcher(path);
        if (job.matches()) {
            String id = job.group(1);
            String action = job.group(2);
            if (action == null && method.equals("GET")) {
                String json = jobs.get(id);
                return json != null ? Answer.json(200, json) : Answer.problem(404, "No job " + id);
            }
            if ("/cancel".equals(action) && method.equals("POST")) {
                Answer answer = cancels.get(id);
                return answer != null ? answer : Answer.problem(404, "No job " + id);
            }
            if ("/events".equals(action) && method.equals("GET")) {
                stream(exchange, id);
                return null;
            }
        }
        Matcher pr = PR.matcher(path);
        if (pr.matches() && method.equals("GET")) {
            String json = prs.get(Integer.parseInt(pr.group(1)));
            return json != null ? Answer.json(200, json) : Answer.problem(404, "No PR " + pr.group(1));
        }
        return Answer.problem(404, "Not found");
    }

    private void stream(HttpExchange exchange, String id) throws IOException {
        Deque<Answer> refusals = refusedStreams.get(id);
        @Nullable Answer refusal;
        synchronized (this) {
            refusal = refusals == null ? null : refusals.poll();
        }
        if (refusal != null) {
            send(exchange, refusal);
            return;
        }
        Deque<List<String>> connections = streams.get(id);
        @Nullable List<String> frames;
        synchronized (this) {
            frames = connections == null ? null : connections.poll();
        }
        if (frames == null) {
            String json = jobs.get(id);
            if (json == null) {
                send(exchange, Answer.problem(404, "No job " + id));
                return;
            }
            frames = List.of(statusFrame(json), endFrame(json));
        }
        exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
        exchange.sendResponseHeaders(200, 0);
        OutputStream out = exchange.getResponseBody();
        for (String frame : frames) {
            out.write(frame.getBytes(UTF_8));
            out.flush();
        }
    }

    private static void send(HttpExchange exchange, @Nullable Answer answer) throws IOException {
        if (answer == null) {
            return;
        }
        byte[] bytes = answer.body().getBytes(UTF_8);
        exchange.getResponseHeaders().add("Content-Type", answer.contentType());
        answer.headers().forEach((k, v) -> exchange.getResponseHeaders().add(k, v));
        exchange.sendResponseHeaders(answer.status(), bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            exchange.getResponseBody().write(bytes);
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
