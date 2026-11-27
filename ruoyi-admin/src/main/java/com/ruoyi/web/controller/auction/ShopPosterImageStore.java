package com.ruoyi.web.controller.auction;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.Iterator;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import org.springframework.web.multipart.MultipartFile;
import com.ruoyi.common.config.RuoYiConfig;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.file.FileUploadUtils;

/** 将海报存为可独立读取的图片，供微信原生图片查看器和保存功能使用。 */
final class ShopPosterImageStore {
    private ShopPosterImageStore() {}

    static String save(Long merchantId,MultipartFile file) throws Exception {
        if(merchantId==null || merchantId<=0) throw new ServiceException("店铺不存在或尚未开放");
        return saveImage(String.valueOf(merchantId),file);
    }

    static String saveHome(MultipartFile file) throws Exception { return saveImage("home",file); }

    static String saveLive(long id,MultipartFile file) throws Exception {
        if(id<=0) throw new ServiceException("直播间不存在");
        return saveImage("live-"+id,file,"jpg");
    }

    static String saveProduct(Long goodsId,MultipartFile file) throws Exception {
        if(goodsId==null || goodsId<=0) throw new ServiceException("商品不存在");
        return saveImage("goods-"+goodsId,file,"jpg");
    }

    private static String saveImage(String namespace,MultipartFile file) throws Exception {
        return saveImage(namespace,file,"png");
    }

    private static String saveImage(String namespace,MultipartFile file,String format) throws Exception {
        if(file==null || file.isEmpty()) throw new ServiceException("请选择要保存的海报");
        if(file.getSize()>FileUploadUtils.IMAGE_MAX_SIZE) throw new ServiceException("海报不能超过10MB");
        byte[] input=file.getBytes();
        byte[] signature="jpg".equals(format)?new byte[]{(byte)255,(byte)216,(byte)255}:new byte[]{(byte)137,80,78,71,13,10,26,10};
        if(input.length<signature.length) throw new ServiceException("海报图片格式错误");
        for(int i=0;i<signature.length;i++) if(input[i]!=signature[i]) throw new ServiceException("海报图片格式错误");

        BufferedImage image;
        try(ImageInputStream stream=ImageIO.createImageInputStream(new ByteArrayInputStream(input))) {
            Iterator<ImageReader> readers=ImageIO.getImageReaders(stream);
            if(!readers.hasNext()) throw new ServiceException("海报必须是有效的图片");
            ImageReader reader=readers.next();
            try {
                reader.setInput(stream,true,true);
                int width=reader.getWidth(0),height=reader.getHeight(0);
                // 先验证像素尺寸再解码，避免压缩图片占用不受控的内存。
                if(!("jpg".equals(format)?"jpeg":"png").equalsIgnoreCase(reader.getFormatName()) || width<320 || height<320 || width>3000 || height>3000
                        || (long)width*height>4500000 || width>height*3 || height>width*3)
                    throw new ServiceException("海报尺寸不符合要求，请重新生成");
                image=reader.read(0);
            } finally {reader.dispose();}
        } catch(ServiceException e) {throw e;}
        catch(Exception e) {throw new ServiceException("海报图片无法读取，请重新生成");}

        // 重新编码只保留像素，移除上传文件中的附加数据。相同内容共用文件，避免重复保存。
        ByteArrayOutputStream output=new ByteArrayOutputStream();
        if(!ImageIO.write(image,format,output)) throw new ServiceException("海报保存失败，请重新生成");
        byte[] png=output.toByteArray();
        if(png.length>FileUploadUtils.IMAGE_MAX_SIZE) throw new ServiceException("海报不能超过10MB");
        StringBuilder hash=new StringBuilder();
        for(byte b:MessageDigest.getInstance("SHA-256").digest(png)) hash.append(String.format("%02x",b&255));
        String relative="posters/"+namespace+"/"+hash+"."+format;
        Path target=Paths.get(RuoYiConfig.getProfile()).resolve(relative);
        Files.createDirectories(target.getParent());
        if(!Files.exists(target)) {
            Path temporary=Files.createTempFile(target.getParent(),"poster-",".tmp");
            try {
                Files.write(temporary,png);
                Files.move(temporary,target,StandardCopyOption.ATOMIC_MOVE);
            } catch(FileAlreadyExistsException e) {
                // 同一海报的并发导出复用同一内容文件。
                if(!Files.isRegularFile(target)) throw e;
            } finally {Files.deleteIfExists(temporary);}
        }
        return "/profile/"+relative;
    }
}
