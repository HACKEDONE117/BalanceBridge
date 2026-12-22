package com.reconciliation.integration.tally;

public class TallyVoucherDraft {
    private String transactionId;
    private String date; // YYYY-MM-DD
    private String voucherType; // Payment, Receipt, Contra
    private String bankLedgerName;
    private String counterpartLedgerName;
    private Double amount; // Always positive
    private String bankTransactionType; // DEBIT (withdrawal -> Payment) or CREDIT (deposit -> Receipt)
    private String narration;
    private String referenceNumber;
    private String chequeNumber;
    private String paymentMode; // NEFT, RTGS, IMPS, UPI, Cheque, Others
    private String remoteId;
    private String matchedRule;
    private String currentSyncStatus;

    public TallyVoucherDraft() {}

    public String getTransactionId() { return transactionId; }
    public void setTransactionId(String transactionId) { this.transactionId = transactionId; }

    public String getDate() { return date; }
    public void setDate(String date) { this.date = date; }

    public String getVoucherType() { return voucherType; }
    public void setVoucherType(String voucherType) { this.voucherType = voucherType; }

    public String getBankLedgerName() { return bankLedgerName; }
    public void setBankLedgerName(String bankLedgerName) { this.bankLedgerName = bankLedgerName; }

    public String getCounterpartLedgerName() { return counterpartLedgerName; }
    public void setCounterpartLedgerName(String counterpartLedgerName) { this.counterpartLedgerName = counterpartLedgerName; }

    public Double getAmount() { return amount; }
    public void setAmount(Double amount) { this.amount = amount; }

    public String getBankTransactionType() { return bankTransactionType; }
    public void setBankTransactionType(String bankTransactionType) { this.bankTransactionType = bankTransactionType; }

    public String getNarration() { return narration; }
    public void setNarration(String narration) { this.narration = narration; }

    public String getReferenceNumber() { return referenceNumber; }
    public void setReferenceNumber(String referenceNumber) { this.referenceNumber = referenceNumber; }

    public String getChequeNumber() { return chequeNumber; }
    public void setChequeNumber(String chequeNumber) { this.chequeNumber = chequeNumber; }

    public String getPaymentMode() { return paymentMode; }
    public void setPaymentMode(String paymentMode) { this.paymentMode = paymentMode; }

    public String getRemoteId() { return remoteId; }
    public void setRemoteId(String remoteId) { this.remoteId = remoteId; }

    public String getMatchedRule() { return matchedRule; }
    public void setMatchedRule(String matchedRule) { this.matchedRule = matchedRule; }

    public String getCurrentSyncStatus() { return currentSyncStatus; }
    public void setCurrentSyncStatus(String currentSyncStatus) { this.currentSyncStatus = currentSyncStatus; }
}
