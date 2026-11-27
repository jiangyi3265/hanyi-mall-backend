package com.ruoyi.auction.live;

import java.util.Map;
import static com.ruoyi.auction.live.LiveRules.*;

/** Percent coordinates remain portable between phone sizes; no client CSS is accepted. */
public final class LivePresentationLayout {
    private LivePresentationLayout() {}
    public static Map<String,Object> defaults() {
        return map("mode","split","camera",map("x",0,"y",0,"width",100,"height",100),
                "material",map("x",4,"y",16,"width",62,"height",42),"front","material");
    }
    public static Map<String,Object> normalize(Object value) {
        require(value instanceof Map,"请选择有效的画面布局");
        Map<?,?> source=(Map<?,?>)value;
        String mode=String.valueOf(source.get("mode")),front=String.valueOf(source.get("front"));
        require("split".equals(mode)||"pip".equals(mode),"布局模式无效");
        require("camera".equals(front)||"material".equals(front),"画面层级无效");
        return map("mode",mode,"front",front,"camera",rect(source.get("camera")),"material",rect(source.get("material")));
    }
    private static Map<String,Object> rect(Object raw) {
        require(raw instanceof Map,"画面位置无效");Map<?,?> r=(Map<?,?>)raw;
        int x=integer(r.get("x"),0,80),y=integer(r.get("y"),0,80),w=integer(r.get("width"),20,100),h=integer(r.get("height"),20,100);
        require(x+w<=100&&y+h<=100,"画面不能超出直播区域");
        return map("x",x,"y",y,"width",w,"height",h);
    }
}
