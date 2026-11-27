package com.ruoyi.auction.live;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import javax.imageio.ImageIO;
import com.alibaba.fastjson2.JSON;
import com.ruoyi.common.exception.ServiceException;
import static com.ruoyi.auction.live.LiveFlowChecks.*;
import static com.ruoyi.auction.live.LiveRules.*;

/** Private material and report checks confined to synthetic loopback data. */
public final class LiveAppraisalExchangeChecks {
    private static final String WORD_NS="http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    private static final byte[] PNG=java.util.Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZkAAAAASUVORK5CYII=");
    private final LiveFlowChecks f=new LiveFlowChecks();
    private LiveAppraisals reports;
    private byte[] word;

    public static void main(String[] args) throws Exception {
        if(args.length!=1||!args[0].matches("jdbc:mysql://127\\.0\\.0\\.1:33628/hanyi_live_test\\?.*"))
            throw new IllegalArgumentException("Only isolated loopback:33628/hanyi_live_test is permitted");
        ((ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).setLevel(ch.qos.logback.classic.Level.WARN);
        LiveAppraisalExchangeChecks test=new LiveAppraisalExchangeChecks();
        test.documentSafety();
        test.f.setup(args[0]);
        test.reports=new LiveAppraisals();test.reports.db=test.f.db;test.reports.live=test.f.live;
        test.f.tx.execute(status->{
            try {test.detailsAndReports();test.singleItemAndSignatures();return null;}
            catch(Exception ex) {throw new IllegalStateException(ex);}
            finally {status.setRollbackOnly();}
        });
        test.concurrentDetailUploads();
        System.out.println("PASS: active caller-only JPEG/PNG detail uploads, ten-image concurrent limit, private owner/host/admin reads, cross-room isolation, real free/paid report eligibility, customer draft isolation, immutable published Word attachments, safe DOCX exports and malicious ZIP/XML/macro/external-reference/size rejection; synthetic local data only");
    }

    private long connect(String token,String kind) {
        long entry=id(f.apply(token,kind,"paid".equals(kind)?f.tier:null,"paid".equals(kind)?"19.90":null).get("id"));
        if("paid".equals(kind))f.pay(entry,token);
        f.action(entry,"invite");f.cloud(entry);
        f.run(()->{f.live.connected(f.room,entry,token);f.live.connected(f.room,entry,f.hostToken);return null;});
        eq(f.entry(entry).get("status"),"connected");
        return entry;
    }

    private long upload(long entry,String token,byte[] bytes) {
        Map<String,Object> result=f.run(()->reports.uploadDetail(entry,token,false,bytes));
        List<?> images=(List<?>)result.get("images");
        return id(((Map<?,?>)images.get(images.size()-1)).get("id"));
    }

    private long syntheticEntry(String kind,String status,boolean connected,boolean legacy) {
        long user=f.user("合成鉴宝用户");
        long entry=f.db.insert("INSERT INTO live_entry(room_id,user_id,kind,request_key,status,duration_seconds,report_enabled) VALUES(?,?,?,?,?,60,?)",
            f.room,user,kind,UUID.randomUUID().toString(),status,legacy);
        if(connected)f.db.update("UPDATE live_entry SET connected_at=CURRENT_TIMESTAMP(3) WHERE id=?",entry);
        return entry;
    }

    private void detailsAndReports() throws Exception {
        long waiting=id(f.apply(f.buyerToken,"free",null,null).get("id"));
        denied(()->reports.uploadDetail(waiting,f.buyerToken,false,PNG));
        denied(()->reports.read(waiting,f.hostToken,false,0));
        f.action(waiting,"invite");
        denied(()->reports.uploadDetail(waiting,f.buyerToken,false,PNG));
        f.cloud(waiting);
        f.live.connected(f.room,waiting,f.buyerToken);f.live.connected(f.room,waiting,f.hostToken);
        eq(f.entry(waiting).get("status"),"connected");
        long entry=waiting;
        eq(reports.details(entry,f.buyerToken,false).get("canDescribe"),true);
        reports.describe(entry,f.buyerToken,map("revision",0,"introduction","传承藏品，请结合底足细节观察。"));
        eq(reports.details(entry,f.hostToken,false).get("introduction"),"传承藏品，请结合底足细节观察。");
        eq(reports.details(entry,null,true).get("introductionRevision"),1L);
        denied(()->reports.describe(entry,f.buyerToken,map("revision",0,"introduction","stale")));
        denied(()->reports.describe(entry,f.hostToken,map("revision",1,"introduction","host cannot overwrite client")));
        denied(()->reports.describe(entry,f.otherToken,map("revision",1,"introduction","foreign client")));
        denied(()->reports.describe(entry,f.buyerToken,map("revision",1,"introduction","x".repeat(4001))));
        eq(reports.details(entry,f.buyerToken,false).get("canUpload"),true);
        denied(()->reports.uploadDetail(entry,f.hostToken,false,PNG));
        denied(()->reports.uploadDetail(entry,null,true,PNG));
        denied(()->reports.uploadDetail(entry,f.otherToken,false,PNG));
        denied(()->reports.uploadDetail(entry,f.buyerToken,false,new byte[0]));
        denied(()->reports.uploadDetail(entry,f.buyerToken,false,new byte[10*1024*1024+1]));
        denied(()->reports.uploadDetail(entry,f.buyerToken,false,"not an image".getBytes(StandardCharsets.UTF_8)));
        denied(()->reports.uploadDetail(entry,f.buyerToken,false,Arrays.copyOf(PNG,32)));
        byte[] hugePixels=PNG.clone();
        java.nio.ByteBuffer.wrap(hugePixels,16,8).putInt(8000).putInt(8000);
        java.util.zip.CRC32 crc=new java.util.zip.CRC32();crc.update(hugePixels,12,17);
        java.nio.ByteBuffer.wrap(hugePixels,29,4).putInt((int)crc.getValue());
        denied(()->reports.uploadDetail(entry,f.buyerToken,false,hugePixels));
        BufferedImage pixel=new BufferedImage(2,2,BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream bmp=new ByteArrayOutputStream();ImageIO.write(pixel,"bmp",bmp);
        denied(()->reports.uploadDetail(entry,f.buyerToken,false,bmp.toByteArray()));
        ByteArrayOutputStream jpeg=new ByteArrayOutputStream();ImageIO.write(pixel,"jpeg",jpeg);
        long image=upload(entry,f.buyerToken,PNG);
        reports.uploadDetail(entry,f.buyerToken,false,PNG);
        eq(reports.details(entry,f.buyerToken,false).get("count"),1);
        long jpegImage=upload(entry,f.buyerToken,jpeg.toByteArray());
        eq(reports.detailImage(entry,jpegImage,f.hostToken,false).get("mime_type"),"image/jpeg");
        for(String token:new String[]{f.buyerToken,f.hostToken})
            require(Arrays.equals(PNG,(byte[])reports.detailImage(entry,image,token,false).get("image_bytes")),"Authorized detail image bytes changed");
        require(Arrays.equals(PNG,(byte[])reports.detailImage(entry,image,null,true).get("image_bytes")),"Admin could not read private detail image");
        f.live.saveRoom(null,map("title","其他专家房间","title_en","Another expert room","mode","appraisal","host_user_id",f.other),"test");
        denied(()->reports.details(entry,f.otherToken,false));
        denied(()->reports.detailImage(entry,image,f.otherToken,false));
        denied(()->reports.detailImage(entry,image,null,false));
        denied(()->reports.detailImage(entry,Long.MAX_VALUE,f.hostToken,false));
        Map<String,Object> metadata=reports.details(entry,f.hostToken,false);
        require(!JSON.toJSONString(metadata).contains("image_bytes"),"Binary image content leaked in metadata");
        f.db.update("UPDATE live_room SET active_entry_id=NULL WHERE id=?",f.room);
        denied(()->reports.uploadDetail(entry,f.buyerToken,false,PNG));
        f.db.update("UPDATE live_room SET active_entry_id=? WHERE id=?",entry,f.room);

        // A camera original between 2 MB and 10 MB must remain usable for close inspection.
        BufferedImage noise=new BufferedImage(1000,1000,BufferedImage.TYPE_INT_RGB);
        Random random=new Random(17);
        for(int y=0;y<1000;y++)for(int x=0;x<1000;x++)noise.setRGB(x,y,random.nextInt());
        ByteArrayOutputStream largePng=new ByteArrayOutputStream();ImageIO.write(noise,"png",largePng);
        require(largePng.size()>2*1024*1024&&largePng.size()<10*1024*1024,"Detail fixture must exercise the larger limit");
        upload(entry,f.buyerToken,largePng.toByteArray());
        for(int i=3;i<10;i++)upload(entry,f.buyerToken,png(i));
        eq(reports.details(entry,f.buyerToken,false).get("count"),10);
        eq(reports.details(entry,f.buyerToken,false).get("canUpload"),false);
        denied(()->reports.uploadDetail(entry,f.buyerToken,false,png(100)));
        reports.uploadDetail(entry,f.buyerToken,false,PNG);
        eq(reports.details(entry,f.buyerToken,false).get("count"),10);
        require(reports.read(entry,f.hostToken,false,0).containsKey("draft"),"Connected free appraisal cannot receive report");
        eq(reports.details(entry,f.buyerToken,false).get("canDescribe"),true);
        reports.describe(entry,f.buyerToken,map("revision",1,"introduction","已上传十张图片，补充介绍仍可保存。"));
        attachments(entry);
        f.action(entry,"hangup");
        denied(()->reports.describe(entry,f.buyerToken,map("revision",2,"introduction","ended")));
        eq(reports.details(entry,f.hostToken,false).get("introduction"),"已上传十张图片，补充介绍仍可保存。");
        denied(()->reports.uploadDetail(entry,f.buyerToken,false,PNG));
        eq(reports.read(entry,f.buyerToken,false,0).get("publishedVersion"),2);
        eq(reports.details(entry,f.buyerToken,false).get("count"),10);

        long paid=connect(f.otherToken,"paid");
        require(reports.read(paid,f.hostToken,false,0).containsKey("draft"),"Connected paid report unavailable");
        denied(()->reports.detailImage(paid,image,f.hostToken,false));
        denied(()->reports.document(paid,1,f.otherToken,false));
        f.action(paid,"hangup");
        require(reports.read(paid,f.hostToken,false,0).containsKey("draft"),"Completed paid report unavailable");
        long neverConnected=syntheticEntry("free","completed",false,false);
        denied(()->reports.read(neverConnected,f.hostToken,false,0));
        denied(()->reports.uploadDocument(neverConnected,f.hostToken,false,"test","opinion.docx",word));
        long fakeConnected=syntheticEntry("paid","connected",false,false);
        denied(()->reports.read(fakeConnected,f.hostToken,false,0));
        long gift=syntheticEntry("gift","completed",true,true);
        denied(()->reports.read(gift,f.hostToken,false,0));
        denied(()->reports.details(gift,f.hostToken,false));
        denied(()->reports.uploadDocument(gift,f.hostToken,false,"test","gift.docx",word));
        long legacy=syntheticEntry("paid","completed",false,true);
        require(reports.read(legacy,f.hostToken,false,0).containsKey("draft"),"Legacy completed report entitlement lost");
        reports.save(legacy,f.hostToken,false,"host",map("revision",0,"publish",true,"document",map("title","中文文字评语","expert","本场专家","summary","仅填写文字评语，无需重复逐件表格。")));
        eq(reports.read(legacy,f.hostToken,false,0).get("publishedVersion"),1);
        Map<String,Object> itemOnly=map("title","茶盏","images",Collections.emptyList());
        Map<String,Object> simplified=map("title","鉴赏报告","expert","本场专家","items",Collections.singletonList(itemOnly));
        reports.validate(legacy,simplified,false,1);
        denied(()->reports.validate(legacy,simplified,true,1));
        simplified.put("summary","胎质细密");simplified.put("summary_en","Fine-grained body");
        reports.save(legacy,f.hostToken,false,"host",map("revision",1,"publish",true,"document",simplified));
        String newHtml=new String(reports.export(legacy,2,f.hostToken,false),StandardCharsets.UTF_8);
        String newWord=String.valueOf(LiveAppraisalDocuments.validate(reports.exportWord(legacy,2,f.hostToken,false)).get("text"));
        require(newHtml.contains("胎质细密")&&newHtml.contains("Fine-grained body")&&!newHtml.contains("鉴宝意见 / Opinion"),"HTML lost the single appraisal or emitted an empty item opinion");
        require(newWord.contains("胎质细密")&&newWord.contains("Fine-grained body")&&!newWord.contains("鉴定评语 / Opinion"),"Word lost the single appraisal or emitted an empty item opinion");
        eq(reports.read(legacy,f.hostToken,false,1).get("selectedVersion"),1);
        simplified.remove("summary");simplified.remove("summary_en");itemOnly.put("conclusion","旧版逐件意见");
        reports.validate(legacy,simplified,true,1);
        List<?> listed=(List<?>)reports.list(f.room,f.hostToken,1).get("rows");
        String listing=JSON.toJSONString(listed);
        require(listing.contains("\"entryId\":"+entry)&&listing.contains("\"entryId\":"+paid),"Actual free and paid calls missing from report list");
        denied(()->reports.list(f.room,f.otherToken,1));
    }

    private void singleItemAndSignatures() {
        f.db.update("UPDATE auc_user SET real_name=?,nickname=? WHERE user_id=?","连麦专家","直播昵称",f.host);
        f.db.update("UPDATE auc_user SET real_name=?,nickname=? WHERE user_id=?","图文专家","接单昵称",f.other);
        long call=syntheticEntry("free","completed",true,true);
        Map<?,?> draft=(Map<?,?>)reports.read(call,f.hostToken,false,0).get("draft");
        eq(draft.get("expert"),"连麦专家");
        long image=syntheticEntry("image","reviewing",false,true);
        f.db.update("INSERT INTO live_image_appraisal(entry_id,expert_user_id,urgency,response_seconds) VALUES(?,?,?,?)",image,f.other,"normal",86400);
        eq(((Map<?,?>)reports.read(image,null,true,0).get("draft")).get("expert"),"图文专家");
        eq(((Map<?,?>)reports.read(image,f.otherToken,false,0).get("draft")).get("expert"),"图文专家");
        denied(()->reports.read(image,f.hostToken,false,0));
        f.db.update("UPDATE auc_user SET real_name=NULL WHERE user_id=?",f.other);
        eq(((Map<?,?>)reports.read(image,null,true,0).get("draft")).get("expert"),"接单昵称");
        f.db.update("UPDATE auc_user SET nickname='' WHERE user_id=?",f.other);
        eq(((Map<?,?>)reports.read(image,null,true,0).get("draft")).get("expert"),"");
        Map<String,Object> single=report("单件",Collections.singletonList(map("title","瓷盘","images",Collections.emptyList())));
        single.remove("expert");
        Map<String,Object> two=report("旧两件",Arrays.asList(map("title","玉器","images",Collections.emptyList()),map("title","茶盏","images",Collections.emptyList())));
        denied(()->reports.save(call,null,true,"operator",map("document",two,"revision",0)));
        denied(()->reports.save(call,null,true,"operator",map("document",two,"revision",0,"publish",true)));
        Map<?,?> publication=(Map<?,?>)reports.save(call,null,true,"operator",map("document",single,"revision",0,"publish",true)).get("report");
        eq(publication.get("expert"),"连麦专家");
        f.db.update("UPDATE auc_user SET real_name='新署名' WHERE user_id=?",f.host);
        eq(((Map<?,?>)reports.read(call,null,true,0).get("draft")).get("expert"),"连麦专家");
        eq(((Map<?,?>)reports.read(call,null,true,1).get("report")).get("expert"),"连麦专家");
        // Simulate a draft saved by the previous editor and revise it without losing either item.
        two.put("expert","原有手填署名");
        f.db.update("UPDATE live_appraisal_report SET draft_json=? WHERE entry_id=?",JSON.toJSONString(two),call);
        Map<?,?> old=(Map<?,?>)reports.read(call,null,true,0).get("draft");
        eq(((List<?>)old.get("items")).size(),2);
        eq(old.get("expert"),"原有手填署名");
        Map<String,Object> three=new LinkedHashMap<>(two);
        three.put("items",Collections.nCopies(3,map("title","测试","images",Collections.emptyList())));
        denied(()->reports.save(call,null,true,"operator",map("document",three,"revision",1)));
        two.remove("expert");
        Map<?,?> revised=(Map<?,?>)reports.save(call,null,true,"operator",map("document",two,"revision",1,"publish",true)).get("report");
        eq(((List<?>)revised.get("items")).size(),2);
        eq(revised.get("expert"),"原有手填署名");
        String exported=new String(reports.export(call,2,f.hostToken,false),StandardCharsets.UTF_8);
        require(exported.contains("原有手填署名")&&exported.contains("玉器")&&exported.contains("茶盏"),"Legacy report lost its signature or items");
        single.put("expert","手填专家");
        eq(((Map<?,?>)reports.save(image,null,true,"operator",map("document",single,"revision",0)).get("draft")).get("expert"),"手填专家");
    }

    private void attachments(long entry) {
        denied(()->reports.uploadDocument(entry,f.buyerToken,false,"buyer","opinion.docx",word));
        denied(()->reports.uploadDocument(entry,f.otherToken,false,"other-host","opinion.docx",word));
        denied(()->reports.uploadDocument(entry,f.hostToken,false,"host","opinion.doc",word));
        denied(()->reports.uploadDocument(entry,f.hostToken,false,"host","opinion.docx",new byte[10*1024*1024+1]));
        Map<String,Object> uploaded=reports.uploadDocument(entry,f.hostToken,false,"host","../../bad\r\nname.docx",word);
        long document=id(uploaded.get("documentId"));
        eq(reports.uploadDocument(entry,f.hostToken,false,"host","duplicate.docx",word).get("documentId"),document);
        eq(uploaded.get("filename"),"appraisal-"+entry+".docx");
        require(Arrays.equals(word,(byte[])reports.document(entry,document,f.hostToken,false).get("document_bytes")),"Uploaded document bytes changed");
        reports.document(entry,document,null,true);
        denied(()->reports.document(entry,document,f.buyerToken,false));
        denied(()->reports.document(entry,document,f.otherToken,false));
        long certificate=reports.upload(entry,f.hostToken,false,"host",PNG);
        Map<String,Object> item=map("title","测试器物","material","陶瓷","dimensions","15 cm × 20 cm","weight","300 g","era","待实物复核","condition","轻微老残","craft","青花线条","description","细节说明","conclusion","参考意见","images",Collections.emptyList());
        Map<String,Object> doc=report("初版",Collections.singletonList(item));doc.put("documentId",document);doc.put("issuer","海南翰艺电子科技有限公司");doc.put("certificates",Collections.singletonList(certificate));
        doc.put("reportNumber","FORGED");doc.put("issuedDate","1900-01-01");
        Map<String,Object> excessive=new LinkedHashMap<>(doc);excessive.put("certificates",Collections.nCopies(11,certificate));denied(()->reports.validate(entry,excessive,true,1));
        excessive.put("certificates",Arrays.asList(certificate,certificate));denied(()->reports.validate(entry,excessive,true,1));
        denied(()->reports.image(entry,certificate,f.buyerToken,false));
        Map<String,Object> payload=map("revision",0,"document",doc,"publish",false);
        reports.save(entry,f.hostToken,false,"host",payload);
        Map<String,Object> customer=reports.read(entry,f.buyerToken,false,0);
        eq(customer.get("report"),null);require(!customer.containsKey("draft"),"Customer read a private draft");
        denied(()->reports.document(entry,document,f.buyerToken,false));
        denied(()->reports.exportWord(entry,0,f.buyerToken,false));
        payload.put("revision",1);payload.put("publish",true);
        denied(()->reports.save(entry,f.buyerToken,false,"buyer",payload));
        reports.save(entry,f.hostToken,false,"host",payload);
        eq(reports.read(entry,f.buyerToken,false,0).get("publishedVersion"),1);
        LiveReportImagesChecks.check(reports,entry,f.buyerToken,f.hostToken,f.otherToken);
        require(Arrays.equals(word,(byte[])reports.document(entry,document,f.buyerToken,false).get("document_bytes")),"Published attachment unavailable to owner");
        reports.image(entry,certificate,f.buyerToken,false);
        denied(()->reports.image(entry,certificate,f.otherToken,false));
        Map<?,?> published=(Map<?,?>)reports.read(entry,f.buyerToken,false,1).get("report");
        eq(published.get("reportNumber"),"HY-JD-"+entry+"-V1");require(!"1900-01-01".equals(published.get("issuedDate")),"Client supplied issue date was trusted");
        String original=JSON.toJSONString(published);
        String exported=String.valueOf(LiveAppraisalDocuments.validate(reports.exportWord(entry,1,f.buyerToken,false)).get("text"));
        require(exported.contains("初版")&&exported.contains(LiveAppraisalDocuments.DISCLAIMER),"Word export lost report text or disclaimer");
        require(exported.contains("陶瓷")&&exported.contains("青花线条")&&exported.contains("HY-JD-"+entry+"-V1")&&exported.contains("证书图片")&&exported.contains("海南翰艺电子科技有限公司"),"Structured report fields missing from Word");
        require(zipHas(reports.exportWord(entry,1,f.buyerToken,false),"word/media/image1.png"),"Certificate not embedded in Word");
        String html=new String(reports.export(entry,1,f.buyerToken,false),StandardCharsets.UTF_8);
        require(html.contains("陶瓷")&&html.contains("Certificate image")&&html.contains("不具备司法鉴定效力"),"HTML export differs from report");
        require(html.contains("参考意见")&&exported.contains("参考意见"),"Legacy item opinion missing from HTML or Word");
        byte[] secondWord=LiveAppraisalDocuments.export(report("第二份专家意见",Collections.emptyList()),entry,2,Collections.emptyList());
        Map<String,Object> second=reports.uploadDocument(entry,null,true,"admin","second.docx",secondWord);
        long next=id(second.get("documentId"));
        require(next!=document,"Different original Word attachments unexpectedly share a document id");
        doc.put("title","第二版");doc.put("documentId",next);doc.put("certificates",Collections.emptyList());
        payload.put("revision",2);payload.put("publish",false);
        reports.save(entry,null,true,"admin",payload);
        denied(()->reports.document(entry,next,f.buyerToken,false));
        eq(JSON.toJSONString(reports.read(entry,f.buyerToken,false,1).get("report")),original);
        payload.put("revision",3);payload.put("publish",true);
        reports.save(entry,null,true,"admin",payload);
        eq(reports.read(entry,f.buyerToken,false,0).get("publishedVersion"),2);
        eq(JSON.toJSONString(reports.read(entry,f.buyerToken,false,1).get("report")),original);
        reports.document(entry,document,f.buyerToken,false);reports.document(entry,next,f.buyerToken,false);
        denied(()->reports.save(entry,f.hostToken,false,"host",payload));
        denied(()->reports.read(entry,f.buyerToken,false,99));
        denied(()->reports.exportWord(entry,1,f.otherToken,false));
        long unrelated=syntheticEntry("paid","completed",true,false);
        Map<String,Object> stolen=report("跨申请附件",Collections.emptyList());stolen.put("documentId",document);
        denied(()->reports.save(unrelated,f.hostToken,false,"host",map("revision",0,"document",stolen,"publish",true)));
        denied(()->reports.document(unrelated,document,f.hostToken,false));
        stolen.remove("documentId");stolen.put("certificates",Collections.singletonList(certificate));
        denied(()->reports.validate(unrelated,stolen,true,1));
        reports.image(entry,certificate,f.buyerToken,false);
    }

    private static boolean zipHas(byte[] bytes,String name){try(ZipInputStream zip=new ZipInputStream(new ByteArrayInputStream(bytes))){ZipEntry e;while((e=zip.getNextEntry())!=null)if(name.equals(e.getName()))return true;return false;}catch(Exception ex){throw new IllegalStateException(ex);}}

    private void concurrentDetailUploads() throws Exception {
        long entry=connect(f.buyerToken,"free");
        try {
            ExecutorService documentWorkers=Executors.newFixedThreadPool(2);
            CountDownLatch documentStart=new CountDownLatch(1);List<Future<Long>> documents=new ArrayList<>();
            try {
                for(int i=0;i<2;i++)documents.add(documentWorkers.submit(()->{
                    documentStart.await();
                    return id(f.run(()->reports.uploadDocument(entry,f.hostToken,false,"host","retry.docx",word)).get("documentId"));
                }));
                documentStart.countDown();
                eq(documents.get(0).get(20,TimeUnit.SECONDS),documents.get(1).get(20,TimeUnit.SECONDS));
                eq(f.db.count("SELECT COUNT(*) FROM live_appraisal_document WHERE entry_id=?",entry),1);
            } finally {documentWorkers.shutdownNow();}
            for(int i=0;i<9;i++)upload(entry,f.buyerToken,png(i));
            ExecutorService workers=Executors.newFixedThreadPool(2);
            CountDownLatch start=new CountDownLatch(1);List<Future<Boolean>> attempts=new ArrayList<>();
            try {
                for(int i=0;i<2;i++) {
                    final byte[] nextImage=png(20+i);
                    attempts.add(workers.submit(()->{
                    start.await();
                    try {upload(entry,f.buyerToken,nextImage);return true;}
                    catch(ServiceException expected) {return false;}
                    }));
                }
                start.countDown();int accepted=0;
                for(Future<Boolean> attempt:attempts)if(attempt.get(20,TimeUnit.SECONDS))accepted++;
                eq(accepted,1);eq(reports.details(entry,f.buyerToken,false).get("count"),10);
            } finally {workers.shutdownNow();}
        } finally {
            f.action(entry,"hangup");
            f.db.update("DELETE FROM live_appraisal_detail_image WHERE entry_id=?",entry);
            f.db.update("DELETE FROM live_appraisal_document WHERE entry_id=?",entry);
        }
    }

    private static Map<String,Object> report(String title,List<?> items) {
        return map("title",title,"title_en","Appraisal report","expert","测试专家","summary","专家意见 & 微观纹理","summary_en","Expert comments","items",items);
    }

    private static byte[] png(int color) {
        try {
            BufferedImage image=new BufferedImage(2,2,BufferedImage.TYPE_INT_RGB);
            image.setRGB(0,0,color+1);
            ByteArrayOutputStream output=new ByteArrayOutputStream();ImageIO.write(image,"png",output);
            return output.toByteArray();
        } catch(Exception ex) {throw new IllegalStateException(ex);}
    }

    private void documentSafety() throws Exception {
        Map<String,Object> item=map("title","釉面 <script>&\"'","title_en","Glaze","description","纹理\n细节","description_en","Detail",
            "conclusion","仅供参考","conclusion_en","For reference","images",Arrays.asList(7L));
        Map<String,Object> report=report("测试 <script>&\"'",Arrays.asList(item));
        word=LiveAppraisalDocuments.export(report,123,1,Arrays.asList(map("id",7L,"mime_type","image/png","image_bytes",PNG)));
        Map<String,Object> valid=LiveAppraisalDocuments.validate(word);
        String text=valid.get("text").toString();
        require(text.contains("测试 <script>&\"'")&&text.contains("纹理")&&text.contains("本鉴定仅供参考，不作为交易拍卖依据"),"DOCX plain text lost content or required disclaimer");
        require(Arrays.equals(word,(byte[])valid.get("bytes")),"Validation changed accepted original bytes");
        Map<String,byte[]> parts=unzip(word);
        String xml=new String(parts.get("word/document.xml"),StandardCharsets.UTF_8);
        require(xml.contains("&lt;script&gt;&amp;&quot;&apos;")&&!xml.contains("<script>"),"Report text was not XML escaped");
        require(Arrays.equals(parts.get("word/media/image1.png"),PNG),"DOCX image bytes changed");
        denied(()->LiveAppraisalDocuments.validate(new byte[0]));
        denied(()->LiveAppraisalDocuments.validate("plain text".getBytes(StandardCharsets.UTF_8)));
        denied(()->LiveAppraisalDocuments.validate(new byte[10*1024*1024+1]));
        deniedPackage(parts,"word/document.xml","<!DOCTYPE x [<!ENTITY leak SYSTEM 'file:///nonexistent-private-test'>]><w:document xmlns:w=\""+WORD_NS+"\"><w:body><w:p><w:r><w:t>&leak;</w:t></w:r></w:p></w:body></w:document>");
        deniedPackage(parts,"word/vbaProject.bin","macro");
        deniedPackage(parts,"../outside.xml","<outside/>");
        deniedPackage(parts,"word/document.xml",xml.replace("<w:body>","<w:body><w:altChunk/>"));
        deniedPackage(parts,"word/document.xml",xml.replace("<w:body>","<w:body><w:p><w:r><w:instrText>DDEAUTO shell</w:instrText></w:r></w:p>"));
        String begin="<w:r><w:fldChar w:fldCharType=\"begin\"/></w:r>",end="<w:r><w:fldChar w:fldCharType=\"end\"/></w:r>",separate="<w:r><w:fldChar w:fldCharType=\"separate\"/></w:r>";
        String include=begin+instruction("INCLUDE")+instruction("PICTURE &quot;https://example.invalid/never-requested&quot;")+separate+"<w:r><w:t>Image</w:t></w:r>"+end;
        String dde=begin+instruction("DD")+instruction("EAUTO harmless-example")+end;
        deniedPackage(parts,"word/document.xml",withField(xml,include));
        deniedPackage(parts,"word/document.xml",withField(xml,dde));
        deniedPackage(parts,"word/document.xml",withField(xml,"<w:fldSimple w:instr=\"HYPERLINK &quot;https://example.invalid/never-requested&quot;\"><w:r><w:t>Link</w:t></w:r></w:fldSimple>"));
        deniedPackage(parts,"word/document.xml",withField(xml,instruction("PAGE")));
        deniedPackage(parts,"word/document.xml",withField(xml,end));
        deniedPackage(parts,"word/document.xml",withField(xml,begin+instruction("PAGE")));
        deniedPackage(parts,"word/document.xml",withField(xml,begin+instruction("PAGE")+begin+instruction("PAGE")+end+end));
        deniedPackage(parts,"word/document.xml",withField(xml,"<w:r><w:delInstrText>PAGE</w:delInstrText></w:r>"));
        String normalPage=begin+instruction("PA")+instruction("GE \\* MERGEFORMAT")+separate+"<w:r><w:t>1</w:t></w:r>"+end;
        Map<String,byte[]> pagination=new LinkedHashMap<>(parts);
        pagination.put("word/document.xml",withField(xml,normalPage+"<w:fldSimple w:instr=\"NUMPAGES\"><w:r><w:t>2</w:t></w:r></w:fldSimple>").getBytes(StandardCharsets.UTF_8));
        byte[] paginationBytes=zip(pagination);
        require(Arrays.equals(paginationBytes,(byte[])LiveAppraisalDocuments.validate(paginationBytes).get("bytes")),"Ordinary split page-number fields were rejected or changed");
        deniedPackage(parts,"word/document.xml","<w:document xmlns:w=\""+WORD_NS+"\"><w:body>"+"<w:sdt>".repeat(200)+"<w:p><w:r><w:t>过深嵌套</w:t></w:r></w:p>"+"</w:sdt>".repeat(200)+"</w:body></w:document>");
        deniedPackage(parts,"word/_rels/document.xml.rels","<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"attack\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/image\" TargetMode=\"External\" Target=\"https://example.invalid/never-requested\"/></Relationships>");
        deniedPackage(parts,"[Content_Types].xml",new String(parts.get("[Content_Types].xml"),StandardCharsets.UTF_8).replace("wordprocessingml.document.main+xml","ms-word.document.macroEnabled.main+xml"));
        deniedPackage(parts,"word/document.xml","<w:document xmlns:w=\""+WORD_NS+"\"><w:body><w:p><w:r><w:t>"+"字".repeat(100001)+"</w:t></w:r></w:p></w:body></w:document>");
        deniedPackage(parts,"word/huge.xml","<large>"+" ".repeat(4*1024*1024)+"</large>");
        Map<String,byte[]> many=new LinkedHashMap<>(parts);
        for(int i=0;i<513;i++)many.put("word/extra"+i+".xml","<part/>".getBytes(StandardCharsets.UTF_8));
        byte[] manyZip=zip(many);denied(()->LiveAppraisalDocuments.validate(manyZip));
        Map<String,byte[]> bomb=new LinkedHashMap<>(parts);bomb.put("word/media/large.dat",new byte[11*1024*1024]);
        byte[] bombZip=zip(bomb);denied(()->LiveAppraisalDocuments.validate(bombZip));
        Map<String,byte[]> duplicate=new LinkedHashMap<>(parts);duplicate.put("WORD/DOCUMENT.XML",parts.get("word/document.xml"));
        byte[] duplicateZip=zip(duplicate);denied(()->LiveAppraisalDocuments.validate(duplicateZip));
    }

    private static void deniedPackage(Map<String,byte[]> original,String path,String value) throws Exception {
        Map<String,byte[]> changed=new LinkedHashMap<>(original);changed.put(path,value.getBytes(StandardCharsets.UTF_8));
        byte[] bytes=zip(changed);denied(()->LiveAppraisalDocuments.validate(bytes));
    }

    private static String instruction(String text) {return "<w:r><w:instrText xml:space=\"preserve\">"+text+"</w:instrText></w:r>";}
    private static String withField(String xml,String field) {return xml.replace("<w:body>","<w:body><w:p>"+field+"</w:p>");}

    private static Map<String,byte[]> unzip(byte[] bytes) throws Exception {
        Map<String,byte[]> parts=new LinkedHashMap<>();
        try(ZipInputStream zip=new ZipInputStream(new ByteArrayInputStream(bytes))) {
            ZipEntry entry;
            while((entry=zip.getNextEntry())!=null)parts.put(entry.getName(),zip.readAllBytes());
        }
        return parts;
    }

    private static byte[] zip(Map<String,byte[]> parts) throws Exception {
        ByteArrayOutputStream output=new ByteArrayOutputStream();
        try(ZipOutputStream zip=new ZipOutputStream(output)) {
            for(Map.Entry<String,byte[]> part:parts.entrySet()) {
                zip.putNextEntry(new ZipEntry(part.getKey()));zip.write(part.getValue());zip.closeEntry();
            }
        }
        return output.toByteArray();
    }
}
