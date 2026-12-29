package com.ruoyi.web.controller.qicai;
import java.util.Map;
import javax.servlet.http.HttpServletRequest;
import com.ruoyi.common.annotation.Anonymous;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.qicai.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
@RestController
public class QicaiArrivalNoticeController {
    private final QicaiArrivalNoticeService service;private final QicaiAuthService auth;
    public QicaiArrivalNoticeController(QicaiArrivalNoticeService service,QicaiAuthService auth){this.service=service;this.auth=auth;}
    @PreAuthorize("@ss.hasRole('admin')") @GetMapping("/qicai/admin/arrival-notice")
    public AjaxResult config(){return AjaxResult.success(service.config());}
    @PreAuthorize("@ss.hasRole('admin')") @PutMapping("/qicai/admin/arrival-notice")
    public AjaxResult save(@RequestBody Map<String,Object> body){return AjaxResult.success(service.save(body));}
    @PreAuthorize("@ss.hasRole('admin')") @GetMapping("/qicai/admin/arrival-notice/jobs")
    public AjaxResult recent(){return AjaxResult.success(service.recent());}
    @Anonymous @GetMapping("/qicai/mobile/orders/{id}/arrival-subscription")
    public AjaxResult subscription(@PathVariable long id,HttpServletRequest request){return AjaxResult.success(service.subscription(auth.requireCustomer(request).getId(),id));}
    @Anonymous @PostMapping("/qicai/mobile/orders/{id}/arrival-subscription")
    public AjaxResult subscribe(@PathVariable long id,HttpServletRequest request,@RequestBody Map<String,Object> body){service.subscribe(auth.requireCustomer(request).getId(),id,body);return AjaxResult.success();}
}
