package com.ruoyi.auction.service;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.PublicKey;
import java.util.function.Function;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component
public class ShouqianbaConfiguration {
    private final Function<String,String> values;
    @Autowired public ShouqianbaConfiguration(Environment env) { this(env::getProperty); }
    ShouqianbaConfiguration(Function<String,String> values) { this.values=values; }
    String value(String name,String fallback) { String v=values.apply(name);return v==null?fallback:v.trim(); }
    public boolean enabled() { return "true".equalsIgnoreCase(value("SQB_ENABLED","false")); }
    Path terminalPath() { return Paths.get(value("SQB_TERMINAL_FILE","/etc/yanzhiyaji/shouqianba/terminal.json")); }
    static byte[] read(Path p) throws Exception {
        if (!p.isAbsolute() || Files.isSymbolicLink(p) || !Files.isRegularFile(p) || Files.size(p)>65536) throw new IllegalArgumentException("Invalid credential file");
        return Files.readAllBytes(p);
    }
    JSONObject terminal() throws Exception {
        JSONObject t=JSON.parseObject(new String(read(terminalPath()),StandardCharsets.UTF_8));
        if (!"2026102000013679".equals(t.getString("app_id")) || !t.getString("terminal_sn").matches("[0-9A-Za-z]{1,32}")
            || !t.getString("terminal_key").matches("[a-fA-F0-9]{32}") || !"hanyi-www-h5-prod-v1".equals(t.getString("device_id"))
            || t.getBooleanValue("rotation_pending")) throw new IllegalArgumentException("Terminal identity or key state invalid");
        return t;
    }
    PublicKey publicKey() throws Exception { return ShouqianbaProtocol.callbackPublicKey(new String(read(Paths.get(value("SQB_PUBLIC_KEY_FILE","/etc/yanzhiyaji/shouqianba/callback-public.pem"))),StandardCharsets.US_ASCII)); }
    public boolean credentialsReady() { try { terminal(); publicKey(); return true; } catch(Exception e) { return false; } }
    public boolean ready() { return enabled() && credentialsReady(); }
    public String terminalSn() { try { return terminal().getString("terminal_sn"); } catch(Exception e) { throw new IllegalStateException("收钱吧终端配置暂不可用"); } }
}
