package dev.joao.skeptic.app.api.jobs;

import dev.joao.skeptic.app.security.SessionTokenFilter;
import java.io.UnsupportedEncodingException;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Calls the API as a local client would (loopback Host, session token on writes) and checks every response
 * against the OpenAPI contract before the test looks at it.
 */
public final class Api {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final MockMvcTester mvc;
    private final OpenApiContract contract = OpenApiContract.get();

    public Api(MockMvcTester mvc) {
        this.mvc = mvc;
    }

    /** A response, already validated against the contract operation {@code method template}. */
    public record Response(int status, @Nullable String contentType, String body) {
        public JsonNode json() {
            return JSON.readTree(body);
        }
    }

    public Response get(String template, String uri) {
        return checked(
                "GET",
                template,
                mvc.get().uri(uri).header("Host", "127.0.0.1:7779").exchange());
    }

    public Response post(String template, String uri, @Nullable String body) {
        var request = mvc.post()
                .uri(uri)
                .header("Host", "127.0.0.1:7779")
                .header(SessionTokenFilter.HEADER, SessionTokenFilter.getSessionToken());
        if (body != null) {
            request = request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return checked("POST", template, request.exchange());
    }

    public Response put(String template, String uri, @Nullable String body) {
        return write(HttpMethod.PUT, template, uri, body);
    }

    public Response patch(String template, String uri, @Nullable String body) {
        return write(HttpMethod.PATCH, template, uri, body);
    }

    /**
     * The status of a write without the session token, as a page on another origin would send it. The body is not
     * checked: {@code SessionTokenFilter} answers 403 with no problem body (an APP-2 follow-up).
     */
    public int withoutSession(HttpMethod method, String uri, @Nullable String body) {
        var request = mvc.method(method).uri(uri).header("Host", "127.0.0.1:7779");
        if (body != null) {
            request = request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return request.exchange().getResponse().getStatus();
    }

    private Response write(HttpMethod method, String template, String uri, @Nullable String body) {
        var request = mvc.method(method)
                .uri(uri)
                .header("Host", "127.0.0.1:7779")
                .header(SessionTokenFilter.HEADER, SessionTokenFilter.getSessionToken());
        if (body != null) {
            request = request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return checked(method.name(), template, request.exchange());
    }

    private Response checked(String method, String template, MvcTestResult result) {
        MockHttpServletResponse response = result.getResponse();
        String body;
        try {
            body = response.getContentAsString();
        } catch (UnsupportedEncodingException e) {
            throw new AssertionError(e);
        }
        contract.assertValid(method, template, response.getStatus(), response.getContentType(), body);
        return new Response(response.getStatus(), response.getContentType(), body);
    }
}
