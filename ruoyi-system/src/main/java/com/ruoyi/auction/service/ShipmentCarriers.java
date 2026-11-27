package com.ruoyi.auction.service;

import java.util.*;
import com.ruoyi.common.exception.ServiceException;

/** Keep the shipping form and provider company codes on one server-owned list. */
public final class ShipmentCarriers {
    private static final String[][] CARRIERS = {
        {"yunda", "韵达快递", "韵达"}, {"shunfeng", "顺丰速运", "顺丰", "顺丰快递"},
        {"zhongtong", "中通快递", "中通"}, {"yuantong", "圆通速递", "圆通", "圆通快递"},
        {"shentong", "申通快递", "申通"}, {"jtexpress", "极兔速递", "极兔", "极兔快递"},
        {"jd", "京东物流", "京东", "京东快递"}, {"ems", "EMS", "邮政EMS"},
        {"youzhengguonei", "邮政快递包裹", "邮政", "邮政快递", "中国邮政"},
        {"debangwuliu", "德邦物流", "德邦"}, {"debangkuaidi", "德邦快递"}
    };
    private ShipmentCarriers() {}
    /** Validate new shipments. Historical provider codes remain readable through code(). */
    public static Map<String, Object> shipment(Map<String, Object> body) {
        String suppliedCode = text(body.get("carrierCode")).toLowerCase(Locale.ROOT);
        String name = text(body.get("carrierName")).replaceAll("\\s+", "");
        String[] selected = null;
        for (String[] carrier : CARRIERS) {
            if (!suppliedCode.isEmpty() ? carrier[0].equals(suppliedCode) : Arrays.asList(carrier).contains(name)) {
                selected = carrier;
                break;
            }
        }
        if (selected == null) throw new ServiceException("请选择支持的快递公司");
        if (!name.isEmpty() && !Arrays.asList(selected).contains(name))
            throw new ServiceException("快递公司与编码不一致，请重新选择快递公司");
        String number = text(body.get("trackingNo"));
        if (!number.matches("[A-Za-z0-9-]{5,100}"))
            throw new ServiceException("请填写正确的快递单号（5至100位字母、数字或短横线）");
        Map<String, Object> shipment = new HashMap<>();
        shipment.put("carrierCode", selected[0]);
        shipment.put("carrierName", selected[1]);
        shipment.put("trackingNo", number);
        return shipment;
    }
    private static String text(Object value) { return value == null ? "" : value.toString().trim(); }
    public static String code(Object suppliedCode, Object name) {
        String code = suppliedCode == null ? "" : suppliedCode.toString().trim().toLowerCase(Locale.ROOT);
        if (!code.isEmpty() && code.matches("[a-z0-9_]{2,40}")) return code;
        String label = name == null ? "" : name.toString().replaceAll("\\s+", "");
        for (String[] carrier : CARRIERS) for (String alias : carrier) if (alias.equalsIgnoreCase(label)) return carrier[0];
        return "";
    }
    public static List<Map<String, Object>> options() {
        List<Map<String, Object>> result = new ArrayList<>();
        for (String[] carrier : CARRIERS) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("code", carrier[0]); item.put("name", carrier[1]); result.add(item);
        }
        return result;
    }
}
