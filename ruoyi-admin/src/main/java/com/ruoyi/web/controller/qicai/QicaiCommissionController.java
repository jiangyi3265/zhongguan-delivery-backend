package com.ruoyi.web.controller.qicai;

import java.time.LocalDate;
import java.util.Map;
import javax.servlet.http.HttpServletResponse;
import com.ruoyi.common.annotation.Anonymous;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.qicai.QicaiCommissionService;
import com.ruoyi.qicai.QicaiPartnerService;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
public class QicaiCommissionController {
    private final QicaiCommissionService commissions;
    private final QicaiPartnerService partners;
    private static final String TOKEN = "X-Warehouse-Session";

    public QicaiCommissionController(QicaiCommissionService commissions, QicaiPartnerService partners) {
        this.commissions = commissions;
        this.partners = partners;
    }

    @GetMapping("/qicai/admin/commissions")
    @PreAuthorize("@ss.hasRole('admin')")
    public AjaxResult report(@RequestParam String group, @RequestParam(required=false) Long targetId,
            @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE) LocalDate start,
            @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE) LocalDate end) {
        return AjaxResult.success(commissions.admin(group,start,end,targetId));
    }

    @GetMapping("/qicai/admin/warehouse-partners")
    @PreAuthorize("@ss.hasRole('admin')")
    public AjaxResult accounts() {
        return AjaxResult.success(partners.list());
    }

    @PutMapping("/qicai/admin/warehouse-partners/{id}")
    @PreAuthorize("@ss.hasRole('admin')")
    public AjaxResult save(@PathVariable long id, @RequestBody Map<String,Object> body) {
        partners.save(id,body);
        return AjaxResult.success();
    }

    @Anonymous
    @PostMapping("/qicai/partner/login")
    public AjaxResult login(@RequestBody Map<String,Object> body, HttpServletResponse response) {
        response.setHeader("Cache-Control","no-store");
        return AjaxResult.success(partners.login(body));
    }

    @Anonymous
    @GetMapping("/qicai/partner/commissions")
    public AjaxResult myReport(@RequestHeader(value=TOKEN,required=false) String token,
            @RequestParam(defaultValue="today") String period, @RequestParam(required=false) String month,
            @RequestParam(defaultValue="1") int page, HttpServletResponse response) {
        response.setHeader("Cache-Control","no-store");
        return AjaxResult.success(commissions.partner(partners.warehouse(token),period,month,page));
    }

    @Anonymous
    @GetMapping("/qicai/partner/session")
    public AjaxResult keepAlive(@RequestHeader(value=TOKEN,required=false) String token, HttpServletResponse response) {
        response.setHeader("Cache-Control","no-store");
        partners.warehouse(token);
        return AjaxResult.success();
    }

    @Anonymous
    @DeleteMapping("/qicai/partner/session")
    public AjaxResult logout(@RequestHeader(value=TOKEN,required=false) String token) {
        partners.logout(token);
        return AjaxResult.success();
    }
}
