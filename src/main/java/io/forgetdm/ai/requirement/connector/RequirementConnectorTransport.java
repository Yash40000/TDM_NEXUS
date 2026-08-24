package io.forgetdm.ai.requirement.connector;

import io.forgetdm.common.ApiException;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.ClassicHttpRequest;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.io.entity.StringEntity;
import org.apache.hc.core5.util.Timeout;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Narrow transport: redirects disabled, DNS pinned, JSON-only, bounded and credential-safe. */
public interface RequirementConnectorTransport {
    Response get(RequirementConnectorEndpointPolicy.ApprovedEndpoint base, URI uri,
                 Map<String, String> headers);
    Response postJson(RequirementConnectorEndpointPolicy.ApprovedEndpoint base, URI uri,
                      Map<String, String> headers, String body);

    record Response(int status, String body, Map<String, String> headers) {}

    @Component
    class PinnedHttpTransport implements RequirementConnectorTransport {
        private static final ThreadPoolExecutor EXCHANGES = new ThreadPoolExecutor(0, 16,
                30, TimeUnit.SECONDS, new SynchronousQueue<>(), runnable -> {
                    Thread thread = new Thread(runnable, "requirement-connector-http");
                    thread.setDaemon(true); return thread;
                }, new ThreadPoolExecutor.AbortPolicy());
        private final RequirementConnectorEndpointPolicy endpoints;
        private final RequirementConnectorProperties properties;

        public PinnedHttpTransport(RequirementConnectorEndpointPolicy endpoints,
                                   RequirementConnectorProperties properties) {
            this.endpoints = endpoints;
            this.properties = properties;
        }

        @Override
        public Response get(RequirementConnectorEndpointPolicy.ApprovedEndpoint base, URI uri,
                            Map<String, String> headers) {
            return exchange(base, new HttpGet(uri), headers, null);
        }

        @Override
        public Response postJson(RequirementConnectorEndpointPolicy.ApprovedEndpoint base, URI uri,
                                 Map<String, String> headers, String body) {
            HttpPost request = new HttpPost(uri);
            request.setEntity(new StringEntity(body == null ? "{}" : body,
                    ContentType.APPLICATION_JSON));
            return exchange(base, request, headers, body);
        }

        private Response exchange(RequirementConnectorEndpointPolicy.ApprovedEndpoint base,
                                  ClassicHttpRequest request, Map<String, String> headers,
                                  String requestBody) {
            Future<Response> future;
            try { future = EXCHANGES.submit(() -> exchangeNow(base, request, headers, requestBody)); }
            catch (RuntimeException exception) {
                throw new ApiException(HttpStatus.BAD_GATEWAY,
                        "Connector transport capacity is temporarily exhausted");
            }
            int absoluteSeconds = bounded(properties.getDnsTimeoutSeconds(), 1, 10)
                    + bounded(properties.getConnectTimeoutSeconds(), 1, 30)
                    + bounded(properties.getRequestTimeoutSeconds(), 1, 60) + 10;
            try { return future.get(absoluteSeconds, TimeUnit.SECONDS); }
            catch (TimeoutException exception) {
                future.cancel(true);
                throw new ApiException(HttpStatus.GATEWAY_TIMEOUT,
                        "Connector request exceeded its absolute wall-clock deadline");
            } catch (InterruptedException exception) {
                future.cancel(true); Thread.currentThread().interrupt();
                throw new ApiException(HttpStatus.BAD_GATEWAY, "Connector request was interrupted");
            } catch (ExecutionException exception) {
                if (exception.getCause() instanceof ApiException api) throw api;
                throw new ApiException(HttpStatus.BAD_GATEWAY,
                        "Connector request failed without exposing provider or credential details");
            }
        }

        private Response exchangeNow(RequirementConnectorEndpointPolicy.ApprovedEndpoint base,
                                     ClassicHttpRequest request, Map<String, String> headers,
                                     String requestBody) {
            if (requestBody != null && requestBody.getBytes(StandardCharsets.UTF_8).length > 256_000)
                throw ApiException.bad("Connector request body exceeds the 256 KB safety limit");
            URI requestUri;
            try { requestUri = request.getUri(); }
            catch (Exception exception) { throw ApiException.bad("Connector request URI is invalid"); }
            RequirementConnectorEndpointPolicy.ApprovedEndpoint pinned =
                    endpoints.approveRequest(base, requestUri);
            DnsResolver resolver = new DnsResolver() {
                @Override public InetAddress[] resolve(String host) throws UnknownHostException {
                    return pinned(host, pinned);
                }
                @Override public String resolveCanonicalHostname(String host) throws UnknownHostException {
                    pinned(host, pinned); return pinned.host();
                }
            };
            var manager = PoolingHttpClientConnectionManagerBuilder.create().setDnsResolver(resolver).build();
            RequestConfig requestConfig = RequestConfig.custom()
                    .setConnectionRequestTimeout(Timeout.ofSeconds(bounded(properties.getConnectTimeoutSeconds(), 1, 30)))
                    .setConnectTimeout(Timeout.ofSeconds(bounded(properties.getConnectTimeoutSeconds(), 1, 30)))
                    .setResponseTimeout(Timeout.ofSeconds(bounded(properties.getRequestTimeoutSeconds(), 1, 60)))
                    .setRedirectsEnabled(false).build();
            try (CloseableHttpClient client = HttpClients.custom().setConnectionManager(manager)
                    .setDefaultRequestConfig(requestConfig).disableRedirectHandling().build()) {
                request.setHeader("Accept", "application/json");
                request.setHeader("Accept-Encoding", "identity");
                safeHeaders(headers).forEach(request::setHeader);
                return client.execute(request, response -> {
                    int status = response.getCode();
                    if (status >= 300 && status < 400)
                        throw new ApiException(HttpStatus.BAD_GATEWAY,
                                "Connector redirect was blocked by endpoint policy");
                    if (status < 200 || status >= 300)
                        throw new ApiException(HttpStatus.BAD_GATEWAY,
                                "Connector provider returned HTTP " + status);
                    String encoding = header(response.getFirstHeader("Content-Encoding"));
                    if (encoding != null && !"identity".equalsIgnoreCase(encoding))
                        throw new ApiException(HttpStatus.BAD_GATEWAY,
                                "Compressed connector responses are disabled by the bounded transport");
                    String contentType = header(response.getFirstHeader("Content-Type"));
                    if (contentType != null && !contentType.toLowerCase(Locale.ROOT).contains("json"))
                        throw new ApiException(HttpStatus.BAD_GATEWAY,
                                "Connector provider did not return JSON");
                    byte[] bytes = bounded(response.getEntity(), maxResponseBytes());
                    Map<String, String> responseHeaders = new LinkedHashMap<>();
                    if (response.getFirstHeader("X-Total-Count") != null)
                        responseHeaders.put("x-total-count", header(response.getFirstHeader("X-Total-Count")));
                    return new Response(status, new String(bytes, StandardCharsets.UTF_8), Map.copyOf(responseHeaders));
                });
            } catch (ApiException exception) {
                throw exception;
            } catch (Exception exception) {
                throw new ApiException(HttpStatus.BAD_GATEWAY,
                        "Connector request failed without exposing provider or credential details");
            }
        }

        private InetAddress[] pinned(String host,
                                     RequirementConnectorEndpointPolicy.ApprovedEndpoint approved)
                throws UnknownHostException {
            if (!approved.host().equalsIgnoreCase(host))
                throw new UnknownHostException("Unapproved connector host");
            return approved.pinnedAddresses();
        }

        private Map<String, String> safeHeaders(Map<String, String> supplied) {
            if (supplied == null || supplied.isEmpty()) return Map.of();
            Map<String, String> result = new LinkedHashMap<>();
            for (var entry : supplied.entrySet()) {
                String name = entry.getKey();
                if (!"Authorization".equalsIgnoreCase(name) && !"User-Agent".equalsIgnoreCase(name))
                    throw ApiException.bad("Connector adapters may set only controlled authentication headers");
                if (entry.getValue() == null || entry.getValue().contains("\r") || entry.getValue().contains("\n"))
                    throw ApiException.bad("Connector header value is invalid");
                result.put(name, entry.getValue());
            }
            return Map.copyOf(result);
        }

        private int maxResponseBytes() { return bounded(properties.getMaxResponseBytes(), 1_024, 10_000_000); }

        private static byte[] bounded(HttpEntity entity, int maxBytes) throws IOException {
            if (entity == null) return new byte[0];
            if (entity.getContentLength() > maxBytes)
                throw new ApiException(HttpStatus.BAD_GATEWAY, "Connector response exceeds the configured byte limit");
            try (InputStream input = entity.getContent(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192]; int total = 0, read;
                while ((read = input.read(buffer)) >= 0) {
                    total += read;
                    if (total > maxBytes)
                        throw new ApiException(HttpStatus.BAD_GATEWAY,
                                "Connector response exceeds the configured byte limit");
                    output.write(buffer, 0, read);
                }
                return output.toByteArray();
            }
        }

        private static String header(org.apache.hc.core5.http.Header header) {
            return header == null ? null : header.getValue();
        }
        private static int bounded(int value, int min, int max) { return Math.max(min, Math.min(max, value)); }
    }
}
