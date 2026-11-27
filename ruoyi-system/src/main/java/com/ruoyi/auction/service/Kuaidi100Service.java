package com.ruoyi.auction.service;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.auction.mapper.Kuaidi100Mapper;

/** Kuaidi100 subscription, callback and rate-limited fallback query service. */
@Service
public class Kuaidi100Service
{
    private static final Logger log = LoggerFactory.getLogger(Kuaidi100Service.class);
    private static final String QUERY_URL = "https://poll.kuaidi100.com/poll/query.do";
    private static final String SUBSCRIBE_URL = "https://poll.kuaidi100.com/poll";
    private static final int TIMEOUT_MS = 12_000;
    private final ExecutorService worker = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "kuaidi100-tracking");
        t.setDaemon(true);
        return t;
    });

    @Autowired
    private Kuaidi100Mapper mapper;

    /** Called after the order transaction has committed; it never delays the shipping response. */
    public void trigger(Long orderId)
    {
        if (!enabled() || orderId == null) return;
        worker.execute(() -> {
            try { subscribeAndQuery(orderId); }
            catch (Exception e) { log.warn("Kuaidi100 tracking setup failed orderId={} message={}", orderId, e.getMessage()); }
        });
    }

    /** Buyer refreshes the shipping page. Provider query is capped at once per 30 minutes per waybill. */
    public void refreshIfDue(Long orderId)
    {
        if (!enabled() || orderId == null) return;
        Map<String, Object> shipment = mapper.selectShipment(orderId);
        if (shipment == null || !due(shipment)) return;
        // This is only used by the explicit logistics detail page. Returning the
        // freshly queried trace here means the user's refresh button has a
        // deterministic result; the scheduled worker remains asynchronous.
        queryAndSave(shipment, false);
    }

    @Scheduled(fixedDelay = 900000L, initialDelay = 60000L)
    public void refreshDueShipments()
    {
        if (!enabled()) return;
        for (Map<String, Object> shipment : mapper.selectDueShipments(100))
        {
            worker.execute(() -> queryAndSave(shipment, false));
        }
    }

    public Map<String, Object> callback(Long shipmentId, String carrierCode, String trackingNo,
            String param, String sign)
    {
        Map<String, Object> shipment = shipmentId == null ? null : mapper.selectShipmentById(shipmentId);
        if (shipment == null && carrierCode != null && trackingNo != null)
        {
            shipment = mapper.selectShipmentByTracking(carrierCode.toLowerCase(), trackingNo);
        }
        if (shipment == null) throw new IllegalArgumentException("物流单不存在");
        String salt = text(shipment.get("providerSalt"));
        if (salt.isEmpty() || sign == null || sign.trim().isEmpty()
                || !signatureMatches(param, salt, sign))
        {
            throw new IllegalArgumentException("物流回调签名无效");
        }
        JSONObject payload = parseObject(param);
        JSONObject last = payload == null ? null : payload.getJSONObject("lastResult");
        if (last == null || !text(shipment.get("trackingNo")).equals(text(last.get("nu")))
                || !carrier(shipment).equalsIgnoreCase(text(last.get("com"))))
            throw new IllegalArgumentException("物流回调单号不匹配");
        // Empty/error callbacks must not erase a previously returned route.
        if (!"200".equals(text(last.get("status"))) || last.getJSONArray("data") == null || last.getJSONArray("data").isEmpty())
            return Collections.singletonMap("accepted", true);
        JSONObject normalized = normalize(last == null ? payload : last,
                payload == null ? "" : payload.getString("message"));
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("shipmentId", shipment.get("shipmentId"));
        values.put("traceJson", normalized.toJSONString());
        values.put("traceState", state(normalized));
        values.put("traceMessage", "");
        values.put("queried", false);
        values.put("pushed", true);
        mapper.updateTrace(values);
        return Collections.singletonMap("accepted", true);
    }

    private void subscribeAndQuery(Long orderId) throws Exception
    {
        Map<String, Object> shipment = mapper.selectShipment(orderId);
        if (shipment == null) return;
        if (carrier(shipment).isEmpty()) { queryAndSave(shipment, false); return; }
        String salt = text(shipment.get("providerSalt"));
        if (salt.isEmpty()) salt = UUID.randomUUID().toString().replace("-", "");
        // Save the salt before the provider can send its first callback.
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("shipmentId", shipment.get("shipmentId"));
        values.put("providerSalt", salt);
        values.put("subscriptionStatus", "pending");
        mapper.updateSubscription(values);
        try {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("callbackurl", callbackUrl(longValue(shipment.get("shipmentId"))));
        params.put("salt", salt);
        params.put("resultv2", "4");
        String phone = receiverPhone(shipment.get("addressSnapshot"));
        if (!phone.isEmpty()) params.put("phone", phone);
        Map<String, Object> param = subscriptionParam(shipment, params, salt);
        Map<String, String> form = new LinkedHashMap<>();
        form.put("schema", "json");
        form.put("param", JSON.toJSONString(param));
        String response = post(SUBSCRIBE_URL, form);
        JSONObject result = parseObject(response);
        String code = result == null ? "" : text(result.get("result"));
        String message = result == null ? "返回格式无效" : text(result.get("message"));
        String returnCode = result == null ? "" : text(result.get("returnCode"));
        values.put("subscriptionStatus", "true".equalsIgnoreCase(code) || "200".equals(returnCode) ? "subscribed" : "failed");
        mapper.updateSubscription(values);
        if (!"true".equalsIgnoreCase(code) && !"200".equals(returnCode))
        {
            log.warn("Kuaidi100 subscription rejected orderId={} message={}", orderId, clip(message, 160));
        }
        } catch (Exception e) {
            values.put("subscriptionStatus", "failed"); mapper.updateSubscription(values);
            log.warn("Kuaidi100 subscription unavailable orderId={}", orderId);
        } finally { queryAndSave(shipment, false); }
    }

    private void queryAndSave(Map<String, Object> shipment, boolean pushed)
    {
        if (mapper.claimQuery(longValue(shipment.get("shipmentId"))) != 1) return;
        try
        {
            if (carrier(shipment).isEmpty()) throw new IllegalStateException("快递公司尚不支持自动查询");
            Map<String, Object> param = new LinkedHashMap<>();
            param.put("com", carrier(shipment));
            param.put("num", text(shipment.get("trackingNo")));
            String phone = receiverPhone(shipment.get("addressSnapshot"));
            if (!phone.isEmpty()) param.put("phone", phone);
            param.put("resultv2", "4");
            String json = JSON.toJSONString(param);
            Map<String, String> form = new LinkedHashMap<>();
            form.put("customer", customer());
            form.put("sign", md5(json + key() + customer()));
            form.put("param", json);
            JSONObject result = parseObject(post(QUERY_URL, form));
            if (result == null) throw new IllegalStateException("返回格式无效");
            if (!"200".equals(text(result.get("status"))) || result.getJSONArray("data") == null || result.getJSONArray("data").isEmpty())
                throw new IllegalStateException("暂未取得新的运输记录");
            JSONObject normalized = normalize(result, result.getString("message"));
            Map<String, Object> values = new LinkedHashMap<>();
            values.put("shipmentId", shipment.get("shipmentId"));
            values.put("traceJson", normalized.toJSONString());
            values.put("traceState", state(normalized));
            values.put("traceMessage", "");
            values.put("queried", true);
            values.put("pushed", pushed);
            mapper.updateTrace(values);
        }
        catch (Exception e)
        {
            log.warn("Kuaidi100 query failed shipmentId={} message={}", shipment.get("shipmentId"), e.getMessage());
            Map<String, Object> values = new LinkedHashMap<>();
            values.put("shipmentId", shipment.get("shipmentId"));
            values.put("traceMessage", clip(e.getMessage(), 255));
            values.put("queried", true);
            values.put("pushed", false);
            mapper.updateTrace(values);
        }
    }

    private static Map<String, Object> subscriptionParam(Map<String, Object> shipment, Map<String, Object> params, String salt)
    {
        Map<String, Object> param = new LinkedHashMap<>();
        param.put("company", carrier(shipment));
        param.put("number", text(shipment.get("trackingNo")));
        param.put("key", key());
        param.put("parameters", params);
        return param;
    }

    private static JSONObject normalize(JSONObject result, String message)
    {
        JSONObject normalized = new JSONObject();
        if (result == null) { normalized.put("items", new JSONArray()); return normalized; }
        normalized.put("state", result.getString("state"));
        normalized.put("ischeck", result.getString("ischeck"));
        normalized.put("message", message == null ? "" : message);
        JSONArray input = result.getJSONArray("data");
        JSONArray items = new JSONArray();
        if (input != null)
        {
            for (Object value : input)
            {
                if (!(value instanceof JSONObject)) continue;
                JSONObject item = (JSONObject) value;
                JSONObject out = new JSONObject();
                out.put("time", item.getString("ftime") == null ? item.getString("time") : item.getString("ftime"));
                out.put("context", item.getString("context"));
                out.put("location", item.getString("location"));
                out.put("status", item.getString("status"));
                items.add(out);
            }
        }
        normalized.put("items", items);
        return normalized;
    }

    private static String carrier(Map<String, Object> shipment)
    {
        return ShipmentCarriers.code(shipment.get("carrierCode"), shipment.get("carrierName"));
    }

    private static boolean due(Map<String, Object> shipment)
    {
        Object value = shipment.get("lastQueriedAt");
        if (value == null) return true;
        return value instanceof java.util.Date && ((java.util.Date)value).getTime() < System.currentTimeMillis() - TimeUnit.MINUTES.toMillis(30);
    }

    private static String receiverPhone(Object snapshot)
    {
        JSONObject value = parseObject(snapshot == null ? null : String.valueOf(snapshot));
        return value == null ? "" : text(value.get("receiverPhone"));
    }

    private static JSONObject parseObject(String value)
    {
        if (value == null || value.trim().isEmpty()) return null;
        try { return JSON.parseObject(value); } catch (Exception e) { return null; }
    }

    protected String post(String endpoint, Map<String, String> form) throws Exception
    {
        HttpURLConnection connection = (HttpURLConnection)new URL(endpoint).openConnection();
        connection.setRequestMethod("POST");
        connection.setConnectTimeout(TIMEOUT_MS);
        connection.setReadTimeout(TIMEOUT_MS);
        connection.setDoOutput(true);
        connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8");
        StringBuilder body = new StringBuilder();
        for (Map.Entry<String, String> entry : form.entrySet())
        {
            if (body.length() > 0) body.append('&');
            body.append(URLEncoder.encode(entry.getKey(), "UTF-8"));
            body.append('=').append(URLEncoder.encode(entry.getValue(), "UTF-8"));
        }
        try (OutputStream output = connection.getOutputStream()) { output.write(body.toString().getBytes(StandardCharsets.UTF_8)); }
        int code = connection.getResponseCode();
        InputStream input = code >= 400 ? connection.getErrorStream() : connection.getInputStream();
        if (input == null) return "";
        StringBuilder text = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8)))
        {
            String line; while ((line = reader.readLine()) != null) text.append(line);
        }
        if (code >= 400) throw new IllegalStateException("HTTP " + code);
        return text.toString();
    }

    private static String md5(String value) throws Exception
    {
        byte[] digest = MessageDigest.getInstance("MD5").digest(value.getBytes(StandardCharsets.UTF_8));
        StringBuilder result = new StringBuilder(32);
        for (byte item : digest) result.append(String.format("%02X", item));
        return result.toString();
    }

    private static boolean signatureMatches(String param, String salt, String sign)
    {
        try { return md5(param == null ? "" : param + salt).equalsIgnoreCase(sign.trim()); }
        catch (Exception e) { return false; }
    }

    private static String state(JSONObject normalized)
    {
        String value = text(normalized.get("state"));
        if ("1".equals(value)) return "1";
        if ("2".equals(value)) return "2";
        if ("3".equals(value) || "1".equals(text(normalized.get("ischeck")))) return "3";
        if ("5".equals(value)) return "5";
        return value.isEmpty() ? "0" : value;
    }

    private static boolean enabled()
    {
        return !key().isEmpty() && !customer().isEmpty();
    }

    private static String key() { return env("KUAIDI100_KEY"); }
    private static String customer() { return env("KUAIDI100_CUSTOMER"); }
    private static String env(String name) { String value = System.getenv(name); return value == null ? "" : value.trim(); }
    private static String callbackUrl(Long shipmentId)
    {
        String base = env("KUAIDI100_CALLBACK_URL");
        if (base.isEmpty()) base = "https://www.hanyipaimai.com/app/logistics/kuaidi100/callback";
        return base + (base.contains("?") ? "&" : "?") + "shipmentId=" + shipmentId;
    }
    private static String text(Object value) { return value == null ? "" : String.valueOf(value).trim(); }
    private static Long longValue(Object value) { try { return value == null ? null : Long.valueOf(String.valueOf(value)); } catch (Exception e) { return null; } }
    private static String clip(String value, int limit) { value = value == null ? "" : value; return value.length() <= limit ? value : value.substring(0, limit); }
}
