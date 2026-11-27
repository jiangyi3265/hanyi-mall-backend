package com.ruoyi.auction.service;

import java.lang.reflect.*;
import java.util.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import com.alibaba.fastjson2.JSON;
import com.ruoyi.auction.mapper.*;
import com.ruoyi.common.exception.ServiceException;

/** Run with test-only KUAIDI100_KEY/CUSTOMER. No production orders or provider requests. */
public final class ShipmentTrackingChecks {
    static Map<String,Object> row(Object... values) { Map<String,Object> r=new LinkedHashMap<>(); for(int i=0;i<values.length;i+=2)r.put((String)values[i],values[i+1]);return r; }
    static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
    static void set(Object target,String field,Object value)throws Exception {Field f=target instanceof Kuaidi100Service?Kuaidi100Service.class.getDeclaredField(field):AuctionAppService.class.getDeclaredField(field);f.setAccessible(true);f.set(target,value);}
    @SuppressWarnings("unchecked") static <T>T proxy(Class<T> type,InvocationHandler handler){return (T)Proxy.newProxyInstance(type.getClassLoader(),new Class[]{type},handler);}
    static String md5(String text)throws Exception{StringBuilder b=new StringBuilder();for(byte v:MessageDigest.getInstance("MD5").digest(text.getBytes(StandardCharsets.UTF_8)))b.append(String.format("%02X",v));return b.toString();}
    static final String RESULT="{\"status\":\"200\",\"com\":\"yunda\",\"nu\":\"QA-WAYBILL-1\",\"state\":\"0\",\"data\":[{\"ftime\":\"2026-09-26 10:00:00\",\"context\":\"Arrived at sorting centre\"}]}";
    static class Tracking extends Kuaidi100Service {
        Map<String,Object> shipment; String response=RESULT; int queries; boolean subscriptionFails;
        protected String post(String endpoint,Map<String,String> form)throws Exception {
            Map<String,Object> p=JSON.parseObject(form.get("param"));
            if(endpoint.endsWith("query.do")) { queries++;check("yunda".equals(p.get("com")),"legacy carrier name resolved"); return response; }
            check(shipment.get("providerSalt")!=null,"salt saved before subscription request");
            if(subscriptionFails)throw new java.io.IOException("offline");return "{\"result\":true,\"returnCode\":\"200\"}";
        }
    }
    @SuppressWarnings("unchecked") public static void main(String[] args)throws Exception {
        check("yunda".equals(ShipmentCarriers.code(null,"韵达快递")),"Yunda mapping");
        check("shunfeng".equals(ShipmentCarriers.code(null,"顺丰")),"SF alias");
        Tracking tracking=new Tracking(); Map<String,Object> shipment=row("shipmentId",1L,"orderId",10L,"carrierName","韵达快递","trackingNo","QA-WAYBILL-1");tracking.shipment=shipment;
        Kuaidi100Mapper km=proxy(Kuaidi100Mapper.class,(p,m,a)->{
            switch(m.getName()){
            case "selectShipment":case "selectShipmentById":return new LinkedHashMap<>(shipment);
            case "claimQuery":if(shipment.get("lastQueriedAt")!=null)return 0;shipment.put("lastQueriedAt",new Date());return 1;
            case "updateTrace":case "updateSubscription":for(Map.Entry<String,Object> e:((Map<String,Object>)a[0]).entrySet())if(e.getValue()!=null)shipment.put(e.getKey(),e.getValue());return 1;
            default:throw new AssertionError(m.getName()); }
        });set(tracking,"mapper",km);
        tracking.refreshIfDue(10L);check(tracking.queries==1,"initial query");
        String saved=(String)shipment.get("traceJson");check(saved.contains("Arrived"),"normalization saved actual event");
        tracking.refreshIfDue(10L);check(tracking.queries==1,"30 min cap");
        shipment.remove("lastQueriedAt");tracking.response="{\"result\":false,\"returnCode\":\"500\"}";
        tracking.refreshIfDue(10L);check(saved.equals(shipment.get("traceJson")),"provider error preserves history");
        shipment.remove("lastQueriedAt");tracking.response=RESULT;tracking.subscriptionFails=true;
        Method sub=Kuaidi100Service.class.getDeclaredMethod("subscribeAndQuery",Long.class);sub.setAccessible(true);sub.invoke(tracking,10L);
        check(tracking.queries==3,"query still runs after subscription error");
        String payload="{\"lastResult\":"+RESULT+"}";String salt=(String)shipment.get("providerSalt");
        for(String sign:new String[]{null,"","bad-sign"})try{tracking.callback(1L,null,null,payload,sign);throw new AssertionError("unsigned callback accepted");}catch(IllegalArgumentException expected){}
        String wrong=payload.replace("QA-WAYBILL-1","OTHER-WAYBILL");try{tracking.callback(1L,null,null,wrong,md5(wrong+salt));throw new AssertionError("wrong waybill accepted");}catch(IllegalArgumentException expected){}
        tracking.callback(1L,null,null,payload,md5(payload+salt));check(Boolean.TRUE.equals(shipment.get("pushed")),"signed callback stored");

        AuctionAppService app=new AuctionAppService(); final int[] reads={0};final Map<String,Object>[] lastQuery=new Map[]{null};final Map<String,Object>[] shipped=new Map[]{null};
        Map<String,Object> order=row("orderId",10L,"merchantId",7L,"userId",2L,"status","shipped");
        AuctionMapper am=proxy(AuctionMapper.class,(p,m,a)->{
            switch(m.getName()){
            case "selectMerchantByUser":return row("merchantId",((Long)a[0])==1?7L:8L,"status","approved");
            case "selectMineStats":return row();
            case "selectMemberProgress":return row("publishedCount",0L,"soldCount",0L);
            case "selectMerchantTypeConfig":return null;
            case "selectOrder":return a[1]==null || a[1].equals(2L)?order:null;
            case "selectOrderItems":return Collections.emptyList();
            case "selectShipment":reads[0]++;return shipment;
            case "selectOrders":case "selectOrderCounts":lastQuery[0]=(Map<String,Object>)a[0];return m.getName().equals("selectOrders")?Collections.emptyList():row("shipped",1);
            case "selectUserByToken":return row("userId",1L);
            case "selectOrderForMerchant":return row("status","pending_shipment","version",0);
            case "insertShipment":shipped[0]=(Map<String,Object>)a[0];return 1;
            case "updateOrderStatus":return 1;
            default:throw new AssertionError(m.getName());}
        });set(app,"mapper",am);set(app,"kuaidi100",new Kuaidi100Service(){public void refreshIfDue(Long id){check(id==10L,"correct order refresh");}});
        set(app,"paypalGuard",new PayPalOrderGuard(){ @Override public boolean storageReady(){return false;} });
        Method page=AuctionAppService.class.getDeclaredMethod("fillPrivatePage",Map.class,String.class,Long.class,String.class,String.class,String.class,boolean.class,Integer.class,Long.class);page.setAccessible(true);
        for(Object[] test:new Object[][]{{"pages/artistysj/wuliu",1L,true},{"pages/artistysj/wuliu",3L,false},{"pages/product/wuliu",2L,true},{"pages/product/wuliu",1L,false}}){
            int before=reads[0];Map<String,Object> data=row();
            try{page.invoke(app,data,test[0],10L,null,null,null,false,null,test[1]);check((Boolean)test[2],"foreign order allowed");check(data.get("shipment")!=null,"shipment supplied");}
            catch(InvocationTargetException e){check(!(Boolean)test[2] && e.getCause() instanceof ServiceException,"unexpected permission failure");check(reads[0]==before,"unauthorized read reached shipment");}
        }
        page.invoke(app,row(),"pages/artistysj/order",null,"shipped",null,null,false,null,1L);check(lastQuery[0].get("merchantId").equals(7L),"seller count scoped");
        page.invoke(app,row(),"pages/product/order",null,"shipped",null,null,false,null,2L);check(lastQuery[0].get("userId").equals(2L),"buyer count scoped");
        app.shipSellerOrder("test",10L,row("carrierName","韵达快递","trackingNo","QA-WAYBILL-1"));check("yunda".equals(shipped[0].get("carrierCode")),"seller shipping saves carrier code without trusting UI");
        System.out.println("PASS: seller/buyer order isolation, count scopes, shipping company mapping, trace normalization, throttling, error preservation, subscription fallback, signed callback identity");
    }
}
