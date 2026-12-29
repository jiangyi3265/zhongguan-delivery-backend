package com.ruoyi.web.controller.qicai;

import java.util.Map;
import javax.servlet.http.HttpServletResponse;
import com.ruoyi.common.annotation.Anonymous;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.qicai.QicaiPartnerService;
import com.ruoyi.qicai.QicaiStockPickupService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
public class QicaiStockPickupController {
    private final QicaiPartnerService partners;
    private final QicaiStockPickupService stock;

    public QicaiStockPickupController(QicaiPartnerService partners, QicaiStockPickupService stock) {
        this.partners=partners;
        this.stock=stock;
    }

    @GetMapping("/qicai/admin/stock-receipts")
    @PreAuthorize("@ss.hasRole('admin')")
    public AjaxResult admin(@RequestParam(defaultValue="ALL") String state, @RequestParam(defaultValue="1") int page,
            HttpServletResponse response) {
        response.setHeader("Cache-Control","no-store");
        return AjaxResult.success(stock.receipts(null,state,page));
    }

    @Anonymous
    @GetMapping("/qicai/partner/stock-receipts")
    public AjaxResult own(@RequestHeader(value="X-Warehouse-Session",required=false) String session,
            @RequestParam(defaultValue="ALL") String state, @RequestParam(defaultValue="1") int page,
            HttpServletResponse response) {
        response.setHeader("Cache-Control","no-store");
        return AjaxResult.success(stock.receipts(partners.warehouse(session),state,page));
    }
}
