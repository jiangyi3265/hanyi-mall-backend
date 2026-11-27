package com.ruoyi.auction.service;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.KeyFactory;
import java.security.interfaces.RSAKey;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.io.ByteArrayInputStream;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.function.Function;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component
public class AlipayConfiguration {
    private final Function<String,String> values;
    @Autowired public AlipayConfiguration(Environment env) { this(env::getProperty); }
    AlipayConfiguration(Function<String,String> values) { this.values=values; }
    public String value(String name,String fallback) { String v=values.apply(name); return v==null?fallback:v.trim(); }
    public boolean enabled() { return "true".equalsIgnoreCase(value("ALIPAY_ENABLED","false")); }
    public String environment() { return value("ALIPAY_ENVIRONMENT","sandbox"); }
    public String appId() { return value("ALIPAY_APP_ID",""); }
    public String sellerId() { return value("ALIPAY_SELLER_ID",""); }
    public boolean certificateMode() { return "certificate".equals(value("ALIPAY_KEY_MODE","public_key")); }
    public String gateway() { return "live".equals(environment())?"https://openapi.alipay.com/gateway.do":"https://openapi-sandbox.dl.alipaydev.com/gateway.do"; }
    String keyFile(String name) throws Exception {
        Path path=Paths.get(value(name,""));
        if (!path.isAbsolute() || !Files.isRegularFile(path) || Files.size(path)>65536) throw new IllegalArgumentException("Invalid key file");
        return new String(Files.readAllBytes(path),StandardCharsets.UTF_8).trim();
    }
    static String pem(String content) { return content.replaceAll("-----BEGIN [A-Z ]+-----|-----END [A-Z ]+-----|\\s",""); }
    String privateKey() throws Exception { return pem(keyFile("ALIPAY_PRIVATE_KEY_FILE")); }
    String publicKey() throws Exception { return pem(keyFile("ALIPAY_PUBLIC_KEY_FILE")); }
    public boolean credentialsReady() {
        try {
            if (!("live".equals(environment()) || "sandbox".equals(environment())) || !appId().matches("[0-9]{16}") || !sellerId().matches("2088[0-9]{12}")) return false;
            RSAKey key=(RSAKey)KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(privateKey())));
            if (key.getModulus().bitLength()<2048) return false;
            if (certificateMode()) {
                CertificateFactory factory=CertificateFactory.getInstance("X.509");
                for (String name:new String[]{"ALIPAY_APP_CERT_FILE","ALIPAY_PUBLIC_CERT_FILE","ALIPAY_ROOT_CERT_FILE"}) {
                    java.util.Collection<? extends java.security.cert.Certificate> certs=factory.generateCertificates(new ByteArrayInputStream(keyFile(name).getBytes(StandardCharsets.UTF_8)));
                    if(certs.isEmpty()) return false;
                    if(!"ALIPAY_ROOT_CERT_FILE".equals(name)) {
                        X509Certificate cert=(X509Certificate)certs.iterator().next(); cert.checkValidity();
                        if(!(cert.getPublicKey() instanceof RSAKey) || ((RSAKey)cert.getPublicKey()).getModulus().bitLength()<2048) return false;
                        if("ALIPAY_APP_CERT_FILE".equals(name) && !key.getModulus().equals(((RSAKey)cert.getPublicKey()).getModulus())) return false;
                    }
                }
            } else {
                if (!"public_key".equals(value("ALIPAY_KEY_MODE","public_key"))) return false;
                RSAKey pub=(RSAKey)KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(publicKey())));
                if (pub.getModulus().bitLength()<2048) return false;
            }
            return true;
        } catch (Exception ignored) { return false; }
    }
    public String siteOrigin() { return value("ALIPAY_SITE_ORIGIN","https://www.hanyipaimai.com"); }
    public String notifyUrl() { return value("ALIPAY_NOTIFY_URL",""); }
    public boolean ready() {
        if (!enabled() || !credentialsReady()) return false;
        try {
            URI site=URI.create(siteOrigin()), notify=URI.create(notifyUrl());
            return "https".equals(site.getScheme()) && site.getHost()!=null && site.getUserInfo()==null && site.getQuery()==null && site.getFragment()==null
                && (site.getPath()==null || site.getPath().isEmpty()) && "https".equals(notify.getScheme()) && site.getHost().equals(notify.getHost())
                && notify.getUserInfo()==null && notify.getQuery()==null && notify.getFragment()==null && notify.getPath().endsWith("/app/alipay/notify");
        } catch (RuntimeException ignored) { return false; }
    }
}
