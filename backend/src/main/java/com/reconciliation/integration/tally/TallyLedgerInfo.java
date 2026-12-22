package com.reconciliation.integration.tally;

public class TallyLedgerInfo {
    private String name;
    private String parentGroup;
    private boolean bankAccount;

    public TallyLedgerInfo() {}

    public TallyLedgerInfo(String name, String parentGroup, boolean bankAccount) {
        this.name = name;
        this.parentGroup = parentGroup;
        this.bankAccount = bankAccount;
    }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }

    public String getParentGroup() { return parentGroup; }
    public void setParentGroup(String parentGroup) { this.parentGroup = parentGroup; }

    public boolean isBankAccount() { return bankAccount; }
    public void setBankAccount(boolean bankAccount) { this.bankAccount = bankAccount; }
}
