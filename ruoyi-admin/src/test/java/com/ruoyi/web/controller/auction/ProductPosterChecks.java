package com.ruoyi.web.controller.auction;

import java.io.*;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import javax.imageio.ImageIO;
import org.springframework.web.multipart.MultipartFile;
import com.ruoyi.common.config.RuoYiConfig;

/** Local file-only checks; no database, cloud storage or payment access. */
public class ProductPosterChecks {
    static int checks;
    static void check(boolean value,String message){if(!value)throw new AssertionError(message);checks++;}
    static MultipartFile file(byte[] bytes){return new MultipartFile(){
        public String getName(){return "file";} public String getOriginalFilename(){return "poster.jpg";}
        public String getContentType(){return "image/jpeg";} public boolean isEmpty(){return bytes.length==0;}
        public long getSize(){return bytes.length;} public byte[] getBytes(){return bytes;}
        public InputStream getInputStream(){return new ByteArrayInputStream(bytes);}
        public void transferTo(File dest)throws IOException{Files.write(dest.toPath(),bytes);}
    };}
    interface Action{void run()throws Exception;}
    static void reject(Action action)throws Exception{try{action.run();throw new AssertionError("invalid upload accepted");}catch(com.ruoyi.common.exception.ServiceException expected){checks++;}}
    public static void main(String[] args)throws Exception{
        Path root=Files.createTempDirectory("product-poster-check-");new RuoYiConfig().setProfile(root.toString());
        try{
            byte[] original=Files.readAllBytes(Paths.get(args[0]));
            String result=ShopPosterImageStore.saveProduct(101L,file(original));
            check(result.matches("/profile/posters/goods-101/[a-f0-9]{64}\\.jpg"),"public JPG path");
            Path stored=root.resolve(result.substring("/profile/".length()));
            BufferedImage image=ImageIO.read(stored.toFile());
            check(image.getWidth()==1080&&image.getHeight()==1560,"dimensions retained");
            check(ShopPosterImageStore.saveProduct(101L,file(original)).equals(result),"repeat export stable");
            Files.copy(stored,Paths.get(args[1]),StandardCopyOption.REPLACE_EXISTING);
            reject(()->ShopPosterImageStore.saveProduct(0L,file(original)));
            reject(()->ShopPosterImageStore.saveProduct(101L,file(new byte[0])));
            reject(()->ShopPosterImageStore.saveProduct(101L,file("<script>bad</script>".getBytes())));
            ByteArrayOutputStream small=new ByteArrayOutputStream();ImageIO.write(new BufferedImage(100,100,BufferedImage.TYPE_INT_RGB),"jpg",small);
            reject(()->ShopPosterImageStore.saveProduct(101L,file(small.toByteArray())));
            ByteArrayOutputStream png=new ByteArrayOutputStream();ImageIO.write(image,"png",png);
            reject(()->ShopPosterImageStore.saveProduct(101L,file(png.toByteArray())));
            check(ShopPosterImageStore.saveHome(file(png.toByteArray())).endsWith(".png"),"existing home PNG still accepted");
            System.out.println("ProductPosterChecks: "+checks+" passed");
        }finally{try(java.util.stream.Stream<Path> paths=Files.walk(root)){paths.sorted(java.util.Comparator.reverseOrder()).forEach(p->{try{Files.delete(p);}catch(IOException e){throw new java.io.UncheckedIOException(e);}});}}
    }
}
