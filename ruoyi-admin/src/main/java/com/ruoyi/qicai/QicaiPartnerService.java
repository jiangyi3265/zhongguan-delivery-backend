package com.ruoyi.qicai;

import java.util.*;
import java.util.concurrent.TimeUnit;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** A partner is bound to one warehouse, never a mobile or admin user. */
@Service
public class QicaiPartnerService {
    private static final long SESSION_SECONDS = TimeUnit.HOURS.toSeconds(24);
    private static final long RENEW_AFTER_SECONDS = TimeUnit.MINUTES.toSeconds(10);
    private final JdbcTemplate jdbc;
    private final BCryptPasswordEncoder passwords;
    private final QicaiAuthService auth;
    private final StringRedisTemplate redis;

    public QicaiPartnerService(JdbcTemplate jdbc, BCryptPasswordEncoder passwords,
                               QicaiAuthService auth, StringRedisTemplate redis) {
        this.jdbc = jdbc;
        this.passwords = passwords;
        this.auth = auth;
        this.redis = redis;
    }

    public List<Map<String,Object>> list() {
        return jdbc.queryForList("SELECT w.id AS warehouseId,w.name,w.district,w.address,p.username,p.enabled,p.version "
                + "FROM qc_forward_warehouse w LEFT JOIN qc_warehouse_partner p ON p.warehouse_id=w.id "
                + "ORDER BY w.sort_order,w.id");
    }

    private static String username(Map<String,Object> body) {
        Object raw = body.get("username");
        if (!(raw instanceof String) || !((String)raw).trim().matches("[a-zA-Z0-9_\\-\\p{IsHan}]{2,32}"))
            throw new QicaiApiException(HttpStatus.BAD_REQUEST, "账号请使用2至32位汉字、字母、数字、下划线或短横线");
        return ((String)raw).trim().toLowerCase(Locale.ROOT);
    }

    private static String password(Map<String,Object> body) {
        Object raw = body.get("password");
        if (!(raw instanceof String) || ((String)raw).trim().isEmpty() || !raw.equals(((String)raw).trim()))
            throw new QicaiApiException(HttpStatus.BAD_REQUEST, "请填写密码，首尾不能有空格");
        QicaiAuthService.validatePassword((String)raw);
        return (String)raw;
    }

    @Transactional
    public void save(long id, Map<String,Object> body) {
        String name = username(body);
        if (!(body.get("enabled") instanceof Boolean))
            throw new QicaiApiException(HttpStatus.BAD_REQUEST, "请选择账号状态");
        boolean enabled = (Boolean) body.get("enabled");
        int version = QicaiAuthService.number(body, "version", -1);
        if (jdbc.queryForList("SELECT id FROM qc_forward_warehouse WHERE id=? FOR UPDATE", id).isEmpty())
            throw new QicaiApiException(HttpStatus.NOT_FOUND, "前置仓不存在");
        Map<String,Object> before = QicaiBusinessAudit.snapshot(jdbc, "warehousePartner", id);
        if (version != (before == null ? -1 : ((Number)before.get("version")).intValue()))
            throw new QicaiApiException(HttpStatus.CONFLICT, "账号已变化，请刷新后再试");
        String hash = before == null || body.containsKey("password") ? passwords.encode(password(body)) : null;
        if (before != null && !name.equals(before.get("username")) && hash == null)
            throw new QicaiApiException(HttpStatus.BAD_REQUEST, "更换账号时请同时设置新密码");
        try {
            if (before == null) {
                jdbc.update("INSERT INTO qc_warehouse_partner(warehouse_id,username,password_hash,enabled) VALUES(?,?,?,?)",
                        id,name,hash,enabled);
            } else {
                jdbc.update("UPDATE qc_warehouse_partner SET username=?,password_hash=COALESCE(?,password_hash),"
                        + "enabled=?,version=version+1 WHERE warehouse_id=?",name,hash,enabled,id);
            }
        } catch (DuplicateKeyException e) {
            throw new QicaiApiException(HttpStatus.CONFLICT, "该账号已绑定其他前置仓，请使用其他账号");
        }
        QicaiBusinessAudit.admin(jdbc,before == null ? "CREATE_WAREHOUSE_PARTNER" : "UPDATE_WAREHOUSE_PARTNER",
                "warehousePartner",id,before);
    }

    private static String sessionKey(String token) {
        if (token == null || !token.matches("[0-9a-f]{64}")) throw expired();
        return "qc:partner:session:" + QicaiAuthService.sha256(token);
    }

    private static QicaiApiException expired() {
        return new QicaiApiException(HttpStatus.UNAUTHORIZED, "账号已停用或登录已失效，请重新登录");
    }

    public Map<String,String> login(Map<String,Object> body) {
        String name = username(body), secret = password(body);
        String key = "qc:login:partner:" + QicaiAuthService.sha256(name);
        auth.checkLoginAttempts(key);
        List<Map<String,Object>> rows = jdbc.queryForList("SELECT warehouse_id,version,password_hash "
                + "FROM qc_warehouse_partner WHERE username=? AND enabled=1",name);
        if (rows.isEmpty() || !passwords.matches(secret, (String)rows.get(0).get("password_hash"))) {
            auth.failedLogin(key);
            throw new QicaiApiException(HttpStatus.UNAUTHORIZED, "账号或密码不正确，或账号已停用");
        }
        redis.delete(key);
        Map<String,Object> account = rows.get(0);
        String token = (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", "");
        redis.opsForValue().set(sessionKey(token), account.get("warehouse_id") + ":" + account.get("version"), SESSION_SECONDS, TimeUnit.SECONDS);
        return Collections.singletonMap("token",token);
    }

    // Recheck the binding and revision on every read. Re-enabling never restores old sessions.
    public long warehouse(String token) { return warehouse(token,false); }

    long warehouse(String token, boolean lock) {
        String key = sessionKey(token);
        String binding = redis.opsForValue().get(key);
        if (binding == null) throw expired();
        String[] parts = binding.split(":");
        List<Long> ids = jdbc.queryForList("SELECT warehouse_id FROM qc_warehouse_partner "
                + "WHERE warehouse_id=? AND version=? AND enabled=1" + (lock ? " FOR SHARE" : ""),Long.class,Long.valueOf(parts[0]),Integer.valueOf(parts[1]));
        if (ids.isEmpty()) throw expired();
        // EXPIRE only an existing key. Never SET a token back after a concurrent logout.
        Long remaining = redis.getExpire(key, TimeUnit.SECONDS);
        if (remaining == null || remaining == -2) throw expired();
        if (remaining <= SESSION_SECONDS - RENEW_AFTER_SECONDS
                && !Boolean.TRUE.equals(redis.expire(key, SESSION_SECONDS, TimeUnit.SECONDS))) throw expired();
        return ids.get(0);
    }

    public void logout(String token) {
        redis.delete(sessionKey(token));
    }
}
