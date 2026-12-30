package com.reconciliation.model;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import com.reconciliation.integration.tally.TallyLedgerInfo;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Document(collection = "integration_configs")
@CompoundIndex(name = "user_software_unique_idx", def = "{'userId': 1, 'softwareType': 1}", unique = true)
public class IntegrationConfig {

    @Id
    private String id;
    @Indexed
    private String userId;
    private String softwareType = "TALLY"; // TALLY (extensible for future connectors)

    private String tallyHost = "http://localhost";
    private Integer tallyPort = 9000;
    private String companyName = "";
    private String bankLedgerName = "";

    private String defaultExpenseLedger = "Bank Charges";
    private String defaultIncomeLedger = "Bank Interest Received";
    private String defaultSuspenseLedger = "Suspense A/c";

    private boolean enabled = true;
    @Indexed(unique = true, sparse = true)
    private String agentToken;
    private LocalDateTime agentLastSeenAt;
    private List<String> cachedCompanies = new ArrayList<>();
    private List<TallyLedgerInfo> cachedLedgers = new ArrayList<>();
    private String cachedLedgersCompany = "";
    private List<CompanyLedgers> companyLedgersList = new ArrayList<>();
    private LocalDateTime updatedAt = LocalDateTime.now();

    public static class CompanyLedgers {
        private String companyName;
        private List<TallyLedgerInfo> ledgers = new ArrayList<>();

        public CompanyLedgers() {}

        public CompanyLedgers(String companyName, List<TallyLedgerInfo> ledgers) {
            this.companyName = companyName;
            this.ledgers = ledgers != null ? ledgers : new ArrayList<>();
        }

        public String getCompanyName() { return companyName; }
        public void setCompanyName(String companyName) { this.companyName = companyName; }

        public List<TallyLedgerInfo> getLedgers() { return ledgers; }
        public void setLedgers(List<TallyLedgerInfo> ledgers) { this.ledgers = ledgers; }
    }

    public IntegrationConfig() {}

    public String getTallyBaseUrl() {
        String host = (tallyHost == null || tallyHost.trim().isEmpty()) ? "http://localhost" : tallyHost.trim();
        while (host.endsWith("/")) {
            host = host.substring(0, host.length() - 1);
        }
        if (!host.startsWith("http://") && !host.startsWith("https://")) {
            host = "http://" + host;
        }
        int port = (tallyPort == null || tallyPort <= 0) ? 9000 : tallyPort;
        // Avoid duplicating port if user already typed host:port
        String withoutScheme = host.substring(host.indexOf("://") + 3);
        if (withoutScheme.contains(":")) {
            return host;
        }
        return host + ":" + port;
    }

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }

    public String getUserId() { return userId; }
    public void setUserId(String userId) { this.userId = userId; }

    public String getSoftwareType() { return softwareType; }
    public void setSoftwareType(String softwareType) { this.softwareType = softwareType; }

    public String getTallyHost() { return tallyHost; }
    public void setTallyHost(String tallyHost) { this.tallyHost = tallyHost; }

    public Integer getTallyPort() { return tallyPort; }
    public void setTallyPort(Integer tallyPort) { this.tallyPort = tallyPort; }

    public String getCompanyName() { return companyName; }
    public void setCompanyName(String companyName) { this.companyName = companyName; }

    public String getBankLedgerName() { return bankLedgerName; }
    public void setBankLedgerName(String bankLedgerName) { this.bankLedgerName = bankLedgerName; }

    public String getDefaultExpenseLedger() { return defaultExpenseLedger; }
    public void setDefaultExpenseLedger(String defaultExpenseLedger) { this.defaultExpenseLedger = defaultExpenseLedger; }

    public String getDefaultIncomeLedger() { return defaultIncomeLedger; }
    public void setDefaultIncomeLedger(String defaultIncomeLedger) { this.defaultIncomeLedger = defaultIncomeLedger; }

    public String getDefaultSuspenseLedger() { return defaultSuspenseLedger; }
    public void setDefaultSuspenseLedger(String defaultSuspenseLedger) { this.defaultSuspenseLedger = defaultSuspenseLedger; }

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }

    public String getAgentToken() { return agentToken; }
    public void setAgentToken(String agentToken) { this.agentToken = agentToken; }

    public LocalDateTime getAgentLastSeenAt() { return agentLastSeenAt; }
    public void setAgentLastSeenAt(LocalDateTime agentLastSeenAt) { this.agentLastSeenAt = agentLastSeenAt; }

    public List<String> getCachedCompanies() { return cachedCompanies; }
    public void setCachedCompanies(List<String> cachedCompanies) { this.cachedCompanies = cachedCompanies; }

    public List<TallyLedgerInfo> getCachedLedgers() { return cachedLedgers; }
    public void setCachedLedgers(List<TallyLedgerInfo> cachedLedgers) { this.cachedLedgers = cachedLedgers; }

    public String getCachedLedgersCompany() { return cachedLedgersCompany; }
    public void setCachedLedgersCompany(String cachedLedgersCompany) { this.cachedLedgersCompany = cachedLedgersCompany; }

    public List<CompanyLedgers> getCompanyLedgersList() { return companyLedgersList; }
    public void setCompanyLedgersList(List<CompanyLedgers> companyLedgersList) { this.companyLedgersList = companyLedgersList; }

    public List<TallyLedgerInfo> findLedgersForCompany(String name) {
        if (name == null || name.isBlank() || companyLedgersList == null) return null;
        String target = name.trim();
        for (CompanyLedgers entry : companyLedgersList) {
            if (entry.getCompanyName() != null && entry.getCompanyName().trim().equalsIgnoreCase(target)) {
                return entry.getLedgers();
            }
        }
        return null;
    }

    public void putLedgersForCompany(String name, List<TallyLedgerInfo> ledgers) {
        if (name == null || name.isBlank()) return;
        if (companyLedgersList == null) companyLedgersList = new ArrayList<>();
        String target = name.trim();
        for (CompanyLedgers entry : companyLedgersList) {
            if (entry.getCompanyName() != null && entry.getCompanyName().trim().equalsIgnoreCase(target)) {
                entry.setCompanyName(target);
                entry.setLedgers(ledgers != null ? ledgers : new ArrayList<>());
                return;
            }
        }
        companyLedgersList.add(new CompanyLedgers(target, ledgers));
    }

    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
