package com.ruoyi.auction.service;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;

/** Offline protocol/configuration regression checks; no real PayPal requests or payments. */
public final class PayPalClientChecks
{
    private static final Instant NOW = Instant.parse("2026-10-03T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private static void check(boolean condition, String message)
    {
        if (!condition) throw new AssertionError(message);
    }

    private static Map<String, String> settings()
    {
        Map<String, String> values = new LinkedHashMap<>();
        values.put("PAYPAL_CLIENT_ID", "offline-client-id");
        values.put("PAYPAL_CLIENT_SECRET", "offline-client-secret");
        values.put("PAYPAL_WEBHOOK_ID", "WH-OFFLINE-123");
        values.put("PAYPAL_MERCHANT_ID", "OFFLINEMERCH1");
        return values;
    }

    private static PayPalConfiguration config(Map<String, String> settings)
    {
        return new PayPalConfiguration(settings::get, CLOCK);
    }

    private static void reject(Runnable action)
    {
        try { action.run(); throw new AssertionError("Unsafe input was accepted"); }
        catch (IllegalArgumentException expected) { }
        catch (IllegalStateException expected) { }
        catch (PayPalRestClient.PayPalException expected) { }
    }

    private static final class FakeTransport implements PayPalRestClient.Transport
    {
        final List<String> paths = new ArrayList<>();
        final List<Map<String, String>> headers = new ArrayList<>();
        final List<String> bodies = new ArrayList<>();
        int status = 200;
        String response = "{\"id\":\"ORDER123\",\"status\":\"COMPLETED\"}";
        boolean fail;

        public PayPalRestClient.Response exchange(String method, String url, Map<String, String> headers, String body) throws Exception
        {
            paths.add(method + " " + url);
            this.headers.add(new LinkedHashMap<>(headers));
            bodies.add(body);
            if (url.endsWith("/v1/oauth2/token"))
                return new PayPalRestClient.Response(200, "{\"access_token\":\"offline-access-token\",\"expires_in\":3600}", null);
            if (fail) throw new IOException("MUST_NOT_LEAK credentials or transport details");
            return new PayPalRestClient.Response(status, response, "1234abcd5678");
        }
    }

    private static Map<String, String> webhookHeaders()
    {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("PAYPAL-TRANSMISSION-ID", "transmission-offline-123");
        headers.put("PAYPAL-TRANSMISSION-TIME", NOW.toString());
        headers.put("PAYPAL-TRANSMISSION-SIG", "abcdefghijklmnop==");
        headers.put("PAYPAL-CERT-URL", "https://api.sandbox.paypal.com/v1/notifications/certs/CERT-OFFLINE");
        headers.put("PAYPAL-AUTH-ALGO", "SHA256withRSA");
        return headers;
    }

    private static void dailyRateFileChecks() throws Exception
    {
        Path directory = Files.createTempDirectory("paypal-rate-check-");
        Path file = directory.resolve("rate.properties");
        Map<String, String> settings = settings();
        settings.put("PAYPAL_ENABLED", "true");
        settings.put("PAYPAL_RATE_FILE", file.toAbsolutePath().toString());
        settings.put("PAYPAL_RATE_MAX_AGE_HOURS", "168");
        // This stale fallback must never be used if the file is configured.
        settings.put("PAYPAL_CNY_TO_USD_RATE", "0.99");
        settings.put("PAYPAL_RATE_UPDATED_AT", NOW.toString());
        PayPalConfiguration configuration = config(settings);
        try
        {
            check(!configuration.ready(), "Missing rate file cannot use environment fallback");
            String valid = "PAYPAL_CNY_TO_USD_RATE=0.1494292725\nPAYPAL_RATE_UPDATED_AT="
                    + NOW.minusSeconds(2 * 86400) + "\nPAYPAL_RATE_CHECKED_AT=" + NOW + "\n";
            Files.write(file, valid.getBytes(StandardCharsets.US_ASCII));
            check(configuration.ready(), "Freshly checked weekend reference remains usable");
            PayPalConfiguration.ExchangeRate snapshot = configuration.exchangeRate();
            Files.write(file, valid.replace("0.1494292725", "0.15").getBytes(StandardCharsets.US_ASCII));
            check(configuration.rate().compareTo(new BigDecimal("0.15")) == 0, "Refresh is read without app restart");
            check(snapshot.rate.compareTo(new BigDecimal("0.1494292725")) == 0
                    && snapshot.updatedAt.equals(NOW.minusSeconds(2 * 86400)), "In-flight quote keeps one rate/date snapshot");
            for (String invalid : new String[] {
                    valid.replace("PAYPAL_RATE_CHECKED_AT=" + NOW, "PAYPAL_RATE_CHECKED_AT=" + NOW.minusSeconds(86400)),
                    valid.replace("PAYPAL_RATE_CHECKED_AT=" + NOW, "PAYPAL_RATE_CHECKED_AT=" + NOW.plusSeconds(1)),
                    valid.replace(NOW.minusSeconds(2 * 86400).toString(), NOW.minusSeconds(7 * 86400).toString()),
                    valid.replace("0.1494292725", "NaN"), valid.replace("0.1494292725", "0"),
                    "PAYPAL_CNY_TO_USD_RATE=0.15\n", new String(new char[4097]).replace('\0', 'x') })
            {
                Files.write(file, invalid.getBytes(StandardCharsets.US_ASCII));
                check(!configuration.ready(), "Invalid public rate file must fail closed");
                check(configuration.credentialsReady(), "Rate outage cannot block historical reconciliation/refund");
            }
        }
        finally { Files.deleteIfExists(file); Files.delete(directory); }
    }

    public static void main(String[] args) throws Exception
    {
        dailyRateFileChecks();
        Map<String, String> values = settings();
        PayPalConfiguration configuration = config(values);
        check(!configuration.enabled() && !configuration.ready(), "Checkout must default off");
        check("sandbox".equals(configuration.environment()), "Must default to sandbox");
        check(configuration.credentialsReady(), "Historical reconciliation has credentials while checkout disabled");
        check(!configuration.publicConfig().containsKey("clientId"), "Disabled config must not expose client ID");
        check(configuration.quoteTtlSeconds() == 600, "Quote TTL defaults to 600 seconds");
        values.put("PAYPAL_ENABLED", "true");
        check(!configuration.ready(), "Enabling without rate must fail closed");
        values.put("PAYPAL_CNY_TO_USD_RATE", "0.14");
        check(!configuration.ready(), "A rate without timestamp must fail closed");
        values.put("PAYPAL_RATE_UPDATED_AT", NOW.minusSeconds(60).toString());
        check(configuration.ready() && configuration.rate().compareTo(new BigDecimal("0.14")) == 0, "Fresh positive rate is usable");
        check(!configuration.cardEnabled() && !configuration.applePayEnabled() && !configuration.googlePayEnabled(),
                "Unverified payment capabilities default off");
        values.put("PAYPAL_CARD_ENABLED", "true");
        values.put("PAYPAL_APPLE_PAY_ENABLED", "true");
        values.put("PAYPAL_GOOGLE_PAY_ENABLED", "true");
        check(configuration.cardEnabled() && configuration.applePayEnabled() && configuration.googlePayEnabled(), "Explicit capabilities supported");
        String publicJson = JSON.toJSONString(configuration.publicConfig());
        check(publicJson.contains("offline-client-id") && !publicJson.contains("offline-client-secret")
                && !publicJson.contains("WH-OFFLINE") && !publicJson.contains("OFFLINEMERCH"), "Only public client ID is exposed");
        values.put("PAYPAL_RATE_UPDATED_AT", NOW.minusSeconds(86400).toString());
        check(!configuration.ready() && !configuration.cardEnabled(), "Expired rates and capabilities fail closed");
        check(configuration.credentialsReady(), "Rate expiry cannot block reconciliation/refund");
        reject(configuration::requireReady);
        values.put("PAYPAL_RATE_UPDATED_AT", NOW.plusSeconds(1).toString());
        check(!configuration.rateFresh(), "Future rate timestamps are rejected");
        values.put("PAYPAL_RATE_UPDATED_AT", NOW.toString());
        for (String invalid : new String[] {"0", "-0.1", "NaN", "1e999999", "0.1234567890123"})
        {
            values.put("PAYPAL_CNY_TO_USD_RATE", invalid);
            check(!configuration.ready(), "Invalid rate must be rejected");
        }
        values.put("PAYPAL_CNY_TO_USD_RATE", "0.14");
        values.put("PAYPAL_CURRENCY", "CNY");
        check(!configuration.ready(), "CNY cannot be sent to advanced card payments");
        values.put("PAYPAL_CURRENCY", "USD");
        values.put("PAYPAL_QUOTE_TTL_SECONDS", "0");
        check(!configuration.ready(), "Invalid quote TTL rejected");
        values.remove("PAYPAL_QUOTE_TTL_SECONDS");
        values.put("PAYPAL_RATE_MAX_AGE_HOURS", "bad");
        check(!configuration.ready(), "Malformed rate age is not silently relaxed");
        values.remove("PAYPAL_RATE_MAX_AGE_HOURS");
        values.put("PAYPAL_ENVIRONMENT", "https://attacker.invalid");
        check(!configuration.credentialsReady(), "Custom API host cannot be configured");
        values.put("PAYPAL_ENVIRONMENT", "live");
        values.put("PAYPAL_ENABLED", "false");
        check(!configuration.ready(), "Live selection alone must not enable checkout");
        values.put("PAYPAL_RETURN_URL", "http://example.invalid/return");
        check(configuration.returnUrl().isEmpty(), "Insecure redirect URL rejected");
        values.put("PAYPAL_RETURN_URL", "https://user@example.invalid/return");
        check(configuration.returnUrl().isEmpty(), "Credentialed redirect URL rejected");
        values.put("PAYPAL_RETURN_URL", "https://example.invalid/return");
        check("https://example.invalid/return".equals(configuration.returnUrl()), "Trusted HTTPS redirect accepted");

        values.put("PAYPAL_ENVIRONMENT", "sandbox");
        FakeTransport transport = new FakeTransport();
        PayPalRestClient client = new PayPalRestClient(configuration, transport, CLOCK);
        JSONObject order = new JSONObject();
        order.put("intent", "CAPTURE");
        client.createOrder(order, "create-stable-1");
        check(transport.paths.size() == 2, "Token and one mutation only");
        check(transport.paths.get(0).equals("POST https://api-m.sandbox.paypal.com/v1/oauth2/token"), "OAuth fixed sandbox host");
        check(transport.headers.get(1).get("PayPal-Request-Id").equals("create-stable-1"), "Caller idempotency key retained");
        client.captureOrder("ORDER123", "capture-stable-1");
        client.getOrder("ORDER123");
        client.getCapture("CAPTURE123");
        client.refundCapture("CAPTURE123", null, "refund-stable-1");
        check("{}".equals(transport.bodies.get(5)), "Full refund sends an empty JSON object");
        client.getRefund("REFUND123");
        check(transport.paths.size() == 7, "Token is reused; all methods map to one request each");
        int calls = transport.paths.size();
        reject(() -> client.getOrder("../capture"));
        reject(() -> client.createOrder(order, "bad\r\nheader"));
        reject(() -> client.captureOrder("ORDER123", null));
        check(transport.paths.size() == calls, "Invalid IDs/keys rejected before transport");

        transport.status = 422;
        transport.response = "{\"name\":\"UNPROCESSABLE_ENTITY\",\"message\":\"MUST_NOT_LEAK\",\"details\":[{\"issue\":\"INSTRUMENT_DECLINED\"}]}";
        try { client.captureOrder("ORDER123", "capture-stable-2"); throw new AssertionError("Decline accepted"); }
        catch (PayPalRestClient.PayPalException e)
        {
            check(e.getStatusCode() == 422 && "INSTRUMENT_DECLINED".equals(e.getIssue()), "Known provider decline preserved");
            check("1234abcd5678".equals(e.getDebugId()) && !e.toString().contains("MUST_NOT_LEAK"), "Error only exposes safe debug ID");
        }
        check(transport.paths.size() == calls + 1, "Declined POST must not auto retry");
        transport.response = "{\"details\":[{\"issue\":\"MUST_NOT_LEAK\"}]}";
        try { client.getOrder("ORDER123"); throw new AssertionError("Error accepted"); }
        catch (PayPalRestClient.PayPalException e) { check("PROVIDER_ERROR".equals(e.getIssue()), "Unknown provider messages redacted"); }
        transport.fail = true;
        calls = transport.paths.size();
        try { client.captureOrder("ORDER123", "capture-timeout-1"); throw new AssertionError("Timeout accepted"); }
        catch (PayPalRestClient.PayPalException e)
        {
            check(e.getStatusCode() == 0 && e.getCause() == null && !e.toString().contains("MUST_NOT_LEAK"), "Transport errors sanitized");
        }
        check(transport.paths.size() == calls + 1, "Ambiguous transport error never auto retries POST");
        transport.fail = false;
        transport.status = 401;
        reject(() -> client.getOrder("ORDER123"));
        calls = transport.paths.size();
        transport.status = 200;
        transport.response = "{\"status\":\"COMPLETED\"}";
        client.getOrder("ORDER123");
        check(transport.paths.size() == calls + 2 && transport.paths.get(calls).endsWith("/v1/oauth2/token"), "401 invalidates token without replaying failed request");

        String event = "{\"id\":\"WH-EVENT1\",\"event_type\":\"PAYMENT.CAPTURE.COMPLETED\"}";
        Map<String, String> webhookHeaders = webhookHeaders();
        calls = transport.paths.size();
        check(!client.verifyWebhook(event, new LinkedHashMap<>()), "Unsigned webhook rejected");
        check(!client.verifyWebhook("not json", webhookHeaders), "Malformed event rejected");
        webhookHeaders.put("PAYPAL-CERT-URL", "https://attacker.invalid/v1/notifications/certs/CERT-1");
        check(!client.verifyWebhook(event, webhookHeaders), "Foreign certificate URL rejected");
        webhookHeaders.put("PAYPAL-CERT-URL", "https://api.paypal.com/v1/notifications/certs/CERT-1");
        check(!client.verifyWebhook(event, webhookHeaders), "Environment-mismatched certificate rejected");
        check(transport.paths.size() == calls, "Invalid webhooks do not call external provider");
        webhookHeaders = webhookHeaders();
        transport.response = "{\"verification_status\":\"FAILURE\"}";
        check(!client.verifyWebhook(event, webhookHeaders), "Provider verification FAILURE rejected");
        transport.response = "{\"verification_status\":\"SUCCESS\"}";
        check(client.verifyWebhook(event, webhookHeaders), "Only verified SUCCESS accepted");
        JSONObject verification = JSON.parseObject(transport.bodies.get(transport.bodies.size() - 1));
        check("WH-OFFLINE-123".equals(verification.getString("webhook_id"))
                && "WH-EVENT1".equals(verification.getJSONObject("webhook_event").getString("id")), "Verification binds configured webhook and original event");
        values.remove("PAYPAL_CLIENT_SECRET");
        calls = transport.paths.size();
        reject(() -> client.getOrder("ORDER123"));
        check(transport.paths.size() == calls, "Missing credentials prevent every transport call");
        System.out.println("PASS: disabled defaults; rate/currency/expiry gates; public configuration redaction; fixed API hosts; token cache; idempotency; no POST retries; safe errors; webhook verification; historical-payment access");
    }
}
