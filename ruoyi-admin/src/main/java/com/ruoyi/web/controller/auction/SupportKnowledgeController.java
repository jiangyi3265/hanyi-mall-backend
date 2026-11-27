package com.ruoyi.web.controller.auction;

import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import com.ruoyi.auction.service.SupportKnowledgeService;
import com.ruoyi.common.annotation.Log;
import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.core.page.TableDataInfo;
import com.ruoyi.common.enums.BusinessType;

/** AI 问答知识库的运营维护。检索本身由 SupportKnowledgeService 直接提供给 AI 侧，这里只有录入、上下线和试搜。 */
@RestController
@RequestMapping("/auction/admin/support/knowledge")
@PreAuthorize("@ss.hasPermi('auction:manage')")
public class SupportKnowledgeController extends BaseController {
    @Autowired private SupportKnowledgeService service;
    @GetMapping
    public TableDataInfo list(@RequestParam(required=false) String keyword,@RequestParam(required=false) String category,@RequestParam(required=false) String status) {
        startPage();return getDataTable(service.list(keyword,category,status));
    }
    /** 试搜。走的就是 AI 侧那条检索路径，多返回清洗后的问句、兜底短词、首条分数和一二名分差，供运营定阈值。 */
    @GetMapping("/search")
    public AjaxResult search(@RequestParam String question,@RequestParam(required=false) String roleScope,@RequestParam(defaultValue="5") int limit) {
        return success(service.preview(question,roleScope,limit));
    }
    @GetMapping("/{knowledgeId}")
    public AjaxResult detail(@PathVariable Long knowledgeId) { return success(service.detail(knowledgeId)); }
    @Log(title="AI 问答知识库",businessType=BusinessType.INSERT)
    @PostMapping
    public AjaxResult create(@RequestBody Map<String,Object> body) { return success(service.create(body,getUsername())); }
    @Log(title="AI 问答知识库",businessType=BusinessType.UPDATE)
    @PutMapping("/{knowledgeId}")
    public AjaxResult update(@PathVariable Long knowledgeId,@RequestBody Map<String,Object> body) { return success(service.update(knowledgeId,body,getUsername())); }
    /** 发布与停用都走这里：published 即刻对用户生效，offline/draft 即刻停止被引用，两者都留在 version 和 updated_by 上。 */
    @Log(title="AI 问答知识库上下线",businessType=BusinessType.UPDATE)
    @PutMapping("/{knowledgeId}/status")
    public AjaxResult status(@PathVariable Long knowledgeId,@RequestBody Map<String,Object> body) {
        Object status=body.get("status");
        return success(service.status(knowledgeId,status==null?"":String.valueOf(status).trim(),getUsername()));
    }
    @Log(title="AI 问答知识库",businessType=BusinessType.DELETE)
    @DeleteMapping("/{knowledgeId}")
    public AjaxResult remove(@PathVariable Long knowledgeId) { service.remove(knowledgeId);return success(); }
}
