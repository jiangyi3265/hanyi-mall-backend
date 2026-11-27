package com.ruoyi.auction.live;

import java.util.*;
import static com.ruoyi.auction.live.LiveRules.*;
import static com.ruoyi.auction.live.LiveFlowChecks.*;

/** Isolated database + synthetic wallet only; never contacts a payment provider. */
public class LiveUrgentAppraisalChecks {
    public static void main(String[] args)throws Exception {
        if(args.length!=1||!args[0].matches("jdbc:mysql://127\\.0\\.0\\.1:33628/hanyi_live_test\\?.*"))throw new IllegalArgumentException("Isolated loopback database only");
        ((ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).setLevel(ch.qos.logback.classic.Level.WARN);
        LiveImageAppraisalChecks t=new LiveImageAppraisalChecks();t.setup(args[0]);
        t.f.tx.execute(tx->{try{check(t);return null;}catch(Exception ex){throw new IllegalStateException(ex);}finally{tx.setRollbackOnly();}});
        System.out.println("PASS urgent appraisal availability: repeatable migration, default-on, assigned expert/admin only, stale revision rejected, paused new submissions and old draft checkout blocked, standard unaffected, created payment order and paid claim preserved, resume, reassigned expert authorization, audit; synthetic local wallet only");
    }
    static void check(LiveImageAppraisalChecks t)throws Exception {
        LiveFlowChecks f=t.f;LiveImageAppraisalSettings settings=t.service.settings;
        for(String kind:List.of("appraisal","privacy","auction")){long did=id(t.agreements.draft(map("kind",kind,"title","加急测试协议","title_en","Local urgent terms","content","仅隔离环境合成协议","content_en","Local synthetic terms only"),"test").get("id"));t.agreements.publish(did,"test");}
        t.terms=t.agreements.bundle().get("version").toString();t.enabled(true);
        eq(t.service.options(f.room).get("urgentAccepting"),true);
        eq(settings.read(f.room,f.hostToken,false).get("editable"),true);eq(settings.read(f.room,f.buyerToken,false).get("editable"),false);
        denied(()->settings.save(f.room,f.buyerToken,false,"",map("urgentAccepting",false,"revision",0)));
        denied(()->settings.save(f.room,f.otherToken,false,"",map("urgentAccepting",false,"revision",0)));
        denied(()->settings.save(f.room,null,false,"",map("urgentAccepting",false,"revision",0)));
        denied(()->settings.save(f.room,f.hostToken,false,"",map("urgentAccepting","false","revision",0)));
        long oldDraft=t.draft(f.buyerToken,"urgent","20.00");t.materials(oldDraft,f.buyerToken);
        long accepted=t.draft(f.otherToken,"urgent","20.00");t.materials(accepted,f.otherToken);long order=id(t.checkout(accepted,f.otherToken).get("order_id"));
        settings.save(f.room,f.hostToken,false,"",map("urgentAccepting",false,"revision",0));
        eq(t.service.options(f.room).get("enabled"),true);eq(t.service.options(f.room).get("urgentAccepting"),false);
        eq(t.service.read(oldDraft,f.buyerToken).get("urgentAccepting"),false);
        denied(()->t.checkout(oldDraft,f.buyerToken));eq(f.entry(oldDraft).get("status"),"draft");
        eq(f.db.count("SELECT COUNT(*) FROM auc_order WHERE order_id=?",order),1L);
        // A submitted payment order remains a promise: closing intake must not strand its payer.
        eq(id(t.checkout(accepted,f.otherToken).get("order_id")),order);f.pay(accepted,f.otherToken);
        eq(t.service.read(accepted,f.otherToken).get("status"),"review_queue");
        t.service.claim(accepted,f.hostToken);eq(f.entry(accepted).get("status"),"reviewing");
        denied(()->t.draft(f.otherToken,"urgent","20.00"));
        long standard=t.draft(f.otherToken,"normal","10.00");t.materials(standard,f.otherToken);t.checkout(standard,f.otherToken);
        eq(f.entry(standard).get("status"),"payment_due");
        denied(()->settings.save(f.room,f.hostToken,false,"",map("urgentAccepting",true,"revision",0)));
        eq(settings.read(f.room,f.hostToken,false).get("urgentAccepting"),false);
        settings.save(f.room,null,true,"test-admin",map("urgentAccepting",true,"revision",1));
        eq(t.service.options(f.room).get("urgentAccepting"),true);t.checkout(oldDraft,f.buyerToken);eq(f.entry(oldDraft).get("status"),"payment_due");
        f.db.update("UPDATE live_room SET host_user_id=? WHERE id=?",f.other,f.room);
        denied(()->settings.save(f.room,f.hostToken,false,"",map("urgentAccepting",false,"revision",2)));
        settings.save(f.room,f.otherToken,false,"",map("urgentAccepting",false,"revision",2));
        eq(f.db.count("SELECT COUNT(*) FROM live_audit WHERE room_id=? AND action='image_appraisal_urgent_setting'",f.room),3L);
    }
}
