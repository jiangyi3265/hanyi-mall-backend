package com.ruoyi.auction.live;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.beans.factory.annotation.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import static com.ruoyi.auction.live.LiveRules.*;

/** Private appraisal video. Never publish customer materials under /profile. */
@Service
public class LiveAppraisalVideo {
    public static final int MAX_BYTES=20*1024*1024;
    @Autowired LiveAppraisals reports;
    @Autowired LiveStore db;
    @Value("${auction.live.media.ffmpeg:/usr/local/bin/ffmpeg}") String ffmpeg="/usr/local/bin/ffmpeg";
    private final Semaphore decoding=new Semaphore(1);
    public void checkUpload(long eid,String token){check(eid,token,false);}
    private void check(long eid,String token,boolean lock){Map<String,Object> e=reports.access(eid,token,false,lock);require("image".equals(e.get("kind"))&&yes(e.get("canUploadDetails")),"资料已锁定，仅客户在提交订单前可修改视频");}
    public static final class Clip {final byte[] bytes;final int duration;Clip(byte[] b,int d){bytes=b;duration=d;}}
    public Clip decode(MultipartFile file)throws IOException {
        require(file!=null&&!file.isEmpty()&&file.getSize()<=MAX_BYTES,"视频不能超过20MB");
        String name=Objects.toString(file.getOriginalFilename(),"").toLowerCase(Locale.ROOT),ext=name.substring(name.lastIndexOf('.')+1);
        require(List.of("mp4","mov","webm").contains(ext),"请选择MP4、MOV或WebM视频");
        byte[] bytes;try(InputStream in=file.getInputStream()){bytes=in.readNBytes(MAX_BYTES+1);}require(bytes.length>0&&bytes.length<=MAX_BYTES,"视频不能超过20MB");
        require(decoding.tryAcquire(),"另一个视频正在处理，请稍后重试");Path dir=null;
        try {
            dir=Files.createTempDirectory("hanyi-private-video-");Path source=dir.resolve("source"),target=dir.resolve("video.mp4"),progress=dir.resolve("progress");Files.write(source,bytes);
            List<String>cmd=new ArrayList<>(List.of(ffmpeg,"-hide_banner","-loglevel","error","-nostdin","-y","-xerror","-max_alloc","67108864","-threads","1","-protocol_whitelist","file,pipe","-f",ext.equals("webm")?"matroska":"mov"));
            if(!ext.equals("webm"))cmd.addAll(List.of("-enable_drefs","0","-use_absolute_path","0"));
            cmd.addAll(List.of("-i",source.toString(),"-map","0:v:0","-map","0:a:0?","-sn","-dn","-map_metadata","-1","-map_chapters","-1","-t","181","-vf","scale=w='min(960,iw)':h='min(960,ih)':force_original_aspect_ratio=decrease:force_divisible_by=2,fps=24","-c:v","libx264","-threads","1","-preset","veryfast","-crf","26","-pix_fmt","yuv420p","-c:a","aac","-b:a","64k","-ac","1","-fs","20971521","-movflags","+faststart","-progress",progress.toString(),target.toString()));
            Process process;try{process=new ProcessBuilder(cmd).redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();}catch(IOException ex){throw new com.ruoyi.common.exception.ServiceException("视频处理服务未就绪，请稍后重试");}
            try{require(process.waitFor(75,TimeUnit.SECONDS),"视频处理超时，请压缩后重试");require(process.exitValue()==0&&Files.exists(target)&&Files.size(target)>0&&Files.size(target)<=MAX_BYTES,"无法处理此视频，请压缩或重新导出");}
            catch(InterruptedException ex){Thread.currentThread().interrupt();throw new IOException("Video processing interrupted",ex);}
            finally{if(process.isAlive()){process.destroyForcibly();try{process.waitFor(5,TimeUnit.SECONDS);}catch(InterruptedException ex){Thread.currentThread().interrupt();}}}
            long micros=0;for(String line:Files.readAllLines(progress))if(line.startsWith("out_time_us=")){try{micros=Math.max(micros,Long.parseLong(line.substring(12)));}catch(NumberFormatException ignored){}}
            require(micros>=100000&&micros<=180100000,"视频须为0.1秒至3分钟，请缩短后重试");
            return new Clip(Files.readAllBytes(target),(int)(micros/1000));
        }finally{try{if(dir!=null){try(java.util.stream.Stream<Path> files=Files.list(dir)){for(Path p:(Iterable<Path>)files::iterator)Files.deleteIfExists(p);}Files.deleteIfExists(dir);}}finally{decoding.release();}}
    }
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> save(long eid,String token,Clip clip){check(eid,token,true);require(clip!=null&&clip.bytes.length>0&&clip.bytes.length<=MAX_BYTES,"视频无效");db.update("INSERT INTO live_image_appraisal_video(entry_id,duration_ms,video_bytes) VALUES(?,?,?) ON DUPLICATE KEY UPDATE duration_ms=VALUES(duration_ms),video_bytes=VALUES(video_bytes),revision=revision+1",eid,clip.duration,clip.bytes);return meta(eid);}
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> remove(long eid,String token){check(eid,token,true);db.update("UPDATE live_image_appraisal_video SET video_bytes=NULL,duration_ms=0,revision=revision+1 WHERE entry_id=?",eid);return meta(eid);}
    Map<String,Object> meta(long eid){return db.one("SELECT revision,duration_ms,(video_bytes IS NOT NULL) present FROM live_image_appraisal_video WHERE entry_id=?",eid);}
    @Transactional(readOnly=true)
    public byte[] read(long eid,String token){reports.access(eid,token,false,false);Map<String,Object> f=db.one("SELECT video_bytes FROM live_image_appraisal_video WHERE entry_id=? AND video_bytes IS NOT NULL",eid);require(f!=null,"未上传视频");return (byte[])f.get("video_bytes");}
}
