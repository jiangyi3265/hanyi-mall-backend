package com.ruoyi.auction.live;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import javax.imageio.ImageIO;
import com.ruoyi.common.exception.ServiceException;

/** Called with a published, synthetic report in the isolated database transaction. */
public final class LiveReportImagesChecks {
    public static void check(LiveAppraisals reports,long entry,String owner,String host,String stranger) {
        try {
        LiveReportImages service=new LiveReportImages();service.reports=reports;
        AtomicLong now=new AtomicLong(1000000);service.clock=now::get;
        BufferedImage image=new BufferedImage(1000,1414,BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream output=new ByteArrayOutputStream();ImageIO.write(image,"png",output);image.flush();byte[] png=output.toByteArray();
        for(String token:Arrays.asList(null,"invalid",stranger))reject(()->service.create(entry,1,token,false,png));
        reject(()->service.create(entry,0,owner,false,png));reject(()->service.create(entry,999,owner,false,png));
        reject(()->service.create(entry,1,owner,false,new byte[LiveReportImages.MAX_BYTES+1]));
        reject(()->service.create(entry,1,owner,false,"<html>not PNG</html>".getBytes()));
        reject(()->service.create(entry,1,owner,false,Arrays.copyOf(png,16)));
        image=new BufferedImage(1001,1414,BufferedImage.TYPE_INT_RGB);output.reset();ImageIO.write(image,"png",output);image.flush();byte[] wrongSize=output.toByteArray();
        reject(()->service.create(entry,1,owner,false,wrongSize));
        Map<String,Object> issued=service.create(entry,1,owner,false,png);String ticket=issued.get("ticket").toString();
        check(ticket.matches("[A-Za-z0-9_-]{43}"),"Unguessable image capability");
        check(((Number)issued.get("expiresAt")).longValue()==now.get()+900000,"Fifteen minute expiry");
        byte[] saved=service.read(ticket);check(saved!=null&&ImageIO.read(new java.io.ByteArrayInputStream(saved)).getWidth()==1000,"PNG is fetchable without app header");
        saved[0]=0;check(service.read(ticket)[0]==(byte)137,"Read cannot mutate cache");
        check(service.read("../"+ticket)==null&&service.read("A".repeat(43))==null,"Unknown capabilities rejected");
        check(!service.create(entry,1,host,false,png).get("ticket").equals(ticket),"Host gets a distinct capability");
        check(service.create(entry,1,null,true,png).containsKey("ticket"),"Authorized admin export");
        now.addAndGet(899999);check(service.read(ticket)!=null,"Image available before expiry");
        now.incrementAndGet();check(service.read(ticket)==null,"Image unavailable at expiry");
        LiveReportImages bounded=new LiveReportImages();bounded.clock=now::get;
        for(int i=0;i<1024;i++)bounded.store(new byte[]{1});reject(()->bounded.store(new byte[]{1}));
        now.addAndGet(900000);check(bounded.store(new byte[]{1})!=null,"Expired entries release cache capacity");
        System.out.println("PASS report image: owner/host/admin issuance, stranger/anonymous/version denial, PNG type/size/decoding, native fetch, random capability, exact expiry and bounded cache");
        } catch(IOException error) { throw new AssertionError(error); }
    }
    interface Action{void run()throws IOException;}
    static void reject(Action action){try{action.run();}catch(ServiceException|IOException expected){return;}throw new AssertionError("Expected image export rejection");}
    static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}
}
