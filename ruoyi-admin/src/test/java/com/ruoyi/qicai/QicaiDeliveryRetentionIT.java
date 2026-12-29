package com.ruoyi.qicai;

import com.ruoyi.common.config.RuoYiConfig;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import static org.junit.jupiter.api.Assertions.*;

/** Actual MySQL, transactions, and disk deletion in the disposable QA runtime only. */
class QicaiDeliveryRetentionIT {
    @Test void expiresOnlyOldDeliveredEvidenceAndRetriesFailedFileDeletion() throws Exception {
        String url=System.getenv("QICAI_DB_URL");
        assertEquals("1",System.getenv("QICAI_ISOLATED_TEST"));
        assertNotNull(url);assertTrue(url.startsWith("jdbc:mysql://127.0.0.1:13319/qicai_acceptance?"));
        DriverManagerDataSource source=new DriverManagerDataSource(url,"root","");
        JdbcTemplate jdbc=new JdbcTemplate(source);
        Path runtime=Paths.get(System.getenv("QICAI_RUNTIME"));
        assertEquals(runtime.resolve("mysql").toAbsolutePath().normalize(),Paths.get(jdbc.queryForObject("SELECT @@datadir",String.class)).toAbsolutePath().normalize());
        Path profile=runtime.resolve("retention-test-files");Files.createDirectories(profile.resolve("qicai-proof"));
        new RuoYiConfig().setProfile(profile.toString());
        QicaiDeliveryRetention service=new QicaiDeliveryRetention(jdbc,new DataSourceTransactionManager(source));
        long customer=jdbc.queryForObject("SELECT id FROM qc_customer WHERE phone='13810101110'",Long.class);
        List<Long> tasks=new ArrayList<>();
        for(int i=0;i<3;i++) {
            String no="RT"+UUID.randomUUID().toString().replace("-","");
            jdbc.update("INSERT INTO qc_order(order_no,customer_id,audience,status,subtotal_amount,payable_amount,contact_name,contact_phone,delivery_address,idempotency_key) VALUES(?,?,'consumer',?,1,1,'test','13810101110','test',?)",no,customer,i==2?"IN_DELIVERY":"COMPLETED",no);
            long order=jdbc.queryForObject("SELECT id FROM qc_order WHERE order_no=?",Long.class,no);
            String file="/profile/qicai-proof/retention-"+i+".png";
            Files.write(profile.resolve("qicai-proof/retention-"+i+".png"),new byte[]{1,2,3});
            jdbc.update("INSERT INTO qc_delivery_task(task_no,order_id,status,delivery_proof_url,signed_name) VALUES(?,?,?,?,'test')",no,order,i==2?"IN_DELIVERY":"DELIVERED",file);
            long task=jdbc.queryForObject("SELECT id FROM qc_delivery_task WHERE task_no=?",Long.class,no);tasks.add(task);
            jdbc.update("INSERT INTO qc_delivery_attachment(delivery_id,phase,file_name) VALUES(?,'DELIVERY',?)",task,file);
            jdbc.update("INSERT INTO qc_upload(file_name,principal_type,principal_id,created_at) VALUES(?,'customer',?,DATE_SUB(NOW(),INTERVAL 40 DAY))",file,customer);
            jdbc.update("INSERT INTO qc_delivery_retention(delivery_id,delivered_at) VALUES(?,DATE_SUB(NOW(),INTERVAL ? DAY))",task,i==1?29:31);
        }
        // A directory in place of a file simulates a failed disk deletion. The queue must survive.
        Path blocked=profile.resolve("qicai-proof/retention-0.png");Files.delete(blocked);Files.createDirectory(blocked);
        service.cleanup();
        assertNotNull(jdbc.queryForObject("SELECT purged_at FROM qc_delivery_retention WHERE delivery_id=?",java.sql.Timestamp.class,tasks.get(0)));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM qc_proof_purge_queue WHERE file_name='/profile/qicai-proof/retention-0.png'",Integer.class));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM qc_delivery_attachment WHERE delivery_id=?",Integer.class,tasks.get(0)));
        for(int i=1;i<3;i++) { assertTrue(Files.exists(profile.resolve("qicai-proof/retention-"+i+".png")));assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM qc_delivery_attachment WHERE delivery_id=?",Integer.class,tasks.get(i))); }
        Files.delete(blocked);Files.write(blocked,new byte[]{1});service.cleanup();service.cleanup();
        assertFalse(Files.exists(blocked));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM qc_proof_purge_queue WHERE file_name='/profile/qicai-proof/retention-0.png'",Integer.class));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM qc_upload WHERE file_name='/profile/qicai-proof/retention-0.png'",Integer.class));
        assertEquals(3,jdbc.queryForObject("SELECT COUNT(*) FROM qc_order WHERE order_no LIKE 'RT%' AND customer_id=?",Integer.class,customer));
    }
}
