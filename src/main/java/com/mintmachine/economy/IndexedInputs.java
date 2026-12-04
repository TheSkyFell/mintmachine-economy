package com.mintmachine.economy;

/** On the Shipping Bin's trade list once {@code TradeManagerMixin} is in place. */
public interface IndexedInputs {
    /** Call after changing the list of accepted items, so the next check reads it again. */
    void mintmachine_economy$forgetInputs();
}
