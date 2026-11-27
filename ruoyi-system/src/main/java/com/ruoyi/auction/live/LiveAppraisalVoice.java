package com.ruoyi.auction.live;

import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.beans.factory.annotation.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import static com.ruoyi.auction.live.LiveRules.*;

/** Audio remains private. Decode only known containers, strip metadata, and cap decoded duration. */
@Service
public class LiveAppraisalVoice {
    public static final int MAX_BYTES=10*1024*1024;
    @Autowired LiveAppraisals reports;
    @Autowired LiveStore db;
    @Value("${auction.live.media.ffmpeg:/usr/local/bin/ffmpeg}") String ffmpeg="/usr/local/bin/ffmpeg";
    private final Semaphore decoding=new Semaphore(1);
    public void checkUpload(long eid,String token){Map<String,Object>e=reports.access(eid,token,false,false);require("image".equals(e.get("kind"))&&yes(e.get("canUploadDetails")),"仅客户在提交订单前可修改语音");}
    public byte[] decode(MultipartFile file)throws IOException {
        require(file!=null&&!file.isEmpty()&&file.getSize()<=MAX_BYTES,"语音请上传10MB以内、3分钟以内的音频");
        byte[] bytes;try(InputStream in=file.getInputStream()){bytes=in.readNBytes(MAX_BYTES+1);}require(bytes.length>0&&bytes.length<=MAX_BYTES,"语音超过10MB");
        String name=Objects.toString(file.getOriginalFilename(),"").toLowerCase(Locale.ROOT),ext=name.substring(name.lastIndexOf('.')+1);
        String format=Map.of("mp3","mp3","wav","wav","m4a","mov","mp4","mov","webm","matroska","ogg","ogg").get(ext);
        require(format!=null,"语音支持MP3、WAV、M4A、MP4、WebM或OGG");
        require(decoding.tryAcquire(),"另一个语音正在处理，请稍后重试");Path dir=null;
        try {
            dir=Files.createTempDirectory("hanyi-private-voice-");Path source=dir.resolve("source"),target=dir.resolve("voice.wav");Files.write(source,bytes);
            List<String>cmd=new ArrayList<>(List.of(ffmpeg,"-hide_banner","-loglevel","error","-nostdin","-y","-xerror","-max_alloc","33554432","-threads","1","-protocol_whitelist","file,pipe","-f",format));
            if("mov".equals(format))cmd.addAll(List.of("-enable_drefs","0","-use_absolute_path","0"));
            cmd.addAll(List.of("-i",source.toString(),"-map","0:a:0","-vn","-sn","-dn","-map_metadata","-1","-t","181","-ar","16000","-ac","1","-c:a","pcm_s16le","-threads","1",target.toString()));
            Process p;try{p=new ProcessBuilder(cmd).redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();}catch(IOException ex){throw new com.ruoyi.common.exception.ServiceException("语音处理服务未就绪，请稍后重试或先提交文字和图片");}
            try{require(p.waitFor(30,TimeUnit.SECONDS),"语音处理超时，请压缩后重试");require(p.exitValue()==0&&Files.exists(target)&&Files.size(target)<=6000000,"无法读取此音频，请重新导出");}
            catch(InterruptedException ex){Thread.currentThread().interrupt();throw new IOException("Voice processing interrupted",ex);}
            finally{if(p.isAlive()){p.destroyForcibly();try{p.waitFor(5,TimeUnit.SECONDS);}catch(InterruptedException ex){Thread.currentThread().interrupt();}}}
            byte[] wav=Files.readAllBytes(target);duration(wav);return wav;
        }finally{try{if(dir!=null){Files.deleteIfExists(dir.resolve("source"));Files.deleteIfExists(dir.resolve("voice.wav"));Files.deleteIfExists(dir);}}finally{decoding.release();}}
    }
    static int duration(byte[] wav){
        require(wav.length>=44&&new String(wav,0,4,java.nio.charset.StandardCharsets.US_ASCII).equals("RIFF")&&new String(wav,8,4,java.nio.charset.StandardCharsets.US_ASCII).equals("WAVE"),"音频格式无效");
        ByteBuffer b=ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN);boolean pcm=false;
        for(int offset=12;offset+8<=wav.length;){int n=b.getInt(offset+4);require(n>=0&&n<=wav.length-offset-8,"音频长度无效");String chunk=new String(wav,offset,4,java.nio.charset.StandardCharsets.US_ASCII);
            if("fmt ".equals(chunk)){require(n>=16,"音频格式无效");pcm=b.getShort(offset+8)==1&&b.getShort(offset+10)==1&&b.getInt(offset+12)==16000&&b.getShort(offset+22)==16;}
            if("data".equals(chunk)){require(pcm&&n>=3200&&n<=5760000,"语音须为0.1秒至3分钟，请缩短后重试");return n/32;}
            offset+=8+n+(n%2);
        }throw new com.ruoyi.common.exception.ServiceException("音频缺少有效声音");
    }
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> save(long eid,String token,byte[] wav){Map<String,Object>e=reports.access(eid,token,false,true);require("image".equals(e.get("kind"))&&yes(e.get("canUploadDetails")),"资料已锁定，不能修改语音");int ms=duration(wav);
        db.update("INSERT INTO live_image_appraisal_voice(entry_id,duration_ms,voice_bytes) VALUES(?,?,?) ON DUPLICATE KEY UPDATE duration_ms=VALUES(duration_ms),voice_bytes=VALUES(voice_bytes),revision=revision+1",eid,ms,wav);return meta(eid);}
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> remove(long eid,String token){Map<String,Object>e=reports.access(eid,token,false,true);require("image".equals(e.get("kind"))&&yes(e.get("canUploadDetails")),"资料已锁定，不能移除语音");db.update("UPDATE live_image_appraisal_voice SET voice_bytes=NULL,duration_ms=0,revision=revision+1 WHERE entry_id=?",eid);return meta(eid);}
    Map<String,Object> meta(long eid){return db.one("SELECT revision,duration_ms,(voice_bytes IS NOT NULL) present FROM live_image_appraisal_voice WHERE entry_id=?",eid);}
    @Transactional(readOnly=true)
    public byte[] read(long eid,String token){reports.access(eid,token,false,false);Map<String,Object>f=db.one("SELECT voice_bytes FROM live_image_appraisal_voice WHERE entry_id=? AND voice_bytes IS NOT NULL",eid);require(f!=null,"未上传语音");return (byte[])f.get("voice_bytes");}
}
