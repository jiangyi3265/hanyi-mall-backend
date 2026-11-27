package com.ruoyi.auction.live;

import java.util.*;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import static com.ruoyi.auction.live.LiveRules.*;
import static com.ruoyi.auction.live.LiveFlowChecks.*;

/** Uses the same isolated real-MySQL fixture as LiveFlowChecks; rolls back record fixtures. */
public class LiveRecordsChecks {
    @SuppressWarnings("unchecked")
    static List<Map<String,Object>> rows(Map<String,Object> page){return (List<Map<String,Object>>)page.get("rows");}
    public static void main(String[] args)throws Exception {
        if(args.length!=1||!args[0].matches("jdbc:mysql://127\\.0\\.0\\.1:33628/hanyi_live_test\\?.*"))throw new IllegalArgumentException("Isolated loopback test database required");
        ((ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).setLevel(ch.qos.logback.classic.Level.WARN);
        LiveFlowChecks f=new LiveFlowChecks();f.setup(args[0]);
        LiveRecords r=new LiveRecords();r.db=f.db;r.live=f.live;
        f.tx.execute(tx->{
            String key=UUID.randomUUID().toString();long first=0;
            for(int i=0;i<227;i++){
                long eid=f.db.insert("INSERT INTO live_entry(room_id,user_id,kind,request_key,status,amount,duration_seconds,report_enabled,report,report_en,created_at,product_snapshot) VALUES(?,?,'gift',?,'completed',1,0,1,'中文说明','English report','2026-10-20 23:59:59',?)",f.room,f.buyer,key+"-"+i,"{\"name\":\"=HYPERLINK(\\\"https://invalid.example\\\")\",\"name_en\":\"Test gift\"}");
                if(i==0)first=eid;
            }
            final long eid=first;
            Map<String,String> p=new HashMap<>();p.put("roomId",String.valueOf(f.room));p.put("pageSize","100");
            Map<String,Object> page1=r.admin("entries",p);eq(page1.get("total"),227);eq(rows(page1).size(),100);
            p.put("pageNum","2");Map<String,Object> page2=r.admin("entries",p);eq(rows(page2).size(),100);
            Set<Object> ids=new HashSet<>();rows(page1).forEach(row->ids.add(row.get("id")));for(Map<String,Object> row:rows(page2))if(ids.contains(row.get("id")))throw new AssertionError("Repeated row across pages");
            p.put("pageNum","3");eq(rows(r.admin("entries",p)).size(),27);
            p.put("pageNum","1");p.put("startDate","2026-10-20");p.put("endDate","2026-10-20");eq(r.admin("entries",p).get("total"),227);
            p.put("endDate","2026-10-19");denied(()->r.admin("entries",p));p.put("endDate","2026-02-30");denied(()->r.admin("entries",p));p.put("endDate","2026-10-20");
            p.put("status","refunded");eq(r.admin("entries",p).get("total"),0);p.put("status","completed");
            p.put("kind","gift");eq(r.admin("entries",p).get("total"),227);p.put("kind","free");eq(r.admin("entries",p).get("total"),0);p.remove("kind");
            p.put("userId",String.valueOf(f.other));eq(r.admin("entries",p).get("total"),0);p.remove("userId");
            eq(r.mine(f.buyerToken,Collections.singletonMap("userId",String.valueOf(f.other))).get("total"),227);
            eq(r.mine(f.otherToken,Collections.singletonMap("userId",String.valueOf(f.buyer))).get("total"),0);
            denied(()->r.detail(f.otherToken,eid));denied(()->r.mine("invalid",Collections.emptyMap()));
            Map<String,Object> detail=r.detail(f.buyerToken,eid);eq(detail.get("report"),"中文说明");eq(detail.get("report_en"),"English report");
            if(!(detail.get("created_at") instanceof Long))throw new AssertionError("Dates must be epoch milliseconds");
            f.db.update("UPDATE live_entry SET status='cancelled' WHERE id=?",eid);eq(r.detail(f.buyerToken,eid).get("report"),null);f.db.update("UPDATE live_entry SET status='completed' WHERE id=?",eid);
            String csv=new String(r.export("entries",p,"record-check"),StandardCharsets.UTF_8);if(!csv.startsWith("\uFEFF")||!csv.contains("'=HYPERLINK")||!csv.contains("\"\"https://invalid.example\"\""))throw new AssertionError("Unsafe CSV: formula or quote");
            eq(f.db.count("SELECT COUNT(*) FROM live_audit WHERE actor='record-check' AND action='export_records'"),1);
            eq(LiveRecords.csvCell("\t=1+1"),"\"'\t=1+1\"");eq(LiveRecords.csvCell("hello,\"world\"\nnext"),"\"hello,\"\"world\"\"\nnext\"");
            denied(()->r.admin("invalid",Collections.emptyMap()));denied(()->r.admin("entries",Collections.singletonMap("pageSize","101")));denied(()->r.admin("entries",Collections.singletonMap("pageNum","0")));denied(()->r.admin("entries",Collections.singletonMap("status","completed' OR 1=1")));denied(()->r.admin("entries",Collections.singletonMap("userId","1 OR 1=1")));
            f.live.restrict(0,null,true,"record-check",map("userId",f.buyer,"muted",true,"reason","Test mute"));
            Map<String,String> restriction=new HashMap<>();restriction.put("userId",String.valueOf(f.buyer));restriction.put("roomId","0");restriction.put("active","true");eq(r.admin("restrictions",restriction).get("total"),1);
            f.live.restrict(0,null,true,"record-check",map("userId",f.buyer,"reason","Test unmute"));eq(r.admin("restrictions",restriction).get("total"),0);restriction.put("active","false");eq(r.admin("restrictions",restriction).get("total"),1);
            eq(f.db.count("SELECT COUNT(*) FROM live_audit WHERE actor='record-check' AND action='restrict' AND JSON_EXTRACT(detail,'$.muted')=false"),1);
            for(String type:Arrays.asList("rooms","refunds","relist","audit","verification"))r.admin(type,Collections.emptyMap());
            List<Object[]> extra=new ArrayList<>();for(int i=0;i<5001;i++)extra.add(new Object[]{f.room,"export-limit-check","limit_fixture"});
            f.db.jdbc.batchUpdate("INSERT INTO live_audit(room_id,actor,action,detail) VALUES(?,?,?,'{}')",extra);
            Map<String,String> export=new HashMap<>();export.put("roomId",String.valueOf(f.room));export.put("action","limit_fixture");denied(()->r.export("audit",export,"record-check"));
            tx.setRollbackOnly();return null;
        });
        System.out.println("PASS: 227-record pagination, exact filters and inclusive dates, owner isolation, report visibility, CSV escaping/formula protection, export limit, restriction release audit; synthetic record fixtures rolled back");
    }
}
