package app.mizan.ledger.internal;

import app.mizan.ledger.LedgerSeedHooks;
import app.mizan.platform.ids.Ids;
import app.mizan.platform.tenancy.TenantContext;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** {@link LedgerSeedHooks}: the posting worker and the numbering job, called synchronously. */
@Component
class LedgerSeedHooksImpl implements LedgerSeedHooks {

    private final PostEventsHandler worker;
    private final NumberJournalsHandler numbering;
    private final JdbcClient jdbc;

    LedgerSeedHooksImpl(PostEventsHandler worker, NumberJournalsHandler numbering, JdbcClient jdbc) {
        this.worker = worker;
        this.numbering = numbering;
        this.jdbc = jdbc;
    }

    @Override
    @Transactional
    public int postPendingNow() {
        UUID tenant = TenantContext.require();
        int total = 0;
        int claimed;
        do {
            claimed = worker.drain(PostEventsHandler.BATCH);
            total += claimed;
        } while (claimed >= PostEventsHandler.BATCH);
        List<UUID> entities = jdbc.sql("""
                        select distinct entity_id from ledger.journal where tenant_id = :tenant and number is null
                        """)
                .param("tenant", tenant).query(UUID.class).list();
        entities.forEach(numbering::number);
        return total;
    }

    @Override
    @Transactional
    public int numberJournalsNow(UUID entityId) {
        return numbering.number(entityId);
    }

    @Override
    @Transactional
    public void addAccountLike(UUID entityId, String code, String nameEn, String nameAr, String likeCode) {
        jdbc.sql("""
                        insert into ledger.account (id, tenant_id, entity_id, code, name_en, name_ar, type, normal_side,
                                                    is_control, parent_id, is_postable, currency, exportable, is_active,
                                                    version, created_at, report_line, revalue)
                        select :id, a.tenant_id, a.entity_id, :code, :en, :ar, a.type, a.normal_side, false, a.parent_id,
                               true, null, true, true, 0, a.created_at, a.report_line, a.revalue
                        from ledger.account a
                        where a.entity_id = :e and a.code = :like
                          and not exists (select 1 from ledger.account b where b.entity_id = :e and b.code = :code)
                        """).param("id", Ids.newId()).param("code", code).param("en", nameEn).param("ar", nameAr)
                .param("e", entityId).param("like", likeCode).update();
    }
}
