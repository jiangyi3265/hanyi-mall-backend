package com.ruoyi.auction.service;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class WechatNoticeClient {
    private final String appId;
    private final String secret;
    private final boolean enabled;
    private String token = "";
    private long expires, catalogExpires, catalogFetchedAt;
    private Map<String,JSONObject> templates = Collections.emptyMap();

    public WechatNoticeClient(@Value("${wechat.notice.app-id:}") String appId,
            @Value("${wechat.notice.app-secret:}") String secret,
            @Value("${wechat.notice.delivery-enabled:false}") boolean enabled) {
        this.appId = appId;
        this.secret = secret;
        this.enabled = enabled;
    }

    public boolean configured(String account) {
        return enabled && appId.equals(account) && appId.matches("wx[0-9a-fA-F]{16}") && !secret.isBlank();
    }
    public String account() { return appId; }

    static class Failure extends RuntimeException {
        final String code;
        Failure(String code) { super(code); this.code = code; }
    }

    JSONObject call(String path, JSONObject body) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection)new URL("https://api.weixin.qq.com" + path).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(3500);
            conn.setReadTimeout(6000);
            if (body != null) {
                conn.setRequestMethod("POST");
                conn.setRequestProperty("Content-Type","application/json; charset=utf-8");
                conn.setDoOutput(true);
                byte[] bytes=body.toJSONString().getBytes(StandardCharsets.UTF_8);
                conn.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream out=conn.getOutputStream()) { out.write(bytes); }
            }
            if (conn.getResponseCode()!=200) throw new Failure("HTTP_"+conn.getResponseCode());
            try (InputStream in=conn.getInputStream()) {
                byte[] bytes=in.readNBytes(1048577);
                if (bytes.length>1048576) throw new Failure("INVALID_RESPONSE");
                JSONObject response=JSON.parseObject(new String(bytes,StandardCharsets.UTF_8));
                if (response==null) throw new Failure("INVALID_RESPONSE");
                int code=response.getIntValue("errcode");
                if (code!=0) throw new Failure(String.valueOf(code));
                return response;
            }
        } catch (Failure e) { throw e; }
        catch (Exception e) { throw new Failure("NETWORK_OR_RESPONSE"); }
        finally { if (conn!=null) conn.disconnect(); }
    }

    private synchronized String token() {
        if (System.currentTimeMillis()<expires) return token;
        JSONObject response=call("/cgi-bin/stable_token",JSONObject.of("grant_type","client_credential",
                "appid",appId,"secret",secret,"force_refresh",false));
        String fresh=response.getString("access_token");
        if (fresh==null || fresh.isEmpty() || response.getIntValue("expires_in")<=0) throw new Failure("TOKEN_RESPONSE");
        token=fresh;
        expires=System.currentTimeMillis()+1000L*Math.max(0,response.getIntValue("expires_in")-120);
        return token;
    }

    private JSONObject authenticated(String path,JSONObject body) {
        try {
            return call(path+(path.contains("?") ? "&" : "?")+"access_token="+WechatGateway.encode(token()),body);
        } catch (Failure e) {
            if (Arrays.asList("40001","40014","42001").contains(e.code)) {
                synchronized(this) { expires=0; }
            }
            throw e;
        }
    }

    String subscription(String openid) {
        if (!configured(appId)) return "unknown";
        try {
            Integer value = authenticated("/cgi-bin/user/info?openid="+WechatGateway.encode(openid),null).getInteger("subscribe");
            return Integer.valueOf(1).equals(value) ? "following" : Integer.valueOf(0).equals(value) ? "unfollowed" : "unknown";
        } catch (Failure e) {
            return "unknown";
        }
    }

    Map<String,JSONObject> fetchCatalog() {
        JSONObject response=authenticated("/cgi-bin/template/get_all_private_template",null);
        if (response.getJSONArray("template_list")==null) throw new Failure("CATALOG_RESPONSE");
        Map<String,JSONObject> found=new HashMap<>();
        for (JSONObject t:response.getJSONArray("template_list").toJavaList(JSONObject.class)) {
            if (t!=null && t.getString("template_id")!=null) found.put(t.getString("template_id"),t);
        }
        return found;
    }

    synchronized Map<String,JSONObject> refreshCatalog() {
        templates=fetchCatalog();
        catalogFetchedAt=System.currentTimeMillis();
        catalogExpires=catalogFetchedAt+60000;
        return templates;
    }

    synchronized JSONObject definition(String templateId) {
        long now=System.currentTimeMillis();
        if (now>=catalogExpires || (!templates.containsKey(templateId) && now-catalogFetchedAt>=5000)) refreshCatalog();
        JSONObject template=templates.get(templateId);
        if (template==null) throw new Failure("TEMPLATE_NOT_IN_ACCOUNT");
        return template;
    }

    String send(JSONObject message) {
        JSONObject response=authenticated("/cgi-bin/message/template/send",message);
        Object id=response.get("msgid");
        if (!"0".equals(response.getString("errcode")) || !(id instanceof Number || id instanceof String) || id.toString().isBlank())
            throw new Failure("UNKNOWN_RECEIPT");
        return id.toString();
    }
}
