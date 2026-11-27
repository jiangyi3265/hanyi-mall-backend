package com.ruoyi.auction.service;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;

/** Server-only Orders v2 client. No automatic mutation retry, redirects, or provider payload logging. */
@Service
public class PayPalRestClient
{
    private static final Set<String> SAFE_ISSUES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "INSTRUMENT_DECLINED", "PAYER_ACTION_REQUIRED", "ORDER_ALREADY_CAPTURED", "ORDER_NOT_APPROVED",
            "DUPLICATE_INVOICE_ID", "RESOURCE_NOT_FOUND", "REFUND_NOT_ALLOWED", "REFUND_AMOUNT_EXCEEDED",
            "REFUND_FAILED_INSUFFICIENT_FUNDS", "CURRENCY_MISMATCH", "PERMISSION_DENIED",
            "NOT_AUTHORIZED", "INVALID_RESOURCE_ID", "UNPROCESSABLE_ENTITY", "INVALID_REQUEST")));
    private final PayPalConfiguration configuration;
    private final Transport transport;
    private final Clock clock;
    private String accessToken;
    private Instant tokenExpires = Instant.EPOCH;
    private String tokenContext;

    @Autowired
    public PayPalRestClient(PayPalConfiguration configuration)
    {
        this(configuration, new HttpTransport(), Clock.systemUTC());
    }

    PayPalRestClient(PayPalConfiguration configuration, Transport transport, Clock clock)
    {
        this.configuration = configuration;
        this.transport = transport;
        this.clock = clock;
    }

    public JSONObject createOrder(JSONObject payload, String requestId)
    {
        return request("POST", "/v2/checkout/orders", payload, requestId);
    }

    public JSONObject captureOrder(String orderId, String requestId)
    {
        return request("POST", "/v2/checkout/orders/" + id(orderId) + "/capture", new JSONObject(), requestId);
    }

    public JSONObject getOrder(String orderId)
    {
        return request("GET", "/v2/checkout/orders/" + id(orderId), null, null);
    }

    public JSONObject getCapture(String captureId)
    {
        return request("GET", "/v2/payments/captures/" + id(captureId), null, null);
    }

    public JSONObject refundCapture(String captureId, JSONObject payload, String requestId)
    {
        return request("POST", "/v2/payments/captures/" + id(captureId) + "/refund",
                payload == null ? new JSONObject() : payload, requestId);
    }

    public JSONObject getRefund(String refundId)
    {
        return request("GET", "/v2/payments/refunds/" + id(refundId), null, null);
    }

    public boolean verifyWebhook(String rawBody, Map<String, String> headers)
    {
        if (rawBody == null || rawBody.length() > 1024 * 1024 || headers == null) return false;
        JSONObject event;
        String transmissionId = header(headers, "paypal-transmission-id");
        String time = header(headers, "paypal-transmission-time");
        String signature = header(headers, "paypal-transmission-sig");
        String certificate = header(headers, "paypal-cert-url");
        String algorithm = header(headers, "paypal-auth-algo");
        if (!transmissionId.matches("[A-Za-z0-9-]{1,100}") || !"SHA256withRSA".equals(algorithm)
                || !signature.matches("[A-Za-z0-9+/=]{16,4096}") || !certificateAllowed(certificate)) return false;
        try
        {
            Instant.parse(time);
            event = JSON.parseObject(rawBody);
            if (event == null || event.getString("id") == null || event.getString("event_type") == null) return false;
        }
        catch (RuntimeException ignored) { return false; }
        JSONObject payload = new JSONObject();
        payload.put("transmission_id", transmissionId);
        payload.put("transmission_time", time);
        payload.put("cert_url", certificate);
        payload.put("auth_algo", algorithm);
        payload.put("transmission_sig", signature);
        payload.put("webhook_id", configuration.webhookId());
        payload.put("webhook_event", event);
        JSONObject result = request("POST", "/v1/notifications/verify-webhook-signature", payload, null);
        return "SUCCESS".equals(result.getString("verification_status"));
    }

    private JSONObject request(String method, String path, JSONObject payload, String requestId)
    {
        if (!configuration.credentialsReady()) throw new PayPalException(0, "", "CONFIGURATION_UNAVAILABLE");
        if ("POST".equals(method) && !path.equals("/v1/notifications/verify-webhook-signature")
                && (requestId == null || !requestId.matches("[A-Za-z0-9_-]{1,108}")))
            throw new IllegalArgumentException("PayPal 请求缺少有效的幂等标识");
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Authorization", "Bearer " + token());
        headers.put("Content-Type", "application/json");
        headers.put("Accept", "application/json");
        headers.put("Prefer", "return=representation");
        if (requestId != null) headers.put("PayPal-Request-Id", requestId);
        try
        {
            Response response = transport.exchange(method, configuration.apiBase() + path, headers,
                    payload == null ? null : payload.toJSONString());
            // A caller may retry explicitly with the same persisted idempotency key after reconciliation.
            if (response.status == 401) clearToken();
            return decode(response);
        }
        catch (PayPalException error) { throw error; }
        catch (Exception ignored) { throw new PayPalException(0, "", "TRANSPORT_ERROR"); }
    }

    private synchronized String token()
    {
        String context = configuration.apiBase() + "\n" + configuration.clientId() + "\n" + configuration.clientSecret();
        if (context.equals(tokenContext) && accessToken != null && clock.instant().isBefore(tokenExpires)) return accessToken;
        Map<String, String> headers = new LinkedHashMap<>();
        String credentials = configuration.clientId() + ":" + configuration.clientSecret();
        headers.put("Authorization", "Basic " + Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8)));
        headers.put("Content-Type", "application/x-www-form-urlencoded");
        headers.put("Accept", "application/json");
        try
        {
            JSONObject response = decode(transport.exchange("POST", configuration.apiBase() + "/v1/oauth2/token",
                    headers, "grant_type=client_credentials"));
            String token = response.getString("access_token");
            Long expires = response.getLong("expires_in");
            if (token == null || !token.matches("[\\x21-\\x7E]{8,16384}") || expires == null || expires < 1)
                throw new PayPalException(0, "", "INVALID_RESPONSE");
            accessToken = token;
            tokenContext = context;
            tokenExpires = clock.instant().plusSeconds(Math.max(0, Math.min(expires, 86400) - 60));
            return token;
        }
        catch (PayPalException error) { throw error; }
        catch (Exception ignored) { throw new PayPalException(0, "", "TRANSPORT_ERROR"); }
    }

    private synchronized void clearToken()
    {
        accessToken = null;
        tokenExpires = Instant.EPOCH;
        tokenContext = null;
    }

    private JSONObject decode(Response response)
    {
        JSONObject object = null;
        try { object = JSON.parseObject(response.body); }
        catch (RuntimeException ignored) { }
        if (response.status < 200 || response.status >= 300)
        {
            String issue = object == null ? "" : object.getString("name");
            if (object != null)
            {
                JSONArray details = object.getJSONArray("details");
                if (details != null && !details.isEmpty() && details.get(0) instanceof JSONObject)
                    issue = details.getJSONObject(0).getString("issue");
            }
            String debug = response.debugId;
            if (debug == null && object != null) debug = object.getString("debug_id");
            throw new PayPalException(response.status, debug, SAFE_ISSUES.contains(issue) ? issue : "PROVIDER_ERROR");
        }
        if (object == null) throw new PayPalException(response.status, response.debugId, "INVALID_RESPONSE");
        return object;
    }

    private boolean certificateAllowed(String certificate)
    {
        try
        {
            URI uri = new URI(certificate);
            String host = uri.getHost();
            boolean sandbox = "sandbox".equals(configuration.environment());
            return "https".equals(uri.getScheme()) && uri.getUserInfo() == null && uri.getFragment() == null
                    && uri.getQuery() == null && (uri.getPort() == -1 || uri.getPort() == 443)
                    && (sandbox ? "api.sandbox.paypal.com".equals(host) || "api-m.sandbox.paypal.com".equals(host)
                                : "api.paypal.com".equals(host) || "api-m.paypal.com".equals(host))
                    && uri.getPath().matches("/v1/notifications/certs/[A-Za-z0-9-]+");
        }
        catch (Exception ignored) { return false; }
    }

    private static String id(String value)
    {
        if (value == null || !value.matches("[A-Za-z0-9]{1,64}")) throw new IllegalArgumentException("PayPal 交易编号无效");
        return value;
    }

    private static String header(Map<String, String> headers, String name)
    {
        for (Map.Entry<String, String> entry : headers.entrySet())
            if (name.equalsIgnoreCase(entry.getKey())) return entry.getValue() == null ? "" : entry.getValue().trim();
        return "";
    }

    public static final class PayPalException extends RuntimeException
    {
        private final int statusCode;
        private final String debugId;
        private final String issue;

        PayPalException(int statusCode, String debugId, String issue)
        {
            super("海外支付处理未完成，请稍后查询订单状态");
            this.statusCode = statusCode;
            this.debugId = debugId != null && debugId.matches("[A-Fa-f0-9]{8,64}") ? debugId : "";
            this.issue = issue;
        }

        public int getStatusCode() { return statusCode; }
        public String getDebugId() { return debugId; }
        public String getIssue() { return issue; }
    }

    interface Transport
    {
        Response exchange(String method, String url, Map<String, String> headers, String body) throws Exception;
    }

    static final class Response
    {
        final int status;
        final String body;
        final String debugId;
        Response(int status, String body, String debugId)
        {
            this.status = status;
            this.body = body;
            this.debugId = debugId;
        }
    }

    private static final class HttpTransport implements Transport
    {
        public Response exchange(String method, String url, Map<String, String> headers, String body) throws Exception
        {
            HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
            try
            {
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(10000);
                connection.setReadTimeout(20000);
                connection.setUseCaches(false);
                connection.setRequestMethod(method);
                for (Map.Entry<String, String> header : headers.entrySet())
                    connection.setRequestProperty(header.getKey(), header.getValue());
                if (body != null)
                {
                    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                    connection.setDoOutput(true);
                    connection.setFixedLengthStreamingMode(bytes.length);
                    try (OutputStream output = connection.getOutputStream()) { output.write(bytes); }
                }
                int status = connection.getResponseCode();
                InputStream input = status >= 200 && status < 300 ? connection.getInputStream() : connection.getErrorStream();
                String content = "";
                if (input != null)
                {
                    try (InputStream stream = input; ByteArrayOutputStream output = new ByteArrayOutputStream())
                    {
                        byte[] buffer = new byte[8192];
                        int count;
                        while ((count = stream.read(buffer)) != -1)
                        {
                            if (output.size() + count > 2 * 1024 * 1024) throw new IllegalStateException("Response too large");
                            output.write(buffer, 0, count);
                        }
                        content = new String(output.toByteArray(), StandardCharsets.UTF_8);
                    }
                }
                return new Response(status, content, connection.getHeaderField("PayPal-Debug-Id"));
            }
            finally { connection.disconnect(); }
        }
    }
}
