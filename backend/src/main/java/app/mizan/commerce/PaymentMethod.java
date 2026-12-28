package app.mizan.commerce;

/** How the customer pays the order ({@code commerce.v_order.payment_method}). */
public enum PaymentMethod {

    /** Cash on delivery: the courier collects and remits. */
    COD,

    /** Paid before shipping (customer deposit until delivery). */
    PREPAID
}
