package com.ruoyi.auction.live;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import com.alibaba.fastjson2.JSON;
import com.ruoyi.common.config.RuoYiConfig;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.file.FileUploadUtils;
import com.ruoyi.common.utils.file.MimeTypeUtils;
import org.springframework.web.multipart.MultipartFile;
import static com.ruoyi.auction.live.LiveFlowChecks.*;
import static com.ruoyi.auction.live.LiveRules.*;

/** Host decoration persistence/security checks, only on synthetic loopback data. */
public final class LiveRoomDecorationChecks {
    private static final byte[] PNG=java.util.Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZkAAAAASUVORK5CYII=");
    private final LiveFlowChecks f=new LiveFlowChecks();
    private LiveRoomDecoration decoration;
    private String image;

    public static void main(String[] args)throws Exception {
        if(args.length!=1||!args[0].matches("jdbc:mysql://127\\.0\\.0\\.1:33628/hanyi_live_test\\?.*"))throw new IllegalArgumentException("Only isolated loopback:33628/hanyi_live_test is permitted");
        ((ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).setLevel(ch.qos.logback.classic.Level.WARN);
        LiveRoomDecorationChecks test=new LiveRoomDecorationChecks();
        test.f.setup(args[0]);test.decoration=test.f.live.decorations;
        String migration=Files.readString(Paths.get("deploy/database/migrations/20261109-live-room-decoration.sql"));
        test.f.db.jdbc.execute(migration);
        long count=test.f.db.count("SELECT COUNT(*) FROM live_room_decoration");
        test.f.db.jdbc.execute(migration);eq(test.f.db.count("SELECT COUNT(*) FROM live_room_decoration"),count);
        Path temp=Files.createTempDirectory("hanyi-decoration-check-");String previous=RuoYiConfig.getProfile();
        try {
            new RuoYiConfig().setProfile(temp.toString());
            test.image=FileUploadUtils.upload(RuoYiConfig.getUploadPath(),new Upload("背景 高清.png",PNG),MimeTypeUtils.IMAGE_EXTENSION);
            require(test.image.startsWith("/profile/upload/")&&test.image.contains("背景 高清"),"Actual upload path must retain supported Unicode and spaces");
            test.defaultsAndPersistence();test.validation(temp);test.permissions();test.adminTitles();test.concurrentVersions();test.rollback();test.remove();
        } finally {
            new RuoYiConfig().setProfile(previous);
            try(java.util.stream.Stream<Path> paths=Files.walk(temp)){paths.sorted(java.util.Comparator.reverseOrder()).forEach(p->{try{Files.delete(p);}catch(java.io.IOException ex){throw new java.io.UncheckedIOException(ex);}});}
        }
        System.out.println("PASS: repeatable migration; real authenticated-upload path with Unicode; default/public read; host persistence; administrator bilingual title edits preserving background with audit/version conflict; bounds/plain text/color/path/signature/size rejection; unknown/disabled/other-host/ended/archived rejection; concurrent optimistic conflicts; event+audit rollback; delete background/title without deleting originals; no financial changes");
    }

    private Map<String,Object> save(Map<String,Object> body) {return f.run(()->decoration.save(f.room,f.hostToken,body));}
    private long revision(){return ((Number)decoration.read(f.room).get("version")).longValue();}
    private Map<String,Object> body(){Map<String,Object>b=decoration.read(f.room);b.put("background_url",image);b.put("title","翰艺鉴宝专场");b.put("title_en","Hanyi appraisal");return b;}
    private String financial(){return JSON.toJSONString(f.db.one("SELECT (SELECT COUNT(*) FROM auc_order) orders,(SELECT COUNT(*) FROM auc_wallet_tx) ledger,(SELECT SUM(balance) FROM auc_user) balances"));}

    @SuppressWarnings("unchecked")
    private void defaultsAndPersistence() {
        eq(decoration.read(f.room),LiveRoomDecoration.defaults());
        eq(((Map<String,Object>)f.live.view(f.room,null,false).get("decoration")),LiveRoomDecoration.defaults());
        long rv=f.db.count("SELECT version FROM live_room WHERE id=?",f.room),events=f.db.count("SELECT COUNT(*) FROM live_event WHERE room_id=?",f.room);
        String money=financial();Map<String,Object> b=body();b.put("title","翰艺鉴宝\n现场交流");b.put("title_en","Hanyi appraisal\r\nLive discussion");b.put("title_color","#aabbCC");b.put("title_x",0);b.put("title_y",100);b.put("background_x",100);b.put("title_size",40);
        Map<String,Object> saved=save(b);eq(saved.get("version"),1);eq(saved.get("title_color"),"#AABBCC");eq(saved.get("background_url"),image);
        eq(saved.get("title"),"翰艺鉴宝\n现场交流");eq(saved.get("title_en"),"Hanyi appraisal\r\nLive discussion");
        LiveRoomDecoration fresh=new LiveRoomDecoration();fresh.db=f.db;eq(fresh.read(f.room),saved);
        eq((Map<String,Object>)f.live.view(f.room,f.buyerToken,false).get("decoration"),saved);
        eq(f.db.count("SELECT version FROM live_room WHERE id=?",f.room),rv+1);
        eq(f.db.count("SELECT COUNT(*) FROM live_event WHERE room_id=?",f.room),events+1);
        Map<String,Object> event=f.db.one("SELECT kind,payload FROM live_event WHERE room_id=? ORDER BY id DESC LIMIT 1",f.room);
        eq(event.get("kind"),"state");eq(JSON.parseObject(event.get("payload").toString()).get("decorationVersion"),1);
        require(!event.get("payload").toString().contains("host_user_id"),"Public refresh event leaked private fields");eq(financial(),money);
        denied(()->save(b));eq(revision(),1L);
    }

    private void validation(Path temp)throws Exception {
        for(String key:Arrays.asList("background_x","background_y","title_x","title_y"))for(Object invalid:Arrays.asList(-1,101,1.5,"bad"))invalid(key,invalid);
        for(Object invalid:Arrays.asList(15,41,22.5))invalid("title_size",invalid);
        for(String invalid:Arrays.asList("red","#fff","#123456;display:none","url(javascript:1)"))invalid("title_color",invalid);
        invalid("title",new String(new char[81]).replace('\0','字'));invalid("title_en",new String(new char[121]).replace('\0','a'));
        invalid("title","<img src=x onerror=alert(1)>");invalid("title","test\u0000title");invalid("title","test\ttitle");invalid("version",-1);invalid("version",null);invalid("version",1.1);
        for(String invalid:Arrays.asList("https://example.test/background.png","//example.test/x.png","/profile/private/test.png","/profile/upload/../secret.png","/profile/upload/%2e%2e/secret.png","/profile/upload//test.png","/profile/upload/a\\test.png","/profile/upload/a.png?x=1","/profile/upload/a.png#x","/profile/upload/missing.png"))invalid("background_url",invalid);
        Path folder=temp.resolve("upload");Files.write(folder.resolve("fake.png"),"<script>alert(1)</script>".getBytes(java.nio.charset.StandardCharsets.UTF_8));invalid("background_url","/profile/upload/fake.png");
        Files.write(folder.resolve("image.svg"),PNG);invalid("background_url","/profile/upload/image.svg");
        try(java.io.RandomAccessFile big=new java.io.RandomAccessFile(folder.resolve("large.png").toFile(),"rw")){big.write(PNG);big.setLength(FileUploadUtils.IMAGE_MAX_SIZE+1);}invalid("background_url","/profile/upload/large.png");
        Path external=temp.resolve("external.png");Files.write(external,PNG);
        try {Files.createSymbolicLink(folder.resolve("linked.png"),external);invalid("background_url","/profile/upload/linked.png");}
        catch(UnsupportedOperationException|java.nio.file.FileSystemException unavailable){System.out.println("SKIP: OS does not permit creating a test symlink");}
        eq(revision(),1L);
    }

    private void invalid(String key,Object value){Map<String,Object>b=body();b.put(key,value);denied(()->save(b));}

    private void permissions() {
        Map<String,Object>b=body();
        for(String token:Arrays.asList("","unknown",f.buyerToken,f.otherToken))denied(()->f.run(()->decoration.save(f.room,token,b)));
        long otherRoom=id(f.run(()->f.live.saveRoom(null,map("title","另一主播","title_en","Other host","host_user_id",f.other,"mode","appraisal"),"test")).get("id"));
        denied(()->f.run(()->decoration.save(otherRoom,f.hostToken,LiveRoomDecoration.defaults())));
        f.db.update("UPDATE auc_user SET status=0 WHERE user_id=?",f.host);denied(()->save(b));f.db.update("UPDATE auc_user SET status=1 WHERE user_id=?",f.host);
        decoration.enabled=false;denied(()->save(b));decoration.enabled=true;
        f.db.update("UPDATE live_room SET status='ended' WHERE id=?",f.room);denied(()->save(b));f.db.update("UPDATE live_room SET status='live' WHERE id=?",f.room);
        denied(()->f.run(()->decoration.save(Long.MAX_VALUE,f.hostToken,b)));eq(revision(),1L);
    }

    private void concurrentVersions()throws Exception {
        ExecutorService workers=Executors.newFixedThreadPool(2);
        try {
            CountDownLatch ready=new CountDownLatch(2),start=new CountDownLatch(1);List<Future<Boolean>> jobs=new ArrayList<>();long expected=revision();
            for(int i=0;i<2;i++){Map<String,Object>b=body();b.put("title","并发标题"+i);jobs.add(workers.submit(()->{ready.countDown();start.await();try{save(b);return true;}catch(ServiceException conflict){require(conflict.getMessage().contains("布置已更新"),"Unexpected concurrent failure: "+conflict.getMessage());return false;}}));}
            require(ready.await(5,TimeUnit.SECONDS),"Workers did not start");start.countDown();int succeeded=0;
            for(Future<Boolean> job:jobs)if(job.get(10,TimeUnit.SECONDS))succeeded++;
            eq(succeeded,1);eq(revision(),expected+1);
        } finally {workers.shutdownNow();}
    }

    private void adminTitles() {
        Map<String,Object> before=decoration.read(f.room);long expected=revision();String money=financial();
        Map<String,Object> patch=map("version",expected,"title","平台修订专场标题","title_en","Platform room title","title_x",45,"title_y",18,"title_size",28,"title_color","#abcdef");
        Map<String,Object> saved=f.run(()->decoration.saveAdmin(f.room,1L,"fixture-admin",patch));
        eq(saved.get("title"),"平台修订专场标题");eq(saved.get("title_en"),"Platform room title");eq(saved.get("title_color"),"#ABCDEF");eq(saved.get("version"),expected+1);
        for(String key:Arrays.asList("background_url","background_x","background_y"))eq(saved.get(key),before.get(key));
        eq(f.db.one("SELECT actor FROM live_audit WHERE room_id=? AND action='room_decoration' ORDER BY id DESC LIMIT 1",f.room).get("actor"),"admin:fixture-admin");eq(financial(),money);
        denied(()->f.run(()->decoration.saveAdmin(f.room,1L,"fixture-admin",patch)));
        denied(()->f.run(()->decoration.saveAdmin(f.room,1L,"fixture-admin",map("version",revision(),"title","<script>invalid</script>"))));
        for(String status:Arrays.asList("ended","cancelled")){f.db.update("UPDATE live_room SET status=? WHERE id=?",status,f.room);denied(()->f.run(()->decoration.saveAdmin(f.room,1L,"fixture-admin",map("version",revision(),"title","不可保存"))));denied(()->save(body()));}
        f.db.update("UPDATE live_room SET status='live' WHERE id=?",f.room);eq(revision(),expected+1);
    }

    private void rollback() {
        Map<String,Object> before=decoration.read(f.room);long eventCount=f.db.count("SELECT COUNT(*) FROM live_event WHERE room_id=?",f.room),auditCount=f.db.count("SELECT COUNT(*) FROM live_audit WHERE room_id=?",f.room),roomVersion=f.db.count("SELECT version FROM live_room WHERE id=?",f.room);String money=financial();
        try {f.run(()->{decoration.save(f.room,f.hostToken,body());throw new IllegalStateException("rollback probe");});throw new AssertionError("Expected rollback");}
        catch(IllegalStateException expected){eq(expected.getMessage(),"rollback probe");}
        eq(decoration.read(f.room),before);eq(f.db.count("SELECT COUNT(*) FROM live_event WHERE room_id=?",f.room),eventCount);eq(f.db.count("SELECT COUNT(*) FROM live_audit WHERE room_id=?",f.room),auditCount);eq(f.db.count("SELECT version FROM live_room WHERE id=?",f.room),roomVersion);eq(financial(),money);
    }

    private void remove() {
        Map<String,Object>b=body();b.put("background_url","");b.put("title","");b.put("title_en","");long previous=revision();
        Map<String,Object> cleared=save(b);eq(cleared.get("version"),previous+1);eq(cleared.get("background_url"),"");eq(cleared.get("title"),"");eq(cleared.get("title_en"),"");
        eq(LiveRoomDecoration.background(image),image);
    }

    private static final class Upload implements MultipartFile {
        private final String name;private final byte[] bytes;
        Upload(String name,byte[] bytes){this.name=name;this.bytes=bytes;}
        public String getName(){return "file";}public String getOriginalFilename(){return name;}public String getContentType(){return "image/png";}
        public boolean isEmpty(){return bytes.length==0;}public long getSize(){return bytes.length;}public byte[] getBytes(){return bytes.clone();}
        public InputStream getInputStream(){return new ByteArrayInputStream(bytes);}public void transferTo(File target)throws java.io.IOException{Files.write(target.toPath(),bytes);}
    }
}
