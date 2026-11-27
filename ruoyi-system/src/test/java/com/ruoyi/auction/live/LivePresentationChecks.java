package com.ruoyi.auction.live;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import com.alibaba.fastjson2.JSON;
import com.ruoyi.common.config.RuoYiConfig;
import com.ruoyi.common.exception.ServiceException;
import org.springframework.web.multipart.MultipartFile;
import static com.ruoyi.auction.live.LiveFlowChecks.*;
import static com.ruoyi.auction.live.LiveRules.*;

/** Isolated database and local upload fixtures only; never opens a stream or calls a provider. */
public final class LivePresentationChecks {
    private final LiveFlowChecks f=new LiveFlowChecks();
    private LivePresentation p;
    private long image,video;
    public static void main(String[] args)throws Exception {
        if(args.length!=1||!args[0].matches("jdbc:mysql://127\\.0\\.0\\.1:33628/hanyi_live_test\\?.*"))throw new IllegalArgumentException("Isolated loopback database only");
        ((ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).setLevel(ch.qos.logback.classic.Level.WARN);
        LivePresentationChecks t=new LivePresentationChecks();t.f.setup(args[0]);t.p=t.f.live.presentations;
        String sql=Files.readString(Paths.get("deploy/database/migrations/20261109-live-presentation.sql"))+Files.readString(Paths.get("deploy/database/migrations/20261111-live-presentation-loop.sql"))+Files.readString(Paths.get("deploy/database/migrations/20261112-live-presentation-layout.sql"));
        // MySQL session variables and prepared statements must share one connection.
        t.f.db.jdbc.execute((org.springframework.jdbc.core.ConnectionCallback<Void>) connection -> {
            try (java.sql.Statement statement=connection.createStatement()) {
                for(int pass=0;pass<2;pass++)for(String command:sql.split(";"))
                    if(!command.trim().isEmpty())statement.execute(command);
            }
            return null;
        });
        Path temp=Files.createTempDirectory("hanyi-presentation-test-");String old=RuoYiConfig.getProfile();
        try{new RuoYiConfig().setProfile(temp.toString());t.check();}
        finally{new RuoYiConfig().setProfile(old);try(java.util.stream.Stream<Path> paths=Files.walk(temp)){for(Path x:(Iterable<Path>)paths.sorted(Comparator.reverseOrder())::iterator)Files.delete(x);}}
        System.out.println("PASS presentation: repeatable migration, authenticated real image upload, private/cross-room isolation, host-only controls, strict bounds, revision concurrency, durable video clock, state push/audit rollback, ended/disabled rejection, unchanged financial records");
    }
    private Map<String,Object> read(){return p.read(f.room);}
    private long revision(){return ((Number)read().get("revision")).longValue();}
    private Map<String,Object> configure(long asset,boolean enabled,String placement,int percent){return map("action","configure","revision",revision(),"asset_id",asset,"enabled",enabled,"placement",placement,"media_percent",percent);}
    private Map<String,Object> save(Map<String,Object> b){return f.run(()->p.save(f.room,f.hostToken,b));}
    private Map<String,Object> action(String action){return map("action",action,"revision",revision());}
    private String financial(){return JSON.toJSONString(f.db.one("SELECT (SELECT COUNT(*) FROM auc_order) orders,(SELECT COUNT(*) FROM auc_wallet_tx) ledger,(SELECT SUM(balance) FROM auc_user) balances"));}
    private void invalid(String key,Object value){Map<String,Object>b=configure(image,true,"top",50);b.put(key,value);denied(()->save(b));}
    private void check()throws Exception {
        eq(JSON.toJSONString(read()),JSON.toJSONString(LivePresentation.defaults()));String money=financial();
        byte[] png=Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZkAAAAASUVORK5CYII=");
        Upload good=new Upload("讲解 细节.png",png);
        for(String token:Arrays.asList("", "bad-token",f.buyerToken,f.otherToken))rejectedUpload(()->p.upload(f.room,token,good));
        rejectedUpload(()->p.upload(f.room,f.hostToken,new Upload("bad.png","<html>fake</html>".getBytes())));
        rejectedUpload(()->p.upload(f.room,f.hostToken,new Upload("bad.svg",png)));
        rejectedUpload(()->p.upload(f.room,f.hostToken,new Upload("large.jpg",new byte[10*1024*1024+1])));
        Map<String,Object> asset=p.upload(f.room,f.hostToken,good);image=id(asset.get("id"));
        require(asset.get("media_url").toString().startsWith("/profile/upload/"),"Public upload URL");
        eq(f.db.count("SELECT COUNT(*) FROM live_presentation_asset WHERE room_id=?",f.room),1);
        // The input schema never accepts a client-supplied URL or private document ID.
        Map<String,Object> forged=configure(0,true,"top",50);forged.put("media_url","/profile/private/customer.png");denied(()->save(forged));
        long otherRoom=id(f.run(()->f.live.saveRoom(null,map("title","其他房间","title_en","Other room","host_user_id",f.other,"mode","appraisal"),"test")).get("id"));
        long cross=f.db.insert("INSERT INTO live_presentation_asset(room_id,media_url,media_type,created_by) VALUES(?,'/profile/upload/other.png','image',?)",otherRoom,f.other);
        denied(()->save(configure(cross,true,"top",50)));denied(()->save(configure(Long.MAX_VALUE,true,"top",50)));
        for(String token:Arrays.asList("", "bad-token",f.buyerToken,f.otherToken))denied(()->f.run(()->p.save(f.room,token,configure(image,true,"top",50))));
        for(Object bad:Arrays.asList(29,71,50.5,"bad"))invalid("media_percent",bad);
        for(Object bad:Arrays.asList(-1,0.5,"bad"))invalid("revision",bad);
        invalid("revision",null);invalid("placement","left");invalid("enabled","true");invalid("action","arbitrary");
        long roomVersion=f.db.count("SELECT version FROM live_room WHERE id=?",f.room);
        Map<String,Object>b=configure(image,true,"top",30);save(b);eq(revision(),1);denied(()->save(b));
        eq(f.db.count("SELECT version FROM live_room WHERE id=?",f.room),roomVersion+1);
        Map<?,?> publicData=(Map<?,?>)f.live.view(f.room,null,false).get("presentation");eq(publicData.get("asset_id"),image);require(!publicData.containsKey("updated_by"),"Actor must not leak");
        LivePresentation fresh=new LivePresentation();fresh.db=f.db;eq(fresh.read(f.room),read());
        denied(()->save(action("play")));save(configure(image,true,"bottom",70));eq(read().get("placement"),"bottom");
        video=f.db.insert("INSERT INTO live_presentation_asset(room_id,media_url,media_type,created_by) VALUES(?,'/profile/upload/presentations/test.mp4','video',?)",f.room,f.host);
        save(configure(video,true,"bottom",50));save(action("play"));require(yes(read().get("playing")),"Playing state");
        f.db.update("UPDATE live_room_presentation SET position_ms=2000,playback_at_ms=? WHERE room_id=?",f.db.now()-5000,f.room);
        save(action("pause"));long position=((Number)read().get("position_ms")).longValue();require(position>=7000&&position<10000,"Pause must retain elapsed server clock");
        Map<String,Object> seek=action("seek");seek.put("position_ms",4500);save(seek);eq(read().get("position_ms"),4500);require(!yes(read().get("playing")),"Paused seek remains paused");
        seek=action("seek");seek.put("position_ms",-1);final Map<String,Object> invalidSeek=seek;denied(()->save(invalidSeek));
        save(action("play"));Object anchor=read().get("playback_at_ms");save(configure(video,true,"top",40));eq(read().get("playback_at_ms"),anchor);require(yes(read().get("playing")),"Layout must not restart video");
        Map<String,Object> loop=action("loop");loop.put("duration_ms",8000);loop.put("loop_playback",true);save(loop);
        f.db.update("UPDATE live_room_presentation SET position_ms=7000,playback_at_ms=? WHERE room_id=?",f.db.now()-2000,f.room);
        save(action("pause"));require(yes(read().get("loop_playback")),"Loop persisted");
        position=((Number)read().get("position_ms")).longValue();require(position>=1000&&position<3000,"Pause wraps loop time");
        Map<String,Object> end=action("seek");end.put("position_ms",8000);save(end);save(action("play"));eq(read().get("position_ms"),0);
        Map<String,Object> invalidLoop=action("loop");invalidLoop.put("duration_ms",-1);invalidLoop.put("loop_playback",true);denied(()->save(invalidLoop));
        eq(fresh.read(f.room).get("duration_ms"),8000);require(yes(fresh.read(f.room).get("loop_playback")),"Reconnect keeps loop");
        save(configure(image,true,"top",50));require(!yes(read().get("playing")),"Replacing video stops playback");eq(read().get("position_ms"),0);
        layoutChecks();concurrent();rollback();
        f.db.update("UPDATE auc_user SET status=0 WHERE user_id=?",f.host);denied(()->save(configure(image,true,"top",50)));f.db.update("UPDATE auc_user SET status=1 WHERE user_id=?",f.host);
        p.enabled=false;denied(()->save(configure(image,true,"top",50)));p.enabled=true;
        f.db.update("UPDATE live_room SET status='ended' WHERE id=?",f.room);denied(()->save(configure(image,true,"top",50)));rejectedUpload(()->p.upload(f.room,f.hostToken,good));f.db.update("UPDATE live_room SET status='live' WHERE id=?",f.room);
        save(configure(image,false,"top",50));require(!yes(read().get("enabled")),"Disabled state");denied(()->save(action("play")));eq(financial(),money);
    }
    private void layoutChecks() {
        Map<String,Object> layout=LivePresentationLayout.defaults();layout.put("mode","pip");layout.put("front","camera");
        Map<String,Object>b=configure(image,true,"top",50);b.put("layout",layout);save(b);require(layout.equals(read().get("layout")),"Saved layout values");
        save(configure(image,true,"bottom",60));require(layout.equals(read().get("layout")),"Old clients preserve layout");
        for(Object bad:Arrays.asList(-1,81,0.5,"NaN")) {Map<String,Object> invalid=LivePresentationLayout.defaults();invalid.put("camera",map("x",bad,"y",0,"width",100,"height",100));Map<String,Object> request=configure(image,true,"top",50);request.put("layout",invalid);denied(()->save(request));}
        Map<String,Object> overflow=LivePresentationLayout.defaults();overflow.put("material",map("x",70,"y",0,"width",50,"height",50));Map<String,Object> request=configure(image,true,"top",50);request.put("layout",overflow);denied(()->save(request));require(layout.equals(read().get("layout")),"Rejected layout leaves values unchanged");
    }
    private void concurrent()throws Exception {
        ExecutorService pool=Executors.newFixedThreadPool(2);CountDownLatch start=new CountDownLatch(1);List<Future<Boolean>> jobs=new ArrayList<>();long v=revision();
        try{for(int i=0;i<2;i++){Map<String,Object>b=configure(image,true,i==0?"top":"bottom",50);jobs.add(pool.submit(()->{start.await();try{save(b);return true;}catch(ServiceException e){require(e.getMessage().contains("设置已更新"),"Expected revision conflict");return false;}}));}start.countDown();int n=0;for(Future<Boolean> j:jobs)if(j.get(10,TimeUnit.SECONDS))n++;eq(n,1);eq(revision(),v+1);}finally{pool.shutdownNow();}
    }
    private void rollback(){Map<String,Object> before=read();long events=f.db.count("SELECT COUNT(*) FROM live_event WHERE room_id=?",f.room),audits=f.db.count("SELECT COUNT(*) FROM live_audit WHERE room_id=?",f.room),version=f.db.count("SELECT version FROM live_room WHERE id=?",f.room);
        try{f.run(()->{p.save(f.room,f.hostToken,configure(image,true,"bottom",60));throw new IllegalStateException("rollback");});throw new AssertionError("Expected rollback");}catch(IllegalStateException e){eq(e.getMessage(),"rollback");}
        eq(read(),before);eq(f.db.count("SELECT COUNT(*) FROM live_event WHERE room_id=?",f.room),events);eq(f.db.count("SELECT COUNT(*) FROM live_audit WHERE room_id=?",f.room),audits);eq(f.db.count("SELECT version FROM live_room WHERE id=?",f.room),version);
    }
    interface IOAction{void run()throws Exception;}
    private static void rejectedUpload(IOAction a)throws Exception{try{a.run();}catch(ServiceException|IOException expected){return;}throw new AssertionError("Expected upload rejection");}
    static class Upload implements MultipartFile {
        final String name;final byte[] bytes;Upload(String n,byte[] b){name=n;bytes=b;}
        public String getName(){return "file";}public String getOriginalFilename(){return name;}public String getContentType(){return "application/octet-stream";}public boolean isEmpty(){return bytes.length==0;}public long getSize(){return bytes.length;}public byte[] getBytes(){return bytes;}public InputStream getInputStream(){return new ByteArrayInputStream(bytes);}public void transferTo(File f)throws IOException{Files.write(f.toPath(),bytes);}
    }
}
