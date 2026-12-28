package app.mizan.ledger.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import app.mizan.ledger.Side;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Every branch of the open-item walk (docs/spec/ledger.md 9.7, D24). */
class OpenItemBookTest {

    static final LocalDate DAY = LocalDate.of(2026, 11, 10);
    final OpenItemBook book = new OpenItemBook();
    final OpenItemBook.ItemKey key = new OpenItemBook.ItemKey(UUID.randomUUID(), "SHIPMENT:A1");

    @Test
    void absentItemWithoutOverflowOpensOnTheMovementSide() {
        OpenItemBook.Tx tx = book.begin();
        assertThat(tx.split(key, -500, false, Side.DEBIT, "x")).isEqualTo(new OpenItemBook.Split(-500, 0));
        tx.move(key, "EGP", -500, -500, null, DAY, null);
        tx.commit();
        assertThat(book.state(key).side()).isEqualTo(Side.CREDIT);
        assertThat(book.state(key).openedOn()).isEqualTo(DAY);
    }

    @Test
    void absentItemWithOverflowOpensOnTheNormalSideAndOverflowsAgainstIt() {
        OpenItemBook.Tx tx = book.begin();
        assertThat(tx.split(key, 700, true, Side.DEBIT, "x")).isEqualTo(new OpenItemBook.Split(700, 0));
        assertThat(tx.split(key, -700, true, Side.DEBIT, "x")).isEqualTo(new OpenItemBook.Split(0, -700));
    }

    @Test
    void anOpenItemGrowsShrinksClosesAndSplitsACrossing() {
        book.load(key, Side.DEBIT, "EGP", 1_000, 1_000, null);
        OpenItemBook.Tx tx = book.begin();
        assertThat(tx.split(key, 200, true, Side.DEBIT, "x")).isEqualTo(new OpenItemBook.Split(200, 0));
        assertThat(tx.split(key, -1_000, false, Side.DEBIT, "x")).isEqualTo(new OpenItemBook.Split(-1_000, 0));
        assertThat(tx.split(key, -1_300, true, Side.DEBIT, "x")).isEqualTo(new OpenItemBook.Split(-1_000, -300));
        assertThatThrownBy(() -> tx.split(key, -1_300, false, Side.DEBIT, "open_item_would_cross_zero"))
                .isInstanceOf(PostingException.class)
                .satisfies(e -> assertThat(((PostingException) e).code()).isEqualTo("open_item_would_cross_zero"));
    }

    @Test
    void aClosedItemReopensOnItsSideAndRefusesTheOtherSide() {
        book.load(key, Side.DEBIT, "EGP", 0, 0, null);
        OpenItemBook.Tx tx = book.begin();
        assertThat(tx.split(key, 300, false, Side.DEBIT, "x")).isEqualTo(new OpenItemBook.Split(300, 0));
        assertThat(tx.split(key, -300, true, Side.DEBIT, "x")).isEqualTo(new OpenItemBook.Split(0, -300));
        assertThatThrownBy(() -> tx.split(key, -300, false, Side.DEBIT, "reversal_would_cross_zero"))
                .isInstanceOf(PostingException.class);
    }

    @Test
    void movementsCommitPerEventAndAccumulateDeltas() {
        book.load(key, Side.DEBIT, "EGP", 1_000, 1_000, null);
        OpenItemBook.Tx first = book.begin();
        first.move(key, "EGP", -400, -400, null, DAY, null);
        first.commit();
        OpenItemBook.Tx failed = book.begin();
        failed.move(key, "EGP", -600, -600, null, DAY, null);
        // not committed: the event failed
        OpenItemBook.State s = book.state(key);
        assertThat(s.balance()).isEqualTo(600);
        assertThat(s.deltaBalance()).isEqualTo(-400);
        assertThat(s.deltaOriginal()).isZero();
        assertThat(s.deltaCount()).isEqualTo(1);
        assertThat(book.touched()).hasSize(1);
    }

    @Test
    void currencyMismatchFails() {
        book.load(key, Side.DEBIT, "EGP", 1_000, 1_000, null);
        OpenItemBook.Tx tx = book.begin();
        assertThatThrownBy(() -> tx.move(key, "USD", -10, -500, null, DAY, null))
                .isInstanceOf(PostingException.class).hasMessageContaining("EGP");
    }
}
