package com.ruoyi.auction.service;

import com.ruoyi.auction.mapper.AuctionMapper;
import com.ruoyi.common.exception.ServiceException;
import java.math.BigDecimal;
import java.util.*;

/** SKU prices and available stock are always read on the server, under the goods lock. */
public final class ProductSkus {
    private ProductSkus() {}
    static long id(Object value) { try { return value == null ? 0 : Long.parseLong(value.toString()); } catch (RuntimeException e) { throw new ServiceException("规格编号不正确"); } }
    static int count(Object value) { try { return new BigDecimal(String.valueOf(value)).intValueExact(); } catch (RuntimeException e) { throw new ServiceException("库存和数量须为整数"); } }
    public static boolean enabled(Map<String,Object> goods) { return goods != null && id(goods.get("hasSkus")) == 1; }
    public static void attach(AuctionMapper mapper, Map<String,Object> goods) {
        if (goods != null) goods.put("skus", mapper.selectGoodsSkus(id(goods.get("goodsId"))));
    }
    public static List<Map<String,Object>> normalize(Object raw, String goodsType) {
        return normalize(raw, goodsType, Collections.emptyList());
    }

    public static List<Map<String,Object>> normalize(Object raw, String goodsType, List<Map<String,Object>> saved) {
        if (!(raw instanceof List) || ((List<?>)raw).size() > 100) throw new ServiceException("规格列表格式不正确，最多100种规格");
        Map<Long,Map<String,Object>> previous = new HashMap<>();
        for (Map<String,Object> sku : saved) previous.put(id(sku.get("skuId")), sku);
        List<Map<String,Object>> rows = new ArrayList<>(); Set<List<String>> labels = new HashSet<>(); Set<Long> ids = new HashSet<>();
        for (Object row : (List<?>)raw) {
            if (!(row instanceof Map)) throw new ServiceException("规格列表格式不正确");
            Map<?,?> input=(Map<?,?>)row;
            long skuId=id(input.get("skuId")); if(skuId<0 || (skuId>0 && !ids.add(skuId))) throw new ServiceException("规格编号重复或无效");
            Map<String,Object> old = previous.getOrDefault(skuId, Collections.emptyMap());
            Object group = input.containsKey("groupType") ? input.get("groupType") : old.getOrDefault("groupType", "main");
            if (!"main".equals(group) && !"accessory".equals(group)) throw new ServiceException("请选择主产品或辅材分组");
            String label = optionText(input.get("specText"));
            Object rawName = input.containsKey("optionName") ? input.get("optionName") : old.get("optionName");
            String name = optionText(rawName);
            if (name.isEmpty()) name = label;
            if (name.isEmpty()) throw new ServiceException("请填写选项名称");
            String size = dimension(input.containsKey("sizeText") ? input.get("sizeText") : old.get("sizeText"));
            if (!labels.add(Arrays.asList((String)group, name.toLowerCase(Locale.ROOT), label.toLowerCase(Locale.ROOT), size.toLowerCase(Locale.ROOT))))
                throw new ServiceException("同组的名称、型号和尺寸不能全部相同，请合并库存或修改规格");
            BigDecimal price;
            try { price=new BigDecimal(String.valueOf(input.get("price"))).setScale(2, java.math.RoundingMode.UNNECESSARY); }
            catch(RuntimeException e) { throw new ServiceException("规格价格最多保留两位小数"); }
            if(price.signum()<=0 || price.compareTo(new BigDecimal("999999999999.99"))>0) throw new ServiceException("规格价格须大于0且在有效范围内");
            int stock=count(input.get("stock")); if(stock<0 || stock>999999) throw new ServiceException("每个规格库存须为0至999999的整数");
            Map<String,Object> item=new LinkedHashMap<>(); item.put("skuId",skuId); item.put("specText",label); item.put("price",price); item.put("stock",stock); item.put("sortNo",rows.size());
            item.put("groupType", group);
            item.put("optionName", name);
            // An omitted image from an older editor must not erase an existing picture.
            if(input.containsKey("image")) item.put("image", image(input.get("image")));
            // Older editors omit this field; preserve the saved measurement on update.
            if(input.containsKey("sizeText")) item.put("sizeText",size);
            rows.add(item);
        }
        if(!rows.isEmpty() && !"normal".equals(goodsType)) throw new ServiceException("多规格仅适用于直接购买商品，拍卖商品请使用单规格");
        if (!rows.isEmpty() && rows.stream().noneMatch(row -> "main".equals(row.get("groupType"))))
            throw new ServiceException("请至少设置一个主产品选项");
        if(rows.stream().mapToInt(r->count(r.get("stock"))).sum()>999999) throw new ServiceException("商品各规格总库存不能超过999999");
        return rows;
    }
    private static String optionText(Object value) {
        if (value == null) return "";
        if (!(value instanceof String)) throw new ServiceException("名称和型号须为文字");
        String text = ((String)value).trim();
        if (text.length() > 120 || text.chars().anyMatch(Character::isISOControl))
            throw new ServiceException("名称和型号每项最多120个字符，不能含控制字符");
        return text;
    }
    public static void totals(Map<String,Object> goods, List<Map<String,Object>> rows) {
        goods.put("hasSkus",rows.isEmpty()?0:1);
        if(rows.isEmpty()) return;
        goods.put("price",rows.stream().filter(r -> !"accessory".equals(r.get("groupType")))
                .map(r->(BigDecimal)r.get("price")).min(BigDecimal::compareTo).get());
        goods.put("stock",rows.stream().mapToInt(r->count(r.get("stock"))).sum());
        if ("详见各规格尺寸".equals(goods.get("sizeText")) && rows.stream().anyMatch(r -> r.containsKey("sizeText") && dimension(r.get("sizeText")).isEmpty())) goods.put("sizeText", "");
        if ((goods.get("sizeText")==null || goods.get("sizeText").toString().trim().isEmpty()) && rows.stream().allMatch(r -> !dimension(r.get("sizeText")).isEmpty())) goods.put("sizeText","详见各规格尺寸");
    }
    private static String dimension(Object value) {
        if(value==null) return "";
        if(!(value instanceof String)) throw new ServiceException("规格尺寸须为文字，最多80个字符");
        String size=((String)value).trim();
        if(size.length()>80 || size.chars().anyMatch(Character::isISOControl)) throw new ServiceException("规格尺寸须为文字，最多80个字符");
        return size;
    }
    private static String image(Object value) {
        if(value==null) return "";
        if(!(value instanceof String)) throw new ServiceException("规格图片地址无效，请重新上传");
        String url=((String)value).trim();
        if(url.isEmpty()) return "";
        if(url.length()>255 || !url.matches("(?i)^(https?://[^\\s<>\"']+|/profile/[^\\s<>\"']+|[a-z0-9_.-]+\\.(png|jpe?g|gif|webp|bmp))$") || url.contains(".."))
            throw new ServiceException("规格图片地址无效，请重新上传");
        return url;
    }
    public static void checkEdit(AuctionMapper mapper, Map<String,Object> current, Object expectedVersion, boolean nextEnabled) {
        if(current==null) throw new ServiceException("商品不存在");
        if(expectedVersion==null || id(current.get("version"))!=id(expectedVersion)) throw new ServiceException("商品或库存已变化，请重新打开商品后编辑");
        if(enabled(current)!=nextEnabled && mapper.countOpenGoodsOrders(id(current.get("goodsId")))>0) throw new ServiceException("该商品尚有未完成订单，请完成后再切换单规格/多规格");
    }
    public static void save(AuctionMapper mapper, Long goodsId, List<Map<String,Object>> rows) {
        Set<Long> existing=new HashSet<>(); for(Map<String,Object> r:mapper.selectGoodsSkus(goodsId)) existing.add(id(r.get("skuId")));
        mapper.retireGoodsSkus(goodsId);
        for(Map<String,Object> row:rows) {
            row.put("goodsId",goodsId);
            if(id(row.get("skuId"))==0) mapper.insertGoodsSku(row);
            else if(!existing.contains(id(row.get("skuId"))) || mapper.updateGoodsSku(row)!=1) throw new ServiceException("规格已变更或不属于此商品，请重新打开商品");
        }
        mapper.syncGoodsSkuMode(goodsId,rows.isEmpty()?0:1);
    }
    public static Map<String,Object> select(AuctionMapper mapper, Map<String,Object> goods, Object rawSkuId) {
        long skuId=id(rawSkuId);
        Map<String,Object> item=new HashMap<>(goods); item.put("skuId",skuId);
        if(enabled(goods)) {
            Map<String,Object> sku=mapper.selectGoodsSku(id(goods.get("goodsId")),skuId);
            if(sku==null || count(sku.get("active"))!=1) throw new ServiceException("请选择有效的商品规格，规格可能已下架");
            item.put("price",sku.get("price")); item.put("stock",sku.get("stock")); item.put("specText",sku.get("specText"));
            item.put("groupType", sku.getOrDefault("groupType", "main"));
            item.put("optionName", sku.getOrDefault("optionName", sku.get("specText")));
            Object image=sku.get("image");
            if(image!=null && !image.toString().trim().isEmpty()) item.put("image",image);
            Object size=sku.get("sizeText");
            if(size!=null && !size.toString().trim().isEmpty()) item.put("sizeText",size);
        } else if(skuId!=0) throw new ServiceException("商品规格已变更，请重新选择");
        return item;
    }
    public static Map<String,Object> select(AuctionMapper mapper, Map<String,Object> goods, Object rawSkuId, Object rawAccessoryId) {
        Map<String,Object> item=select(mapper,goods,rawSkuId);
        long accessoryId=id(rawAccessoryId);
        item.put("accessorySkuId",accessoryId);
        if(accessoryId==0) return item;
        if(!"main".equals(item.get("groupType"))) throw new ServiceException("请选择有效的主产品搭配辅材");
        Map<String,Object> accessory=mapper.selectGoodsSku(id(goods.get("goodsId")),accessoryId);
        if(accessory==null || count(accessory.get("active"))!=1 || !"accessory".equals(accessory.get("groupType")))
            throw new ServiceException("所选辅材已变更，请重新选择");
        Set<String> label=new LinkedHashSet<>();
        for(String key:Arrays.asList("optionName","specText","sizeText")) {
            Object part=accessory.get(key);
            if(part!=null && !part.toString().isBlank()) label.add(part.toString().trim());
        }
        item.put("accessoryLabel",String.join(" · ",label));
        item.put("accessoryPrice",accessory.get("price"));
        item.put("price", new BigDecimal(item.get("price").toString()).add(new BigDecimal(accessory.get("price").toString())));
        item.put("mainStock", item.get("stock"));
        item.put("accessoryStock", accessory.get("stock"));
        item.put("stock", Math.min(count(item.get("stock")),count(accessory.get("stock"))));
        return item;
    }
    public static void reserve(AuctionMapper mapper, Map<String,Object> item) {
        long goodsId=id(item.get("goodsId")), skuId=id(item.get("skuId")); int quantity=count(item.get("quantity"));
        long accessoryId=id(item.get("accessorySkuId"));
        Map<String,Object> current=mapper.lockGoodsById(goodsId);
        if(skuId>0 && mapper.decreaseSkuStock(goodsId,skuId,quantity)!=1) throw new ServiceException("所选规格库存不足，请重新选择");
        if(accessoryId!=0 && mapper.decreaseSkuStock(goodsId,accessoryId,quantity)!=1) throw new ServiceException("所选辅材库存不足，请重新选择");
        int version=count(current.get("version"));
        int changed=accessoryId==0?mapper.decreaseGoodsStock(goodsId,quantity,version):mapper.decreasePairStock(goodsId,quantity,version);
        if(changed!=1) throw new ServiceException("商品库存已变化，请重新确认");
    }
    public static void restore(AuctionMapper mapper, Map<String,Object> item) {
        // Server-created live service items have no physical inventory.
        if ("0".equals(String.valueOf(item.get("goodsId")))) return;
        long goodsId=id(item.get("goodsId")),skuId=id(item.get("skuId")); int quantity=count(item.get("quantity"));
        mapper.lockGoodsById(goodsId);
        if(skuId>0) {
            if(mapper.increaseSkuStock(goodsId,skuId,quantity)!=1) throw new ServiceException("退款库存恢复失败，请人工核查");
            long accessoryId=id(item.get("accessorySkuId"));
            if(accessoryId!=0 && mapper.increaseSkuStock(goodsId,accessoryId,quantity)!=1) throw new ServiceException("退款辅材库存恢复失败，请人工核查");
            mapper.restoreSkuGoodsStock(goodsId,quantity);
        } else if(mapper.increaseGoodsStock(goodsId,quantity)!=1) throw new ServiceException("库存恢复失败，请人工核查");
    }
    public static List<Map<String,Object>> requests(List<Map<String,Object>> source) {
        if(source.size()>100) throw new ServiceException("一次最多结算100种商品规格");
        Map<String,Map<String,Object>> combined=new TreeMap<>();
        for(Map<String,Object> row:source) {
            long goodsId=id(row.get("goodsId")),skuId=id(row.get("skuId")); int quantity=row.get("quantity")==null?1:count(row.get("quantity"));
            if(goodsId<=0 || skuId<0 || quantity<1 || quantity>99) throw new ServiceException("请选择有效的商品及数量（1至99件）");
            long accessoryId=id(row.get("accessorySkuId"));
            if(accessoryId<0 || (accessoryId>0 && (skuId==0 || skuId==accessoryId))) throw new ServiceException("主产品与辅材搭配无效");
            String key=String.format("%020d-%020d-%020d",goodsId,skuId,accessoryId); Map<String,Object> item=combined.get(key);
            if(item==null) { item=new HashMap<>();item.put("goodsId",goodsId);item.put("skuId",skuId);item.put("accessorySkuId",accessoryId);item.put("quantity",0);combined.put(key,item); }
            quantity+=count(item.get("quantity")); if(quantity>99) throw new ServiceException("每种规格每次最多购买99件"); item.put("quantity",quantity);
        }
        return new ArrayList<>(combined.values());
    }
}
