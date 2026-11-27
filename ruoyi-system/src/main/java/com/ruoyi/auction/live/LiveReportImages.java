package com.ruoyi.auction.live;

import java.awt.image.BufferedImage;
import java.io.*;
import java.security.SecureRandom;
import java.util.*;
import java.util.function.LongSupplier;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import static com.ruoyi.auction.live.LiveRules.*;

/** Temporary, single-image capabilities for native WeChat image saving.
 * Never writes private reports to /profile. The published report remains the source of truth.
 */
@Service
public class LiveReportImages {
    public static final int MAX_BYTES=6*1024*1024;
    private static final long TTL=15*60*1000L, MAX_CACHE=64*1024*1024L;
    @Autowired LiveAppraisals reports;
    LongSupplier clock=System::currentTimeMillis;
    private final SecureRandom random=new SecureRandom();
    private final Map<String,Page> pages=new LinkedHashMap<>();
    private long bytes;
    private static class Page {
        final byte[] image; final long expires;
        Page(byte[] image,long expires){this.image=image;this.expires=expires;}
    }
    public Map<String,Object> create(long eid,int version,String token,boolean admin,byte[] input)throws IOException {
        require(version>0,"请先发送报告，再保存报告图片");
        Map<String,Object> report=reports.read(eid,token,admin,version);
        require(report.get("report")!=null,"报告尚未发送");
        byte[] png=validate(input);
        // Recheck permission after decoding; no client-supplied URL or file path is accepted.
        reports.read(eid,token,admin,version);
        return store(png);
    }
    private void purge(){long now=clock.getAsLong();Iterator<Page> i=pages.values().iterator();while(i.hasNext()){Page p=i.next();if(p.expires<=now){bytes-=p.image.length;i.remove();}}}
    synchronized Map<String,Object> store(byte[] png){
        purge();require(pages.size()<1024&&bytes+png.length<=MAX_CACHE,"图片保存请求较多，请稍后重试或下载Word报告");
        byte[] nonce=new byte[32];random.nextBytes(nonce);String ticket=Base64.getUrlEncoder().withoutPadding().encodeToString(nonce);
        long expires=clock.getAsLong()+TTL;pages.put(ticket,new Page(png,expires));bytes+=png.length;
        return map("ticket",ticket,"expiresAt",expires);
    }
    public synchronized byte[] read(String ticket){
        purge();if(ticket==null||!ticket.matches("[A-Za-z0-9_-]{43}"))return null;
        Page p=pages.get(ticket);return p==null?null:p.image.clone();
    }
    static byte[] validate(byte[] input)throws IOException {
        require(input!=null&&input.length>8&&input.length<=MAX_BYTES,"报告图片过大，请重新生成");
        require(Arrays.equals(Arrays.copyOf(input,8),new byte[]{(byte)137,80,78,71,13,10,26,10}),"请选择生成的PNG报告图片");
        try(ImageInputStream stream=ImageIO.createImageInputStream(new ByteArrayInputStream(input))){
            Iterator<ImageReader> readers=ImageIO.getImageReaders(stream);require(readers.hasNext(),"图片无效");ImageReader r=readers.next();
            try{r.setInput(stream,true,true);require(r.getWidth(0)==1000&&r.getHeight(0)==1414,"报告图片尺寸无效");
                BufferedImage image=r.read(0);require(image!=null,"图片无效");ByteArrayOutputStream output=new ByteArrayOutputStream();
                try{require(ImageIO.write(image,"png",output),"无法保存图片");}finally{image.flush();}
                require(output.size()<=MAX_BYTES,"报告图片过大");return output.toByteArray();
            }finally{r.dispose();}
        }
    }
}
