package com.ruoyi.auction.service;

import java.sql.*;
import java.util.*;
import java.nio.file.*;
import java.io.*;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.*;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import com.ruoyi.auction.mapper.*;

/** Only runs against the disposable loopback MySQL test instance on 3407. */
public final class ShipmentMapperChecks {
    public static void main(String[] args)throws Exception {
        String base="jdbc:mysql://127.0.0.1:3407/", opts="?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai";
        try(Connection c=DriverManager.getConnection(base+opts,"root","");Statement s=c.createStatement()){s.execute("CREATE DATABASE logistics_checks");}
        UnpooledDataSource ds=new UnpooledDataSource("com.mysql.cj.jdbc.Driver",base+"logistics_checks"+opts,"root","");
        try(Connection c=ds.getConnection();Statement s=c.createStatement()){
            s.execute("CREATE TABLE auc_merchant(merchant_id BIGINT PRIMARY KEY,name VARCHAR(80))");
            s.execute("CREATE TABLE auc_order(order_id BIGINT PRIMARY KEY,order_no VARCHAR(80),user_id BIGINT,merchant_id BIGINT,auction_id BIGINT,order_type VARCHAR(20),status VARCHAR(30),auction_rules JSON,goods_amount DECIMAL(12,2),freight_amount DECIMAL(12,2),discount_amount DECIMAL(12,2),pay_amount DECIMAL(12,2),buyer_remark TEXT,created_at DATETIME,updated_at DATETIME,paid_at DATETIME,shipped_at DATETIME,received_at DATETIME,completed_at DATETIME,address_snapshot JSON,version INT DEFAULT 0,payment_deadline DATETIME)");
            s.execute("CREATE TABLE auc_order_item(item_id BIGINT PRIMARY KEY,order_id BIGINT,goods_id BIGINT,title VARCHAR(100),cover_image VARCHAR(255),quantity INT)");
            s.execute("CREATE TABLE auc_shipment(shipment_id BIGINT AUTO_INCREMENT PRIMARY KEY,order_id BIGINT UNIQUE,carrier_code VARCHAR(40),carrier_name VARCHAR(80),tracking_no VARCHAR(100),trace_json JSON,trace_state VARCHAR(30),trace_message VARCHAR(255),provider_salt VARCHAR(64),subscription_status VARCHAR(30),last_queried_at DATETIME,last_pushed_at DATETIME,shipped_at DATETIME DEFAULT CURRENT_TIMESTAMP,updated_at DATETIME DEFAULT CURRENT_TIMESTAMP)");
            s.execute("INSERT INTO auc_merchant VALUES(7,'Test seller'),(8,'Other seller')");
            s.execute("INSERT INTO auc_order(order_id,order_no,user_id,merchant_id,status,created_at,pay_amount) VALUES(10,'QA10',2,7,'paid',NOW(),100),(11,'QA11',2,7,'pending_shipment',NOW(),200),(12,'QA12',3,8,'shipped',NOW(),300)");
            s.execute("INSERT INTO auc_order_item VALUES(1,10,100,'One',NULL,1),(2,10,101,'Two',NULL,1),(3,11,102,'Three',NULL,1),(4,12,103,'Other',NULL,1)");
        }
        Configuration config=new Configuration(new Environment("test",new JdbcTransactionFactory(),ds));
        config.setMapUnderscoreToCamelCase(true);
        for(String file:new String[]{"AuctionMapper.xml","Kuaidi100Mapper.xml"}){
            try(InputStream in=Files.newInputStream(Paths.get("ruoyi-system/src/main/resources/mapper/auction",file))){new XMLMapperBuilder(in,config,file,config.getSqlFragments()).parse();}
        }
        try(SqlSession session=new SqlSessionFactoryBuilder().build(config).openSession(true)){
            AuctionMapper orders=session.getMapper(AuctionMapper.class);Kuaidi100Mapper tracking=session.getMapper(Kuaidi100Mapper.class);
            Map<String,Object> q=ShipmentTrackingChecks.row("merchantId",7L,"status","pending_shipment","limit",100);
            List<Map<String,Object>> rows=orders.selectOrders(q);
            ShipmentTrackingChecks.check(rows.size()==3,"paid plus pending orders and both products");
            Map<String,Object> counts=orders.selectOrderCounts(q);
            ShipmentTrackingChecks.check(((Number)counts.get("total")).intValue()==2,"counts are orders, not order items");
            ShipmentTrackingChecks.check(((Number)counts.get("pendingShipment")).intValue()==2,"paid included in awaiting shipment");
            Map<String,Object> sh=ShipmentTrackingChecks.row("orderId",10L,"carrierCode","yunda","carrierName","Yunda","trackingNo","QA-WAYBILL-1");orders.insertShipment(sh);
            orders.updateOrderStatus(10L,"paid","shipped","shipped_at",0);
            Long id=((Number)sh.get("shipmentId")).longValue();
            ShipmentTrackingChecks.check(tracking.claimQuery(id)==1 && tracking.claimQuery(id)==0,"atomic query rate limit");
            tracking.updateTrace(ShipmentTrackingChecks.row("shipmentId",id,"traceJson","{\"state\":\"0\",\"items\":[{\"context\":\"Arrived at test depot\",\"time\":\"2026-09-26 10:20:00\"}]}","traceState","0","traceMessage","","queried",true,"pushed",false));
            q.put("status","shipped");rows=orders.selectOrders(q);
            ShipmentTrackingChecks.check(rows.size()==2 && "Arrived at test depot".equals(rows.get(0).get("latestTrace")),"shipped list includes real cached summary, no other seller");
            ShipmentTrackingChecks.check(orders.selectOrders(ShipmentTrackingChecks.row("userId",2L,"status","shipped","limit",100)).size()==2,"buyer sees own shipment");
            ShipmentTrackingChecks.check(orders.selectOrders(ShipmentTrackingChecks.row("userId",4L,"status","shipped","limit",100)).isEmpty(),"foreign buyer sees no shipment");
            tracking.updateTrace(ShipmentTrackingChecks.row("shipmentId",id,"traceMessage","temporary failure","queried",true,"pushed",false));
            ShipmentTrackingChecks.check(orders.selectShipment(10L).get("traceJson").toString().contains("Arrived"),"SQL keeps history when provider is unavailable");
            tracking.updateTrace(ShipmentTrackingChecks.row("shipmentId",id,"traceState","3","queried",false,"pushed",true));
            ShipmentTrackingChecks.check(tracking.claimQuery(id)==0,"signed shipment no longer queried");
            ShipmentTrackingChecks.check(tracking.selectDueShipments(100).isEmpty(),"signed shipment not scheduled");
        }
        System.out.println("PASS: real MySQL mapper bindings, status filters, order counts, seller/buyer scoping, shipment insert, atomic claim, cached list summary, failure preservation, signed delivery scheduler stop");
    }
}
