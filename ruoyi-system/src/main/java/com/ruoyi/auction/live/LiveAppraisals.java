package com.ruoyi.auction.live;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.concurrent.Semaphore;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import com.alibaba.fastjson2.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.ruoyi.auction.live.LiveRules.*;

/** Private single-item appraisals; older reports retain their items and published versions. */
@Service
public class LiveAppraisals {
    public static final int PRIVATE_FILE_LIMIT=10*1024*1024;
    public static final String DISCLAIMER=LiveAppraisalDocuments.DISCLAIMER;
    public static final String DISCLAIMER_EN="This appraisal is for reference only and must not be used as a basis for trading or auctioning.";
    private static final Semaphore IMAGE_VALIDATION=new Semaphore(1);
    private static final String ELIGIBLE="COALESCE(JSON_UNQUOTE(JSON_EXTRACT(e.product_snapshot,'$.genericCohost')),'false')<>'true' AND e.kind IN ('free','paid') AND e.status IN ('connected','completed') AND (e.connected_at IS NOT NULL OR EXISTS (SELECT 1 FROM live_call_clock c WHERE c.entry_id=e.id AND (c.served_ms>0 OR c.running_since_ms IS NOT NULL)) OR (e.status='completed' AND e.report_enabled=1))";
    @Autowired LiveStore db;
    @Autowired LiveService live;
    @Autowired LiveCommerce commerce;
    @Transactional(readOnly=true)
    public Map<String,Object> list(long rid,String token,int page){
        live.host(live.room(rid,false),live.user(token),false);require(page>0&&page<=100000,"页码无效");
        String where=" FROM live_entry e LEFT JOIN live_appraisal_report r ON r.entry_id=e.id LEFT JOIN auc_user u ON u.user_id=e.user_id WHERE e.room_id=? AND "+ELIGIBLE;
        return map("total",db.count("SELECT COUNT(*)"+where,rid),"rows",db.list("SELECT e.id,e.id entryId,e.status,e.ended_at,CONCAT(LEFT(COALESCE(NULLIF(u.nickname,''),'用户'),1),'***') nickname,COALESCE(r.published_version,0) published_version"+where+" ORDER BY e.id DESC LIMIT 10 OFFSET ?",rid,(page-1)*10));
    }
    Map<String,Object> access(long eid,String token,boolean admin,boolean lock){
        // Authenticate before looking up private records, including unknown entry IDs.
        long uid=admin?0:live.user(token);
        Map<String,Object> peek=db.one("SELECT room_id FROM live_entry WHERE id=?",eid);require(peek!=null,"服务记录不存在");
        Map<String,Object> r=live.room(id(peek.get("room_id")),lock);
        Map<String,Object> e=db.one("SELECT * FROM live_entry WHERE id=?"+(lock?" FOR UPDATE":""),eid);require(e!=null,"服务记录不存在");
        boolean manager=admin||uid==id(r.get("host_user_id"));
        if("image".equals(e.get("kind"))){
            Map<String,Object> assignment=db.one("SELECT expert_user_id FROM live_image_appraisal WHERE entry_id=?",eid);
            require(assignment!=null,"图文鉴宝资料不存在");
            e.put("reportExpertUserId",assignment.get("expert_user_id"));
            manager=admin||(uid==id(assignment.get("expert_user_id"))&&LiveImageAppraisals.PAID.contains(e.get("status")));
            require(manager||uid==id(e.get("user_id")),"无权查看此鉴宝报告");
            e.put("canEdit",manager&&Arrays.asList("reviewing","completed").contains(e.get("status")));
            e.put("canUploadDetails",!admin&&uid==id(e.get("user_id"))&&"draft".equals(e.get("status")));
            return e;
        }
        require(manager||uid==id(e.get("user_id")),"无权查看此鉴宝报告");
        require(Arrays.asList("free","paid").contains(e.get("kind")),"此记录不是连麦鉴宝申请");
        Map<String,Object> snapshot=e.get("product_snapshot")==null?Collections.emptyMap():JSON.parseObject(e.get("product_snapshot").toString());require(!yes(snapshot.get("genericCohost")),"普通连麦不提供鉴宝资料和鉴定报告");
        e.put("reportExpertUserId",r.get("host_user_id"));
        e.put("canEdit",manager);
        e.put("canUploadDetails",!admin&&uid==id(e.get("user_id"))&&"connected".equals(e.get("status"))&&Objects.equals(e.get("id"),r.get("active_entry_id")));
        return e;
    }
    Map<String,Object> entry(long eid,String token,boolean admin,boolean write){
        Map<String,Object> e=access(eid,token,admin,write);
        require("image".equals(e.get("kind"))?LiveImageAppraisals.PAID.contains(e.get("status")):db.count("SELECT COUNT(*) FROM live_entry e WHERE e.id=? AND "+ELIGIBLE,eid)==1,"请在服务到账或实际连麦后查看鉴宝报告");
        require(!write||yes(e.get("canEdit")),"仅本场主播或运营人员可编辑报告");return e;
    }
    Map<String,Object> blank(Map<String,Object> e){return map("title","鉴宝意见报告","title_en","Appraisal opinion report","expert","","summary",Objects.toString(e.get("report"),""),"summary_en",Objects.toString(e.get("report_en"),""),"items",new ArrayList<>());}
    private String assignedExpertName(Map<String,Object> entry){
        Map<String,Object> profile=db.one("SELECT COALESCE(NULLIF(TRIM(real_name),''),TRIM(nickname)) AS expert FROM auc_user WHERE user_id=?",entry.get("reportExpertUserId"));
        return profile==null?"":Objects.toString(profile.get("expert"),"");
    }
    @Transactional(readOnly=true)
    public Map<String,Object> read(long eid,String token,boolean admin,int version){
        Map<String,Object> e=entry(eid,token,admin,false),current=db.one("SELECT * FROM live_appraisal_report WHERE entry_id=?",eid);
        int published=current==null?0:((Number)current.get("published_version")).intValue();
        int selected=version==0?published:version;Map<String,Object> v=selected==0?null:db.one("SELECT content_json,published_at FROM live_appraisal_report_version WHERE entry_id=? AND version=?",eid,selected);
        require(version==0||v!=null,"报告版本不存在");
        Map<String,Object> result=map("entryId",eid,"canEdit",e.get("canEdit"),"revision",current==null?0:current.get("revision"),"publishedVersion",published,"selectedVersion",selected,"report",v==null?null:JSON.parseObject(v.get("content_json").toString()),"publishedAt",v==null?null:epoch(v.get("published_at")),"versions",db.list("SELECT version,UNIX_TIMESTAMP(published_at)*1000 published_at FROM live_appraisal_report_version WHERE entry_id=? ORDER BY version DESC",eid));
        Map<String,Object> person=db.one("SELECT CONCAT(LEFT(COALESCE(NULLIF(nickname,''),'用户'),1),'***') nickname FROM auc_user WHERE user_id=?",e.get("user_id"));result.put("nickname",person==null?"用户":person.get("nickname"));
        result.put("disclaimer",DISCLAIMER);result.put("disclaimerEn",DISCLAIMER_EN);
        if(yes(e.get("canEdit"))){
            Map<String,Object> draft=current==null?blank(e):JSON.parseObject(current.get("draft_json").toString());
            if(Objects.toString(draft.get("expert"),"").trim().isEmpty())draft.put("expert",assignedExpertName(e));
            result.put("draft",draft);
        }
        return result;
    }
    Map<String,Object> validate(long eid,Map<String,Object> body,boolean publishing,int maxItems){
        Map<String,Object> out=new LinkedHashMap<>();
        boolean attached=body.get("documentId")!=null&&!"".equals(body.get("documentId"));
        if(attached){long did=id(body.get("documentId"));Map<String,Object> file=db.one("SELECT id,filename,document_text,byte_size FROM live_appraisal_document WHERE id=? AND entry_id=?",did,eid);require(file!=null,"Word文件不属于本次鉴宝");out.put("documentId",did);out.put("documentText",file.get("document_text"));out.put("documentName",file.get("filename"));out.put("documentSize",file.get("byte_size"));}
        for(String field:Arrays.asList("title","title_en","expert","summary","summary_en"))out.put(field,text(body.get(field),field.startsWith("summary")?6000:160,publishing&&(field.equals("title")||field.equals("expert"))));
        out.put("issuer",text(body.get("issuer"),160,false));
        Object certificates=body.getOrDefault("certificates",Collections.emptyList());
        require(certificates instanceof List&&((List<?>)certificates).size()<=10,"证书图片最多10张");
        List<Long> certificateIds=new ArrayList<>();
        for(Object rawId:(List<?>)certificates){long iid=id(rawId);require(!certificateIds.contains(iid)&&db.count("SELECT COUNT(*) FROM live_appraisal_image WHERE id=? AND entry_id=?",iid,eid)==1,"证书图片重复或不属于本次鉴宝");certificateIds.add(iid);}
        out.put("certificates",certificateIds);
        Object raw=body.getOrDefault("items",Collections.emptyList());require(raw instanceof List,"请填写藏品列表");List<?> rows=(List<?>)raw;
        require(rows.size()<=maxItems,maxItems==1?"每次鉴宝限一件藏品":"旧报告可以修订已有藏品，不能新增藏品");
        boolean hasComments=!out.get("summary").toString().isEmpty();
        List<Object> items=new ArrayList<>();Set<Long> allImages=new HashSet<>();
        for(Object value:rows){
            require(value instanceof Map,"藏品内容无效");Map<?,?> row=(Map<?,?>)value;Map<String,Object> item=new LinkedHashMap<>();
            for(String field:Arrays.asList("title","title_en","description","description_en","conclusion","conclusion_en"))item.put(field,text(row.get(field),field.startsWith("title")?160:4000,publishing&&field.equals("title")));
            hasComments|=!item.get("conclusion").toString().isEmpty();
            for(String field:Arrays.asList("material","dimensions","weight","era","condition"))item.put(field,text(row.get(field),160,false));
            item.put("craft",text(row.get("craft"),4000,false));
            Object images=row.get("images");require(images instanceof List&&((List<?>)images).size()<=6,"每件藏品最多6张图片");List<Long> ids=new ArrayList<>();
            for(Object rawId:(List<?>)images){long imageId=id(rawId);require(!ids.contains(imageId),"图片重复");require(db.count("SELECT COUNT(*) FROM live_appraisal_image WHERE id=? AND entry_id=?",imageId,eid)==1,"图片不属于本次鉴宝");ids.add(imageId);allImages.add(imageId);}
            item.put("images",ids);items.add(item);
        }
        require(!publishing||attached||hasComments,"请填写鉴定评语或上传Word评语");
        require(allImages.size()<=60,"一份报告最多60张图片");out.put("items",items);return out;
    }
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> save(long eid,String token,boolean admin,String actor,Map<String,Object> body){
        Map<String,Object> e=entry(eid,token,admin,true);Map<String,Object> current=db.one("SELECT * FROM live_appraisal_report WHERE entry_id=? FOR UPDATE",eid);
        long revision=current==null?0:((Number)current.get("revision")).longValue();
        require(String.valueOf(revision).equals(String.valueOf(body.get("revision"))),"报告已被其他操作更新，请重新读取后编辑");
        boolean publish=yes(body.get("publish"));Object document=body.get("document");require(document instanceof Map,"报告内容无效");
        Map<String,Object> previous=current==null?Collections.emptyMap():JSON.parseObject(current.get("draft_json").toString());
        List<?> previousItems=(List<?>)previous.getOrDefault("items",Collections.emptyList());
        int maxItems=Math.min(12,Math.max(1,previousItems.size()));
        @SuppressWarnings("unchecked") Map<String,Object> submitted=new LinkedHashMap<>((Map<String,Object>)document);
        if(Objects.toString(submitted.get("expert"),"").trim().isEmpty()){
            String signature=Objects.toString(previous.get("expert"),"").trim();
            submitted.put("expert",signature.isEmpty()?assignedExpertName(e):signature);
        }
        Map<String,Object> clean=validate(eid,submitted,publish,maxItems);
        int version=current==null?0:((Number)current.get("published_version")).intValue();if(publish)version++;
        if(publish){clean.put("reportNumber","HY-JD-"+eid+"-V"+version);clean.put("issuedDate",java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).toString());}
        String json=JSON.toJSONString(clean);
        if(publish&&"image".equals(e.get("kind"))){
            require(Arrays.asList("reviewing","completed").contains(e.get("status")),"请先接单再发布报告");
            commerce.complete(e);
            db.update("UPDATE live_entry SET status='completed',ended_at=COALESCE(ended_at,CURRENT_TIMESTAMP(3)) WHERE id=?",eid);
        }
        db.update("INSERT INTO live_appraisal_report(entry_id,revision,draft_json,published_version,updated_by) VALUES(?,?,?,?,?) ON DUPLICATE KEY UPDATE revision=VALUES(revision),draft_json=VALUES(draft_json),published_version=VALUES(published_version),updated_by=VALUES(updated_by)",eid,revision+1,json,version,actor);
        if(publish)db.update("INSERT INTO live_appraisal_report_version(entry_id,version,content_json,published_by) VALUES(?,?,?,?)",eid,version,json,actor);
        live.audit(id(e.get("room_id")),actor,publish?"report_publish":"report_draft",eid,map("revision",revision+1,"version",version,"items",((List<?>)clean.get("items")).size()),"");
        return read(eid,token,admin,0);
    }
    /** Separate customer originals: these are never public and never become report edits. */
    @Transactional(readOnly=true)
    public Map<String,Object> details(long eid,String token,boolean admin){
        Map<String,Object> e=access(eid,token,admin,false);
        return detailResult(eid,e,false);
    }
    private Map<String,Object> detailResult(long eid,Map<String,Object> e,boolean lock){
        List<Map<String,Object>> images=db.list("SELECT id,mime_type,byte_size,width,height,created_at FROM live_appraisal_detail_image WHERE entry_id=? ORDER BY id"+(lock?" FOR UPDATE":""),eid);
        Map<String,Object> intro=db.one("SELECT introduction,revision FROM live_appraisal_introduction WHERE entry_id=?"+(lock?" FOR UPDATE":""),eid);
        return map("entryId",eid,"canEdit",e.get("canEdit"),"canDescribe",yes(e.get("canUploadDetails")),"introduction",intro==null?"":intro.get("introduction"),"introductionRevision",intro==null?0:intro.get("revision"),"canUpload",yes(e.get("canUploadDetails"))&&images.size()<10,"limit",10,"maxBytes",PRIVATE_FILE_LIMIT,"count",images.size(),"images",images);
    }
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> describe(long eid,String token,Map<String,Object> body){
        Map<String,Object> e=access(eid,token,false,true);require(yes(e.get("canUploadDetails")),"仅本次连麦客户可修改藏品介绍");
        Map<String,Object> prior=db.one("SELECT introduction,revision FROM live_appraisal_introduction WHERE entry_id=? FOR UPDATE",eid);
        long revision=prior==null?0:id(prior.get("revision"));
        String submittedRevision=String.valueOf(body.get("revision"));
        String intro=text(body.get("introduction"),4000,false);
        // A one-step submission may retry after the server saved the text but its response was lost.
        if ("image".equals(e.get("kind")) && prior!=null && String.valueOf(revision-1).equals(submittedRevision)
                && intro.equals(prior.get("introduction"))) return detailResult(eid,e,true);
        require(String.valueOf(revision).equals(submittedRevision),"藏品介绍已更新，请刷新后重试");
        db.update("INSERT INTO live_appraisal_introduction(entry_id,revision,introduction) VALUES(?,?,?) ON DUPLICATE KEY UPDATE revision=VALUES(revision),introduction=VALUES(introduction)",eid,revision+1,intro);
        live.audit(id(e.get("room_id")),"user:"+e.get("user_id"),"appraisal_introduction",eid,map("revision",revision+1),"");
        return detailResult(eid,e,true);
    }
    static Map<String,Object> inspectImage(byte[] bytes,int maxBytes,long maxPixels){
        require(bytes!=null&&bytes.length>0&&bytes.length<=maxBytes,"图片须为"+(maxBytes/1024/1024)+"MB以内的JPEG或PNG");
        require(IMAGE_VALIDATION.tryAcquire(),"正在处理高清图片，请稍后重试");
        try(ImageInputStream stream=ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))){
            Iterator<ImageReader> readers=ImageIO.getImageReaders(stream);require(readers.hasNext(),"无法识别图片");ImageReader reader=readers.next();
            try{reader.setInput(stream);String format=reader.getFormatName().toLowerCase(Locale.ROOT);require(Arrays.asList("jpeg","jpg","png").contains(format),"仅支持JPEG或PNG");int width=reader.getWidth(0),height=reader.getHeight(0);require(width>0&&height>0&&(long)width*height<=maxPixels,"图片像素过大，请选择4800万像素以内的图片");require(reader.read(0)!=null,"图片内容损坏");return map("mime_type",format.equals("png")?"image/png":"image/jpeg","width",width,"height",height);}finally{reader.dispose();}
        }catch(IOException ex){throw new com.ruoyi.common.exception.ServiceException("图片内容损坏");}finally{IMAGE_VALIDATION.release();}
    }
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> uploadDetail(long eid,String token,boolean admin,byte[] bytes){
        Map<String,Object> e=access(eid,token,admin,true);require(yes(e.get("canUploadDetails")),"仅当前连麦客户可上传自己的藏品细节图");
        require(bytes!=null&&bytes.length>0&&bytes.length<=PRIVATE_FILE_LIMIT,"图片须为10MB以内的JPEG或PNG");String hash=sha256(bytes);
        // A locking current read is required even after the entry lock: access()
        // may already have established an older REPEATABLE READ snapshot.
        List<Map<String,Object>> existing=db.list("SELECT id,sha256 FROM live_appraisal_detail_image WHERE entry_id=? ORDER BY id FOR UPDATE",eid);
        for(Map<String,Object> prior:existing)if(hash.equals(prior.get("sha256")))return detailResult(eid,e,true);
        require(existing.size()<10,"每次连麦最多上传10张细节图");
        Map<String,Object> image=inspectImage(bytes,PRIVATE_FILE_LIMIT,48000000L);
        long iid=db.insert("INSERT INTO live_appraisal_detail_image(entry_id,user_id,mime_type,byte_size,width,height,image_bytes,sha256) VALUES(?,?,?,?,?,?,?,?)",eid,e.get("user_id"),image.get("mime_type"),bytes.length,image.get("width"),image.get("height"),bytes,hash);
        live.audit(id(e.get("room_id")),"user:"+e.get("user_id"),"appraisal_detail_image",eid,map("imageId",iid),"");
        return detailResult(eid,e,true);
    }
    @Transactional(readOnly=true)
    public Map<String,Object> detailImage(long eid,long iid,String token,boolean admin){
        access(eid,token,admin,false);Map<String,Object> file=db.one("SELECT mime_type,image_bytes FROM live_appraisal_detail_image WHERE entry_id=? AND id=?",eid,iid);require(file!=null,"细节图片不存在");return file;
    }
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> uploadDocument(long eid,String token,boolean admin,String actor,String filename,byte[] bytes){
        Map<String,Object> e=entry(eid,token,admin,true);
        require(filename!=null&&filename.toLowerCase(Locale.ROOT).endsWith(".docx"),"仅支持Word .docx文件");
        require(bytes!=null&&bytes.length>0&&bytes.length<=PRIVATE_FILE_LIMIT,"Word文件不能超过10MB");
        String hash=sha256(bytes);Map<String,Object> prior=db.one("SELECT id,filename,byte_size,document_text FROM live_appraisal_document WHERE entry_id=? AND sha256=? FOR UPDATE",eid,hash);
        if(prior!=null)return map("documentId",prior.get("id"),"documentText",prior.get("document_text"),"filename",prior.get("filename"),"size",prior.get("byte_size"));
        Map<String,Object> checked=LiveAppraisalDocuments.validate(bytes);byte[] content=(byte[])checked.get("bytes");String words=Objects.toString(checked.get("text"),"");
        require(content!=null&&content.length>0&&content.length<=PRIVATE_FILE_LIMIT,"Word文件大小无效");
        // Do not reflect a caller-controlled path, control character or file name in download headers.
        String safeName="appraisal-"+eid+".docx";
        long did=db.insert("INSERT INTO live_appraisal_document(entry_id,filename,byte_size,document_text,document_bytes,created_by,sha256) VALUES(?,?,?,?,?,?,?)",eid,safeName,content.length,words,content,actor,hash);
        live.audit(id(e.get("room_id")),actor,"report_document",eid,map("documentId",did),"");
        return map("documentId",did,"documentText",words,"filename",safeName,"size",content.length);
    }
    static String sha256(byte[] bytes){try{StringBuilder hex=new StringBuilder();for(byte b:MessageDigest.getInstance("SHA-256").digest(bytes))hex.append(String.format(Locale.ROOT,"%02x",b&255));return hex.toString();}catch(NoSuchAlgorithmException ex){throw new IllegalStateException(ex);}}
    boolean documentPublished(long eid,long did){
        for(Map<String,Object> row:db.list("SELECT content_json FROM live_appraisal_report_version WHERE entry_id=?",eid)){
            Object value=JSON.parseObject(row.get("content_json").toString()).get("documentId");if(value!=null&&String.valueOf(did).equals(value.toString()))return true;
        }return false;
    }
    @Transactional(readOnly=true)
    public Map<String,Object> document(long eid,long did,String token,boolean admin){
        Map<String,Object> e=entry(eid,token,admin,false);require(yes(e.get("canEdit"))||documentPublished(eid,did),"该Word评语尚未发布");
        Map<String,Object> file=db.one("SELECT filename,byte_size,document_bytes FROM live_appraisal_document WHERE entry_id=? AND id=?",eid,did);require(file!=null,"Word评语不存在");return file;
    }
    @Transactional(readOnly=true)
    public byte[] exportWord(long eid,int version,String token,boolean admin){
        Map<String,Object> result=read(eid,token,admin,version);require(result.get("report") instanceof Map,"报告尚未发布");
        @SuppressWarnings("unchecked") Map<String,Object> report=(Map<String,Object>)result.get("report");
        List<Map<String,Object>> images=new ArrayList<>();Set<Long> seen=new HashSet<>();
        for(Object raw:(List<?>)report.getOrDefault("items",Collections.emptyList()))for(Object rawId:(List<?>)((Map<?,?>)raw).get("images")){
            long iid=id(rawId);if(seen.add(iid)){Map<String,Object> file=image(eid,iid,token,admin);file.put("id",iid);images.add(file);}
        }
        for(Object rawId:(List<?>)report.getOrDefault("certificates",Collections.emptyList())){long iid=id(rawId);if(seen.add(iid)){Map<String,Object> file=image(eid,iid,token,admin);file.put("id",iid);images.add(file);}}
        return LiveAppraisalDocuments.export(report,eid,((Number)result.get("selectedVersion")).intValue(),images);
    }
    @Transactional(rollbackFor=Exception.class)
    public long upload(long eid,String token,boolean admin,String actor,byte[] bytes){
        Map<String,Object> e=entry(eid,token,admin,true);require(bytes.length>0&&bytes.length<=2097152,"图片须为2MB以内的JPEG或PNG");
        String type;
        try(ImageInputStream stream=ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))){
            Iterator<ImageReader> readers=ImageIO.getImageReaders(stream);require(readers.hasNext(),"无法识别图片");ImageReader reader=readers.next();
            try{reader.setInput(stream);String format=reader.getFormatName().toLowerCase(Locale.ROOT);require(Arrays.asList("jpeg","jpg","png").contains(format),"仅支持JPEG或PNG");require((long)reader.getWidth(0)*reader.getHeight(0)<=16000000,"图片像素过大，请压缩后上传");require(reader.read(0)!=null,"图片内容损坏");type=format.equals("png")?"image/png":"image/jpeg";}finally{reader.dispose();}
        }catch(IOException ex){throw new com.ruoyi.common.exception.ServiceException("图片内容损坏");}
        require(db.count("SELECT COUNT(*) FROM live_appraisal_image WHERE entry_id=?",eid)<80,"本次鉴宝已达到图片存档上限");
        long iid=db.insert("INSERT INTO live_appraisal_image(entry_id,mime_type,image_bytes,created_by) VALUES(?,?,?,?)",eid,type,bytes,actor);
        live.audit(id(e.get("room_id")),actor,"report_image",eid,map("imageId",iid),"");return iid;
    }
    @Transactional(readOnly=true)
    public Map<String,Object> image(long eid,long iid,String token,boolean admin){
        Map<String,Object> e=entry(eid,token,admin,false);
        if(!yes(e.get("canEdit"))){
            boolean found=false;for(Map<String,Object> v:db.list("SELECT content_json FROM live_appraisal_report_version WHERE entry_id=?",eid)){
                JSONObject doc=JSON.parseObject(v.get("content_json").toString());for(Object o:doc.getJSONArray("items")){JSONArray images=((JSONObject)o).getJSONArray("images");for(Object image:images)if(id(image)==iid)found=true;}
                for(Object certificate:doc.getJSONArray("certificates")==null?Collections.emptyList():doc.getJSONArray("certificates"))if(id(certificate)==iid)found=true;
            }require(found,"该图片尚未发布");
        }
        Map<String,Object> file=db.one("SELECT mime_type,image_bytes FROM live_appraisal_image WHERE id=? AND entry_id=?",iid,eid);require(file!=null,"图片不存在");return file;
    }
    static String escape(Object value){return Objects.toString(value,"").replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;").replace("'","&#39;");}
    static String bilingual(Map<?,?> row,String key){return "<p>"+escape(row.get(key))+"</p><p lang=\"en\">"+escape(row.get(key+"_en"))+"</p>";}
    @Transactional(readOnly=true)
    public byte[] export(long eid,int version,String token,boolean admin){
        Map<String,Object> result=read(eid,token,admin,version);require(result.get("report")!=null,"报告尚未发布");Map<?,?> doc=(Map<?,?>)result.get("report");
        StringBuilder html=new StringBuilder("<!doctype html><html lang=\"zh-CN\"><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; img-src data:; style-src 'unsafe-inline'\"><title>Appraisal report</title><style>body{font:16px/1.7 system-ui,sans-serif;color:#392e24;background:#fffcf7;max-width:800px;margin:auto;padding:32px}h1{font-size:28px}article{border-top:1px solid #d7cdbd;margin-top:30px;padding-top:18px}p{white-space:pre-wrap;overflow-wrap:anywhere}p[lang=en]{color:#6d6256}img{max-width:100%;max-height:440px;object-fit:contain;margin:12px 0}small{color:#6d6256}@media print{body{padding:0;background:white}img{break-inside:avoid}h2{break-after:avoid}}</style><body>");
        html.append("<h1>").append(escape(doc.get("title"))).append("</h1><p lang=en>").append(escape(doc.get("title_en"))).append("</p><small>申请 / Request #").append(eid).append(" · 版本 / Version ").append(result.get("selectedVersion")).append("</small><p>出具人 / Prepared by: ").append(escape(doc.get("expert"))).append("</p>").append(bilingual(doc,"summary"));
        for(String key:Arrays.asList("reportNumber","issuedDate","issuer"))if(doc.get(key)!=null)html.append("<p>").append(escape(doc.get(key))).append("</p>");
        int index=0;for(Object raw:(List<?>)doc.get("items")){Map<?,?> item=(Map<?,?>)raw;html.append("<article><h2>").append(++index).append(". ").append(escape(item.get("title"))).append("</h2><p lang=en>").append(escape(item.get("title_en"))).append("</p>").append(bilingual(item,"description"));
            for(Object rawId:(List<?>)item.get("images")){Map<String,Object> file=image(eid,id(rawId),token,admin);html.append("<img alt=\"藏品 / Item\" src=\"data:").append(file.get("mime_type")).append(";base64,").append(Base64.getEncoder().encodeToString((byte[])file.get("image_bytes"))).append("\">");}
            for(String[] field:LiveAppraisalDocuments.FIELDS)if(item.get(field[0])!=null)html.append("<p>").append(escape(field[1])).append(": ").append(escape(item.get(field[0]))).append("</p>");
            if(LiveAppraisalDocuments.hasItemOpinion(item))html.append("<h3>鉴宝意见 / Opinion</h3>").append(bilingual(item,"conclusion"));
            html.append("</article>");}
        if(doc.get("certificates") instanceof List)for(Object rawId:(List<?>)doc.get("certificates")){Map<String,Object> file=image(eid,id(rawId),token,admin);html.append("<p>证书图片 / Certificate image</p><img alt=certificate src=\"data:").append(file.get("mime_type")).append(";base64,").append(Base64.getEncoder().encodeToString((byte[])file.get("image_bytes"))).append("\">");}
        for(String statement:LiveAppraisalDocuments.STATEMENTS)html.append("<p>").append(escape(statement)).append("</p>");
        if(doc.get("documentText")!=null)html.append("<article><h2>Word评语 / Word comments</h2><p>").append(escape(doc.get("documentText"))).append("</p></article>");
        html.append("<hr><p>").append(escape(DISCLAIMER)).append("</p><p lang=en>").append(escape(DISCLAIMER_EN)).append("</p></body></html>");
        return html.toString().getBytes(StandardCharsets.UTF_8);
    }
}
