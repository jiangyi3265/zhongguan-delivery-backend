package com.ruoyi.qicai;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.*;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** A consistent, bounded workbook; IDs, codes and user input are always text cells. */
@Service
public class QicaiOrderExport {
    private final JdbcTemplate jdbc;
    public QicaiOrderExport(JdbcTemplate jdbc) { this.jdbc=jdbc; }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public byte[] export(String keyword,String status,long warehouse) {
        List<Object> args=new ArrayList<>();
        String filter=QicaiService.orderFilter(keyword,status,"consumer",warehouse,args);
        long count=jdbc.queryForObject("SELECT COUNT(*) FROM qc_order o"+filter,Long.class,args.toArray());
        String itemsFrom=" FROM qc_order o JOIN qc_order_item i ON i.order_id=o.id";
        long itemCount=jdbc.queryForObject("SELECT COUNT(*)"+itemsFrom+filter,Long.class,args.toArray());
        if(count>5000 || itemCount>20000) throw new QicaiApiException(HttpStatus.BAD_REQUEST,"导出最多5000笔订单、20000条商品明细，请缩小筛选范围后重试");
        String from=" FROM qc_order o LEFT JOIN qc_order_warehouse w ON w.order_id=o.id LEFT JOIN qc_order_pickup_code pc ON pc.order_id=o.id AND o.fulfillment_mode='DELIVERY'";
        List<Map<String,Object>> orders=jdbc.queryForList("SELECT o.order_no,COALESCE(w.name,'未关联前置仓') AS warehouse,COALESCE(w.address,o.delivery_address) AS address,o.contact_name,o.contact_phone,pc.code,CASE WHEN o.fulfillment_mode='IN_STOCK' THEN IF(o.pickup_verified_at IS NULL,'仓内现货','已核销') WHEN pc.code IS NOT NULL AND o.status<>'CANCELLED' AND o.payment_status IN('PAID','NOT_REQUIRED','NO_PAYMENT_REQUIRED') THEN '有效' WHEN pc.code IS NOT NULL THEN '已失效' ELSE '未生成' END AS code_state,o.status,o.payment_status,o.subtotal_amount,o.discount_amount,o.payable_amount,o.created_at,o.remark"+from+filter+" ORDER BY o.id DESC",args.toArray());
        List<Map<String,Object>> items=jdbc.queryForList("SELECT o.order_no,i.sku,i.product_name,i.quantity,i.unit,i.unit_price,i.line_amount"+itemsFrom+filter+" ORDER BY o.id DESC,i.id",args.toArray());
        try(XSSFWorkbook workbook=new XSSFWorkbook();ByteArrayOutputStream output=new ByteArrayOutputStream()) {
            sheet(workbook,"订单汇总",new String[]{"订单编号","前置仓","收货地址","联系人","联系电话","提货码","提货码状态","订单状态","支付状态","商品金额","优惠金额","应付金额","下单时间","备注"},new String[]{"order_no","warehouse","address","contact_name","contact_phone","code","code_state","status","payment_status","subtotal_amount","discount_amount","payable_amount","created_at","remark"},orders);
            sheet(workbook,"商品明细",new String[]{"订单编号","商品SKU","商品名称","数量","单位","单价","商品金额"},new String[]{"order_no","sku","product_name","quantity","unit","unit_price","line_amount"},items);
            workbook.write(output);return output.toByteArray();
        } catch(IOException ex) { throw new IllegalStateException("订单导出失败",ex); }
    }
    private void sheet(Workbook wb,String name,String[] headers,String[] keys,List<Map<String,Object>> data) {
        Sheet sheet=wb.createSheet(name);sheet.createFreezePane(0,1);
        CellStyle head=wb.createCellStyle();Font font=wb.createFont();font.setBold(true);head.setFont(font);head.setFillForegroundColor(IndexedColors.LIGHT_CORNFLOWER_BLUE.getIndex());head.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        CellStyle money=wb.createCellStyle();money.setDataFormat(wb.createDataFormat().getFormat("0.00"));
        Row header=sheet.createRow(0);header.setHeightInPoints(26);
        for(int c=0;c<headers.length;c++){Cell cell=header.createCell(c);cell.setCellValue(headers[c]);cell.setCellStyle(head);sheet.setColumnWidth(c,(keys[c].equals("address")||keys[c].equals("product_name")||keys[c].equals("remark")?40:keys[c].equals("order_no")?32:20)*256);}
        int index=1;
        for(Map<String,Object> values:data) {
            Row row=sheet.createRow(index++);
            for(int c=0;c<keys.length;c++) {
                String key=keys[c];Object value=values.get(key);Cell cell=row.createCell(c);
                if(value instanceof Number && (key.endsWith("amount") || key.equals("unit_price") || key.equals("quantity"))) {cell.setCellValue(((Number)value).doubleValue());if(!key.equals("quantity"))cell.setCellStyle(money);}
                else cell.setCellValue(label(key,value));
            }
        }
        sheet.setAutoFilter(new org.apache.poi.ss.util.CellRangeAddress(0,Math.max(0,index-1),0,keys.length-1));
    }
    private String label(String key,Object value) {
        if(value==null)return "";String text=value.toString();
        if("status".equals(key)||"payment_status".equals(key)) {
            switch(text) {
                case "PENDING_GROUP":return "待成团";case "GROUP_FAILED":return "拼团退款";case "PENDING_PAYMENT":return "待支付";case "PENDING_PICKUP":return "待提货";case "PENDING_SHIPMENT":return "待发货";case "ASSIGNED":return "待取货";case "PICKED_UP":return "已取货";case "IN_DELIVERY":return "配送中";case "COMPLETED":return "已完成";case "CANCELLED":return "已取消";case "EXCEPTION":return "异常";
                case "UNPAID":return "待支付";case "PAID":return "已支付";case "CLOSED":return "已关闭";case "NOT_REQUIRED":return "原有结算方式";case "NO_PAYMENT_REQUIRED":return "无需付款";case "REFUND_REVIEW":return "退款待审核";case "REFUNDING":return "退款中";case "REFUNDED":return "已退款";
                default:return text;
            }
        }
        return text;
    }
}
