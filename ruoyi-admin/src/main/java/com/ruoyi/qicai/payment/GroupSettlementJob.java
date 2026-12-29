package com.ruoyi.qicai.payment;

import com.ruoyi.qicai.QicaiNoticeService;
import com.ruoyi.qicai.QicaiPickupCode;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Durable work is derived from membership state. Safe to resume after a restart. */
@Component
public class GroupSettlementJob {
    private static final Logger LOG=LoggerFactory.getLogger(GroupSettlementJob.class);
    private final JdbcTemplate db;
    private final WechatPaymentService payments;
    private final WechatRefundService refunds;
    private final QicaiPickupCode codes;
    private final QicaiNoticeService notices;
    private final TransactionTemplate tx;
    @Value("${qicai.wechat-pay.maintenance-enabled:true}") private boolean enabled;

    public GroupSettlementJob(JdbcTemplate db,WechatPaymentService payments,WechatRefundService refunds,
            QicaiPickupCode codes,QicaiNoticeService notices,PlatformTransactionManager manager) {
        this.db=db; this.payments=payments; this.refunds=refunds; this.codes=codes; this.notices=notices;
        tx=new TransactionTemplate(manager);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Scheduled(initialDelay=5000,fixedDelay=5000)
    public void run() {
        if(enabled && payments.isEnabled()) settle();
    }

    public void settle() {
        // Query WeChat before closing uncertain attempts. An unknown payment blocks
        // only the affected round, never all other warehouses.
        List<Long> unpaid=db.queryForList("SELECT m.order_id FROM qc_group_order m JOIN qc_group_campaign g ON g.id=m.campaign_id"
            +" LEFT JOIN qc_payment_maintenance p ON p.order_id=m.order_id"
            +" WHERE m.state='RESERVED' AND g.cutoff<=UNIX_TIMESTAMP() AND (p.next_attempt_at IS NULL OR p.next_attempt_at<=NOW()) ORDER BY m.order_id LIMIT 50",Long.class);
        for(long id:unpaid) {
            try {payments.expireUnpaid(id);}
            catch(RuntimeException e){LOG.error("Group payment verification deferred order={}",id);}
        }
        List<Map<String,Object>> rounds=db.queryForList("SELECT r.campaign_id,r.warehouse_id FROM qc_group_round r JOIN qc_group_campaign g ON g.id=r.campaign_id"
            +" WHERE r.state='OPEN' AND g.cutoff<=UNIX_TIMESTAMP() AND NOT EXISTS (SELECT 1 FROM qc_group_order m WHERE m.campaign_id=r.campaign_id AND m.warehouse_id=r.warehouse_id AND m.state='RESERVED')"
            +" ORDER BY g.cutoff LIMIT 500");
        for(Map<String,Object> round:rounds) {
            Object campaign=round.get("campaign_id"),warehouse=round.get("warehouse_id");
            try { tx.executeWithoutResult(s->{
                // Wait out checkouts still holding the round's shared lock, then
                // recheck committed reservations while the round cannot change.
                if(db.queryForList("SELECT state FROM qc_group_round WHERE campaign_id=? AND warehouse_id=? AND state='OPEN' FOR UPDATE",campaign,warehouse).isEmpty())return;
                if(db.queryForList("SELECT order_id FROM qc_group_order WHERE campaign_id=? AND warehouse_id=? AND state='RESERVED' LIMIT 1",campaign,warehouse).isEmpty())
                    db.update("UPDATE qc_group_round SET state='LOST' WHERE campaign_id=? AND warehouse_id=?",campaign,warehouse);
            }); } catch(RuntimeException e){LOG.error("Group close deferred campaign={} warehouse={}",campaign,warehouse);}
        }
        List<Long> due=db.queryForList("SELECT m.order_id FROM qc_group_order m JOIN qc_group_round r ON r.campaign_id=m.campaign_id AND r.warehouse_id=m.warehouse_id"
            +" WHERE m.state='LATE' OR (m.state='WAITING' AND r.state IN ('WON','LOST')) ORDER BY m.order_id LIMIT 300",Long.class);
        for(long id:due) {
            try {tx.executeWithoutResult(s->finish(id));}
            catch(RuntimeException e){LOG.error("Group fulfillment deferred order={} type={}",id,e.getClass().getSimpleName());}
        }
    }

    private void finish(long id) {
        if(db.queryForList("SELECT id FROM qc_order WHERE id=? AND status='PENDING_GROUP' AND payment_status='PAID' FOR UPDATE",id).isEmpty())return;
        Map<String,Object> row=db.queryForMap("SELECT m.state AS memberState,r.state FROM qc_group_order m JOIN qc_group_round r"
            +" ON r.campaign_id=m.campaign_id AND r.warehouse_id=m.warehouse_id WHERE m.order_id=?",id);
        boolean late="LATE".equals(row.get("memberState"));
        if(!late && !"WAITING".equals(row.get("memberState")))return;
        if(!late && "WON".equals(row.get("state"))) {
            db.update("UPDATE qc_group_order SET state='READY' WHERE order_id=?",id);
            db.update("UPDATE qc_order SET status='PENDING_SHIPMENT',version=version+1 WHERE id=?",id);
            codes.issue(id);
            notices.orderEvent(id,"GROUP_WON");
        } else if(late || "LOST".equals(row.get("state"))) {
            db.update("UPDATE qc_group_order SET state='FAILED' WHERE order_id=?",id);
            refunds.queueFailedGroup(id,late);
            notices.orderEvent(id,late?"GROUP_LATE":"GROUP_LOST");
        }
    }
}
