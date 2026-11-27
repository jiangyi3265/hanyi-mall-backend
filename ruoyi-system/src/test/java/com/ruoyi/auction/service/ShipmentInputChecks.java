package com.ruoyi.auction.service;

import java.util.Map;
import com.ruoyi.common.exception.ServiceException;

/** Shared admin/seller input rules, including old clients which only send the company name. */
public final class ShipmentInputChecks {
    public static void main(String[] args) {
        Map<String,Object> valid=ShipmentCarriers.shipment(ShipmentTrackingChecks.row("carrierCode","YUNDA","carrierName","韵达","trackingNo","  QA12345  "));
        ShipmentTrackingChecks.check("yunda".equals(valid.get("carrierCode")),"canonical carrier code");
        ShipmentTrackingChecks.check("韵达快递".equals(valid.get("carrierName")),"canonical carrier name");
        ShipmentTrackingChecks.check("QA12345".equals(valid.get("trackingNo")),"trim waybill");
        ShipmentTrackingChecks.check("shunfeng".equals(ShipmentCarriers.shipment(ShipmentTrackingChecks.row("carrierName","顺丰","trackingNo","SF123456789")).get("carrierCode")),"legacy name-only client");
        for (Map<String,Object> input : new Map[]{
            ShipmentTrackingChecks.row("carrierCode","12345","carrierName","韵达快递","trackingNo","QA12345"),
            ShipmentTrackingChecks.row("carrierCode","notreal","carrierName","韵达快递","trackingNo","QA12345"),
            ShipmentTrackingChecks.row("carrierCode","shunfeng","carrierName","韵达快递","trackingNo","QA12345"),
            ShipmentTrackingChecks.row("carrierName","不存在快递","trackingNo","QA12345"),
            ShipmentTrackingChecks.row("trackingNo","QA12345")}) reject(input);
        for (String tracking : new String[]{"", "x", "1234", "中文单号12345", "QA 12345", "QA/12345", new String(new char[101]).replace('\0','1')})
            reject(ShipmentTrackingChecks.row("carrierCode","yunda","trackingNo",tracking));
        ShipmentTrackingChecks.check("legacy_carrier".equals(ShipmentCarriers.code("legacy_carrier","历史快递")),"historical provider lookup compatibility");
        System.out.println("PASS: supported carriers, canonical names, alias compatibility, mismatch/unknown code rejection, waybill boundaries, historical lookup");
    }
    private static void reject(Map<String,Object> input) {
        try { ShipmentCarriers.shipment(input); throw new AssertionError("Invalid shipment accepted"); }
        catch (ServiceException expected) { }
    }
}
