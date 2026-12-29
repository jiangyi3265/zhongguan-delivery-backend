package com.ruoyi.web.controller.qicai;
import java.util.Map;
import com.ruoyi.common.annotation.Anonymous;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.qicai.QicaiFoodCategoryService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
@RestController
public class QicaiFoodCategoryController {
    private final QicaiFoodCategoryService service;
    public QicaiFoodCategoryController(QicaiFoodCategoryService service){this.service=service;}
    @Anonymous @GetMapping("/qicai/mobile/catalog/food-categories")
    public AjaxResult catalog(){return AjaxResult.success(service.list(false));}
    @PreAuthorize("@ss.hasRole('admin')") @GetMapping("/qicai/admin/food-categories")
    public AjaxResult list(){return AjaxResult.success(service.list(true));}
    @PreAuthorize("@ss.hasRole('admin')") @PostMapping("/qicai/admin/food-categories")
    public AjaxResult create(@RequestBody Map<String,Object> body){return AjaxResult.success(service.save(null,body));}
    @PreAuthorize("@ss.hasRole('admin')") @PutMapping("/qicai/admin/food-categories/{id}")
    public AjaxResult update(@PathVariable long id,@RequestBody Map<String,Object> body){return AjaxResult.success(service.save(id,body));}
}
