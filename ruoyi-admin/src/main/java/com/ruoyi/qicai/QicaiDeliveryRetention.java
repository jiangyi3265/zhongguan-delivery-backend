package com.ruoyi.qicai;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import com.ruoyi.common.config.RuoYiConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Retain financial orders; expire delivery evidence 30 days after delivery. */
@Component
@EnableScheduling
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name="qicai.delivery-retention.enabled",havingValue="true",matchIfMissing=true)
public class QicaiDeliveryRetention {
    private static final Logger LOG=LoggerFactory.getLogger(QicaiDeliveryRetention.class);
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    public QicaiDeliveryRetention(JdbcTemplate jdbc,PlatformTransactionManager manager) {
        this.jdbc=jdbc;this.tx=new TransactionTemplate(manager);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Scheduled(initialDelay=120000,fixedDelay=3600000)
    public void cleanup() {
        try {
            List<Long> due=jdbc.queryForList("SELECT delivery_id FROM qc_delivery_retention WHERE purged_at IS NULL AND delivered_at<=DATE_SUB(NOW(),INTERVAL 30 DAY) ORDER BY delivered_at LIMIT 200",Long.class);
            for(Long id:due) tx.execute(state -> { expire(id);return null; });
            // Abandoned uploads also consume disk. Active delivery attachments are excluded.
            jdbc.update("INSERT IGNORE INTO qc_proof_purge_queue(file_name) SELECT u.file_name FROM qc_upload u WHERE u.created_at<=DATE_SUB(NOW(),INTERVAL 30 DAY) AND NOT EXISTS(SELECT 1 FROM qc_delivery_attachment a WHERE a.file_name=u.file_name) AND NOT EXISTS(SELECT 1 FROM qc_delivery_task d WHERE d.pickup_proof_url=u.file_name OR d.delivery_proof_url=u.file_name) LIMIT 200");
            for(String file:jdbc.queryForList("SELECT file_name FROM qc_proof_purge_queue ORDER BY created_at LIMIT 500",String.class)) {
                try { tx.execute(state -> { purge(file);return null; }); }
                catch(RuntimeException ex) { LOG.warn("Delivery file cleanup deferred, retrying next run: {}",ex.getClass().getSimpleName()); }
            }
        } catch(RuntimeException ex) { LOG.error("Delivery retention failed; pending cleanup will retry",ex); }
    }

    void expire(long id) {
        List<Map<String,Object>> tasks=jdbc.queryForList("SELECT id,status,pickup_proof_url,delivery_proof_url FROM qc_delivery_task WHERE id=? FOR UPDATE",id);
        if(tasks.isEmpty() || !"DELIVERED".equals(tasks.get(0).get("status")))return;
        if(jdbc.queryForObject("SELECT COUNT(*) FROM qc_delivery_retention WHERE delivery_id=? AND purged_at IS NULL AND delivered_at<=DATE_SUB(NOW(),INTERVAL 30 DAY)",Long.class,id)!=1)return;
        Set<String> files=new LinkedHashSet<>(jdbc.queryForList("SELECT file_name FROM qc_delivery_attachment WHERE delivery_id=?",String.class,id));
        for(String key:Arrays.asList("pickup_proof_url","delivery_proof_url"))if(tasks.get(0).get(key)!=null)files.add(String.valueOf(tasks.get(0).get(key)));
        for(String file:files)jdbc.update("INSERT IGNORE INTO qc_proof_purge_queue(file_name) VALUES(?)",file);
        jdbc.update("DELETE FROM qc_delivery_attachment WHERE delivery_id=?",id);
        jdbc.update("DELETE FROM qc_delivery_event WHERE delivery_id=?",id);
        jdbc.update("UPDATE qc_delivery_task SET pickup_proof_url=NULL,delivery_proof_url=NULL,signed_name=NULL,version=version+1 WHERE id=?",id);
        jdbc.update("UPDATE qc_delivery_retention SET purged_at=NOW() WHERE delivery_id=?",id);
    }

    void purge(String file) {
        // Lock the upload before checking references; attaching evidence takes a shared
        // lock on the same row, so a newly attached photo cannot be deleted in a race.
        jdbc.queryForList("SELECT file_name FROM qc_upload WHERE file_name=? FOR UPDATE",file);
        long references=jdbc.queryForObject("SELECT (SELECT COUNT(*) FROM qc_delivery_attachment WHERE file_name=?)+(SELECT COUNT(*) FROM qc_delivery_task WHERE pickup_proof_url=? OR delivery_proof_url=?)",Long.class,file,file,file);
        if(references>0) { jdbc.update("DELETE FROM qc_proof_purge_queue WHERE file_name=?",file);return; }
        Path path=safeProofPath(Paths.get(RuoYiConfig.getProfile()),file);
        try { Files.deleteIfExists(path); }
        catch(IOException ex) { throw new IllegalStateException("Cannot delete delivery evidence",ex); }
        jdbc.update("DELETE FROM qc_upload WHERE file_name=?",file);
        jdbc.update("DELETE FROM qc_proof_purge_queue WHERE file_name=?",file);
    }

    static Path safeProofPath(Path profile,String file) {
        if(file==null || !file.matches("/profile/(qicai-proof|upload)/[A-Za-z0-9_./-]+") || file.contains(".."))
            throw new IllegalArgumentException("Invalid proof path");
        Path root=profile.toAbsolutePath().normalize();
        Path target=root.resolve(file.substring("/profile/".length())).normalize();
        if(!target.startsWith(root) || target.equals(root))throw new IllegalArgumentException("Proof outside profile");
        // Reject links anywhere in the resolved chain, including the profile directory.
        for(Path cursor=target;cursor!=null;cursor=cursor.getParent())
            if(Files.isSymbolicLink(cursor))throw new IllegalArgumentException("Symbolic proof path");
        if(Files.isDirectory(target,LinkOption.NOFOLLOW_LINKS))throw new IllegalArgumentException("Proof is not a file");
        try {
            if(Files.exists(target) && !target.toRealPath().startsWith(root.toRealPath()))
                throw new IllegalArgumentException("Resolved proof outside profile");
        } catch(IOException ex) { throw new IllegalArgumentException("Cannot resolve proof path",ex); }
        return target;
    }
}
