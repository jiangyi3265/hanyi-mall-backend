package com.ruoyi.auction.live;

import java.util.*;
import static com.ruoyi.auction.live.LiveRules.*;
import static com.ruoyi.auction.live.LiveFlowChecks.*;

/** Isolated synthetic orders only. The controller separately requires auction:live:manage. */
public class LiveImageAppraisalAdminChecks {
    public static void main(String[] args)throws Exception {
        if(args.length!=1||!args[0].matches("jdbc:mysql://127\\.0\\.0\\.1:33628/hanyi_live_test\\?.*"))throw new IllegalArgumentException("Isolated loopback database only");
        ((ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).setLevel(ch.qos.logback.classic.Level.WARN);
        LiveImageAppraisalChecks t=new LiveImageAppraisalChecks();t.setup(args[0]);
        t.f.tx.execute(s->{try{flow(t);return null;}catch(Exception e){throw new IllegalStateException(e);}finally{s.setRollbackOnly();}});
        System.out.println("PASS admin image appraisal: paid queue claim, late payment reconciliation, idempotent claim audit, immutable expert assignment, private materials, admin report draft/publish, customer delivery, version conflicts, settlement once, unpaid/refunded/non-image orders and unrelated H5 users rejected; synthetic local orders only");
    }
    static void flow(LiveImageAppraisalChecks t)throws Exception {
        LiveFlowChecks f=t.f;
        for(String kind:List.of("appraisal","privacy","auction")){long did=id(t.agreements.draft(map("kind",kind,"title","本地测试协议","title_en","Local terms","content","隔离环境合成协议","content_en","Synthetic local terms"),"test").get("id"));t.agreements.publish(did,"test");}
        t.terms=t.agreements.bundle().get("version").toString();t.enabled(true);
        LiveImageAppraisalAdmin admin=new LiveImageAppraisalAdmin();admin.db=f.db;admin.images=t.service;admin.reports=t.reports;admin.commerce=f.commerce;admin.live=f.live;
        long eid=t.draft(f.buyerToken,"normal","10.00");t.materials(eid,f.buyerToken);
        denied(()->admin.claim(eid,"admin-test"));
        long oid=id(t.checkout(eid,f.buyerToken).get("order_id"));denied(()->admin.claim(eid,"admin-test"));
        denied(()->t.reports.save(eid,null,true,"admin-test",map("revision",0,"publish",true,"document",t.document())));
        f.pay(eid,f.buyerToken);
        // Payment may have arrived before the background reconciler; admin reads/claims must reconcile safely.
        eq(admin.claim(eid,"admin-test").get("status"),"reviewing");admin.claim(eid,"admin-test");
        eq(f.db.count("SELECT COUNT(*) FROM live_audit WHERE action='image_appraisal_admin_claim' AND subject_id=? AND actor='admin-test'",eid),1L);
        eq(id(f.db.one("SELECT expert_user_id FROM live_image_appraisal WHERE entry_id=?",eid).get("expert_user_id")),f.host);
        eq(t.reports.details(eid,null,true).get("count"),1);eq(admin.read(eid).get("status"),"reviewing");
        @SuppressWarnings("unchecked") List<Map<String,Object>> rows=(List<Map<String,Object>>)admin.list("pending",1).get("rows");require(rows.stream().anyMatch(r->id(r.get("id"))==eid),"Paid order missing from admin work queue");
        denied(()->admin.list("bad-status",1));denied(()->admin.list("all",0));
        denied(()->t.service.claim(eid,f.otherToken));denied(()->t.reports.details(eid,f.otherToken,false));
        denied(()->t.reports.save(eid,f.otherToken,false,"user:"+f.other,map("revision",0,"publish",true,"document",t.document())));
        // Private source media remains authenticated rather than using a public profile URL.
        byte[] video={1,2,3},voice={4,5,6};
        f.db.update("INSERT INTO live_image_appraisal_video(entry_id,duration_ms,video_bytes) VALUES(?,1000,?)",eid,video);
        f.db.update("INSERT INTO live_image_appraisal_voice(entry_id,duration_ms,voice_bytes) VALUES(?,1000,?)",eid,voice);
        require(Arrays.equals(admin.video(eid),video)&&Arrays.equals(admin.voice(eid),voice),"Admin media reads failed");
        denied(()->t.video.read(eid,f.otherToken));denied(()->t.voice.read(eid,f.otherToken));
        t.reports.save(eid,null,true,"admin-test",map("revision",0,"publish",false,"document",t.document()));
        Map<String,Object> client=t.reports.read(eid,f.buyerToken,false,0);eq(client.get("report"),null);require(!client.containsKey("draft"),"Admin draft leaked to customer");
        t.reports.save(eid,null,true,"admin-test",map("revision",1,"publish",true,"document",t.document()));
        eq(f.entry(eid).get("status"),"completed");eq(t.reports.read(eid,f.buyerToken,false,0).get("publishedVersion"),1);
        eq(f.db.count("SELECT COUNT(*) FROM live_income_ledger WHERE tx_key=?","SETTLE_"+oid),1L);
        denied(()->t.reports.save(eid,null,true,"admin-test",map("revision",1,"publish",true,"document",t.document())));
        t.reports.save(eid,null,true,"admin-test",map("revision",2,"publish",true,"document",t.document()));
        eq(f.db.count("SELECT COUNT(*) FROM live_income_ledger WHERE tx_key=?","SETTLE_"+oid),1L);
        eq(f.db.count("SELECT COUNT(*) FROM live_audit WHERE action='report_publish' AND subject_id=? AND actor='admin-test'",eid),2L);
        long refund=t.draft(f.buyerToken,"normal","10.00");t.materials(refund,f.buyerToken);t.checkout(refund,f.buyerToken);f.pay(refund,f.buyerToken);t.service.read(refund,f.buyerToken);t.service.cancel(refund,f.buyerToken);
        denied(()->admin.claim(refund,"admin-test"));denied(()->t.reports.save(refund,null,true,"admin-test",map("revision",0,"publish",true,"document",t.document())));
        f.db.update("UPDATE live_entry SET status='refunding' WHERE id=?",refund);
        @SuppressWarnings("unchecked") List<Map<String,Object>> refunding=(List<Map<String,Object>>)admin.list("refunding",1).get("rows");require(refunding.stream().anyMatch(r->id(r.get("id"))==refund),"Refund-in-progress filter omitted the order");denied(()->admin.claim(refund,"admin-test"));
        long nonImage=id(f.apply(f.otherToken,"free",null,null).get("id"));denied(()->admin.claim(nonImage,"admin-test"));
        denied(()->admin.read(-1));
    }
}
