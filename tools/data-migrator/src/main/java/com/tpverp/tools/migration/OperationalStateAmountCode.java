package com.tpverp.tools.migration;

/** Aggregate monetary or points totals; never contains row-level values. */
public enum OperationalStateAmountCode {
    CUSTOMER_DAILY_BALANCE_TOTAL,
    SUPPLIER_DAILY_BALANCE_TOTAL,
    CUSTOMER_RECEIPT_TOTAL,
    SUPPLIER_PAYMENT_TOTAL,
    OPEN_RECEIVABLE_OUTSTANDING_TOTAL,
    OPEN_PAYABLE_OUTSTANDING_TOTAL,
    VOUCHER_UNUSED_ACTIVE_TOTAL,
    VOUCHER_UNUSED_EXPIRED_TOTAL,
    VOUCHER_USED_TOTAL,
    LOYALTY_BALANCE_TOTAL
}
