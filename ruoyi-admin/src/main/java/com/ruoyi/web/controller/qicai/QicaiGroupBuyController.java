package com.ruoyi.web.controller.qicai;

import java.util.Map;
import com.ruoyi.common.annotation.Anonymous;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.qicai.QicaiGroupBuy;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
public class QicaiGroupBuyController {
    private final QicaiGroupBuy groups;
    public QicaiGroupBuyController(QicaiGroupBuy groups){this.groups=groups;}

    @Anonymous @GetMapping("/qicai/mobile/catalog/group-buys/available")
    public AjaxResult available(){return AjaxResult.success(groups.available());}
    @PreAuthorize("@ss.hasRole('admin')") @GetMapping("/qicai/admin/group-buys/options")
    public AjaxResult options(){return AjaxResult.success(groups.options());}
    @Anonymous @GetMapping("/qicai/mobile/catalog/group-buys")
    public AjaxResult catalog(@RequestParam(required=false) Long warehouseId,@RequestParam(required=false) Long campaignId) {
        return AjaxResult.success(groups.catalog(warehouseId,campaignId));
    }
    @PreAuthorize("@ss.hasRole('admin')") @GetMapping("/qicai/admin/group-buys/switch")
    public AjaxResult readSwitch(){return AjaxResult.success(groups.readSwitch());}
    @PreAuthorize("@ss.hasRole('admin')") @PutMapping("/qicai/admin/group-buys/switch")
    public AjaxResult switchAll(@RequestBody Map<String,Object> body){return AjaxResult.success(groups.switchAll(body));}
    @PreAuthorize("@ss.hasRole('admin')") @GetMapping("/qicai/admin/group-buys")
    public AjaxResult list(@RequestParam(defaultValue="1") int page) {
        return AjaxResult.success(groups.campaigns(page));
    }
    @PreAuthorize("@ss.hasRole('admin')") @GetMapping("/qicai/admin/group-buys/{id}")
    public AjaxResult rounds(@PathVariable long id){return AjaxResult.success(groups.rounds(id));}
    @PreAuthorize("@ss.hasRole('admin')") @PostMapping("/qicai/admin/group-buys")
    public AjaxResult create(@RequestBody Map<String,Object> body){return AjaxResult.success(groups.create(body));}
    @PreAuthorize("@ss.hasRole('admin')") @PutMapping("/qicai/admin/group-buys/{id}")
    public AjaxResult toggle(@PathVariable long id,@RequestBody Map<String,Object> body){return AjaxResult.success(groups.toggle(id,body));}
}
