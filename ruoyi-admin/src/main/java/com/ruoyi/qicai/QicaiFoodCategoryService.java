package com.ruoyi.qicai;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.http.HttpStatus;
import com.ruoyi.common.utils.SecurityUtils;

@Service
public class QicaiFoodCategoryService {
    private final JdbcTemplate jdbc;
    public QicaiFoodCategoryService(JdbcTemplate jdbc) { this.jdbc=jdbc; }
    public static final String CATEGORY="COALESCE((SELECT pf.category_id FROM qc_product_food_category pf WHERE pf.product_id=qc_product.id),1)";
    public static final String VISIBLE=" AND EXISTS(SELECT 1 FROM qc_food_category fc WHERE fc.id="+CATEGORY+" AND fc.visible=1)";
    private static final String SELECT_CATEGORY = "SELECT c.id,c.name,c.visible,c.sort_order AS sortOrder,c.version,"
            + "COALESCE(CONCAT('" + QicaiProductMedia.PREFIX + "',i.image_hash,'.jpg'),'') AS imageUrl "
            + "FROM qc_food_category c LEFT JOIN qc_food_category_image i ON i.category_id=c.id";
    public List<Map<String,Object>> list(boolean admin) {
        return jdbc.queryForList(SELECT_CATEGORY+(admin?"":" WHERE c.visible=1")+" ORDER BY c.sort_order,c.id");
    }
    public void filter(StringBuilder sql,List<Object> args,Long id) {
        sql.append(VISIBLE);
        if(id!=null) { if(id<=0)throw bad("食品大类编号无效");sql.append(" AND "+CATEGORY+"=?");args.add(id); }
    }
    public List<Map<String,Object>> brands(Long categoryId,QicaiBrandService brands) {
        List<Map<String,Object>> result=brands.list(false);
        if(categoryId==null)return result;
        List<Long> ids=jdbc.queryForList("SELECT DISTINCT pb.brand_id FROM qc_product_brand pb JOIN qc_product ON qc_product.id=pb.product_id WHERE qc_product.deleted=0 AND qc_product.status='ACTIVE'"+VISIBLE+" AND "+CATEGORY+"=?",Long.class,categoryId);
        result.removeIf(row->!ids.contains(((Number)row.get("id")).longValue()));return result;
    }
    @Transactional public Map<String,Object> save(Long id,Map<String,Object> body) {
        String name=QicaiAuthService.required(body,"name",40);
        int sort=QicaiAuthService.number(body,"sortOrder",0);
        if(sort<0 || sort>9999 || !(body.get("visible") instanceof Boolean))throw bad("大类显示或排序无效");
        boolean visible=Boolean.TRUE.equals(body.get("visible"));
        try {
            if(id==null) {
                jdbc.queryForList("SELECT version FROM qc_schema_version WHERE version='operations-20261121' FOR UPDATE");
                if(jdbc.queryForObject("SELECT COUNT(*) FROM qc_food_category",Long.class)>=100)throw bad("最多可设置100个食品大类");
                jdbc.update("INSERT INTO qc_food_category(name,visible,sort_order) VALUES(?,?,?)",name,visible,sort);
                id=jdbc.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
            } else if(jdbc.update("UPDATE qc_food_category SET name=?,visible=?,sort_order=?,version=version+1 WHERE id=? AND version=?",name,visible,sort,id,QicaiAuthService.number(body,"version",-1))!=1)
                throw new QicaiApiException(HttpStatus.CONFLICT,"食品大类已变化，请刷新后重试");
        } catch(org.springframework.dao.DuplicateKeyException ex) {throw bad("食品大类名称已存在");}
        if (body.containsKey("imageUrl")) {
            Object imageUrl = body.get("imageUrl");
            if (!(imageUrl instanceof String)) throw bad("大类图片地址无效");
            if ("".equals(imageUrl)) {
                jdbc.update("DELETE FROM qc_food_category_image WHERE category_id=?", id);
            } else {
                String hash = QicaiProductMedia.uploadedImageHash(jdbc, (String)imageUrl);
                jdbc.update("INSERT INTO qc_food_category_image(category_id,image_hash) VALUES(?,?) "
                        + "ON DUPLICATE KEY UPDATE image_hash=VALUES(image_hash)", id, hash);
            }
        }
        Map<String,Object> result=jdbc.queryForMap(SELECT_CATEGORY+" WHERE c.id=?",id);
        QicaiBusinessAudit.record(jdbc,"admin",SecurityUtils.getUserId(),SecurityUtils.getUsername(),"SAVE_FOOD_CATEGORY","food_category",id,null,result,null);
        return result;
    }
    public void assign(long productId,Map<String,Object> body) {
        if(!body.containsKey("foodCategoryId"))return;
        long id=QicaiAuthService.number(body,"foodCategoryId",1);
        if(jdbc.queryForList("SELECT id FROM qc_food_category WHERE id=? FOR SHARE",id).isEmpty())throw bad("食品大类不存在");
        jdbc.update("INSERT INTO qc_product_food_category(product_id,category_id) VALUES(?,?) ON DUPLICATE KEY UPDATE category_id=VALUES(category_id)",productId,id);
    }
    public void requireVisible(long productId) {
        if(jdbc.queryForObject("SELECT COUNT(*) FROM qc_product WHERE id=?"+VISIBLE,Long.class,productId)!=1)
            throw new QicaiApiException(HttpStatus.NOT_FOUND,"该食品大类暂未开放");
    }
    @SuppressWarnings("unchecked") public Object attach(Object result) {
        List<Map<String,Object>> rows=result instanceof Map && ((Map<?,?>)result).get("rows") instanceof List ? (List<Map<String,Object>>)((Map<?,?>)result).get("rows") : Collections.singletonList((Map<String,Object>)result);
        if(rows.isEmpty())return result;
        List<Object> ids=new ArrayList<>();for(Map<String,Object> row:rows)ids.add(row.get("id"));
        List<Map<String,Object>> links=jdbc.queryForList("SELECT qc_product.id AS productId,fc.id,fc.name FROM qc_product JOIN qc_food_category fc ON fc.id="+CATEGORY+" WHERE qc_product.id IN ("+String.join(",",Collections.nCopies(ids.size(),"?"))+")",ids.toArray());
        for(Map<String,Object> row:rows)for(Map<String,Object> link:links)if(((Number)row.get("id")).longValue()==((Number)link.get("productId")).longValue()) {row.put("foodCategoryId",link.get("id"));row.put("foodCategoryName",link.get("name"));}
        return result;
    }
    private static QicaiApiException bad(String msg) {return new QicaiApiException(HttpStatus.BAD_REQUEST,msg);}
}
