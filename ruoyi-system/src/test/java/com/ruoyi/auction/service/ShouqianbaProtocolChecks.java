package com.ruoyi.auction.service;

import java.math.BigDecimal;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;

/** Offline only: generated keys, published vectors, no HTTP or financial actions. */
public final class ShouqianbaProtocolChecks {
    private static final String KEY = "0123456789abcdef0123456789abcdef";
    private static final String BACK = "https://www.hanyipaimai.com/#/pages/product/order_detail?id=12&payment=sqb";
    private static final String NOTIFY = "https://www.hanyipaimai.com/app/shouqianba/notify";
    private static int checks;

    private static void check(boolean condition, String name) {
        if (!condition) throw new AssertionError(name);
        checks++;
    }

    private static void rejected(Runnable action) {
        try { action.run(); throw new AssertionError("Invalid input accepted"); }
        catch (IllegalArgumentException expected) { checks++; }
    }

    private static String sign(byte[] body, KeyPair pair) throws Exception {
        Signature signer = Signature.getInstance("SHA256withRSA");
        signer.initSign(pair.getPrivate());
        signer.update(body);
        return Base64.getEncoder().encodeToString(signer.sign());
    }

    public static void main(String[] args) throws Exception {
        byte[] body = "{\"terminal_sn\":\"123\",\"client_sn\":\"订单_001\"}".getBytes(StandardCharsets.UTF_8);
        // Expected digest independently calculated with Python hashlib.
        check("123 5bf07bad8507390263d6d781a099e824".equals(ShouqianbaProtocol.apiAuthorization("123", KEY, body)), "Exact UTF-8 JSON signature");
        check(!ShouqianbaProtocol.apiAuthorization("123", KEY, body).equals(ShouqianbaProtocol.apiAuthorization("123", KEY,
                "{ \"terminal_sn\":\"123\",\"client_sn\":\"订单_001\"}".getBytes(StandardCharsets.UTF_8))), "Whitespace changes signature");
        rejected(() -> ShouqianbaProtocol.apiAuthorization("123\r\nHeader", KEY, body));
        rejected(() -> ShouqianbaProtocol.apiAuthorization("123", "bad key", body));

        Map<String, String> vector = new HashMap<>();
        vector.put("terminal_sn", "test"); vector.put("client_sn", "test"); vector.put("total_amount", "3");
        vector.put("operator", "TEST"); vector.put("subject", "TEST"); vector.put("return_url", "test");
        // Published official PHP example, digest calculated independently.
        check("D5AFC533FFD5EE8DA62A96661D636FF7".equals(ShouqianbaProtocol.wapSignature(vector, "test")), "Official WAP signing vector");
        vector.put("sign", "discard"); vector.put("sign_type", "discard");
        check("D5AFC533FFD5EE8DA62A96661D636FF7".equals(ShouqianbaProtocol.wapSignature(vector, "test")), "Exclude sign/sign_type");

        check("950".equals(ShouqianbaProtocol.cents(new BigDecimal("9.50"))), "Yuan to fen");
        check("1".equals(ShouqianbaProtocol.cents(new BigDecimal("0.0100"))), "Trailing zero precision");
        check("9999999999".equals(ShouqianbaProtocol.cents(new BigDecimal("99999999.99"))), "Maximum amount");
        for (String amount : new String[]{"0", "-0.01", "0.001", "100000000"})
            rejected(() -> ShouqianbaProtocol.cents(new BigDecimal(amount)));

        String url = ShouqianbaProtocol.checkoutUrl("123", KEY, "SQ123", new BigDecimal("9.50"), "翰艺订单 & 茶杯 + 画", BACK, NOTIFY);
        URI uri = URI.create(url);
        check("https".equals(uri.getScheme()) && "qr.shouqianba.com".equals(uri.getHost()) && "/gateway".equals(uri.getPath()), "Fixed HTTPS provider");
        Map<String, String> decoded = new TreeMap<>();
        for (String part : uri.getRawQuery().split("&")) {
            String[] split = part.split("=", 2);
            decoded.put(URLDecoder.decode(split[0], "UTF-8"), URLDecoder.decode(split[1], "UTF-8"));
        }
        String actualSign = decoded.remove("sign");
        check("翰艺订单 & 茶杯 + 画".equals(decoded.get("subject")), "Unicode and reserved characters round trip");
        check(BACK.equals(decoded.get("return_url")) && NOTIFY.equals(decoded.get("notify_url")), "URLs preserved after encoding");
        check(!decoded.containsKey("key") && !url.contains(KEY) && "950".equals(decoded.get("total_amount")), "Secret excluded and amount exact");
        String canonical = decoded.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue())
                .collect(java.util.stream.Collectors.joining("&")) + "&key=" + KEY;
        byte[] digest = MessageDigest.getInstance("MD5").digest(canonical.getBytes(StandardCharsets.UTF_8));
        String expectedSign = String.format("%032X", new java.math.BigInteger(1, digest));
        check(expectedSign.equals(actualSign), "Sign raw parameters before URL encoding");
        rejected(() -> ShouqianbaProtocol.checkoutUrl("123", KEY, "SQ123", new BigDecimal("9.50"), "订单", "http://www.hanyipaimai.com", NOTIFY));
        rejected(() -> ShouqianbaProtocol.checkoutUrl("123", KEY, "SQ123", new BigDecimal("9.50"), "订单", "https://www.hanyipaimai.com.attacker.example", NOTIFY));
        rejected(() -> ShouqianbaProtocol.checkoutUrl("123", KEY, "SQ123", new BigDecimal("9.50"), "订单", BACK, NOTIFY + "?override=1"));
        rejected(() -> ShouqianbaProtocol.checkoutUrl("123", KEY, "SQ123", new BigDecimal("9.50"), String.join("", java.util.Collections.nCopies(22, "画")), BACK, NOTIFY));
        rejected(() -> ShouqianbaProtocol.checkoutUrl("123", KEY, "123456789012345678901234567890123", new BigDecimal("9.50"), "订单", BACK, NOTIFY));

        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA"); generator.initialize(2048);
        KeyPair provider = generator.generateKeyPair(); KeyPair stranger = generator.generateKeyPair();
        String pem = "-----BEGIN PUBLIC KEY-----\n" + Base64.getMimeEncoder(64, new byte[]{10}).encodeToString(provider.getPublic().getEncoded()) + "\n-----END PUBLIC KEY-----";
        PublicKey parsed = ShouqianbaProtocol.callbackPublicKey(pem);
        byte[] callback = "{\"client_sn\":\"SQ123\",\"total_amount\":\"950\",\"order_status\":\"PAID\"}".getBytes(StandardCharsets.UTF_8);
        String authorization = sign(callback, provider);
        check(ShouqianbaProtocol.verifyCallback(callback, authorization, parsed), "Valid RSA SHA256 callback");
        byte[] tampered = new String(callback, StandardCharsets.UTF_8).replace("950", "951").getBytes(StandardCharsets.UTF_8);
        check(!ShouqianbaProtocol.verifyCallback(tampered, authorization, parsed), "Tampered amount rejected");
        check(!ShouqianbaProtocol.verifyCallback(callback, sign(callback, stranger), parsed), "Untrusted key rejected");
        check(!ShouqianbaProtocol.verifyCallback(callback, KEY, parsed), "Vendor/terminal key is not callback verification");
        check(!ShouqianbaProtocol.verifyCallback(callback, null, parsed), "Missing authorization rejected");
        check(!ShouqianbaProtocol.verifyCallback(callback, authorization, null), "Missing public key rejected");
        check(!ShouqianbaProtocol.verifyCallback(new byte[262145], authorization, parsed), "Oversized callback rejected");
        check(!ShouqianbaProtocol.verifyCallback(callback, "bad_base64", parsed), "Malformed signature rejected");
        rejected(() -> ShouqianbaProtocol.callbackPublicKey("-----BEGIN PRIVATE KEY-----secret"));
        generator.initialize(1024); KeyPair weak = generator.generateKeyPair();
        rejected(() -> ShouqianbaProtocol.callbackPublicKey(Base64.getEncoder().encodeToString(weak.getPublic().getEncoded())));
        System.out.println("Shouqianba offline protocol checks passed: " + checks + "; no network or payment actions");
    }
}
