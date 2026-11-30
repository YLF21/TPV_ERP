package com.tpverp.tools.migration;

/** Source entities inspected without applying operational state to the ERP. */
public enum OperationalStateEntityCode {
    CUSTOMER_DAILY_BALANCE,
    SUPPLIER_DAILY_BALANCE,
    CUSTOMER_RECEIPT,
    SUPPLIER_PAYMENT,
    OPEN_TICKET_RECEIVABLE,
    OPEN_OTHER_RECEIVABLE,
    OPEN_OTHER_PAYABLE,
    VOUCHER,
    LOYALTY_ACCOUNT,
    LOYALTY_EARNING,
    LOYALTY_REDEMPTION,
    DAILY_SALES_SUMMARY,
    STOCK_ENTRY,
    STOCK_ENTRY_LINE,
    STOCK_ADJUSTMENT,
    STOCK_ADJUSTMENT_LINE
}
