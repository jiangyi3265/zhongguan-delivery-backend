package com.ruoyi.web.controller.qicai;
import java.util.Map;
import javax.servlet.http.HttpServletRequest;
import com.ruoyi.common.annotation.Anonymous;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.qicai.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
@RestController
public class QicaiCouponDistributionController {
    private final QicaiCouponDistribution service;private final QicaiAuthService auth;
    public QicaiCouponDistributionController(QicaiCouponDistribution service,QicaiAuthService auth){this.service=service;this.auth=auth;}
    @PreAuthorize("@ss.hasRole('admin')") @PostMapping("/qicai/admin/coupons/{id}/distribute")
    public AjaxResult distribute(@PathVariable long id,@RequestBody Map<String,Object> body){return AjaxResult.success(service.distribute(id,body));}
    @Anonymous @GetMapping("/qicai/mobile/coupon-notices")
    public AjaxResult unread(HttpServletRequest request){return AjaxResult.success(service.unread(auth.requireCustomer(request).getId()));}
    @Anonymous @PostMapping("/qicai/mobile/coupon-notices/{id}/read")
    public AjaxResult read(@PathVariable long id,HttpServletRequest request){service.read(auth.requireCustomer(request).getId(),id);return AjaxResult.success();}
}
