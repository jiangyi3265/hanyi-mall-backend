package com.ruoyi.auction.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.RSAKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.Locale;
import java.util.Map;
import java.util.StringJoiner;
import java.util.TreeMap;

/**
 * SQB protocol primitives. Not a Spring service and not a payment endpoint.
 * The order/accounting integration must provide ownership, amount, merchant,
 * idempotency and cross-channel checks before using these primitives.
 *
 * JSON API signatures use the exact UTF-8 request bytes, whereas WAP signatures
 * use sorted, unescaped parameters. A browser return is never proof of payment.
 */
public final class ShouqianbaProtocol {
    public static final String API_ORIGIN = "https://vsi-api.shouqianba.com";
    public static final String WAP_GATEWAY = "https://qr.shouqianba.com/gateway";
    private static final int MAX_BODY = 262144;

    private ShouqianbaProtocol() { }

    public static String apiAuthorization(String serial, String key, byte[] exactBody) {
        identifier(serial, 32);
        terminalKey(key);
        if (exactBody == null || exactBody.length == 0 || exactBody.length > MAX_BODY)
            throw new IllegalArgumentException("Invalid request body");
        try {
            MessageDigest digest = MessageDigest.getInstance("MD5");
            digest.update(exactBody);
            digest.update(key.getBytes(StandardCharsets.UTF_8));
            return serial + " " + hex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("Required signature algorithm unavailable");
        }
    }

    /** CNY to integer fen, never round an order amount silently. */
    public static String cents(BigDecimal amount) {
        if (amount == null || amount.signum() <= 0 || amount.compareTo(new BigDecimal("99999999.99")) > 0)
            throw new IllegalArgumentException("Amount outside supported range");
        try {
            return amount.movePointRight(2).setScale(0, RoundingMode.UNNECESSARY).toPlainString();
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("Amount contains fractions of a cent");
        }
    }

    public static String checkoutUrl(String serial, String key, String paymentNo,
            BigDecimal amount, String subject, String returnUrl, String notifyUrl) {
        identifier(serial, 32);
        identifier(paymentNo, 32);
        terminalKey(key);
        text(subject, 64);
        callbackUrl(returnUrl, false);
        callbackUrl(notifyUrl, true);
        Map<String, String> fields = new TreeMap<>();
        fields.put("terminal_sn", serial);
        fields.put("client_sn", paymentNo);
        fields.put("total_amount", cents(amount));
        fields.put("subject", subject);
        fields.put("operator", "hanyi-mall");
        fields.put("return_url", returnUrl);
        fields.put("notify_url", notifyUrl);
        fields.put("sign", wapSignature(fields, key));
        StringJoiner query = new StringJoiner("&");
        fields.forEach((name, value) -> query.add(encode(name) + "=" + encode(value)));
        return WAP_GATEWAY + "?" + query;
    }

    static String wapSignature(Map<String, String> fields, String key) {
        if (fields == null || key == null || key.isEmpty()) throw new IllegalArgumentException("Missing signing input");
        StringJoiner canonical = new StringJoiner("&");
        new TreeMap<>(fields).forEach((name, value) -> {
            if (!"sign".equals(name) && !"sign_type".equals(name)) {
                if (name == null || !name.matches("[a-z_]+") || value == null)
                    throw new IllegalArgumentException("Invalid WAP parameter");
                canonical.add(name + "=" + value);
            }
        });
        try {
            byte[] bytes = (canonical.toString() + "&key=" + key).getBytes(StandardCharsets.UTF_8);
            return hex(MessageDigest.getInstance("MD5").digest(bytes)).toUpperCase(Locale.ROOT);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("Required signature algorithm unavailable");
        }
    }

    /** Only provider-supplied X.509 SubjectPublicKeyInfo PEM/base64 is accepted. */
    public static PublicKey callbackPublicKey(String pem) {
        if (pem == null || pem.length() > 16384 || pem.contains("PRIVATE KEY"))
            throw new IllegalArgumentException("Invalid callback public key");
        try {
            String body = pem.replace("-----BEGIN PUBLIC KEY-----", "")
                    .replace("-----END PUBLIC KEY-----", "").replaceAll("\\s", "");
            PublicKey key = KeyFactory.getInstance("RSA")
                    .generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(body)));
            if (!(key instanceof RSAKey) || ((RSAKey) key).getModulus().bitLength() < 2048)
                throw new IllegalArgumentException("Callback public key must be RSA 2048 bits or stronger");
            return key;
        } catch (java.security.GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid callback public key");
        }
    }

    /** Verify raw bytes before parsing JSON; vendor_key cannot verify this signature. */
    public static boolean verifyCallback(byte[] exactBody, String authorization, PublicKey publicKey) {
        if (exactBody == null || exactBody.length == 0 || exactBody.length > MAX_BODY
                || authorization == null || authorization.length() > 2048
                || !(publicKey instanceof RSAKey) || ((RSAKey) publicKey).getModulus().bitLength() < 2048)
            return false;
        try {
            byte[] signature = Base64.getDecoder().decode(authorization.trim());
            Signature verifier = Signature.getInstance("SHA256withRSA");
            verifier.initVerify(publicKey);
            verifier.update(exactBody);
            return verifier.verify(signature);
        } catch (java.security.GeneralSecurityException | IllegalArgumentException e) {
            return false;
        }
    }

    private static void callbackUrl(String value, boolean notify) {
        text(value, 128);
        URI uri = URI.create(value);
        if (!"https".equals(uri.getScheme()) || !"www.hanyipaimai.com".equals(uri.getHost())
                || uri.getUserInfo() != null || (uri.getPort() != -1 && uri.getPort() != 443)
                || (notify && (!"/app/shouqianba/notify".equals(uri.getPath())
                    || uri.getRawQuery() != null || uri.getRawFragment() != null)))
            throw new IllegalArgumentException("Unexpected mall callback URL");
    }

    private static void identifier(String value, int length) {
        if (value == null || !value.matches("[A-Za-z0-9_-]{1," + length + "}"))
            throw new IllegalArgumentException("Invalid identifier");
    }

    private static void terminalKey(String value) {
        if (value == null || !value.matches("[0-9a-fA-F]{32}"))
            throw new IllegalArgumentException("Invalid terminal key");
    }

    private static void text(String value, int byteLimit) {
        if (value == null || value.trim().isEmpty() || value.getBytes(StandardCharsets.UTF_8).length > byteLimit
                || value.chars().anyMatch(c -> Character.isISOControl(c)))
            throw new IllegalArgumentException("Invalid parameter length or characters");
    }

    private static String encode(String value) {
        try { return URLEncoder.encode(value, "UTF-8").replace("+", "%20"); }
        catch (java.io.UnsupportedEncodingException e) { throw new IllegalStateException("UTF-8 unavailable"); }
    }

    private static String hex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) result.append(String.format(Locale.ROOT, "%02x", value & 0xff));
        return result.toString();
    }
}
