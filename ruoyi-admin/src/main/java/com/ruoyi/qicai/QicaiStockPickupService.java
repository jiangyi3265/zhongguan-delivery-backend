package com.ruoyi.qicai;

import java.util.*;
import java.math.BigDecimal;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Warehouse counter. Read-only verified sales and the associated warehouse commission. */
@Service
public class QicaiStockPickupService {
    private final JdbcTemplate jdbc;

    public QicaiStockPickupService(JdbcTemplate jdbc) {
        this.jdbc=jdbc;
    }

    // A receipt must match the verified transaction, including its amount. Free orders are distinct.
    private static final String RECEIPTS =
            " FROM qc_order o JOIN qc_order_warehouse w ON w.order_id=o.id "
            + "LEFT JOIN qc_payment p ON p.order_id=o.id "
            + "WHERE o.fulfillment_mode='IN_STOCK' AND o.deleted=0 AND o.audience='consumer' "
            + "AND o.status='COMPLETED' AND " + QicaiCommissionService.STOCK_SETTLED + " ";

    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> receipts(Long warehouse, String state, int page) {
        if (page < 1 || !Arrays.asList("ALL","COMPLETED","PENDING_PICKUP").contains(state))
            throw new QicaiApiException(HttpStatus.BAD_REQUEST,"请核对筛选条件");
        List<Object> args = new ArrayList<>();
        String filter = RECEIPTS;
        if (warehouse != null) {
            filter += "AND w.warehouse_id=? ";
            args.add(warehouse);
        }
        Map<String,Object> result = jdbc.queryForMap("SELECT COUNT(*) AS total,MAX(o.id) AS latestId" + filter,args.toArray());
        result.put("received",result.get("total"));
        result.put("pending",0);
        // Old open tabs may still request the retired verification queue.
        if ("PENDING_PICKUP".equals(state)) {
            result.put("total",0);
            result.put("rows",Collections.emptyList());
            return result;
        }
        args.add(((long)page-1)*10);
        List<Map<String,Object>> rows = jdbc.queryForList(
                "SELECT o.id,o.order_no AS orderNo,w.name AS warehouseName,o.status,o.payment_status AS paymentStatus,"
                + "RIGHT(o.contact_phone,4) AS phoneTail,o.payable_amount AS amount,"
                + "UNIX_TIMESTAMP(COALESCE(p.paid_at,o.created_at))*1000 AS paidAt " + filter
                + "ORDER BY COALESCE(p.paid_at,o.created_at) DESC,o.id DESC LIMIT 10 OFFSET ?",args.toArray());
        Map<Long,Map<String,Object>> tickets = new LinkedHashMap<>();
        for (Map<String,Object> row: rows) {
            List<Map<String,Object>> items = new ArrayList<>();
            tickets.put(((Number)row.get("id")).longValue(),row);
            row.put("commission",BigDecimal.ZERO);
            row.put("unpriced",0);
            row.put("items",items);
        }
        if (!tickets.isEmpty()) {
            String ids=String.join(",", Collections.nCopies(tickets.size(),"?"));
            String sql = "SELECT i.order_id,i.product_name AS name,i.sku,i.quantity,i.unit,"
                    + "i.quantity*" + QicaiCommissionService.WAREHOUSE_RATE + " AS share FROM qc_order_item i "
                    + QicaiCommissionService.RATES + "WHERE i.order_id IN (" + ids + ") ORDER BY i.id";
            for (Map<String,Object> item: jdbc.queryForList(sql, tickets.keySet().toArray())) {
                Map<String,Object> ticket=tickets.get(((Number)item.remove("order_id")).longValue());
                BigDecimal share=(BigDecimal)item.remove("share");
                if (share==null) ticket.put("unpriced",(int)ticket.get("unpriced")+((Number)item.get("quantity")).intValue());
                else ticket.put("commission",((BigDecimal)ticket.get("commission")).add(share));
                @SuppressWarnings("unchecked")
                List<Map<String,Object>> items=(List<Map<String,Object>>)ticket.get("items");
                items.add(item);
            }
        }
        result.put("rows",rows);
        return result;
    }
}
