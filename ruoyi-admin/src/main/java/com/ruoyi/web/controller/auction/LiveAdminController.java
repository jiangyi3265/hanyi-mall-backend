package com.ruoyi.web.controller.auction;

import java.util.Map;
import com.ruoyi.auction.live.*;
import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.ResponseEntity;

@RestController
@RequestMapping("/auction/admin/live")
@PreAuthorize("@ss.hasPermi('auction:live:manage')")
public class LiveAdminController extends BaseController {
    @Autowired LiveDirectory directory;
    @GetMapping("/directory-cards") public AjaxResult cards(@RequestParam String list,@RequestParam(defaultValue="") String keyword,@RequestParam(defaultValue="1") int page){return success(directory.manageCards(list,keyword,page));}
    @PutMapping("/directory-cards/{rid}") public AjaxResult setCard(@PathVariable long rid,@RequestParam String list,@RequestParam boolean visible){directory.setCard(rid,list,visible,getUsername());return success();}
    @GetMapping("/directory-config") public AjaxResult directory(){return success(directory.read());}
    @PutMapping("/directory-config") public AjaxResult directory(@RequestBody Map<String,Object>b){return success(directory.save(b,getUsername()));}
    @Autowired LiveRoomDecoration decorations;
    @GetMapping("/rooms/{rid}/decoration") public AjaxResult decoration(@PathVariable long rid){live.room(rid,false);return success(decorations.read(rid));}
    @PostMapping("/rooms/{rid}/decoration") public AjaxResult decoration(@PathVariable long rid,@RequestBody Map<String,Object>b){return success(decorations.saveAdmin(rid,getUserId(),getUsername(),b));}
    @Autowired CommerceFeatureConfig featureConfig;
    @GetMapping("/feature-config") public AjaxResult featureConfig(){return success(featureConfig.read());}
    @PutMapping("/feature-config") public AjaxResult featureConfig(@RequestBody Map<String,Object>b){return success(featureConfig.save(b,getUsername()));}
    @Autowired LiveReportImages reportImages;
    @PostMapping("/appraisals/{eid}/export-image") public ResponseEntity<AjaxResult> exportImage(@PathVariable long eid,@RequestParam int version,@RequestParam("file") org.springframework.web.multipart.MultipartFile file)throws java.io.IOException{
        try(java.io.InputStream stream=file.getInputStream()){return ResponseEntity.ok().header("Cache-Control","no-store").body(success(reportImages.create(eid,version,null,true,stream.readNBytes(LiveReportImages.MAX_BYTES+1))));}
    }
    @Autowired LiveAppraisals reports;
    @GetMapping("/appraisals/{eid}") public ResponseEntity<AjaxResult> report(@PathVariable long eid,@RequestParam(defaultValue="0") int version){return ResponseEntity.ok().header("Cache-Control","no-store").body(success(reports.read(eid,null,true,version)));}
    @PostMapping("/appraisals/{eid}") public ResponseEntity<AjaxResult> reportSave(@PathVariable long eid,@RequestBody Map<String,Object>b){return ResponseEntity.ok().header("Cache-Control","no-store").body(success(reports.save(eid,null,true,getUsername(),b)));}
    @PostMapping("/appraisals/{eid}/images") public AjaxResult reportUpload(@PathVariable long eid,@RequestParam("file") org.springframework.web.multipart.MultipartFile file)throws java.io.IOException{try(java.io.InputStream stream=file.getInputStream()){return success(java.util.Collections.singletonMap("id",reports.upload(eid,null,true,getUsername(),stream.readNBytes(2097153))));}}
    @GetMapping("/appraisals/{eid}/images/{iid}") public ResponseEntity<byte[]> reportImage(@PathVariable long eid,@PathVariable long iid){Map<String,Object> f=reports.image(eid,iid,null,true);return ResponseEntity.ok().header("Cache-Control","no-store").header("X-Content-Type-Options","nosniff").header("Content-Type",f.get("mime_type").toString()).body((byte[])f.get("image_bytes"));}
    @GetMapping("/appraisals/{eid}/download") public ResponseEntity<byte[]> reportDownload(@PathVariable long eid,@RequestParam(defaultValue="0") int version,@RequestParam(defaultValue="docx") String format){
        LiveRules.require("docx".equals(format)||"html".equals(format),"下载格式无效");boolean html="html".equals(format);
        return ResponseEntity.ok().header("Cache-Control","no-store").header("Content-Type",html?"text/html; charset=UTF-8":LiveAppraisalDocuments.MIME).header("X-Content-Type-Options","nosniff").header("Content-Disposition","attachment; filename=appraisal-"+eid+"."+format).body(html?reports.export(eid,version,null,true):reports.exportWord(eid,version,null,true));
    }
    @GetMapping("/appraisals/{eid}/details") public ResponseEntity<AjaxResult> details(@PathVariable long eid){return ResponseEntity.ok().header("Cache-Control","no-store").body(success(reports.details(eid,null,true)));}
    @GetMapping("/appraisals/{eid}/details/{iid}") public ResponseEntity<byte[]> detailImage(@PathVariable long eid,@PathVariable long iid){Map<String,Object> f=reports.detailImage(eid,iid,null,true);return ResponseEntity.ok().header("Cache-Control","no-store").header("X-Content-Type-Options","nosniff").header("Content-Type",f.get("mime_type").toString()).body((byte[])f.get("image_bytes"));}
    @PostMapping("/appraisals/{eid}/document") public ResponseEntity<AjaxResult> uploadDocument(@PathVariable long eid,@RequestParam("file") org.springframework.web.multipart.MultipartFile file)throws java.io.IOException{
        try(java.io.InputStream stream=file.getInputStream()){return ResponseEntity.ok().header("Cache-Control","no-store").body(success(reports.uploadDocument(eid,null,true,getUsername(),file.getOriginalFilename(),stream.readNBytes(LiveAppraisals.PRIVATE_FILE_LIMIT+1))));}
    }
    @GetMapping("/appraisals/{eid}/documents/{did}") public ResponseEntity<byte[]> document(@PathVariable long eid,@PathVariable long did){Map<String,Object> f=reports.document(eid,did,null,true);return ResponseEntity.ok().header("Cache-Control","no-store").header("X-Content-Type-Options","nosniff").header("Content-Type",LiveAppraisalDocuments.MIME).header("Content-Disposition","attachment; filename=appraisal-"+eid+"-original.docx").body((byte[])f.get("document_bytes"));}
    @Autowired LiveService live;
    @Autowired LiveAuctionService auctions;
    @Autowired LiveStore db;
    @Autowired LiveRecords records;
    @Autowired LiveCatalogue catalogue;
    @Autowired LiveAgreements agreements;
    @Autowired LiveIdentity identity;
    @Autowired LiveGiftImageUpload giftImages;
    @PostMapping("/products/image")
    public AjaxResult uploadGiftImage(@RequestParam("file") org.springframework.web.multipart.MultipartFile file,
            @RequestParam(defaultValue="true") boolean removeBackground) throws java.io.IOException {
        try (java.io.InputStream stream = file.getInputStream()) {
            String path = giftImages.upload(file.getOriginalFilename(), stream, removeBackground);
            AjaxResult result = success();
            result.put("fileName", path);
            result.put("url", path);
            return result;
        }
    }
    @Autowired LiveGiftMediaUpload giftMedia;
    @PostMapping("/products/animation")
    public AjaxResult uploadGiftAnimation(@RequestParam("file") org.springframework.web.multipart.MultipartFile file,
            @RequestParam(defaultValue="auto") String background) throws java.io.IOException {
        String path = giftMedia.upload(file, background);
        AjaxResult result = success();
        result.put("fileName", path);
        result.put("url", path);
        return result;
    }
    @GetMapping("/rooms/{rid}/ranking") public AjaxResult ranking(@PathVariable long rid,@RequestParam(defaultValue="all") String kind,@RequestParam(defaultValue="1") int pageNum){return success(catalogue.adminRanking(rid,kind,pageNum));}
    @GetMapping("/identity") public AjaxResult identity(@RequestParam(defaultValue="pending") String status,@RequestParam(defaultValue="1") int pageNum){return success(identity.applications(status,pageNum));}
    @GetMapping("/identity/{id}") public ResponseEntity<AjaxResult> identity(@PathVariable long id){return ResponseEntity.ok().header("Cache-Control","no-store").body(success(identity.read(id,getUsername(),"detail")));}
    @GetMapping("/identity/{id}/evidence") public ResponseEntity<byte[]> evidence(@PathVariable long id,@RequestParam(defaultValue="front") String side){LiveRules.require("front".equals(side)||"back".equals(side),"材料页无效");Map<String,Object> file=identity.read(id,getUsername(),side);return ResponseEntity.ok().header("Cache-Control","no-store").header("X-Content-Type-Options","nosniff").header("Content-Disposition","attachment; filename=identity-evidence").header("Content-Type",file.get("type").toString()).body((byte[])file.get("bytes"));}
    @PostMapping("/identity/{id}/review") public AjaxResult review(@PathVariable long id,@RequestBody Map<String,Object>b){identity.review(id,b,getUsername());return success();}
    @GetMapping("/agreements") public AjaxResult agreements(){return success(agreements.admin());}
    @PostMapping("/agreements") public AjaxResult draft(@RequestBody Map<String,Object>b){return success(agreements.draft(b,getUsername()));}
    @PostMapping("/agreements/{id}/publish") public AjaxResult publish(@PathVariable long id){agreements.publish(id,getUsername());return success();}
    @PostMapping("/rooms/{rid}/schedule") public AjaxResult schedule(@PathVariable long rid,@RequestBody Map<String,Object>b){catalogue.schedule(rid,null,true,getUsername(),b);return success();}
    @PostMapping("/rooms/{rid}/lots/{aid}/detail") public AjaxResult lotDetail(@PathVariable long rid,@PathVariable long aid,@RequestBody Map<String,Object>b){catalogue.detail(rid,aid,null,true,getUsername(),b);return success();}
    @GetMapping("/records/{type}") public AjaxResult records(@PathVariable String type,@RequestParam Map<String,String> params){return success(records.admin(type,params));}
    @GetMapping("/entries/{eid}/report") public AjaxResult entry(@PathVariable long eid){return success(records.adminEntry(eid));}
    @GetMapping("/records/{type}/export") public ResponseEntity<byte[]> export(@PathVariable String type,@RequestParam Map<String,String> params){
        byte[] csv=records.export(type,params,getUsername());
        return ResponseEntity.ok().header("Content-Type","text/csv; charset=UTF-8").header("Cache-Control","no-store").header("Content-Disposition","attachment; filename=live-records.csv").body(csv);
    }
    @GetMapping("/settings") public AjaxResult settings(){return success(live.settings());}
    @PutMapping("/settings") public AjaxResult settings(@RequestBody Map<String,Object>b){live.saveSettings(b,getUsername());return success();}
    @GetMapping("/rooms") public AjaxResult rooms(){return success(live.rooms(true));}
    @GetMapping("/rooms/{rid}") public AjaxResult room(@PathVariable long rid){return success(live.view(rid,null,true));}
    @GetMapping("/rooms/{rid}/queue") public AjaxResult queuePage(@PathVariable long rid,@RequestParam(defaultValue="") String kind,@RequestParam(defaultValue="1") int pageNum){return success(live.queuePage(rid,null,true,kind,pageNum));}
    @PostMapping("/rooms") public AjaxResult create(@RequestBody Map<String,Object>b){return success(live.saveRoom(null,b,getUsername()));}
    @PutMapping("/rooms/{rid}") public AjaxResult save(@PathVariable long rid,@RequestBody Map<String,Object>b){return success(live.saveRoom(rid,b,getUsername()));}
    @PostMapping("/rooms/{rid}/control") public AjaxResult control(@PathVariable long rid,@RequestBody Map<String,Object>b){return success(live.control(rid,null,true,getUsername(),b));}
    @PostMapping("/rooms/{rid}/lots") public AjaxResult attach(@PathVariable long rid,@RequestBody Map<String,Object>b){auctions.attach(rid,b,getUsername());return success();}
    @PostMapping("/rooms/{rid}/lots/{aid}") public AjaxResult lot(@PathVariable long rid,@PathVariable long aid,@RequestBody Map<String,Object>b){auctions.control(rid,aid,null,true,getUsername(),b);return success();}
    @PostMapping("/rooms/{rid}/entries/{eid}") public AjaxResult queue(@PathVariable long rid,@PathVariable long eid,@RequestBody Map<String,Object>b){live.queueAction(rid,eid,null,true,getUsername(),b);return success();}
    @PostMapping("/rooms/{rid}/restrict") public AjaxResult restrict(@PathVariable long rid,@RequestBody Map<String,Object>b){live.restrict(rid,null,true,getUsername(),b);return success();}
    @PostMapping("/rooms/{rid}/chat/{eid}/remove") public AjaxResult removeChat(@PathVariable long rid,@PathVariable long eid,@RequestBody Map<String,Object>b){live.removeChat(rid,eid,null,true,getUsername(),b);return success();}
    @GetMapping("/rooms/{rid}/audit") public AjaxResult audit(@PathVariable long rid){return success(live.audit(rid));}
    @GetMapping("/products") public AjaxResult products(@RequestParam(defaultValue="false") boolean archived){return success(live.products(archived));}
    @PostMapping("/products/{pid}/restore") public AjaxResult restore(@PathVariable long pid){live.restoreProduct(pid,getUsername());return success();}
    @PostMapping("/products") public AjaxResult createProduct(@RequestBody Map<String,Object>b){return success(live.saveProduct(null,b,getUsername()));}
    @PutMapping("/products/{pid}") public AjaxResult product(@PathVariable long pid,@RequestBody Map<String,Object>b){return success(live.saveProduct(pid,b,getUsername()));}
    @DeleteMapping("/products/{pid}") public AjaxResult remove(@PathVariable long pid){live.removeProduct(pid,getUsername());return success();}
    @PostMapping("/verification/{uid}") public AjaxResult verify(@PathVariable long uid,@RequestBody Map<String,Object>b){live.verify(uid,b,getUsername());return success();}
    @GetMapping("/refunds") public AjaxResult refunds(){live.available();return success(db.list("SELECT * FROM live_refund ORDER BY entry_id DESC LIMIT 200"));}
    @GetMapping("/relist") public AjaxResult relist(){live.available();return success(db.list("SELECT * FROM live_relist ORDER BY created_at DESC LIMIT 200"));}
    @GetMapping("/keywords") public AjaxResult keywords(){live.available();return success(db.list("SELECT word FROM live_keyword ORDER BY word"));}
    @PostMapping("/keywords") public AjaxResult keyword(@RequestBody Map<String,Object>b){live.keyword(b,getUsername());return success();}
    @GetMapping("/stats") public AjaxResult stats(@RequestParam Map<String,String> params){return success(records.stats(params));}
}
