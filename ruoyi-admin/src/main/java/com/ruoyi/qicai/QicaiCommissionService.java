package com.ruoyi.qicai;

import java.math.BigDecimal;
import java.time.*;
import java.time.format.DateTimeParseException;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class QicaiCommissionService {
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final String UNIT = "COALESCE((SELECT u.consumer_unit FROM qc_product_unit u "
            + "WHERE u.product_id=qc_product.id),qc_product.unit)";
    private static final String RATE_FILTER = " FROM qc_product_commission r WHERE r.product_id=qc_product.id "
            + "AND r.unit=" + UNIT + " COLLATE utf8mb4_bin)";
    static final String PRODUCT_FIELDS = "(SELECT r.warehouse_rate" + RATE_FILTER + " AS warehouseRate,"
            + "(SELECT r.courier_rate" + RATE_FILTER + " AS courierRate,";

    private final JdbcTemplate jdbc;
    public QicaiCommissionService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    private static QicaiApiException bad(String message) {
        return new QicaiApiException(HttpStatus.BAD_REQUEST, message);
    }

    private static BigDecimal rate(Object value) {
        String text = value instanceof Double && Double.isFinite((Double)value)
                ? BigDecimal.valueOf((Double)value).toPlainString() : String.valueOf(value);
        if (!text.matches("[0-9]{1,10}(\\.[0-9]{1,2})?"))
            throw bad("请填写两项分成金额，金额不能为负数，最多保留两位小数");
        return new BigDecimal(text);
    }

    // Load all saved unit pairs for just the current admin page. A product may be
    // switched back to a former unit, in which case its saved rates apply again.
    @SuppressWarnings("unchecked")
    static void attachRates(JdbcTemplate jdbc, Map<String,Object> result) {
        List<Map<String,Object>> rows = result.get("rows") instanceof List
                ? (List<Map<String,Object>>) result.get("rows") : Collections.singletonList(result);
        if (rows.isEmpty()) return;
        Map<Long,List<Map<String,Object>>> byProduct = new LinkedHashMap<>();
        for (Map<String,Object> row : rows) {
            byProduct.put(((Number)row.get("id")).longValue(),new ArrayList<>());
        }
        String placeholders = String.join(",",Collections.nCopies(byProduct.size(),"?"));
        for (Map<String,Object> rate : jdbc.queryForList("SELECT product_id,unit,warehouse_rate AS warehouseRate,"
                + "courier_rate AS courierRate FROM qc_product_commission WHERE product_id IN (" + placeholders + ")",
                byProduct.keySet().toArray())) {
            byProduct.get(((Number)rate.remove("product_id")).longValue()).add(rate);
        }
        for (Map<String,Object> row : rows) {
            List<Map<String,Object>> rates = byProduct.get(((Number)row.get("id")).longValue());
            row.put("commissionRates", rates);
            for (Map<String,Object> rate : rates) {
                if (rate.get("unit").equals(row.get("consumerUnit"))) {
                    row.put("warehouseRate",rate.get("warehouseRate"));
                    row.put("courierRate",rate.get("courierRate"));
                }
            }
        }
    }

    // Called under the product version lock. Omission by an older client preserves both values.
    static void setRates(JdbcTemplate jdbc, long productId, Map<String,Object> body) {
        if (body.get("warehouseRate") == null && body.get("courierRate") == null) return;
        BigDecimal warehouse = rate(body.get("warehouseRate")), courier = rate(body.get("courierRate"));
        String unit = jdbc.queryForObject("SELECT " + UNIT + " FROM qc_product WHERE id=?",String.class,productId);
        jdbc.update("INSERT INTO qc_product_commission(product_id,unit,warehouse_rate,courier_rate,"
                + "first_warehouse_rate,first_courier_rate) VALUES(?,?,?,?,?,?) "
                + "ON DUPLICATE KEY UPDATE warehouse_rate=?,courier_rate=?",
                productId,unit,warehouse,courier,warehouse,courier,warehouse,courier);
    }

    // Both courier delivery and buyer confirmation reach this transaction. No updates on a replay.
    static void snapshot(JdbcTemplate jdbc, long deliveryId) {
        jdbc.update("INSERT INTO qc_item_commission(item_id,warehouse_rate,courier_rate) "
                + "SELECT i.id,r.warehouse_rate,r.courier_rate FROM qc_delivery_task d "
                + "JOIN qc_order o ON o.id=d.order_id JOIN qc_order_item i ON i.order_id=o.id "
                + "JOIN qc_product_commission r ON r.product_id=i.product_id AND r.unit=i.unit COLLATE utf8mb4_bin "
                + "WHERE d.id=? AND d.status='DELIVERED' AND o.audience='consumer' "
                + "ON DUPLICATE KEY UPDATE item_id=qc_item_commission.item_id",deliveryId);
    }

    public static void snapshotStock(JdbcTemplate jdbc, long orderId) {
        jdbc.update("INSERT INTO qc_item_commission(item_id,warehouse_rate,courier_rate) "
                + "SELECT i.id,r.warehouse_rate,0 FROM qc_order_item i JOIN qc_product_commission r "
                + "ON r.product_id=i.product_id AND r.unit=i.unit COLLATE utf8mb4_bin WHERE i.order_id=?",orderId);
    }

    // A completed delivery remains a sale if the dispatcher later archives its task.
    // When multiple historical tasks exist, count only the final delivered one.
    private static final String FINAL_DELIVERY = " AND (d.deleted=0 OR d.id=("
            + "SELECT x.id FROM qc_delivery_task x JOIN qc_delivery_retention tx ON tx.delivery_id=x.id "
            + "WHERE x.order_id=d.order_id AND x.status='DELIVERED' "
            + "ORDER BY x.deleted ASC,tx.delivered_at DESC,x.id DESC LIMIT 1)) ";
    static final String RATES = "LEFT JOIN qc_item_commission s ON s.item_id=i.id "
            + "LEFT JOIN qc_product_commission r ON r.product_id=i.product_id AND r.unit=i.unit COLLATE utf8mb4_bin ";

    // Keep historical manual collection dates. New counter sales are complete when WeChat confirms payment.
    static final String STOCK_COMPLETED_AT = "COALESCE(o.pickup_verified_at,p.paid_at,o.created_at)";
    static final String STOCK_SETTLED = "((o.payment_status='PAID' AND p.status='PAID' AND p.amount_fen=o.payable_amount*100 AND p.paid_at IS NOT NULL) "
            + "OR (o.payment_status='NO_PAYMENT_REQUIRED' AND o.payable_amount=0))";
    private static String sales(boolean warehouse) {
        return " FROM qc_order o JOIN qc_order_item i ON i.order_id=o.id "
                + "LEFT JOIN qc_order_warehouse w ON w.order_id=o.id "
                + "LEFT JOIN qc_payment p ON p.order_id=o.id "
                + (warehouse ? "LEFT JOIN " : "JOIN ")
                + "(qc_delivery_task d JOIN qc_delivery_retention t ON t.delivery_id=d.id) "
                + "ON d.order_id=o.id AND o.fulfillment_mode='DELIVERY' AND d.status='DELIVERED' ";
    }
    private static String valid(boolean warehouse) {
        return " WHERE o.audience='consumer' AND o.deleted=0 AND o.status='COMPLETED' "
                + "AND o.payment_status IN ('PAID','NOT_REQUIRED','NO_PAYMENT_REQUIRED') "
                + "AND ((d.id IS NOT NULL " + FINAL_DELIVERY + ")"
                + (warehouse ? " OR (o.fulfillment_mode='IN_STOCK' AND " + STOCK_SETTLED + ")" : "") + ") ";
    }
    private static final String SOLD_AT = "COALESCE(t.delivered_at," + STOCK_COMPLETED_AT + ")";
    static final String WAREHOUSE_RATE = "COALESCE(s.warehouse_rate,r.first_warehouse_rate)";
    private static final String COURIER_RATE = "COALESCE(s.courier_rate,r.first_courier_rate)";

    private static String dates(List<Object> args, LocalDate start, LocalDate end) {
        if (start == null && end == null) return "";
        if (start == null || end == null || end.isBefore(start) || start.getYear()<1971 || end.getYear()>9998)
            throw bad("请选择有效的起止日期");
        args.add(start.atStartOfDay(SHANGHAI).toEpochSecond());
        args.add(end.plusDays(1).atStartOfDay(SHANGHAI).toEpochSecond());
        return " AND " + SOLD_AT + ">=FROM_UNIXTIME(?) AND " + SOLD_AT + "<FROM_UNIXTIME(?)";
    }

    private static String totals(String rate) {
        return "COUNT(DISTINCT o.id) AS orderCount,SUM(i.quantity) AS quantity,"
                + "SUM(CASE WHEN " + rate + " IS NULL THEN i.quantity ELSE 0 END) AS unpriced,"
                + "SUM(i.quantity*COALESCE(" + rate + ",0)) AS amount";
    }

    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> admin(String group, LocalDate start, LocalDate end, Long targetId) {
        boolean warehouse = "warehouse".equals(group);
        if (!warehouse && !"courier".equals(group)) throw bad("请选择前置仓或配送员");
        if (targetId != null && targetId < 0) throw bad("统计对象无效");
        String rate = warehouse ? WAREHOUSE_RATE : COURIER_RATE;
        String id = warehouse ? "w.warehouse_id" : "d.courier_id";
        String label = warehouse ? "COALESCE(a.name,w.name,'未关联前置仓')" : "COALESCE(a.name,'未关联配送员')";
        String detail = warehouse ? "a.address" : "a.phone";
        String table = warehouse ? "qc_forward_warehouse" : "qc_courier";
        List<Object> args = new ArrayList<>();
        String range = dates(args,start,end);
        String from = sales(warehouse) + RATES + "LEFT JOIN " + table + " a ON a.id=" + id + valid(warehouse) + range;
        String select;
        if (targetId == null) {
            select = "SELECT COALESCE(" + id + ",0) AS targetId,MAX(" + label + ") AS name,"
                    + "MAX(" + detail + ") AS reference," + (warehouse ? "MAX(a.district) AS district," : "") + totals(rate) + from
                    + " GROUP BY " + id + " ORDER BY amount DESC,targetId";
        } else {
            args.add(targetId);
            select = "SELECT i.product_name AS productName,i.sku,i.unit," + rate + " AS unitRate,"
                    + totals(rate) + from + " AND COALESCE(" + id + ",0)=? "
                    + "GROUP BY i.product_id,i.sku,i.product_name,i.unit,unitRate ORDER BY amount DESC,i.product_id,unitRate";
        }
        List<Map<String,Object>> rows = jdbc.queryForList(select,args.toArray());
        // Never present boxes, bags and other purchase units as one interchangeable quantity.
        if (targetId == null && !rows.isEmpty()) {
            Map<Long,StringJoiner> quantities = new HashMap<>();
            for (Map<String,Object> unit : jdbc.queryForList(
                    "SELECT COALESCE(" + id + ",0) AS targetId,i.unit,SUM(i.quantity) AS quantity"
                    + sales(warehouse) + valid(warehouse) + range + " GROUP BY " + id + ",i.unit ORDER BY i.unit",args.toArray())) {
                long key = ((Number)unit.get("targetId")).longValue();
                quantities.computeIfAbsent(key, k -> new StringJoiner("、")).add(unit.get("quantity") + " " + unit.get("unit"));
            }
            for (Map<String,Object> row : rows) {
                row.put("quantityLabel",quantities.get(((Number)row.get("targetId")).longValue()).toString());
            }
        }
        BigDecimal amount = BigDecimal.ZERO;
        long unpriced = 0;
        for (Map<String,Object> row : rows) {
            amount = amount.add((BigDecimal)row.get("amount"));
            unpriced += ((Number)row.get("unpriced")).longValue();
        }
        Map<String,Object> result = new LinkedHashMap<>();
        result.put("rows",rows);
        result.put("amount",amount);
        result.put("unpriced",unpriced);
        return result;
    }

    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> partner(long warehouseId, String period, String month, int page) {
        if (page < 1) throw bad("页码无效");
        LocalDate today = LocalDate.now(SHANGHAI), start = null, end = null;
        if ("today".equals(period)) {
            start = end = today;
        } else if ("month".equals(period)) {
            try {
                YearMonth ym = month == null ? YearMonth.from(today) : YearMonth.parse(month);
                start = ym.atDay(1);
                end = ym.atEndOfMonth();
            } catch (DateTimeParseException e) { throw bad("月份格式应为年-月"); }
        } else if (!"all".equals(period)) throw bad("统计周期无效");
        List<Object> args = new ArrayList<>();
        args.add(warehouseId);
        String filter = sales(true) + RATES + valid(true) + " AND w.warehouse_id=?" + dates(args,start,end);
        String amount = "i.quantity*COALESCE(" + WAREHOUSE_RATE + ",0)";
        Map<String,Object> result = jdbc.queryForMap("SELECT COUNT(*) AS total,COALESCE(SUM(" + amount
                + "),0) AS amount" + filter, args.toArray());
        args.add(((long)page-1)*20);
        // Explicit projection: no addresses, order IDs, pickup codes, prices or courier compensation.
        result.put("rows",jdbc.queryForList("SELECT o.contact_name AS customer,o.contact_phone AS phone,"
                + "i.product_name AS productName,i.sku,i.unit,i.quantity," + WAREHOUSE_RATE + " AS unitRate,"
                + amount + " AS amount" + filter + " ORDER BY " + SOLD_AT + " DESC,i.id DESC LIMIT 20 OFFSET ?",
                args.toArray()));
        return result;
    }
}
