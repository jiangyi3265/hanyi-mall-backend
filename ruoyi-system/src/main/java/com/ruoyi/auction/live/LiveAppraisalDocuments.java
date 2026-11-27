package com.ruoyi.auction.live;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.*;
import org.xml.sax.InputSource;
import static com.ruoyi.auction.live.LiveRules.*;

/** Bounded, offline DOCX validation and deterministic Word report generation. */
public final class LiveAppraisalDocuments {
    public static final String DISCLAIMER="本鉴定仅供参考，不作为交易拍卖依据。";
    public static final String[] STATEMENTS={"本报告为线上视觉鉴赏结论，不具备司法鉴定效力。","仅对送检图片／本次实物视频负责，不做保真担保。","不承诺藏品升值，交易风险由买卖双方自行承担。",DISCLAIMER};
    public static final String[][] FIELDS={{"material","材质 / Material"},{"dimensions","规格 / Dimensions"},{"weight","重量 / Weight"},{"era","年代参考 / Period reference"},{"condition","品相 / Condition"},{"craft","工艺描述 / Craft description"}};
    public static final String MIME="application/vnd.openxmlformats-officedocument.wordprocessingml.document";
    private static final String W="http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    private static final String R="http://schemas.openxmlformats.org/package/2006/relationships";
    private static final int MAX_FILE=10*1024*1024, MAX_EXPANDED=50*1024*1024, MAX_XML=4*1024*1024;
    private LiveAppraisalDocuments() {}

    /** Never resolve remote resources or deserialize an Office package with a general Office engine. */
    public static Map<String,Object> validate(byte[] bytes) {
        require(bytes!=null&&bytes.length>0&&bytes.length<=MAX_FILE,"Word文件须为10MB以内的DOCX文件");
        Map<String,byte[]> parts=new HashMap<>();Set<String> names=new HashSet<>();long expanded=0;
        try(ZipInputStream zip=new ZipInputStream(new ByteArrayInputStream(bytes))){
            ZipEntry entry;byte[] buffer=new byte[8192];
            while((entry=zip.getNextEntry())!=null){
                String name=entry.getName(),lower=name.toLowerCase(Locale.ROOT);
                require(names.add(lower)&&names.size()<=512,"Word文件结构过于复杂或包含重复项目");
                require(!name.startsWith("/")&&!name.contains("\\")&&!name.contains(":")&&!Arrays.asList(name.split("/")).contains(".."),"Word文件路径无效");
                require(!lower.contains("vbaproject")&&!lower.contains("/activex/")&&!lower.contains("/embeddings/")&&!lower.matches(".*\\.(exe|dll|js|vbs|html?|bin)$"),"请移除Word中的宏、嵌入对象或活动内容");
                if(entry.isDirectory())continue;
                boolean xml=lower.endsWith(".xml")||lower.endsWith(".rels");
                ByteArrayOutputStream content=new ByteArrayOutputStream();int n;long size=0;
                while((n=zip.read(buffer))!=-1){size+=n;expanded+=n;require(expanded<=MAX_EXPANDED&&size<=(xml?MAX_XML:MAX_FILE),"Word文件解压内容过大");if(xml)content.write(buffer,0,n);}
                require(size<1024*1024||entry.getCompressedSize()<=0||size/entry.getCompressedSize()<=200,"Word文件压缩比例异常");
                if(xml){byte[] body=content.toByteArray();Document parsed=parse(body);
                    if(lower.endsWith(".rels")){NodeList rels=parsed.getElementsByTagNameNS(R,"Relationship");for(int i=0;i<rels.getLength();i++){
                        Element rel=(Element)rels.item(i);String type=rel.getAttribute("Type").toLowerCase(Locale.ROOT),target=rel.getAttribute("Target");
                        require(!"external".equalsIgnoreCase(rel.getAttribute("TargetMode"))&&!target.matches("(?i)^[a-z][a-z0-9+.-]*:.*")&&!target.startsWith("//"),"请移除Word中的外部链接后上传");
                        require(!type.endsWith("/oleobject")&&!type.endsWith("/package")&&!type.endsWith("/afchunk")&&!type.endsWith("/attachedtemplate"),"Word文件不能包含嵌入对象或外部模板");
                    }}
                    require(parsed.getElementsByTagNameNS(W,"altChunk").getLength()==0&&parsed.getElementsByTagNameNS(W,"object").getLength()==0,"Word文件不能包含活动内容");
                    validateFields(parsed);
                    parts.put(name,body);
                }
            }
            require(parts.containsKey("word/document.xml")&&parts.containsKey("[Content_Types].xml")&&parts.containsKey("_rels/.rels"),"请选择有效的DOCX文件");
            Document types=parse(parts.get("[Content_Types].xml"));boolean main=false;
            NodeList overrides=types.getElementsByTagNameNS("*","Override");for(int i=0;i<overrides.getLength();i++){Element e=(Element)overrides.item(i);String type=e.getAttribute("ContentType");require(!type.toLowerCase(Locale.ROOT).contains("macroenabled"),"不支持带宏的Word文件");if("/word/document.xml".equals(e.getAttribute("PartName"))&&"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml".equals(type))main=true;}
            require(main,"请选择标准DOCX文档");
            Document document=parse(parts.get("word/document.xml"));require(W.equals(document.getDocumentElement().getNamespaceURI())&&"document".equals(document.getDocumentElement().getLocalName()),"Word正文无效");
            StringBuilder text=new StringBuilder();NodeList paras=document.getElementsByTagNameNS(W,"p");for(int i=0;i<paras.getLength();i++){collect(paras.item(i),text);text.append('\n');require(text.length()<=100000,"Word文字请控制在10万字以内");}
            String plain=text.toString().trim();require(!plain.isEmpty(),"Word中须包含可读取的文字评语");
            return map("text",plain,"bytes",bytes);
        }catch(com.ruoyi.common.exception.ServiceException ex){throw ex;}
        catch(Exception ex){throw new com.ruoyi.common.exception.ServiceException("Word文件损坏或格式不受支持，请另存为DOCX后上传");}
    }
    private static void validateFields(Document document){
        // Word may split one instruction across many runs. Check the complete
        // instruction, not each instrText fragment. Keep ordinary page numbers;
        // uploaded originals must not carry links or other executable fields.
        StringBuilder instruction=null;boolean result=false;
        NodeList nodes=document.getElementsByTagNameNS("*","*");
        for(int i=0;i<nodes.getLength();i++){
            Element node=(Element)nodes.item(i);String name=node.getLocalName();
            if(!Arrays.asList("fldChar","instrText","delInstrText","fldSimple").contains(name))continue;
            require(W.equals(node.getNamespaceURI())&&!"delInstrText".equals(name),"请将Word中的活动字段转换为普通文字后上传");
            if("fldSimple".equals(name)){require(instruction==null,"Word文件不支持嵌套字段");validateInstruction(node.getAttributeNS(W,"instr"));}
            else if("instrText".equals(name)){require(instruction!=null&&!result,"Word字段结构无效");instruction.append(node.getTextContent());require(instruction.length()<=4096,"Word字段过长");}
            else {
                String type=node.getAttributeNS(W,"fldCharType");
                if("begin".equals(type)){require(instruction==null,"Word文件不支持嵌套字段");instruction=new StringBuilder();result=false;}
                else if("separate".equals(type)){require(instruction!=null&&!result,"Word字段结构无效");validateInstruction(instruction.toString());result=true;}
                else if("end".equals(type)){require(instruction!=null,"Word字段结构无效");validateInstruction(instruction.toString());instruction=null;result=false;}
                else require(false,"Word字段结构无效");
            }
        }
        require(instruction==null,"Word字段结构不完整");
    }
    private static void validateInstruction(String instruction){
        String value=instruction.trim().toUpperCase(Locale.ROOT);
        require(value.matches("(PAGE|NUMPAGES|SECTION|SECTIONPAGES)(\\s+\\\\\\*\\s+(MERGEFORMAT|CHARFORMAT|ARABIC|ROMAN|ALPHABETIC))*"),"请将Word中的链接或活动字段转换为普通文字后上传（页码可保留）");
    }
    private static Document parse(byte[] bytes)throws Exception{
        DocumentBuilderFactory factory=DocumentBuilderFactory.newInstance();factory.setNamespaceAware(true);
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING,true);factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities",false);factory.setFeature("http://xml.org/sax/features/external-parameter-entities",false);
        factory.setAttribute("http://www.oracle.com/xml/jaxp/properties/maxElementDepth","128");
        factory.setXIncludeAware(false);factory.setExpandEntityReferences(false);factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD,"");factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA,"");
        javax.xml.parsers.DocumentBuilder builder=factory.newDocumentBuilder();builder.setErrorHandler(new org.xml.sax.helpers.DefaultHandler(){@Override public void fatalError(org.xml.sax.SAXParseException ex)throws org.xml.sax.SAXException{throw ex;}});
        return builder.parse(new InputSource(new ByteArrayInputStream(bytes)));
    }
    private static void collect(Node node,StringBuilder out){
        if(W.equals(node.getNamespaceURI())){if("t".equals(node.getLocalName())){out.append(node.getTextContent());return;}if("tab".equals(node.getLocalName()))out.append('\t');if("br".equals(node.getLocalName()))out.append('\n');if("del".equals(node.getLocalName()))return;}
        for(Node n=node.getFirstChild();n!=null;n=n.getNextSibling())collect(n,out);
    }
    private static String xml(Object value){StringBuilder safe=new StringBuilder();Objects.toString(value,"").codePoints().filter(c->c==9||c==10||c==13||(c>=32&&c<=0xd7ff)||(c>=0xe000&&c<=0xfffd)||(c>=0x10000&&c<=0x10ffff)).forEach(safe::appendCodePoint);return safe.toString().replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;").replace("'","&apos;");}
    private static void paragraph(StringBuilder body,Object value,String style){
        String text=Objects.toString(value,"");if(text.trim().isEmpty())return;
        for(String line:text.split("\\r?\\n",-1))body.append("<w:p><w:pPr><w:pStyle w:val=\"").append(style).append("\"/></w:pPr><w:r><w:t xml:space=\"preserve\">").append(xml(line)).append("</w:t></w:r></w:p>");
    }
    private static void bilingual(StringBuilder body,Map<?,?> row,String key){paragraph(body,row.get(key),"Normal");paragraph(body,row.get(key+"_en"),"Normal");}
    static boolean hasItemOpinion(Map<?,?> item){
        return !Objects.toString(item.get("conclusion"),"").trim().isEmpty()
            || !Objects.toString(item.get("conclusion_en"),"").trim().isEmpty();
    }
    private static void put(ZipOutputStream zip,String name,byte[] bytes)throws IOException{zip.putNextEntry(new ZipEntry(name));zip.write(bytes);zip.closeEntry();}
    private static void put(ZipOutputStream zip,String name,String text)throws IOException{put(zip,name,text.getBytes(StandardCharsets.UTF_8));}

    public static byte[] export(Map<String,Object> report,long entryId,int version,List<Map<String,Object>> images){
        try{
            StringBuilder body=new StringBuilder(),rels=new StringBuilder("<Relationships xmlns=\""+R+"\"><Relationship Id=\"styles\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\" Target=\"styles.xml\"/>");
            Map<Long,Map<String,Object>> files=new HashMap<>();for(Map<String,Object> image:images)files.put(id(image.get("id")),image);
            Map<String,byte[]> media=new LinkedHashMap<>();
            paragraph(body,report.get("title"),"Title");paragraph(body,report.get("title_en"),"Subtitle");
            paragraph(body,"鉴宝服务 / Service #"+entryId+"    版本 / Version "+version,"Normal");
            paragraph(body,"编号 / Report number: "+Objects.toString(report.get("reportNumber"),"HY-JD-"+entryId+"-V"+version),"Normal");
            paragraph(body,"日期 / Date: "+Objects.toString(report.get("issuedDate"),""),"Normal");
            paragraph(body,"出具单位 / Issuing organisation: "+Objects.toString(report.get("issuer"),""),"Normal");
            paragraph(body,"出具人 / Prepared by: "+Objects.toString(report.get("expert"),""),"Normal");
            paragraph(body,DISCLAIMER,"Normal");paragraph(body,"For reference only. Not a basis for transactions or auctions.","Normal");bilingual(body,report,"summary");
            int index=0,picture=0;List<Object> exportItems=new ArrayList<>();
            if(report.get("items") instanceof List)exportItems.addAll((List<?>)report.get("items"));
            if(report.get("certificates") instanceof List&&!((List<?>)report.get("certificates")).isEmpty())exportItems.add(map("title","证书图片 / Certificate images","certificateSection",true,"images",report.get("certificates")));
            Object rawItems=exportItems;
            if(rawItems instanceof List)for(Object raw:(List<?>)rawItems){Map<?,?> item=(Map<?,?>)raw;paragraph(body,(++index)+" "+Objects.toString(item.get("title"),""),"Heading1");paragraph(body,item.get("title_en"),"Normal");bilingual(body,item,"description");
                Object rawImages=item.get("images");if(rawImages instanceof List)for(Object rawId:(List<?>)rawImages){Map<String,Object> image=files.get(id(rawId));if(image==null)continue;byte[] bytes=(byte[])image.get("image_bytes");int width,height;
                    try(ImageInputStream stream=ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))){ImageReader reader=ImageIO.getImageReaders(stream).next();try{reader.setInput(stream);width=reader.getWidth(0);height=reader.getHeight(0);}finally{reader.dispose();}}
                    String ext="image/png".equals(image.get("mime_type"))?"png":"jpg",name="image"+(++picture)+"."+ext,rid="picture"+picture;
                    media.put("word/media/"+name,bytes);rels.append("<Relationship Id=\"").append(rid).append("\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/image\" Target=\"media/").append(name).append("\"/>");
                    double scale=Math.min(5486400d/width,3657600d/height);long cx=Math.round(width*scale),cy=Math.round(height*scale);
                    body.append("<w:p><w:r><w:drawing><wp:inline distT=\"0\" distB=\"0\" distL=\"0\" distR=\"0\"><wp:extent cx=\"").append(cx).append("\" cy=\"").append(cy).append("\"/><wp:docPr id=\"").append(picture).append("\" name=\"").append(name).append("\" descr=\"藏品细节图\"/><a:graphic><a:graphicData uri=\"http://schemas.openxmlformats.org/drawingml/2006/picture\"><pic:pic><pic:nvPicPr><pic:cNvPr id=\"0\" name=\"").append(name).append("\"/><pic:cNvPicPr/></pic:nvPicPr><pic:blipFill><a:blip r:embed=\"").append(rid).append("\"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill><pic:spPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"").append(cx).append("\" cy=\"").append(cy).append("\"/></a:xfrm><a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom></pic:spPr></pic:pic></a:graphicData></a:graphic></wp:inline></w:drawing></w:r></w:p>");
                }
                if(!Boolean.TRUE.equals(item.get("certificateSection"))){
                    for(String[] field:FIELDS)if(!Objects.toString(item.get(field[0]),"").isEmpty())paragraph(body,field[1]+": "+item.get(field[0]),"Normal");
                    if(hasItemOpinion(item)){
                        paragraph(body,"鉴定评语 / Opinion","Heading2");bilingual(body,item,"conclusion");
                    }
                }
            }
            if(!Objects.toString(report.get("documentText"),"").isEmpty()){paragraph(body,"专家上传文档文字 / Uploaded comments","Heading1");paragraph(body,report.get("documentText"),"Normal");}
            for(String statement:STATEMENTS)paragraph(body,statement,"Normal");
            body.append("<w:sectPr><w:pgSz w:w=\"12240\" w:h=\"15840\"/><w:pgMar w:top=\"1080\" w:right=\"1080\" w:bottom=\"1080\" w:left=\"1080\"/></w:sectPr>");rels.append("</Relationships>");
            ByteArrayOutputStream result=new ByteArrayOutputStream();try(ZipOutputStream zip=new ZipOutputStream(result)){
                put(zip,"[Content_Types].xml","<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/><Default Extension=\"png\" ContentType=\"image/png\"/><Default Extension=\"jpg\" ContentType=\"image/jpeg\"/><Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/><Override PartName=\"/word/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml\"/></Types>");
                put(zip,"_rels/.rels","<Relationships xmlns=\""+R+"\"><Relationship Id=\"doc\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/></Relationships>");
                put(zip,"word/document.xml","<?xml version=\"1.0\" encoding=\"UTF-8\"?><w:document xmlns:w=\""+W+"\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\" xmlns:wp=\"http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing\" xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\" xmlns:pic=\"http://schemas.openxmlformats.org/drawingml/2006/picture\"><w:body>"+body+"</w:body></w:document>");
                put(zip,"word/_rels/document.xml.rels",rels.toString());
                put(zip,"word/styles.xml","<w:styles xmlns:w=\""+W+"\"><w:docDefaults><w:rPrDefault><w:rPr><w:rFonts w:ascii=\"Calibri\" w:hAnsi=\"Calibri\" w:eastAsia=\"Microsoft YaHei\"/><w:sz w:val=\"22\"/><w:color w:val=\"222222\"/></w:rPr></w:rPrDefault><w:pPrDefault><w:pPr><w:spacing w:after=\"140\" w:line=\"320\" w:lineRule=\"auto\"/></w:pPr></w:pPrDefault></w:docDefaults><w:style w:type=\"paragraph\" w:default=\"1\" w:styleId=\"Normal\"><w:name w:val=\"Normal\"/></w:style><w:style w:type=\"paragraph\" w:styleId=\"Title\"><w:name w:val=\"Title\"/><w:basedOn w:val=\"Normal\"/><w:pPr><w:keepNext/><w:spacing w:after=\"240\"/></w:pPr><w:rPr><w:b/><w:sz w:val=\"36\"/></w:rPr></w:style><w:style w:type=\"paragraph\" w:styleId=\"Subtitle\"><w:name w:val=\"Subtitle\"/><w:basedOn w:val=\"Normal\"/></w:style><w:style w:type=\"paragraph\" w:styleId=\"Heading1\"><w:name w:val=\"heading 1\"/><w:basedOn w:val=\"Normal\"/><w:pPr><w:keepNext/><w:spacing w:before=\"280\"/><w:outlineLvl w:val=\"0\"/></w:pPr><w:rPr><w:b/><w:sz w:val=\"28\"/></w:rPr></w:style><w:style w:type=\"paragraph\" w:styleId=\"Heading2\"><w:name w:val=\"heading 2\"/><w:basedOn w:val=\"Normal\"/><w:pPr><w:keepNext/><w:outlineLvl w:val=\"1\"/></w:pPr><w:rPr><w:b/><w:sz w:val=\"24\"/></w:rPr></w:style></w:styles>");
                for(Map.Entry<String,byte[]> file:media.entrySet())put(zip,file.getKey(),file.getValue());
            }return result.toByteArray();
        }catch(Exception ex){throw new com.ruoyi.common.exception.ServiceException("生成Word报告失败，请稍后重试");}
    }
}
