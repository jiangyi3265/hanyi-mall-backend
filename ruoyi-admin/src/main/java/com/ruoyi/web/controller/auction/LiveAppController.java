package com.ruoyi.web.controller.auction;

import org.springframework.web.multipart.MultipartFile;
import java.util.Map;
import com.ruoyi.auction.live.*;
import com.ruoyi.common.annotation.Anonymous;
import com.ruoyi.common.core.domain.AjaxResult;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

@Anonymous
@RestController
@RequestMapping("/app/live")
public class LiveAppController {
    @Autowired LiveDirectory directory;
    @GetMapping("/directory-config") public AjaxResult directory(){return AjaxResult.success(directory.publicConfig());}
    @GetMapping("/experts") public AjaxResult experts(@RequestParam(defaultValue="1") int pageNum,@RequestParam(defaultValue="") String keyword){return AjaxResult.success(directory.experts(pageNum,keyword));}
    @Autowired LivePresentation presentations;
    @PostMapping("/rooms/{rid}/presentation") public AjaxResult presentation(@PathVariable long rid,@RequestHeader("X-App-Token") String token,@RequestBody Map<String,Object>b){return AjaxResult.success(presentations.save(rid,token,b));}
    @PostMapping("/rooms/{rid}/presentation/media") public AjaxResult presentationUpload(@PathVariable long rid,@RequestHeader("X-App-Token") String token,@RequestParam("file") org.springframework.web.multipart.MultipartFile file)throws java.io.IOException{return AjaxResult.success(presentations.upload(rid,token,file));}
    @Autowired LiveRoomDecoration decorations;
    @PostMapping("/rooms/{rid}/decoration") public AjaxResult decoration(@PathVariable long rid,@RequestHeader("X-App-Token") String token,@RequestBody Map<String,Object>b){return AjaxResult.success(decorations.save(rid,token,b));}
    @Autowired LiveReportImages reportImages;
    @PostMapping("/appraisals/{eid}/export-image") public org.springframework.http.ResponseEntity<AjaxResult> exportImage(@PathVariable long eid,@RequestHeader("X-App-Token") String token,@RequestParam int version,@RequestParam("file") org.springframework.web.multipart.MultipartFile file)throws java.io.IOException{
        try(java.io.InputStream stream=file.getInputStream()){return org.springframework.http.ResponseEntity.ok().header("Cache-Control","no-store").body(AjaxResult.success(reportImages.create(eid,version,token,false,stream.readNBytes(LiveReportImages.MAX_BYTES+1))));}
    }
    @GetMapping("/report-images/{ticket}.png") public org.springframework.http.ResponseEntity<byte[]> savedReportImage(@PathVariable String ticket){
        byte[] image=reportImages.read(ticket);return org.springframework.http.ResponseEntity.status(image==null?404:200).header("Cache-Control","no-store, private").header("Referrer-Policy","no-referrer").header("X-Content-Type-Options","nosniff").header("Content-Type","image/png").header("Content-Disposition","inline; filename=appraisal-report.png").body(image);
    }
    @Autowired LiveAppraisals reports;
    @GetMapping("/rooms/{rid}/reports") public org.springframework.http.ResponseEntity<AjaxResult> reports(@PathVariable long rid,@RequestHeader("X-App-Token") String token,@RequestParam(defaultValue="1") int pageNum){return org.springframework.http.ResponseEntity.ok().header("Cache-Control","no-store").body(AjaxResult.success(reports.list(rid,token,pageNum)));}
    @GetMapping("/appraisals/{eid}") public org.springframework.http.ResponseEntity<AjaxResult> report(@PathVariable long eid,@RequestHeader("X-App-Token") String token,@RequestParam(defaultValue="0") int version){return org.springframework.http.ResponseEntity.ok().header("Cache-Control","no-store").body(AjaxResult.success(reports.read(eid,token,false,version)));}
    @PostMapping("/appraisals/{eid}") public org.springframework.http.ResponseEntity<AjaxResult> reportSave(@PathVariable long eid,@RequestHeader("X-App-Token") String token,@RequestBody Map<String,Object>b){return org.springframework.http.ResponseEntity.ok().header("Cache-Control","no-store").body(AjaxResult.success(reports.save(eid,token,false,"host:"+liveUser(token),b)));}
    private long liveUser(String token){return com.ruoyi.auction.live.LiveRules.id(appUser(token).get("userId"));}
    @Autowired com.ruoyi.auction.service.AuctionAppService account;
    private Map<String,Object> appUser(String token){return account.requireUser(token);}
    @PostMapping("/appraisals/{eid}/images") public AjaxResult reportUpload(@PathVariable long eid,@RequestHeader("X-App-Token") String token,@RequestParam("file") org.springframework.web.multipart.MultipartFile file)throws java.io.IOException{try(java.io.InputStream stream=file.getInputStream()){return AjaxResult.success(java.util.Collections.singletonMap("id",reports.upload(eid,token,false,"host:"+liveUser(token),stream.readNBytes(2097153))));}}
    @GetMapping("/appraisals/{eid}/images/{iid}") public org.springframework.http.ResponseEntity<byte[]> reportImage(@PathVariable long eid,@PathVariable long iid,@RequestHeader("X-App-Token") String token){Map<String,Object> f=reports.image(eid,iid,token,false);return org.springframework.http.ResponseEntity.ok().header("Cache-Control","no-store").header("X-Content-Type-Options","nosniff").header("Content-Type",f.get("mime_type").toString()).body((byte[])f.get("image_bytes"));}
    @GetMapping("/appraisals/{eid}/download") public org.springframework.http.ResponseEntity<byte[]> reportDownload(@PathVariable long eid,@RequestHeader("X-App-Token") String token,@RequestParam(defaultValue="0") int version,@RequestParam(defaultValue="docx") String format){
        LiveRules.require("docx".equals(format)||"html".equals(format),"下载格式无效");boolean html="html".equals(format);
        return org.springframework.http.ResponseEntity.ok().header("Cache-Control","no-store").header("Content-Type",html?"text/html; charset=UTF-8":LiveAppraisalDocuments.MIME).header("X-Content-Type-Options","nosniff").header("Content-Disposition","attachment; filename=appraisal-"+eid+"."+format).body(html?reports.export(eid,version,token,false):reports.exportWord(eid,version,token,false));
    }
    @GetMapping("/appraisals/{eid}/details") public org.springframework.http.ResponseEntity<AjaxResult> details(@PathVariable long eid,@RequestHeader("X-App-Token") String token){return org.springframework.http.ResponseEntity.ok().header("Cache-Control","no-store").body(AjaxResult.success(reports.details(eid,token,false)));}
    @PostMapping("/appraisals/{eid}/introduction") public org.springframework.http.ResponseEntity<AjaxResult> introduction(@PathVariable long eid,@RequestHeader("X-App-Token") String token,@RequestBody Map<String,Object> body){return org.springframework.http.ResponseEntity.ok().header("Cache-Control","no-store").body(AjaxResult.success(reports.describe(eid,token,body)));}
    @PostMapping("/appraisals/{eid}/details") public org.springframework.http.ResponseEntity<AjaxResult> uploadDetail(@PathVariable long eid,@RequestHeader("X-App-Token") String token,@RequestParam("file") org.springframework.web.multipart.MultipartFile file)throws java.io.IOException{
        try(java.io.InputStream stream=file.getInputStream()){return org.springframework.http.ResponseEntity.ok().header("Cache-Control","no-store").body(AjaxResult.success(reports.uploadDetail(eid,token,false,stream.readNBytes(LiveAppraisals.PRIVATE_FILE_LIMIT+1))));}
    }
    @GetMapping("/appraisals/{eid}/details/{iid}") public org.springframework.http.ResponseEntity<byte[]> detailImage(@PathVariable long eid,@PathVariable long iid,@RequestHeader("X-App-Token") String token){Map<String,Object> f=reports.detailImage(eid,iid,token,false);return org.springframework.http.ResponseEntity.ok().header("Cache-Control","no-store").header("X-Content-Type-Options","nosniff").header("Content-Type",f.get("mime_type").toString()).body((byte[])f.get("image_bytes"));}
    @PostMapping("/appraisals/{eid}/document") public org.springframework.http.ResponseEntity<AjaxResult> uploadDocument(@PathVariable long eid,@RequestHeader("X-App-Token") String token,@RequestParam("file") org.springframework.web.multipart.MultipartFile file)throws java.io.IOException{
        try(java.io.InputStream stream=file.getInputStream()){return org.springframework.http.ResponseEntity.ok().header("Cache-Control","no-store").body(AjaxResult.success(reports.uploadDocument(eid,token,false,"host:"+liveUser(token),file.getOriginalFilename(),stream.readNBytes(LiveAppraisals.PRIVATE_FILE_LIMIT+1))));}
    }
    @GetMapping("/appraisals/{eid}/documents/{did}") public org.springframework.http.ResponseEntity<byte[]> document(@PathVariable long eid,@PathVariable long did,@RequestHeader("X-App-Token") String token){Map<String,Object> f=reports.document(eid,did,token,false);return org.springframework.http.ResponseEntity.ok().header("Cache-Control","no-store").header("X-Content-Type-Options","nosniff").header("Content-Type",LiveAppraisalDocuments.MIME).header("Content-Disposition","attachment; filename=appraisal-"+eid+"-original.docx").body((byte[])f.get("document_bytes"));}
    @Autowired LiveService live;
    @Autowired LiveAuctionService auctions;
    @Autowired LiveMedia media;
    @Autowired LiveSocket socket;
    @Autowired LiveRecords records;
    @Autowired LiveCatalogue catalogue;
    @Autowired LiveShop shop;
    @GetMapping("/rooms/{rid}/shop") public AjaxResult shop(@PathVariable long rid,@RequestHeader(value="X-App-Token",required=false) String token,@RequestParam(defaultValue="false") boolean candidates,@RequestParam(defaultValue="1") int pageNum,@RequestParam(defaultValue="") String keyword,@RequestParam(defaultValue="false") boolean market){return AjaxResult.success(shop.goods(rid,token,candidates,pageNum,keyword,market));}
    @PostMapping("/rooms/{rid}/shop/goods") public AjaxResult shopGoods(@PathVariable long rid,@RequestHeader("X-App-Token") String token,@RequestBody Map<String,Object>b){shop.attach(rid,token,b);return AjaxResult.success();}
    @PostMapping("/rooms/{rid}/shop/import") public AjaxResult shopImport(@PathVariable long rid,@RequestHeader("X-App-Token") String token){return AjaxResult.success(shop.importGoods(rid,token));}
    @PostMapping("/rooms/{rid}/shop/featured") public AjaxResult shopFeatured(@PathVariable long rid,@RequestHeader("X-App-Token") String token,@RequestBody Map<String,Object>b){shop.feature(rid,token,b);return AjaxResult.success();}
    @PostMapping("/rooms/{rid}/shop/orders") public AjaxResult shopOrder(@PathVariable long rid,@RequestHeader("X-App-Token") String token,@RequestHeader("Idempotency-Key") String key,@RequestBody Map<String,Object>b){return AjaxResult.success(shop.purchase(rid,token,key,b));}
    @Autowired LiveAgreements agreements;
    @Autowired LiveIdentity identity;
    @Autowired LiveShowcase showcase;
    @GetMapping("/showcase") public AjaxResult showcase(@RequestHeader(value="X-App-Token",required=false) String token,@RequestParam(defaultValue="all") String status,@RequestParam(defaultValue="") String search,@RequestParam(defaultValue="false") boolean mine,@RequestParam(defaultValue="1") int pageNum){return AjaxResult.success(showcase.rooms(token,status,search,mine,pageNum));}
    @GetMapping("/showcase/{rid}") public AjaxResult showcase(@PathVariable long rid,@RequestHeader(value="X-App-Token",required=false) String token,@RequestParam(defaultValue="1") int pageNum){return AjaxResult.success(showcase.lots(rid,token,pageNum));}
    @PostMapping("/rooms/{rid}/subscription") public AjaxResult subscribe(@PathVariable long rid,@RequestHeader("X-App-Token") String token,@RequestBody Map<String,Object>b){LiveRules.require(b.get("active") instanceof Boolean,"订阅状态无效");showcase.subscribe(rid,token,Boolean.TRUE.equals(b.get("active")));return AjaxResult.success();}
    @PostMapping("/session-notices/{id}/read") public AjaxResult readSession(@RequestHeader("X-App-Token") String token,@PathVariable long id){catalogue.readSessionNotice(token,id);return AjaxResult.success();}
    @Autowired com.ruoyi.auction.service.AuctionAppService app;
    @Autowired com.ruoyi.auction.service.PayPalConfiguration exchange;
    @GetMapping("/display-rate") public AjaxResult rate(){live.available();return AjaxResult.success(exchange.displayRate());}
    @GetMapping("/auctions/{aid}/reminder") public AjaxResult lotReminder(@PathVariable long aid,@RequestHeader(value="X-App-Token",required=false) String token,@RequestParam(required=false) Long sourceRoomId){return AjaxResult.success(catalogue.lotReminder(aid,token,sourceRoomId));}
    @GetMapping("/auctions/{aid}/proxy") public AjaxResult proxy(@PathVariable long aid,@RequestHeader("X-App-Token") String token,@RequestParam(required=false) Long sourceRoomId){return AjaxResult.success(app.liveProxy(token,aid,sourceRoomId));}
    @PostMapping("/auctions/{aid}/proxy") public AjaxResult proxy(@PathVariable long aid,@RequestHeader("X-App-Token") String token,@RequestBody Map<String,Object>b,javax.servlet.http.HttpServletRequest request){return AjaxResult.success(app.configureLiveProxy(token,aid,b,com.ruoyi.common.utils.ip.IpUtils.getIpAddr(request)));}
    @GetMapping("/identity") public AjaxResult identity(@RequestHeader("X-App-Token") String token){return AjaxResult.success(identity.mine(token));}
    @PostMapping(value="/identity",consumes="multipart/form-data") public AjaxResult submitIdentity(@RequestHeader("X-App-Token") String token,@RequestParam Map<String,String>b,@RequestParam(value="front",required=false) MultipartFile front,@RequestParam(value="back",required=false) MultipartFile back,@RequestParam(value="file",required=false) MultipartFile legacy)throws java.io.IOException {
        MultipartFile first=front!=null?front:legacy;
        LiveRules.require(first!=null&&!first.isEmpty(),"请上传证件资料页");
        LiveRules.require(first.getSize()<=5*1024*1024&&(back==null||back.getSize()<=5*1024*1024),"每张材料不得超过5MB");
        return AjaxResult.success(identity.submit(token,new java.util.HashMap<String,Object>(b),first.getBytes(),back==null?null:back.getBytes()));
    }
    @GetMapping("/agreements") public AjaxResult agreements(){return AjaxResult.success(agreements.bundle());}
    @GetMapping("/my-auctions") public AjaxResult myAuctions(@RequestHeader("X-App-Token") String token,@RequestParam(defaultValue="all") String status,@RequestParam(defaultValue="1") int pageNum){return AjaxResult.success(catalogue.mine(token,status,pageNum));}
    @GetMapping("/notices") public AjaxResult notices(@RequestHeader("X-App-Token") String token,@RequestParam(defaultValue="1") int pageNum){return AjaxResult.success(catalogue.notices(token,pageNum));}
    @PostMapping("/notices/{id}/read") public AjaxResult read(@RequestHeader("X-App-Token") String token,@PathVariable long id){catalogue.readNotice(token,id);return AjaxResult.success();}
    @GetMapping("/rooms/{rid}/candidates") public AjaxResult candidates(@PathVariable long rid,@RequestHeader("X-App-Token") String token,@RequestParam(defaultValue="1") int pageNum){return AjaxResult.success(catalogue.candidates(rid,token,pageNum));}
    @GetMapping("/rooms/{rid}/goods") public AjaxResult goods(@PathVariable long rid,@RequestHeader("X-App-Token") String token,@RequestParam(defaultValue="1") int pageNum,@RequestParam(defaultValue="") String keyword){return AjaxResult.success(catalogue.goods(rid,token,pageNum,keyword));}
    @GetMapping("/rooms/{rid}/shop/auctions")
    public AjaxResult shopAuctions(@PathVariable long rid,@RequestHeader(value="X-App-Token",required=false) String token,
            @RequestParam(defaultValue="false") boolean candidates,@RequestParam(defaultValue="1") int pageNum,@RequestParam(defaultValue="") String keyword,@RequestParam(defaultValue="false") boolean market) {
        return AjaxResult.success(catalogue.shopAuctions(rid,token,candidates,pageNum,keyword,market));
    }
    @GetMapping("/my-showcases") public AjaxResult myShowcases(@RequestHeader("X-App-Token") String token) {
        return AjaxResult.success(shop.myShowcases(token));
    }
    @GetMapping("/goods/{gid}/consignments")
    public AjaxResult consignmentRooms(@PathVariable long gid,@RequestHeader("X-App-Token") String token) {
        return AjaxResult.success(shop.consignmentRooms(gid,token));
    }
    @PutMapping("/goods/{gid}/consignments/{rid}")
    public AjaxResult consign(@PathVariable long gid,@PathVariable long rid,@RequestHeader("X-App-Token") String token,@RequestParam boolean enabled) {
        shop.consign(gid,rid,token,enabled);
        return AjaxResult.success();
    }
    @PutMapping("/rooms/{rid}/store-auction-links/{aid}") public AjaxResult storeAuctionLink(@PathVariable long rid,@PathVariable long aid,@RequestHeader("X-App-Token") String token,@RequestParam boolean show,@RequestParam(defaultValue="false") boolean market){catalogue.storeAuctionLink(rid,aid,token,show,market);return AjaxResult.success();}
    @PostMapping("/rooms/{rid}/create-lot") public AjaxResult createLot(@PathVariable long rid,@RequestHeader("X-App-Token") String token,@RequestBody Map<String,Object>b){return AjaxResult.success(catalogue.createLot(rid,token,b));}
    @PostMapping("/rooms/{rid}/lots") public AjaxResult attach(@PathVariable long rid,@RequestHeader("X-App-Token") String token,@RequestBody Map<String,Object>b){catalogue.attach(rid,token,b);return AjaxResult.success();}
    @PostMapping("/rooms/{rid}/schedule") public AjaxResult schedule(@PathVariable long rid,@RequestHeader("X-App-Token") String token,@RequestBody Map<String,Object>b){catalogue.schedule(rid,token,false,"host",b);return AjaxResult.success();}
    @PostMapping("/rooms/{rid}/lots/{aid}/detail") public AjaxResult detail(@PathVariable long rid,@PathVariable long aid,@RequestHeader("X-App-Token") String token,@RequestBody Map<String,Object>b){catalogue.detail(rid,aid,token,false,"host",b);return AjaxResult.success();}
    @PostMapping("/rooms/{rid}/lots/{aid}/reservation") public AjaxResult reserve(@PathVariable long rid,@PathVariable long aid,@RequestHeader("X-App-Token") String token,@RequestBody Map<String,Object>b){LiveRules.require(b.get("enabled") instanceof Boolean,"预约状态无效");catalogue.reserve(rid,aid,token,Boolean.TRUE.equals(b.get("enabled")));return AjaxResult.success();}
    @GetMapping("/rooms/{rid}/lots/{aid}/bids") public AjaxResult bids(@PathVariable long rid,@PathVariable long aid,@RequestHeader(value="X-App-Token",required=false) String token,@RequestParam(defaultValue="1") int pageNum){return AjaxResult.success(catalogue.bids(rid,aid,token,pageNum));}
    @GetMapping("/rooms/{rid}/ranking") public AjaxResult ranking(@PathVariable long rid,@RequestHeader(value="X-App-Token",required=false) String token,@RequestParam(defaultValue="all") String kind,@RequestParam(defaultValue="1") int pageNum){return AjaxResult.success(catalogue.ranking(rid,token,kind,pageNum));}
    @GetMapping("/my-records") public AjaxResult records(@RequestHeader("X-App-Token") String token,@RequestParam Map<String,String> params){return AjaxResult.success(records.mine(token,params));}
    @GetMapping("/my-records/{eid}") public AjaxResult record(@RequestHeader("X-App-Token") String token,@PathVariable long eid){return AjaxResult.success(records.detail(token,eid));}
    @PostMapping("/rooms/{rid}/poster/image")
    @com.ruoyi.common.annotation.RateLimiter(time=60,count=10,limitType=com.ruoyi.common.enums.LimitType.IP)
    public AjaxResult exportPoster(@PathVariable long rid,org.springframework.web.multipart.MultipartFile file)throws Exception {
        // Sharing is public only after a room has been published, even for its manager.
        live.view(rid,null,false);
        AjaxResult out=AjaxResult.success();out.put("fileName",ShopPosterImageStore.saveLive(rid,file));return out;
    }
    @GetMapping("/config") public AjaxResult config(){return AjaxResult.success(live.capabilities());}
    @GetMapping("/official-rooms") public AjaxResult officialRooms(){return AjaxResult.success(live.officialRooms());}
    @GetMapping("/rooms") public AjaxResult rooms(@RequestParam(defaultValue="") String category,@RequestParam(defaultValue="") String keyword){return AjaxResult.success(live.rooms(false,category,keyword));}
    @GetMapping("/store-rooms") public AjaxResult storeRooms(@RequestParam long merchantId){return AjaxResult.success(live.storeRooms(merchantId));}
    @GetMapping("/mine") public AjaxResult mine(@RequestHeader("X-App-Token") String token){return AjaxResult.success(live.mine(token));}
    @GetMapping("/rooms/{rid}") public AjaxResult room(@PathVariable long rid,@RequestHeader(value="X-App-Token",required=false) String token,@RequestParam(required=false) Long auctionId){return AjaxResult.success(live.view(rid,token,false,auctionId));}
    @PostMapping("/rooms/{rid}/follow") public AjaxResult followHost(@PathVariable long rid,@RequestHeader("X-App-Token") String token,@RequestBody Map<String,Object> b) {
        LiveRules.require(b.get("active") instanceof Boolean,"请选择关注状态");
        return AjaxResult.success(live.followHost(rid,token,Boolean.TRUE.equals(b.get("active"))));
    }
    @GetMapping("/rooms/{rid}/queue") public AjaxResult queue(@PathVariable long rid,@RequestHeader(value="X-App-Token",required=false) String token,@RequestParam(defaultValue="") String kind,@RequestParam(defaultValue="1") int pageNum){return AjaxResult.success(live.queuePage(rid,token,false,kind,pageNum));}
    @GetMapping("/rooms/{rid}/restrictions") public AjaxResult restrictions(@PathVariable long rid,@RequestHeader("X-App-Token") String token,@RequestParam(defaultValue="1") int pageNum){return AjaxResult.success(live.hostRestrictions(rid,token,pageNum));}
    @GetMapping("/rooms/{rid}/events") public AjaxResult events(@PathVariable long rid,@RequestParam(defaultValue="0") long after,@RequestHeader(value="X-App-Token",required=false) String token){return AjaxResult.success(live.events(rid,after,token));}
    @PostMapping("/rooms/{rid}/ticket") public AjaxResult ticket(@PathVariable long rid,@RequestHeader(value="X-App-Token",required=false) String token,@RequestBody Map<String,Object>b){live.view(rid,token,false);return AjaxResult.success(socket.issue(rid,live.viewerIdentity(token,LiveRules.text(b.get("visitor"),36,false))));}
    @PostMapping("/rooms/{rid}/preview-media") public AjaxResult previewMedia(@PathVariable long rid,@RequestHeader(value="X-App-Token",required=false) String token){return AjaxResult.success(media.preview(rid,token));}
    @PostMapping("/rooms/{rid}/media") public AjaxResult media(@PathVariable long rid,@RequestHeader(value="X-App-Token",required=false) String token){return AjaxResult.success(media.credentials(rid,token));}
    @PostMapping("/rooms/{rid}/entries") public AjaxResult apply(@PathVariable long rid,@RequestHeader("X-App-Token") String token,@RequestBody Map<String,Object> b){return AjaxResult.success(live.apply(rid,token,b));}
    @PostMapping("/rooms/{rid}/entries/{eid}") public AjaxResult action(@PathVariable long rid,@PathVariable long eid,@RequestHeader("X-App-Token") String token,@RequestBody Map<String,Object>b){live.queueAction(rid,eid,token,false,"host/user",b);return AjaxResult.success();}
    @PostMapping("/rooms/{rid}/entries/{eid}/connected") public AjaxResult connected(@PathVariable long rid,@PathVariable long eid,@RequestHeader("X-App-Token") String token){live.connected(rid,eid,token);return AjaxResult.success();}
    @PostMapping("/rooms/{rid}/entries/{eid}/connection") public AjaxResult connection(@PathVariable long rid,@PathVariable long eid,@RequestHeader("X-App-Token") String token,@RequestBody Map<String,Object>b){live.connection(rid,eid,token,LiveRules.yes(b.get("ready")));return AjaxResult.success();}
    @PostMapping("/rooms/{rid}/chat") public AjaxResult chat(@PathVariable long rid,@RequestHeader("X-App-Token") String token,@RequestBody Map<String,Object>b){live.chat(rid,token,b);return AjaxResult.success();}
    @GetMapping("/rooms/{rid}/chat/{eid}") public AjaxResult chatAuthor(@PathVariable long rid,@PathVariable long eid,@RequestHeader("X-App-Token") String token){return AjaxResult.success(live.chatAuthor(rid,eid,token,false));}
    @PostMapping("/rooms/{rid}/chat/{eid}/remove") public AjaxResult removeChat(@PathVariable long rid,@PathVariable long eid,@RequestHeader("X-App-Token") String token,@RequestBody Map<String,Object>b){live.removeChat(rid,eid,token,false,"host",b);return AjaxResult.success();}
    @PostMapping("/rooms/{rid}/appraisal-timing") public AjaxResult appraisalTiming(@PathVariable long rid,@RequestHeader("X-App-Token") String token,@RequestBody Map<String,Object>b){return AjaxResult.success(live.saveAppraisalTiming(rid,token,b));}
    @PostMapping("/rooms/{rid}/control") public AjaxResult control(@PathVariable long rid,@RequestHeader("X-App-Token") String token,@RequestBody Map<String,Object>b){return AjaxResult.success(live.control(rid,token,false,"host",b));}
    @PostMapping("/rooms/{rid}/lots/{aid}") public AjaxResult lot(@PathVariable long rid,@PathVariable long aid,@RequestHeader("X-App-Token") String token,@RequestBody Map<String,Object>b){auctions.control(rid,aid,token,false,"host",b);return AjaxResult.success();}
    @PostMapping("/rooms/{rid}/restrict") public AjaxResult restrict(@PathVariable long rid,@RequestHeader("X-App-Token") String token,@RequestBody Map<String,Object>b){live.restrict(rid,token,false,"host",b);return AjaxResult.success();}
}
