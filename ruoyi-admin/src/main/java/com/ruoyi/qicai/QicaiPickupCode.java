package com.ruoyi.qicai;

import java.security.SecureRandom;
import java.util.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** An immutable customer collection reference, distinct from courier pickup and delivery. */
@Service
public class QicaiPickupCode {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final List<String> SETTLED = Arrays.asList("PAID", "NOT_REQUIRED", "NO_PAYMENT_REQUIRED");
    private final JdbcTemplate jdbc;

    public QicaiPickupCode(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Transactional
    public String issue(long orderId) {
        // The same lock is held by order creation and verified payment settlement.
        List<Map<String,Object>> orders = jdbc.queryForList("SELECT audience,status,payment_status,fulfillment_mode FROM qc_order WHERE id=? AND deleted=0 FOR UPDATE", orderId);
        if (orders.isEmpty()) return null;
        Map<String,Object> order = orders.get(0);
        if ("IN_STOCK".equals(order.get("fulfillment_mode")) || !"consumer".equals(order.get("audience")) || "CANCELLED".equals(order.get("status"))
                || "PENDING_GROUP".equals(order.get("status")) || "GROUP_FAILED".equals(order.get("status"))
                || "PENDING_PAYMENT".equals(order.get("status")) || !SETTLED.contains(order.get("payment_status"))) return null;
        List<String> existing = jdbc.queryForList("SELECT code FROM qc_order_pickup_code WHERE order_id=?", String.class, orderId);
        if (!existing.isEmpty()) return existing.get(0);
        if (!Long.valueOf(1).equals(jdbc.queryForObject("SELECT COUNT(*) FROM qc_order_warehouse WHERE order_id=?", Long.class, orderId))) return null;
        // Six digits normally. Grow only after repeated collisions rather than exhaust a fixed pool.
        // Codes are never recycled, including cancelled and historical orders.
        for (int attempt = 0; attempt < 160; attempt++) {
            String code = candidate(6 + attempt / 32);
            try {
                jdbc.update("INSERT INTO qc_order_pickup_code(order_id,code) VALUES(?,?)", orderId, code);
                return code;
            } catch (DuplicateKeyException collision) {
                // Unique index resolves collisions across concurrent orders; retry a fresh value.
            }
        }
        throw new QicaiApiException(HttpStatus.SERVICE_UNAVAILABLE, "提货码生成繁忙，请稍后重试");
    }

    String candidate(int digits) {
        StringBuilder value = new StringBuilder().append(1 + RANDOM.nextInt(9));
        for (int i = 1; i < digits; i++) value.append(RANDOM.nextInt(10));
        return value.toString();
    }

    public void attach(Map<String,Object> order) { attach(Collections.singletonList(order)); }

    @SuppressWarnings("unchecked")
    public Map<String,Object> attachPage(Map<String,Object> page) {
        List<Map<String,Object>> visible = new ArrayList<>();
        for (Map<String,Object> row : (List<Map<String,Object>>)page.get("rows"))
            if (!"IN_STOCK".equals(row.get("fulfillmentMode"))) visible.add(row);
        attach(visible);
        return page;
    }

    /** Only enrich already-authorized order rows. Never offer a public code-to-order lookup. */
    public void attach(List<Map<String,Object>> orders) {
        if (orders == null || orders.isEmpty()) return;
        List<Object> ids = new ArrayList<>();
        for (Map<String,Object> order : orders) ids.add(order.get("id"));
        Map<Long,String> codes = new HashMap<>();
        for (Map<String,Object> row : jdbc.queryForList("SELECT order_id,code FROM qc_order_pickup_code WHERE order_id IN (" + String.join(",", Collections.nCopies(ids.size(), "?")) + ")", ids.toArray()))
            codes.put(((Number)row.get("order_id")).longValue(), (String)row.get("code"));
        for (Map<String,Object> order : orders) {
            String code = codes.get(((Number)order.get("id")).longValue());
            if ("IN_STOCK".equals(order.get("fulfillmentMode"))) code=null;
            order.put("pickupCode", code);
            order.put("pickupCodeValid", code != null && !"CANCELLED".equals(order.get("status"))
                    && !"PENDING_PAYMENT".equals(order.get("status")) && SETTLED.contains(order.get("paymentStatus")));
        }
    }
}
