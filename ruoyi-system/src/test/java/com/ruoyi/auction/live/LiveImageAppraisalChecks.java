package com.ruoyi.auction.live;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import javax.imageio.ImageIO;
import com.ruoyi.common.exception.ServiceException;
import static com.ruoyi.auction.live.LiveRules.*;
import static com.ruoyi.auction.live.LiveFlowChecks.*;

/** Real isolated transactions; synthetic wallet payments only, never a provider or real customer. */
public class LiveImageAppraisalChecks {
    final LiveFlowChecks f=new LiveFlowChecks();
    LiveImageAppraisals service;LiveAppraisals reports;CommerceFeatureConfig config;LiveAgreements agreements;LiveAppraisalVoice voice;LiveAppraisalVideo video;
    String terms;
    public static void main(String[] args)throws Exception {
        if(args.length!=1||!args[0].matches("jdbc:mysql://127\\.0\\.0\\.1:33628/hanyi_live_test\\?.*"))throw new IllegalArgumentException("Isolated loopback database only");
        ((ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).setLevel(ch.qos.logback.classic.Level.WARN);
        LiveImageAppraisalChecks t=new LiveImageAppraisalChecks();t.setup(args[0]);
        t.f.tx.execute(s->{try{t.flow();return null;}catch(Exception ex){throw new IllegalStateException(ex);}finally{s.setRollbackOnly();}});
        t.concurrentDrafts();
        System.out.println("PASS image appraisal: disabled defaults, server prices, repeatable migration, concurrent draft/checkout idempotency and claim/cancel exclusion, ten original images, private unpaid/paid/assigned-expert access, private video with preserved frames, duration/size/format rejection, ownership and checkout locking, legacy audio with real FFmpeg validation, mandatory introduction and consent, immutable submitted materials, verified payment/deadline, room-end isolation, expert claim, draft secrecy, report publish settlement once, original balance refund once, legacy queue rejection; no external payments or RTC");
    }
    void setup(String url)throws Exception {
        f.setup(url);
        String sql=Files.readString(Paths.get("deploy/database/migrations/20261113-image-appraisal.sql"));
        for(int i=0;i<2;i++)for(String part:sql.split(";"))if(!part.trim().isEmpty())f.db.update(part);
        String videoSql=Files.readString(Paths.get("deploy/database/migrations/20261114-image-appraisal-video.sql"));
        for(int i=0;i<2;i++)for(String part:videoSql.split(";"))if(!part.trim().isEmpty())f.db.update(part);
        String urgentSql=Files.readString(Paths.get("deploy/database/migrations/20261116-image-appraisal-urgent.sql"));
        for(int i=0;i<2;i++)for(String part:urgentSql.split(";"))if(!part.trim().isEmpty())f.db.update(part);
        config=new CommerceFeatureConfig();config.db=f.db;agreements=new LiveAgreements();agreements.db=f.db;
        service=new LiveImageAppraisals();service.db=f.db;service.live=f.live;service.commerce=f.commerce;service.config=config;service.agreements=agreements;service.transactions=f.lifecycle.transactions;
        service.settings=new LiveImageAppraisalSettings();service.settings.db=f.db;service.settings.live=f.live;
        reports=new LiveAppraisals();reports.db=f.db;reports.live=f.live;reports.commerce=f.commerce;
        voice=new LiveAppraisalVoice();voice.db=f.db;voice.reports=reports;String ffmpeg=System.getenv("LIVE_TEST_FFMPEG");require(ffmpeg!=null&&!ffmpeg.isBlank(),"Set LIVE_TEST_FFMPEG to the local FFmpeg executable");voice.ffmpeg=ffmpeg;video=new LiveAppraisalVideo();video.db=f.db;video.reports=reports;video.ffmpeg=ffmpeg;
    }
    Map<String,Object> request(String urgency,String price,String key){return map("urgency",urgency,"price",price,"requestKey",key);}
    long draft(String token,String urgency,String price){return id(f.run(()->service.create(f.room,token,request(urgency,price,UUID.randomUUID().toString()))).get("id"));}
    void enabled(boolean enabled){Map<String,Object> c=config.read();c.put("normalPrice","10.00");c.put("urgentPrice","20.00");c.put("imageAppraisalEnabled",enabled);config.save(c,"test");}
    byte[] png(int n)throws Exception{BufferedImage p=new BufferedImage(2,2,BufferedImage.TYPE_INT_RGB);p.setRGB(0,0,n);ByteArrayOutputStream b=new ByteArrayOutputStream();ImageIO.write(p,"png",b);return b.toByteArray();}
    void materials(long eid,String token)throws Exception{reports.uploadDetail(eid,token,false,png(0));reports.describe(eid,token,map("revision",0,"introduction","合成藏品资料，不是真实鉴定"));}
    Map<String,Object> checkout(long eid,String token){return f.run(()->service.checkout(eid,token,map("accepted",true,"termsVersion",terms)));}
    Map<String,Object> document(){return map("title","测试鉴赏报告","expert","测试专家","summary","仅供测试的鉴赏意见","items",List.of());}
    Map<String,Object> publish(long eid,long revision,boolean publish){return f.run(()->reports.save(eid,f.hostToken,false,"test",map("revision",revision,"publish",publish,"document",document())));}
    void flow()throws Exception {
        for(String kind:List.of("appraisal","privacy","auction")){long did=id(agreements.draft(map("kind",kind,"title","本地测试协议","title_en","Local test terms","content","隔离环境合成协议，不用于真实交易","content_en","Isolated synthetic terms only"),"test").get("id"));agreements.publish(did,"test");}
        terms=agreements.bundle().get("version").toString();
        enabled(false);eq(service.options(f.room).get("enabled"),false);denied(()->draft(f.buyerToken,"normal","10.00"));
        enabled(true);denied(()->draft(f.buyerToken,"normal","0.01"));denied(()->draft(f.buyerToken,"invalid","10.00"));denied(()->draft(f.hostToken,"normal","10.00"));
        Map<String,Object> rates=config.read();rates.put("liveCommissionRate","11");rates.put("giftCommissionRate","12");rates.put("imageCommissionRate","13");config.save(rates,"test");
        LiveIncome income=new LiveIncome(f.db);Object ordinaryIncome=f.db.one("SELECT balance FROM auc_user WHERE user_id=?",f.host).get("balance");
        String key=UUID.randomUUID().toString();long eid=id(service.create(f.room,f.buyerToken,request("normal","10.00",key)).get("id"));
        eq(id(service.create(f.room,f.buyerToken,request("normal","10.00",key)).get("id")),eid);
        eq(draft(f.buyerToken,"normal","10.00"),eid);denied(()->service.read(eid,f.otherToken));denied(()->service.read(eid,f.hostToken));
        denied(()->reports.details(eid,f.hostToken,false));denied(()->reports.details(eid,f.otherToken,false));denied(()->reports.read(eid,f.buyerToken,false,0));
        byte[] wav=voiceChecks(eid);LiveAppraisalVideo.Clip clip=videoChecks(eid);
        denied(()->checkout(eid,f.buyerToken));reports.uploadDetail(eid,f.buyerToken,false,png(0));denied(()->checkout(eid,f.buyerToken));
        reports.describe(eid,f.buyerToken,map("revision",0,"introduction","　　"));
        denied(()->checkout(eid,f.buyerToken));
        Map<String,Object> introduction=map("revision",1,"introduction","十张原图测试");
        reports.describe(eid,f.buyerToken,introduction);
        eq(reports.describe(eid,f.buyerToken,introduction).get("introductionRevision"),2);
        denied(()->reports.describe(eid,f.buyerToken,map("revision",1,"introduction","同一旧版本的不同介绍")));
        for(int i=1;i<10;i++)reports.uploadDetail(eid,f.buyerToken,false,png(i));eq(reports.details(eid,f.buyerToken,false).get("count"),10);
        byte[] eleventh=png(11);denied(()->reports.uploadDetail(eid,f.buyerToken,false,eleventh));
        denied(()->service.checkout(eid,f.buyerToken,map("accepted",false,"termsVersion",terms)));
        denied(()->service.checkout(eid,f.buyerToken,map("accepted",true,"termsVersion","stale")));
        long oid=id(checkout(eid,f.buyerToken).get("order_id"));eq(id(checkout(eid,f.buyerToken).get("order_id")),oid);
        Map<String,Object> snapshot=f.db.one("SELECT commission_rate,commission_amount,net_amount,seller_user_id FROM auc_order_settlement WHERE order_id=?",oid);
        eq(snapshot.get("commission_rate").toString(),"13.00");eq(snapshot.get("commission_amount").toString(),"1.30");eq(snapshot.get("net_amount").toString(),"8.70");eq(id(snapshot.get("seller_user_id")),f.host);
        eq(f.entry(eid).get("status"),"payment_due");denied(()->reports.describe(eid,f.buyerToken,map("revision",2,"introduction","locked")));
        denied(()->video.save(eid,f.buyerToken,clip));denied(()->video.remove(eid,f.buyerToken));denied(()->video.read(eid,f.hostToken));
        denied(()->voice.save(eid,f.buyerToken,wav));denied(()->voice.remove(eid,f.buyerToken));denied(()->voice.read(eid,f.hostToken));
        denied(()->reports.uploadDetail(eid,f.buyerToken,false,eleventh));denied(()->service.claim(eid,f.hostToken));
        f.pay(eid,f.buyerToken);service.payments();service.payments();eq(service.read(eid,f.buyerToken).get("status"),"review_queue");require(Arrays.equals(clip.bytes,video.read(eid,f.hostToken)),"Assigned expert cannot view paid video");
        eq(f.db.count("SELECT COUNT(*) FROM auc_payment WHERE order_id=? AND status='success'",oid),1L);
        eq(f.db.one("SELECT TIMESTAMPDIFF(SECOND,e.paid_at,a.deadline_at) seconds FROM live_entry e JOIN live_image_appraisal a ON a.entry_id=e.id WHERE e.id=?",eid).get("seconds"),86400);
        eq(((List<?>)service.list(f.hostToken,"expert",1).get("rows")).size(),1);eq(((List<?>)service.list(f.otherToken,"client",1).get("rows")).size(),0);
        // #137: a paid item awaiting an expert must not block a separate submission.
        long second=draft(f.buyerToken,"normal","10.00");require(second!=eid,"Second item reused the pending appraisal");
        materials(second,f.buyerToken);long secondOrder=id(checkout(second,f.buyerToken).get("order_id"));require(secondOrder!=oid,"Separate items must have separate payment orders");
        f.pay(second,f.buyerToken);eq(service.read(second,f.buyerToken).get("status"),"review_queue");eq(service.read(eid,f.buyerToken).get("status"),"review_queue");
        eq(reports.details(eid,f.buyerToken,false).get("count"),10);eq(reports.details(second,f.buyerToken,false).get("count"),1);
        eq(((List<?>)service.list(f.hostToken,"expert",1).get("rows")).size(),2);service.cancel(second,f.buyerToken);eq(f.entry(eid).get("status"),"review_queue");
        long urgent=draft(f.otherToken,"urgent","20.00");materials(urgent,f.otherToken);checkout(urgent,f.otherToken);f.pay(urgent,f.otherToken);service.read(urgent,f.otherToken);
        f.db.update("UPDATE live_image_appraisal SET deadline_at=DATE_SUB(NOW(),INTERVAL 1 HOUR) WHERE entry_id=?",eid);
        @SuppressWarnings("unchecked") List<Map<String,Object>> queue=(List<Map<String,Object>>)service.list(f.hostToken,"expert",1).get("rows");
        eq(id(queue.get(0).get("id")),urgent);eq(id(queue.get(1).get("id")),eid);service.cancel(urgent,f.otherToken);
        eq(reports.details(eid,f.hostToken,false).get("count"),10);eq(voice.read(eid,f.hostToken).length,wav.length);denied(()->voice.read(eid,f.otherToken));denied(()->publish(eid,0,true));
        denied(()->f.action(eid,"invite"));
        service.claim(eid,f.hostToken);service.claim(eid,f.hostToken);eq(f.entry(eid).get("status"),"reviewing");denied(()->service.cancel(eid,f.buyerToken));
        publish(eid,0,false);require(!reports.read(eid,f.buyerToken,false,0).containsKey("draft"),"Draft leaked to customer");eq(reports.read(eid,f.buyerToken,false,0).get("report"),null);
        eq(f.db.count("SELECT COUNT(*) FROM live_income_ledger WHERE tx_key=?","SETTLE_"+oid),0L);
        // A room replacement must not give a new host this customer's paid private materials.
        f.db.update("UPDATE live_room SET host_user_id=? WHERE id=?",f.other,f.room);denied(()->reports.details(eid,f.otherToken,false));denied(()->voice.read(eid,f.otherToken));eq(reports.details(eid,f.hostToken,false).get("count"),10);
        publish(eid,1,true);eq(f.entry(eid).get("status"),"completed");eq(f.db.count("SELECT COUNT(*) FROM live_income_ledger WHERE tx_key=?","SETTLE_"+oid),1L);
        eq(income.balance(f.host).get("available").toString(),"8.70");eq(new java.math.BigDecimal(income.balance(f.other).get("available").toString()).signum(),0);eq(f.db.one("SELECT balance FROM auc_user WHERE user_id=?",f.host).get("balance"),ordinaryIncome);
        f.db.update("UPDATE live_room SET host_user_id=? WHERE id=?",f.host,f.room);
        denied(()->publish(eid,1,true));publish(eid,2,true);eq(f.db.count("SELECT COUNT(*) FROM live_income_ledger WHERE tx_key=?","SETTLE_"+oid),1L);eq(reports.read(eid,f.buyerToken,false,0).get("publishedVersion"),2);
        eq(income.balance(f.host).get("available").toString(),"8.70");
        Object before=f.db.one("SELECT balance FROM auc_user WHERE user_id=?",f.buyer).get("balance");
        long refund=draft(f.buyerToken,"urgent","20.00");materials(refund,f.buyerToken);checkout(refund,f.buyerToken);f.pay(refund,f.buyerToken);service.read(refund,f.buyerToken);
        eq(f.db.one("SELECT TIMESTAMPDIFF(SECOND,e.paid_at,a.deadline_at) seconds FROM live_entry e JOIN live_image_appraisal a ON a.entry_id=e.id WHERE e.id=?",refund).get("seconds"),1800);
        service.cancel(refund,f.buyerToken);service.cancel(refund,f.buyerToken);eq(f.entry(refund).get("status"),"refunded");eq(f.db.one("SELECT balance FROM auc_user WHERE user_id=?",f.buyer).get("balance"),before);eq(f.db.count("SELECT COUNT(*) FROM auc_wallet_tx WHERE tx_no=?","LIVE_REFUND_"+refund),1L);
        denied(()->service.claim(refund,f.hostToken));denied(()->reports.details(refund,f.hostToken,false));
        long unpaid=draft(f.buyerToken,"normal","10.00");materials(unpaid,f.buyerToken);checkout(unpaid,f.buyerToken);service.cancel(unpaid,f.buyerToken);eq(f.entry(unpaid).get("status"),"cancelled");
        long late=draft(f.buyerToken,"normal","10.00");materials(late,f.buyerToken);checkout(late,f.buyerToken);
        f.live.control(f.room,null,true,"test",map("action","end"));f.pay(late,f.buyerToken);service.read(late,f.buyerToken);
        f.db.update("UPDATE live_entry SET refund_due=DATE_SUB(NOW(),INTERVAL 10 MINUTE) WHERE id=?",late);f.lifecycle.advance(f.room);eq(f.entry(late).get("status"),"review_queue");
        service.claim(late,f.hostToken);publish(late,0,true);eq(f.entry(late).get("status"),"completed");eq(service.options(f.room).get("enabled"),false);
    }
    void concurrentDrafts()throws Exception {
        Map<String,Object> prior=f.db.one("SELECT * FROM auc_feature_config WHERE id=1");
        ExecutorService pool=Executors.newFixedThreadPool(2);
        try{f.run(()->{enabled(true);return null;});String key=UUID.randomUUID().toString();CountDownLatch start=new CountDownLatch(1);
            Callable<Long> action=()->{start.await();return id(f.run(()->service.create(f.room,f.buyerToken,request("normal","10.00",key))).get("id"));};
            Future<Long>a=pool.submit(action),b=pool.submit(action);start.countDown();long eid=a.get(10,TimeUnit.SECONDS);eq(eid,b.get(10,TimeUnit.SECONDS));
            eq(f.db.count("SELECT COUNT(*) FROM live_entry WHERE user_id=? AND request_key=?",f.buyer,key),1L);
            f.run(()->{for(String kind:List.of("appraisal","privacy","auction")){long did=id(agreements.draft(map("kind",kind,"title","并发测试协议","title_en","Concurrency test terms","content","隔离环境测试","content_en","Isolated test only"),"test").get("id"));agreements.publish(did,"test");}terms=agreements.bundle().get("version").toString();return null;});
            materials(eid,f.buyerToken);CountDownLatch checkoutStart=new CountDownLatch(1);
            Callable<Long> payOrder=()->{checkoutStart.await();return id(checkout(eid,f.buyerToken).get("order_id"));};
            Future<Long> c=pool.submit(payOrder),d=pool.submit(payOrder);checkoutStart.countDown();long oid=c.get(10,TimeUnit.SECONDS);eq(oid,d.get(10,TimeUnit.SECONDS));
            eq(f.db.count("SELECT COUNT(*) FROM live_entry WHERE id=? AND order_id=?",eid,oid),1L);
            f.pay(eid,f.buyerToken);f.run(()->service.read(eid,f.buyerToken));
            CountDownLatch decision=new CountDownLatch(1);
            Future<Boolean> claim=pool.submit(()->{decision.await();try{f.run(()->service.claim(eid,f.hostToken));return true;}catch(ServiceException ex){return false;}});
            Future<Boolean> cancel=pool.submit(()->{decision.await();try{f.run(()->service.cancel(eid,f.buyerToken));return true;}catch(ServiceException ex){return false;}});
            decision.countDown();boolean claimed=claim.get(10,TimeUnit.SECONDS),cancelled=cancel.get(10,TimeUnit.SECONDS);require(claimed!=cancelled,"Exactly one of claim and cancellation may succeed");
            if(claimed){publish(eid,0,true);eq(f.entry(eid).get("status"),"completed");eq(f.db.count("SELECT COUNT(*) FROM live_income_ledger WHERE tx_key=?","SETTLE_"+oid),1L);eq(f.db.count("SELECT COUNT(*) FROM auc_wallet_tx WHERE tx_no=?","LIVE_REFUND_"+eid),0L);}
            else{eq(f.entry(eid).get("status"),"refunded");eq(f.db.count("SELECT COUNT(*) FROM auc_wallet_tx WHERE tx_no=?","LIVE_REFUND_"+eid),1L);eq(f.db.count("SELECT COUNT(*) FROM live_income_ledger WHERE tx_key=?","SETTLE_"+oid),0L);}
        }finally{pool.shutdownNow();f.db.update("UPDATE auc_feature_config SET payload=?,revision=?,updated_by=? WHERE id=1",prior.get("payload"),prior.get("revision"),prior.get("updated_by"));}
    }
    byte[] voiceChecks(long eid)throws Exception {
        denied(()->voice.checkUpload(eid,f.hostToken));denied(()->voice.checkUpload(eid,f.otherToken));voice.checkUpload(eid,f.buyerToken);
        byte[] source=wav(1000);byte[] clean=voice.decode(new LivePresentationChecks.Upload("intro.wav",source));eq(LiveAppraisalVoice.duration(clean),1000);
        for(String ext:List.of("mp3","m4a","mp4","webm","ogg")){int ms=LiveAppraisalVoice.duration(voice.decode(new LivePresentationChecks.Upload("intro."+ext,encodedVoice(ext,source))));require(ms>=900&&ms<=1500,"Converted audio duration differs: "+ext);}
        eq(LiveAppraisalVoice.duration(voice.decode(new LivePresentationChecks.Upload("max.wav",wav(180000)))),180000);
        rejected(()->voice.decode(new LivePresentationChecks.Upload("long.wav",wav(181000))));
        rejected(()->voice.decode(new LivePresentationChecks.Upload("bad.wav",new byte[]{1,2,3})));
        rejected(()->voice.decode(new LivePresentationChecks.Upload("audio.m3u8",source)));
        rejected(()->voice.decode(new LivePresentationChecks.Upload("large.wav",new byte[LiveAppraisalVoice.MAX_BYTES+1])));
        rejected(()->voice.decode(new LivePresentationChecks.Upload("empty.wav",new byte[0])));
        eq(voice.save(eid,f.buyerToken,clean).get("duration_ms"),1000);require(Arrays.equals(clean,voice.read(eid,f.buyerToken)),"Private voice bytes changed");
        denied(()->voice.read(eid,f.hostToken));denied(()->voice.read(eid,f.otherToken));voice.remove(eid,f.buyerToken);denied(()->voice.read(eid,f.buyerToken));voice.save(eid,f.buyerToken,clean);eq(voice.meta(eid).get("revision"),3);
        return clean;
    }
    LiveAppraisalVideo.Clip videoChecks(long eid)throws Exception {
        byte[] source=Files.readAllBytes(Paths.get("runtime/live-presentation-20261109/fixture.mp4"));
        LiveAppraisalVideo.Clip clip=video.decode(new LivePresentationChecks.Upload("item.mp4",source));
        require(clip.duration>7000&&clip.duration<9000,"Video duration changed");
        video.checkUpload(eid,f.buyerToken);denied(()->video.checkUpload(eid,f.hostToken));denied(()->video.checkUpload(eid,f.otherToken));
        video.save(eid,f.buyerToken,clip);require(Arrays.equals(clip.bytes,video.read(eid,f.buyerToken)),"Video bytes changed");
        denied(()->video.read(eid,f.hostToken));denied(()->video.read(eid,f.otherToken));
        video.remove(eid,f.buyerToken);denied(()->video.read(eid,f.buyerToken));video.save(eid,f.buyerToken,clip);eq(video.meta(eid).get("revision"),3);
        rejected(()->video.decode(new LivePresentationChecks.Upload("fake.mp4",new byte[]{1,2,3})));
        rejected(()->video.decode(new LivePresentationChecks.Upload("audio.mp4",encodedVoice("mp4",wav(1000)))));
        rejected(()->video.decode(new LivePresentationChecks.Upload("large.mp4",new byte[LiveAppraisalVideo.MAX_BYTES+1])));
        rejected(()->video.decode(new LivePresentationChecks.Upload("playlist.m3u8",source)));
        Path longFile=Files.createTempFile("hanyi-long-video-",".mp4");
        try{Process process=new ProcessBuilder(video.ffmpeg,"-hide_banner","-loglevel","error","-nostdin","-y","-f","lavfi","-i","color=size=32x32:rate=1","-t","182","-c:v","libx264",longFile.toString()).start();require(process.waitFor(20,TimeUnit.SECONDS)&&process.exitValue()==0,"Cannot create long video");rejected(()->video.decode(new LivePresentationChecks.Upload("long.mp4",Files.readAllBytes(longFile))));}finally{Files.deleteIfExists(longFile);}
        // Decode the saved result to prove video frames survive (old audio pipeline discarded them).
        Path result=Files.createTempFile("hanyi-video-result-",".mp4");try{Files.write(result,clip.bytes);Process process=new ProcessBuilder(video.ffmpeg,"-hide_banner","-loglevel","error","-nostdin","-i",result.toString(),"-map","0:v:0","-frames:v","1","-f","null","-").start();require(process.waitFor(20,TimeUnit.SECONDS)&&process.exitValue()==0,"Converted file has no video frames");}finally{Files.deleteIfExists(result);}
        return clip;
    }
    byte[] encodedVoice(String ext,byte[] wav)throws Exception {
        Path dir=Files.createTempDirectory("hanyi-voice-check-"),source=dir.resolve("source.wav"),target=dir.resolve("encoded."+ext);
        try{Files.write(source,wav);String codec=Map.of("mp3","libmp3lame","m4a","aac","mp4","aac","webm","libopus","ogg","libvorbis").get(ext);
            Process p=new ProcessBuilder(voice.ffmpeg,"-hide_banner","-loglevel","error","-nostdin","-y","-i",source.toString(),"-c:a",codec,target.toString()).redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            try{require(p.waitFor(15,TimeUnit.SECONDS)&&p.exitValue()==0,"Cannot prepare synthetic "+ext+" audio");return Files.readAllBytes(target);}finally{if(p.isAlive())p.destroyForcibly().waitFor();}
        }finally{Files.deleteIfExists(source);Files.deleteIfExists(target);Files.deleteIfExists(dir);}
    }
    static byte[] wav(int ms){int bytes=ms*32;java.nio.ByteBuffer b=java.nio.ByteBuffer.allocate(44+bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN);b.put("RIFF".getBytes(java.nio.charset.StandardCharsets.US_ASCII)).putInt(36+bytes).put("WAVEfmt ".getBytes(java.nio.charset.StandardCharsets.US_ASCII)).putInt(16).putShort((short)1).putShort((short)1).putInt(16000).putInt(32000).putShort((short)2).putShort((short)16).put("data".getBytes(java.nio.charset.StandardCharsets.US_ASCII)).putInt(bytes);return b.array();}
    interface Checked {void run()throws Exception;}
    static void rejected(Checked c)throws Exception{try{c.run();}catch(ServiceException expected){return;}throw new AssertionError("Expected audio rejection");}
}
