package com.reconciliation.integration.tally;

import com.reconciliation.model.*;
import com.reconciliation.parser.CsvParser;
import com.reconciliation.parser.ExcelParser;
import com.reconciliation.parser.PdfParser;
import com.reconciliation.repository.*;
import com.reconciliation.service.AuditService;
import org.apache.commons.text.similarity.JaroWinklerSimilarity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.InputStream;

import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.*;

@Service
public class TallyPrimeService {

    private static final Logger logger = LoggerFactory.getLogger(TallyPrimeService.class);

    private final IntegrationConfigRepository configRepository;
    private final LedgerMappingRuleRepository ruleRepository;
    private final SyncJobRepository syncJobRepository;
    private final ReconciliationRepository reconciliationRepository;
    private final TransactionRepository transactionRepository;
    private final AuditService auditService;
    private final TallyXmlBuilder xmlBuilder;
    private final TallyResponseParser responseParser;
    private final ExcelParser excelParser;
    private final CsvParser csvParser;
    private final PdfParser pdfParser;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    private final JaroWinklerSimilarity jaroWinkler = new JaroWinklerSimilarity();

    public TallyPrimeService(IntegrationConfigRepository configRepository,
                             LedgerMappingRuleRepository ruleRepository,
                             SyncJobRepository syncJobRepository,
                             ReconciliationRepository reconciliationRepository,
                             TransactionRepository transactionRepository,
                             AuditService auditService,
                             TallyXmlBuilder xmlBuilder,
                             TallyResponseParser responseParser,
                             ExcelParser excelParser,
                             CsvParser csvParser,
                             PdfParser pdfParser) {
        this.configRepository = configRepository;
        this.ruleRepository = ruleRepository;
        this.syncJobRepository = syncJobRepository;
        this.reconciliationRepository = reconciliationRepository;
        this.transactionRepository = transactionRepository;
        this.auditService = auditService;
        this.xmlBuilder = xmlBuilder;
        this.responseParser = responseParser;
        this.excelParser = excelParser;
        this.csvParser = csvParser;
        this.pdfParser = pdfParser;
    }

    public IntegrationConfig getOrCreateConfig(String userId) {
        if (userId == null || userId.isBlank()) {
            throw new SecurityException("Authenticated userId is required.");
        }
        String cleanUserId = userId.trim();
        Optional<IntegrationConfig> existingOpt = configRepository.findByUserIdAndSoftwareType(cleanUserId, "TALLY");
        if (existingOpt.isPresent()) {
            IntegrationConfig cfg = existingOpt.get();
            // Guarantee every account has its own non-empty, unique pairing token
            if (cfg.getAgentToken() == null || cfg.getAgentToken().isBlank()) {
                cfg.setAgentToken(generateUniqueAgentToken());
                cfg.setUpdatedAt(LocalDateTime.now());
                return configRepository.save(cfg);
            }
            return cfg;
        }
        IntegrationConfig cfg = new IntegrationConfig();
        cfg.setUserId(cleanUserId);
        cfg.setSoftwareType("TALLY");
        cfg.setAgentToken(generateUniqueAgentToken());
        return configRepository.save(cfg);
    }

    public IntegrationConfig regenerateAgentToken(String userId) {
        IntegrationConfig cfg = getOrCreateConfig(userId);
        cfg.setAgentToken(generateUniqueAgentToken());
        cfg.setUpdatedAt(LocalDateTime.now());
        return configRepository.save(cfg);
    }

    private String generateUniqueAgentToken() {
        String candidate;
        do {
            candidate = "bb_agent_" + UUID.randomUUID().toString().replace("-", "");
        } while (configRepository.findByAgentToken(candidate).isPresent());
        return candidate;
    }

    public boolean isAgentOnline(IntegrationConfig cfg) {
        return cfg.getAgentLastSeenAt() != null
                && cfg.getAgentLastSeenAt().isAfter(LocalDateTime.now().minusSeconds(60));
    }

    public IntegrationConfig saveConfig(String userId, IntegrationConfig incoming) {
        IntegrationConfig cfg = getOrCreateConfig(userId);
        if (incoming.getTallyHost() != null && !incoming.getTallyHost().isBlank()) {
            cfg.setTallyHost(incoming.getTallyHost().trim());
        }
        if (incoming.getTallyPort() != null && incoming.getTallyPort() > 0 && incoming.getTallyPort() <= 65535) {
            cfg.setTallyPort(incoming.getTallyPort());
        }
        if (incoming.getCompanyName() != null) {
            String newCompany = incoming.getCompanyName().trim();
            String oldCompany = cfg.getCompanyName() != null ? cfg.getCompanyName().trim() : "";
            if (!newCompany.equalsIgnoreCase(oldCompany)) {
                // Switch active cachedLedgers snapshot to the newly selected company if available
                List<TallyLedgerInfo> existingForNew = cfg.findLedgersForCompany(newCompany);
                if (existingForNew != null) {
                    cfg.setCachedLedgers(existingForNew);
                    cfg.setCachedLedgersCompany(newCompany);
                } else {
                    cfg.setCachedLedgers(new ArrayList<>());
                    cfg.setCachedLedgersCompany("");
                }
            }
            cfg.setCompanyName(newCompany);
        }
        if (incoming.getBankLedgerName() != null) cfg.setBankLedgerName(incoming.getBankLedgerName().trim());
        if (incoming.getDefaultExpenseLedger() != null && !incoming.getDefaultExpenseLedger().isBlank()) {
            cfg.setDefaultExpenseLedger(incoming.getDefaultExpenseLedger().trim());
        }
        if (incoming.getDefaultIncomeLedger() != null && !incoming.getDefaultIncomeLedger().isBlank()) {
            cfg.setDefaultIncomeLedger(incoming.getDefaultIncomeLedger().trim());
        }
        if (incoming.getDefaultSuspenseLedger() != null && !incoming.getDefaultSuspenseLedger().isBlank()) {
            cfg.setDefaultSuspenseLedger(incoming.getDefaultSuspenseLedger().trim());
        }
        cfg.setEnabled(incoming.isEnabled());
        cfg.setUpdatedAt(LocalDateTime.now());
        return configRepository.save(cfg);
    }

    public Map<String, Object> testConnection(String userId, String userEmail, String overrideHost, Integer overridePort) {
        IntegrationConfig cfg = getOrCreateConfig(userId);
        if (overrideHost != null && !overrideHost.isBlank()) cfg.setTallyHost(overrideHost.trim());
        if (overridePort != null && overridePort > 0) cfg.setTallyPort(overridePort);

        String url = cfg.getTallyBaseUrl();
        SyncJob job = new SyncJob();
        job.setUserId(userId);
        job.setSoftwareType("TALLY");
        job.setJobType("TEST_CONNECTION");

        try {
            String responseXml = postXml(url, xmlBuilder.buildListCompaniesRequest());
            List<String> companies = responseParser.parseCompanies(responseXml);

            job.setStatus("SUCCESS");
            job.setTotalCount(companies.size());
            job.setMessage("Connected to TallyPrime at " + url + ". Open companies: " + companies.size());
            syncJobRepository.save(job);

            return Map.of(
                    "connected", true,
                    "url", url,
                    "companies", companies,
                    "message", companies.isEmpty()
                            ? "Connected to TallyPrime, but no company is currently open."
                            : "Connected! Found " + companies.size() + " open company(ies)."
            );
        } catch (Exception e) {
            if (isAgentOnline(cfg)) {
                List<String> cached = cfg.getCachedCompanies() != null ? cfg.getCachedCompanies() : List.of();
                job.setStatus("SUCCESS");
                job.setTotalCount(cached.size());
                job.setMessage("Connected via Desktop Sync Agent. Cached open companies: " + cached.size());
                syncJobRepository.save(job);
                return Map.of(
                        "connected", true,
                        "url", "Desktop Sync Agent",
                        "companies", cached,
                        "message", cached.isEmpty()
                                ? "Desktop Sync Agent is Online! Open a company in TallyPrime to sync masters."
                                : "Connected via Desktop Sync Agent! Found " + cached.size() + " open company(ies)."
                );
            }
            String friendly = toFriendlyConnectionError(url, e);
            job.setStatus("FAILED");
            job.setErrorCount(1);
            job.setMessage(friendly);
            job.getErrors().add(e.getMessage());
            syncJobRepository.save(job);

            return Map.of(
                    "connected", false,
                    "url", url,
                    "companies", List.of(),
                    "message", friendly
            );
        }
    }

    public List<TallyLedgerInfo> fetchLedgers(String userId, String overrideHost, Integer overridePort, String companyName) throws Exception {
        IntegrationConfig cfg = getOrCreateConfig(userId);
        if (overrideHost != null && !overrideHost.isBlank()) cfg.setTallyHost(overrideHost.trim());
        if (overridePort != null && overridePort > 0) cfg.setTallyPort(overridePort);
        String targetCompany = (companyName != null && !companyName.isBlank()) ? companyName.trim() : cfg.getCompanyName();

        String url = cfg.getTallyBaseUrl();
        try {
            String responseXml = postXml(url, xmlBuilder.buildListLedgersRequest(targetCompany));
            List<TallyLedgerInfo> live = responseParser.parseLedgers(responseXml);
            if (!live.isEmpty()) {
                if (targetCompany != null && !targetCompany.isBlank()) {
                    cfg.putLedgersForCompany(targetCompany, live);
                }
                cfg.setCachedLedgers(live);
                cfg.setCachedLedgersCompany(targetCompany != null ? targetCompany : "");
                configRepository.save(cfg);
            }
            return live;
        } catch (Exception e) {
            String reqComp = targetCompany != null ? targetCompany.trim() : "";
            if (!reqComp.isEmpty()) {
                List<TallyLedgerInfo> byCompany = cfg.findLedgersForCompany(reqComp);
                if (byCompany != null && !byCompany.isEmpty()) {
                    return byCompany;
                }
            }
            if (cfg.getCachedLedgers() != null && !cfg.getCachedLedgers().isEmpty()) {
                String cachedComp = cfg.getCachedLedgersCompany() != null ? cfg.getCachedLedgersCompany().trim() : "";
                if (reqComp.isEmpty() || cachedComp.equalsIgnoreCase(reqComp)) {
                    return cfg.getCachedLedgers();
                }
                throw new IllegalStateException("No synced ledgers found yet for '" + reqComp
                        + "'. Make sure '" + reqComp + "' is open in TallyPrime and Desktop Sync Agent is running.", e);
            }
            throw new IllegalStateException(toFriendlyConnectionError(url, e), e);
        }
    }

    public Map<String, Object> pullBankVouchers(String userId,
                                                String userEmail,
                                                String reconciliationId,
                                                String overrideCompany,
                                                String overrideBankLedger) throws Exception {
        Reconciliation recon = requireOwnedReconciliation(userId, reconciliationId);
        IntegrationConfig cfg = getOrCreateConfig(userId);

        String company = firstNonBlank(overrideCompany, cfg.getCompanyName(), recon.getCompanyName());
        String bankLedger = firstNonBlank(overrideBankLedger, cfg.getBankLedgerName(), recon.getBankLedgerName());

        if (bankLedger.isBlank()) {
            throw new IllegalArgumentException("Please select or configure a Tally Bank Ledger Name first.");
        }
        if (recon.getPeriodStart() == null || recon.getPeriodEnd() == null) {
            throw new IllegalArgumentException("Reconciliation period start and end dates are required.");
        }

        String url = cfg.getTallyBaseUrl();
        SyncJob job = new SyncJob();
        job.setUserId(userId);
        job.setReconciliationId(reconciliationId);
        job.setSoftwareType("TALLY");
        job.setJobType("PULL_BOOKS");

        try {
            String reqXml = xmlBuilder.buildPullBankVouchersRequest(company, recon.getPeriodStart(), recon.getPeriodEnd());
            String respXml = postXml(url, reqXml);
            List<Transaction> pulled = responseParser.parseBankVouchers(
                    respXml, reconciliationId, bankLedger, recon.getPeriodStart(), recon.getPeriodEnd()
            );

            // Replace previous ACCOUNTING transactions for a clean re-pull
            List<Transaction> existingAcc = transactionRepository.findByReconciliationIdAndSource(reconciliationId, "ACCOUNTING");
            if (!existingAcc.isEmpty()) {
                transactionRepository.deleteAll(existingAcc);
            }
            if (!pulled.isEmpty()) {
                transactionRepository.saveAll(pulled);
            }

            job.setStatus("SUCCESS");
            job.setTotalCount(pulled.size());
            job.setCreatedCount(pulled.size());
            job.setMessage("Pulled " + pulled.size() + " voucher(s) for ledger '" + bankLedger + "' from TallyPrime.");
            syncJobRepository.save(job);

            recon.setSourceSystem("TALLY");
            recon.setBankLedgerName(bankLedger);
            recon.setLastSyncJobId(job.getId());
            recon.setUpdatedAt(LocalDateTime.now());
            reconciliationRepository.save(recon);

            auditService.logAction(userId, userEmail, "TALLY_SYNC_PULL",
                    "Pulled " + pulled.size() + " vouchers from TallyPrime (" + company + " / " + bankLedger + ") for session: " + recon.getName());

            return Map.of(
                    "jobId", job.getId(),
                    "pulledCount", pulled.size(),
                    "companyName", company,
                    "bankLedgerName", bankLedger,
                    "message", job.getMessage()
            );
        } catch (Exception e) {
            if (isAgentOnline(cfg)) {
                List<String> cached = cfg.getCachedCompanies() != null ? cfg.getCachedCompanies() : List.of();
                job.setStatus("SUCCESS");
                job.setTotalCount(cached.size());
                job.setMessage("Connected via Desktop Sync Agent. Cached open companies: " + cached.size());
                syncJobRepository.save(job);
                return Map.of(
                        "connected", true,
                        "url", "Desktop Sync Agent",
                        "companies", cached,
                        "message", cached.isEmpty()
                                ? "Desktop Sync Agent is Online! Open a company in TallyPrime to sync masters."
                                : "Connected via Desktop Sync Agent! Found " + cached.size() + " open company(ies)."
                );
            }
            String friendly = toFriendlyConnectionError(url, e);
            job.setStatus("FAILED");
            job.setErrorCount(1);
            job.setMessage(friendly);
            job.getErrors().add(e.getMessage());
            syncJobRepository.save(job);
            throw new IllegalStateException(friendly, e);
        }
    }

    public Map<String, Object> buildVoucherPreview(String userId,
                                                   String reconciliationId,
                                                   String overrideBankLedger,
                                                   List<String> transactionIds) {
        Reconciliation recon = requireOwnedReconciliation(userId, reconciliationId);
        IntegrationConfig cfg = getOrCreateConfig(userId);
        List<LedgerMappingRule> rules = ruleRepository.findByUserIdOrderByCreatedAtDesc(userId);

        String bankLedger = firstNonBlank(overrideBankLedger, recon.getBankLedgerName(), cfg.getBankLedgerName());
        List<Transaction> allTxns = transactionRepository.findByReconciliationIdAndSource(reconciliationId, "BANK");

        Set<String> idFilter = (transactionIds != null && !transactionIds.isEmpty())
                ? new HashSet<>(transactionIds) : null;

        List<TallyVoucherDraft> drafts = new ArrayList<>();
        for (Transaction tx : allTxns) {
            if (idFilter != null) {
                if (!idFilter.contains(tx.getId())) continue;
            } else {
                // Default: all unmatched bank transactions (missing in accounting)
                if (!"UNMATCHED".equalsIgnoreCase(tx.getStatus())) continue;
            }

            TallyVoucherDraft d = new TallyVoucherDraft();
            d.setTransactionId(tx.getId());
            d.setDate(tx.getTransactionDate() != null ? tx.getTransactionDate().toString() : "");
            d.setBankLedgerName(bankLedger);
            d.setAmount(tx.getAmount() != null ? tx.getAmount() : 0.0);
            d.setBankTransactionType(tx.getTransactionType() != null ? tx.getTransactionType() : "DEBIT");
            d.setNarration(tx.getDescription() != null ? tx.getDescription() : "");
            d.setReferenceNumber(tx.getReferenceNumber());
            d.setChequeNumber(tx.getChequeNumber());
            d.setCurrentSyncStatus(tx.getSyncStatus());

            // Determine counterpart ledger & voucher type via user rules -> smart defaults
            MappingMatch match = resolveLedgerAndVoucherType(tx, rules, cfg);
            d.setCounterpartLedgerName(match.ledgerName);
            d.setVoucherType(match.voucherType);
            d.setMatchedRule(match.ruleLabel);
            d.setPaymentMode(tx.getChequeNumber() != null && !tx.getChequeNumber().isBlank() ? "Cheque" : inferPaymentMode(tx.getDescription()));

            String amtStr = String.format(Locale.US, "%.2f", Math.abs(d.getAmount()));
            d.setRemoteId(xmlBuilder.generateRemoteId(tx.getId(), d.getDate(), amtStr, tx.getReferenceNumber(), d.getNarration()));

            drafts.add(d);
        }

        return Map.of(
                "companyName", firstNonBlank(cfg.getCompanyName(), recon.getCompanyName()),
                "bankLedgerName", bankLedger,
                "tallyUrl", cfg.getTallyBaseUrl(),
                "drafts", drafts
        );
    }

    public byte[] exportTallyXml(String userId,
                                 String userEmail,
                                 String reconciliationId,
                                 String overrideCompany,
                                 String overrideBankLedger,
                                 List<TallyVoucherDraft> drafts) {
        Reconciliation recon = requireOwnedReconciliation(userId, reconciliationId);
        IntegrationConfig cfg = getOrCreateConfig(userId);

        String company = firstNonBlank(overrideCompany, cfg.getCompanyName(), recon.getCompanyName());
        String bankLedger = firstNonBlank(overrideBankLedger, recon.getBankLedgerName(), cfg.getBankLedgerName());

        if (drafts == null || drafts.isEmpty()) {
            throw new IllegalArgumentException("No vouchers selected to export.");
        }
        if (bankLedger.isBlank()) {
            throw new IllegalArgumentException("Bank Ledger Name is required for Tally XML export.");
        }

        for (TallyVoucherDraft d : drafts) {
            if (d.getBankLedgerName() == null || d.getBankLedgerName().isBlank()) {
                d.setBankLedgerName(bankLedger);
            }
            if (d.getCounterpartLedgerName() == null || d.getCounterpartLedgerName().isBlank()) {
                d.setCounterpartLedgerName(cfg.getDefaultSuspenseLedger());
            }
        }

        String xml = xmlBuilder.buildVoucherImportEnvelope(company, drafts);

        // Update syncStatus = EXPORTED on transactions not already SYNCED
        for (TallyVoucherDraft d : drafts) {
            if (d.getTransactionId() == null) continue;
            transactionRepository.findById(d.getTransactionId()).ifPresent(tx -> {
                if (reconciliationId.equals(tx.getReconciliationId()) && !"SYNCED".equalsIgnoreCase(tx.getSyncStatus())) {
                    tx.setSyncStatus("EXPORTED");
                    tx.setSyncedLedgerName(d.getCounterpartLedgerName());
                    tx.setSyncedVoucherType(d.getVoucherType());
                    tx.setExternalRefId(d.getRemoteId());
                    transactionRepository.save(tx);
                }
            });
        }

        SyncJob job = new SyncJob();
        job.setUserId(userId);
        job.setReconciliationId(reconciliationId);
        job.setSoftwareType("TALLY");
        job.setJobType("EXPORT_XML");
        job.setStatus("SUCCESS");
        job.setTotalCount(drafts.size());
        job.setCreatedCount(drafts.size());
        job.setMessage("Generated TallyPrime XML with " + drafts.size() + " voucher(s).");
        syncJobRepository.save(job);

        auditService.logAction(userId, userEmail, "TALLY_XML_EXPORT",
                "Exported " + drafts.size() + " Tally vouchers XML for session: " + recon.getName());

        return xml.getBytes(StandardCharsets.UTF_8);
    }

    public Map<String, Object> pushVouchersToTally(String userId,
                                                   String userEmail,
                                                   String reconciliationId,
                                                   String overrideCompany,
                                                   String overrideBankLedger,
                                                   List<TallyVoucherDraft> drafts,
                                                   boolean force) {
        Reconciliation recon = requireOwnedReconciliation(userId, reconciliationId);
        IntegrationConfig cfg = getOrCreateConfig(userId);

        String company = firstNonBlank(overrideCompany, cfg.getCompanyName(), recon.getCompanyName());
        String bankLedger = firstNonBlank(overrideBankLedger, recon.getBankLedgerName(), cfg.getBankLedgerName());

        if (drafts == null || drafts.isEmpty()) {
            throw new IllegalArgumentException("No vouchers selected to push.");
        }
        if (bankLedger.isBlank()) {
            throw new IllegalArgumentException("Bank Ledger Name is required to push vouchers to TallyPrime.");
        }

        String url = cfg.getTallyBaseUrl();

        // If Desktop Sync Agent is online (Cloud -> Client PC mode), queue job for the agent
        if (isAgentOnline(cfg)) {
            for (TallyVoucherDraft d : drafts) {
                if (d.getBankLedgerName() == null || d.getBankLedgerName().isBlank()) d.setBankLedgerName(bankLedger);
                if (d.getCounterpartLedgerName() == null || d.getCounterpartLedgerName().isBlank()) {
                    d.setCounterpartLedgerName(cfg.getDefaultSuspenseLedger());
                }
            }
            String envelopeXml = xmlBuilder.buildVoucherImportEnvelope(company, drafts);
            SyncJob queued = new SyncJob();
            queued.setUserId(userId);
            queued.setSoftwareType("TALLY");
            queued.setJobType("DIRECT_PUSH_VOUCHERS");
            queued.setStatus("QUEUED");
            queued.setTotalCount(drafts.size());
            queued.setPayloadXml(envelopeXml);
            queued.setMessage("Queued " + drafts.size() + " voucher(s) for Desktop Sync Agent (" + company + " / " + bankLedger + ").");
            syncJobRepository.save(queued);

            auditService.logAction(userId, userEmail, "TALLY_DIRECT_QUEUED",
                    "Queued " + drafts.size() + " vouchers for Desktop Sync Agent (" + company + " / " + bankLedger + ")");

            return Map.of(
                    "jobId", queued.getId(),
                    "status", "QUEUED",
                    "createdCount", 0,
                    "alteredCount", 0,
                    "errorCount", 0,
                    "message", queued.getMessage(),
                    "errors", List.of(),
                    "results", List.of()
            );
        }

        int createdTotal = 0;
        int alteredTotal = 0;
        int skippedTotal = 0;
        int errorTotal = 0;
        List<String> errorDetails = new ArrayList<>();
        List<Map<String, Object>> itemResults = new ArrayList<>();

        for (TallyVoucherDraft d : drafts) {
            if (d.getBankLedgerName() == null || d.getBankLedgerName().isBlank()) {
                d.setBankLedgerName(bankLedger);
            }
            if (d.getCounterpartLedgerName() == null || d.getCounterpartLedgerName().isBlank()) {
                d.setCounterpartLedgerName(cfg.getDefaultSuspenseLedger());
            }

            Optional<Transaction> txOpt = (d.getTransactionId() != null)
                    ? transactionRepository.findById(d.getTransactionId())
                    .filter(t -> reconciliationId.equals(t.getReconciliationId()))
                    : Optional.empty();

            if (!force && txOpt.isPresent() && "SYNCED".equalsIgnoreCase(txOpt.get().getSyncStatus())) {
                skippedTotal++;
                itemResults.add(Map.of(
                        "transactionId", d.getTransactionId(),
                        "status", "SKIPPED",
                        "message", "Already synced to TallyPrime"
                ));
                continue;
            }

            try {
                String singleXml = xmlBuilder.buildVoucherImportEnvelope(company, List.of(d));
                String respXml = postXml(url, singleXml);
                TallyResponseParser.ImportResult res = responseParser.parseImportResult(respXml);

                if (res.isSuccess()) {
                    createdTotal += res.getCreated();
                    alteredTotal += res.getAltered();
                    if (txOpt.isPresent()) {
                        Transaction tx = txOpt.get();
                        tx.setSyncStatus("SYNCED");
                        tx.setSyncError(null);
                        tx.setSyncedLedgerName(d.getCounterpartLedgerName());
                        tx.setSyncedVoucherType(d.getVoucherType());
                        tx.setExternalRefId(d.getRemoteId());
                        transactionRepository.save(tx);
                    }
                    itemResults.add(Map.of(
                            "transactionId", d.getTransactionId() != null ? d.getTransactionId() : "",
                            "status", "SYNCED",
                            "message", res.getAltered() > 0 ? "Altered in Tally" : "Created in Tally"
                    ));
                } else {
                    errorTotal++;
                    String errMsg = (res.getLineError() != null && !res.getLineError().isBlank())
                            ? res.getLineError()
                            : "Tally rejected voucher (check if ledger '" + d.getCounterpartLedgerName() + "' and '" + d.getBankLedgerName() + "' exist exactly in TallyPrime).";
                    errorDetails.add(d.getDate() + " | ₹" + d.getAmount() + " → " + errMsg);
                    if (txOpt.isPresent()) {
                        Transaction tx = txOpt.get();
                        tx.setSyncStatus("FAILED");
                        tx.setSyncError(errMsg);
                        tx.setSyncedLedgerName(d.getCounterpartLedgerName());
                        tx.setSyncedVoucherType(d.getVoucherType());
                        transactionRepository.save(tx);
                    }
                    itemResults.add(Map.of(
                            "transactionId", d.getTransactionId() != null ? d.getTransactionId() : "",
                            "status", "FAILED",
                            "message", errMsg
                    ));
                }
            } catch (Exception e) {
                errorTotal++;
                String friendly = toFriendlyConnectionError(url, e);
                errorDetails.add(d.getDate() + " | ₹" + d.getAmount() + " → " + friendly);
                if (txOpt.isPresent()) {
                    Transaction tx = txOpt.get();
                    tx.setSyncStatus("FAILED");
                    tx.setSyncError(friendly);
                    transactionRepository.save(tx);
                }
                itemResults.add(Map.of(
                        "transactionId", d.getTransactionId() != null ? d.getTransactionId() : "",
                        "status", "FAILED",
                        "message", friendly
                ));
                // If Tally is completely unreachable, stop retrying remaining rows
                if (e instanceof ConnectException || (e.getCause() instanceof ConnectException)) {
                    break;
                }
            }
        }

        String overallStatus = errorTotal == 0
                ? "SUCCESS"
                : ((createdTotal + alteredTotal) > 0 ? "PARTIAL" : "FAILED");

        String summaryMsg = String.format("Created: %d, Altered: %d, Skipped: %d, Failed: %d",
                createdTotal, alteredTotal, skippedTotal, errorTotal);

        SyncJob job = new SyncJob();
        job.setUserId(userId);
        job.setReconciliationId(reconciliationId);
        job.setSoftwareType("TALLY");
        job.setJobType("PUSH_VOUCHERS");
        job.setStatus(overallStatus);
        job.setTotalCount(drafts.size());
        job.setCreatedCount(createdTotal);
        job.setAlteredCount(alteredTotal);
        job.setErrorCount(errorTotal);
        job.setMessage(summaryMsg);
        job.setErrors(errorDetails);
        syncJobRepository.save(job);

        recon.setLastSyncJobId(job.getId());
        recon.setUpdatedAt(LocalDateTime.now());
        reconciliationRepository.save(recon);

        auditService.logAction(userId, userEmail, "TALLY_SYNC_PUSH",
                "Pushed vouchers to TallyPrime (" + company + ") for session '" + recon.getName() + "': " + summaryMsg);

        return Map.of(
                "jobId", job.getId(),
                "status", overallStatus,
                "createdCount", createdTotal,
                "alteredCount", alteredTotal,
                "skippedCount", skippedTotal,
                "errorCount", errorTotal,
                "message", summaryMsg,
                "errors", errorDetails,
                "results", itemResults
        );
    }

    // --- Direct Bank Statement -> TallyPrime Automation (NO Reconciliation Required) ---

    public Map<String, Object> parseBankStatementToDrafts(String userId,
                                                          MultipartFile file,
                                                          String pdfPassword,
                                                          String overrideCompany,
                                                          String overrideBankLedger) throws Exception {
        return parseBankStatementToDrafts(userId, file, pdfPassword, overrideCompany, overrideBankLedger, "AUTO");
    }

    public Map<String, Object> parseBankStatementToDrafts(String userId,
                                                          MultipartFile file,
                                                          String pdfPassword,
                                                          String overrideCompany,
                                                          String overrideBankLedger,
                                                          String bankFormat) throws Exception {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Please upload a bank statement file (.xlsx, .xls, .csv, or .pdf).");
        }
        String filename = file.getOriginalFilename() != null ? file.getOriginalFilename() : "statement";
        int dotIdx = filename.lastIndexOf('.');
        String ext = dotIdx >= 0 ? filename.substring(dotIdx + 1).toLowerCase() : "";

        IntegrationConfig cfg = getOrCreateConfig(userId);
        List<LedgerMappingRule> rules = ruleRepository.findByUserIdOrderByCreatedAtDesc(userId);

        String company = firstNonBlank(overrideCompany, cfg.getCompanyName());
        String bankLedger = firstNonBlank(overrideBankLedger, cfg.getBankLedgerName());

        List<Transaction> parsed;
        try (InputStream is = file.getInputStream()) {
            if ("xlsx".equals(ext) || "xls".equals(ext)) {
                parsed = excelParser.parseExcel(is, "DIRECT_TALLY", "DIRECT_FILE", "BANK", null);
            } else if ("csv".equals(ext)) {
                parsed = csvParser.parseCsv(is, "DIRECT_TALLY", "DIRECT_FILE", "BANK", null);
            } else if ("pdf".equals(ext)) {
                parsed = pdfParser.parsePdf(is, "DIRECT_TALLY", "DIRECT_FILE", "BANK", pdfPassword, bankFormat);
            } else {
                throw new IllegalArgumentException("Unsupported file type: ." + ext + ". Upload .xlsx, .xls, .csv, or .pdf.");
            }
        }

        List<TallyLedgerInfo> tallyLedgers = List.of();
        try {
            tallyLedgers = fetchLedgers(userId, null, null, company);
        } catch (Exception ignored) {
            // Tally offline: party auto-match will be skipped gracefully
        }

        List<TallyVoucherDraft> drafts = new ArrayList<>();
        Map<String, Integer> occurrenceCounter = new HashMap<>();
        int rowIdx = 1;
        java.time.LocalDate lastValidDate = java.time.LocalDate.now();

        for (Transaction tx : parsed) {
            if (tx.getAmount() == null || tx.getAmount() <= 0) continue;
            if (tx.getTransactionDate() != null) {
                lastValidDate = tx.getTransactionDate();
            }

            TallyVoucherDraft d = new TallyVoucherDraft();
            d.setTransactionId("direct-" + rowIdx++);
            d.setDate((tx.getTransactionDate() != null ? tx.getTransactionDate() : lastValidDate).toString());
            d.setBankLedgerName(bankLedger);
            d.setAmount(tx.getAmount());
            d.setBankTransactionType(tx.getTransactionType() != null ? tx.getTransactionType() : "DEBIT");
            d.setNarration(tx.getDescription() != null ? tx.getDescription() : "");
            d.setReferenceNumber(tx.getReferenceNumber());
            d.setChequeNumber(tx.getChequeNumber());

            MappingMatch match = resolveLedgerAndVoucherType(tx, rules, cfg, tallyLedgers, bankLedger);
            d.setCounterpartLedgerName(match.ledgerName);
            d.setVoucherType(match.voucherType);
            d.setMatchedRule(match.ruleLabel);
            d.setPaymentMode(tx.getChequeNumber() != null && !tx.getChequeNumber().isBlank()
                    ? "Cheque"
                    : inferPaymentMode(tx.getDescription()));

            // Content-based deterministic REMOTEID + occurrence index so:
            //  - Re-uploading the same statement stays duplicate-safe in Tally
            //  - Two genuinely identical same-day charges still get distinct REMOTEIDs
            String amtStr = String.format(Locale.US, "%.2f", Math.abs(d.getAmount()));
            String sig = String.join("|", company, bankLedger, d.getDate(), d.getBankTransactionType(), amtStr,
                    d.getReferenceNumber() != null ? d.getReferenceNumber() : "", d.getNarration());
            int occ = occurrenceCounter.merge(sig, 1, Integer::sum);
            d.setRemoteId(xmlBuilder.generateRemoteId("DIR-" + occ, d.getDate(), amtStr, d.getReferenceNumber(), bankLedger + "|" + d.getNarration()));

            drafts.add(d);
        }

        return Map.of(
                "fileName", filename,
                "totalCount", drafts.size(),
                "companyName", company,
                "bankLedgerName", bankLedger,
                "tallyUrl", cfg.getTallyBaseUrl(),
                "drafts", drafts
        );
    }

    public byte[] exportDirectXml(String userId,
                                  String userEmail,
                                  String overrideCompany,
                                  String overrideBankLedger,
                                  List<TallyVoucherDraft> drafts) {
        IntegrationConfig cfg = getOrCreateConfig(userId);
        String company = firstNonBlank(overrideCompany, cfg.getCompanyName());
        String bankLedger = firstNonBlank(overrideBankLedger, cfg.getBankLedgerName());

        if (drafts == null || drafts.isEmpty()) {
            throw new IllegalArgumentException("No entries selected to export.");
        }
        if (bankLedger.isBlank()) {
            throw new IllegalArgumentException("Bank Ledger Name is required for Tally XML export.");
        }

        for (TallyVoucherDraft d : drafts) {
            if (d.getBankLedgerName() == null || d.getBankLedgerName().isBlank()) {
                d.setBankLedgerName(bankLedger);
            }
            if (d.getCounterpartLedgerName() == null || d.getCounterpartLedgerName().isBlank()) {
                d.setCounterpartLedgerName(cfg.getDefaultSuspenseLedger());
            }
        }

        String xml = xmlBuilder.buildVoucherImportEnvelope(company, drafts);

        SyncJob job = new SyncJob();
        job.setUserId(userId);
        job.setSoftwareType("TALLY");
        job.setJobType("DIRECT_EXPORT_XML");
        job.setStatus("SUCCESS");
        job.setTotalCount(drafts.size());
        job.setCreatedCount(drafts.size());
        job.setMessage("Direct export: Generated TallyPrime XML with " + drafts.size() + " bank statement entry(ies).");
        syncJobRepository.save(job);

        auditService.logAction(userId, userEmail, "TALLY_DIRECT_XML_EXPORT",
                "Direct XML export of " + drafts.size() + " entries for bank ledger: " + bankLedger);

        return xml.getBytes(StandardCharsets.UTF_8);
    }

    public Map<String, Object> pushDirectVouchers(String userId,
                                                  String userEmail,
                                                  String overrideCompany,
                                                  String overrideBankLedger,
                                                  List<TallyVoucherDraft> drafts) {
        IntegrationConfig cfg = getOrCreateConfig(userId);
        String company = firstNonBlank(overrideCompany, cfg.getCompanyName());
        String bankLedger = firstNonBlank(overrideBankLedger, cfg.getBankLedgerName());

        if (drafts == null || drafts.isEmpty()) {
            throw new IllegalArgumentException("No entries selected to push.");
        }
        if (bankLedger.isBlank()) {
            throw new IllegalArgumentException("Bank Ledger Name is required to push entries to TallyPrime.");
        }

        String url = cfg.getTallyBaseUrl();

        // If Desktop Sync Agent is online (Cloud -> Client PC mode), queue job for the agent
        if (isAgentOnline(cfg)) {
            for (TallyVoucherDraft d : drafts) {
                if (d.getBankLedgerName() == null || d.getBankLedgerName().isBlank()) d.setBankLedgerName(bankLedger);
                if (d.getCounterpartLedgerName() == null || d.getCounterpartLedgerName().isBlank()) {
                    d.setCounterpartLedgerName(cfg.getDefaultSuspenseLedger());
                }
            }
            String envelopeXml = xmlBuilder.buildVoucherImportEnvelope(company, drafts);
            SyncJob queued = new SyncJob();
            queued.setUserId(userId);
            queued.setSoftwareType("TALLY");
            queued.setJobType("DIRECT_PUSH_VOUCHERS");
            queued.setStatus("QUEUED");
            queued.setTotalCount(drafts.size());
            queued.setPayloadXml(envelopeXml);
            queued.setMessage("Queued " + drafts.size() + " voucher(s) for Desktop Sync Agent (" + company + " / " + bankLedger + ").");
            syncJobRepository.save(queued);

            auditService.logAction(userId, userEmail, "TALLY_DIRECT_QUEUED",
                    "Queued " + drafts.size() + " vouchers for Desktop Sync Agent (" + company + " / " + bankLedger + ")");

            return Map.of(
                    "jobId", queued.getId(),
                    "status", "QUEUED",
                    "createdCount", 0,
                    "alteredCount", 0,
                    "errorCount", 0,
                    "message", queued.getMessage(),
                    "errors", List.of(),
                    "results", List.of()
            );
        }

        int createdTotal = 0;
        int alteredTotal = 0;
        int errorTotal = 0;
        List<String> errorDetails = new ArrayList<>();
        List<Map<String, Object>> itemResults = new ArrayList<>();

        for (TallyVoucherDraft d : drafts) {
            if (d.getBankLedgerName() == null || d.getBankLedgerName().isBlank()) {
                d.setBankLedgerName(bankLedger);
            }
            if (d.getCounterpartLedgerName() == null || d.getCounterpartLedgerName().isBlank()) {
                d.setCounterpartLedgerName(cfg.getDefaultSuspenseLedger());
            }

            String txId = d.getTransactionId() != null ? d.getTransactionId() : "";
            try {
                String singleXml = xmlBuilder.buildVoucherImportEnvelope(company, List.of(d));
                String respXml = postXml(url, singleXml);
                TallyResponseParser.ImportResult res = responseParser.parseImportResult(respXml);

                if (res.isSuccess()) {
                    createdTotal += res.getCreated();
                    alteredTotal += res.getAltered();
                    itemResults.add(Map.of(
                            "transactionId", txId,
                            "status", "SYNCED",
                            "message", res.getAltered() > 0 ? "Altered in Tally" : "Created in Tally"
                    ));
                } else {
                    errorTotal++;
                    String errMsg = (res.getLineError() != null && !res.getLineError().isBlank())
                            ? res.getLineError()
                            : "Tally rejected entry (verify ledger names '" + d.getCounterpartLedgerName() + "' and '" + d.getBankLedgerName() + "' match TallyPrime exactly).";
                    errorDetails.add(d.getDate() + " | ₹" + d.getAmount() + " → " + errMsg);
                    itemResults.add(Map.of(
                            "transactionId", txId,
                            "status", "FAILED",
                            "message", errMsg
                    ));
                }
            } catch (Exception e) {
                errorTotal++;
                String friendly = toFriendlyConnectionError(url, e);
                errorDetails.add(d.getDate() + " | ₹" + d.getAmount() + " → " + friendly);
                itemResults.add(Map.of(
                        "transactionId", txId,
                        "status", "FAILED",
                        "message", friendly
                ));
                if (e instanceof ConnectException || (e.getCause() instanceof ConnectException)) {
                    break;
                }
            }
        }

        String overallStatus = errorTotal == 0
                ? "SUCCESS"
                : ((createdTotal + alteredTotal) > 0 ? "PARTIAL" : "FAILED");

        String summaryMsg = String.format("Created: %d, Altered: %d, Failed: %d",
                createdTotal, alteredTotal, errorTotal);

        SyncJob job = new SyncJob();
        job.setUserId(userId);
        job.setSoftwareType("TALLY");
        job.setJobType("DIRECT_PUSH_VOUCHERS");
        job.setStatus(overallStatus);
        job.setTotalCount(drafts.size());
        job.setCreatedCount(createdTotal);
        job.setAlteredCount(alteredTotal);
        job.setErrorCount(errorTotal);
        job.setMessage(summaryMsg);
        job.setErrors(errorDetails);
        syncJobRepository.save(job);

        auditService.logAction(userId, userEmail, "TALLY_DIRECT_PUSH",
                "Direct push to TallyPrime (" + company + " / " + bankLedger + "): " + summaryMsg);

        return Map.of(
                "jobId", job.getId(),
                "status", overallStatus,
                "createdCount", createdTotal,
                "alteredCount", alteredTotal,
                "errorCount", errorTotal,
                "message", summaryMsg,
                "errors", errorDetails,
                "results", itemResults
        );
    }

    // --- Desktop Sync Agent Endpoints (Cloud <-> Client PC Bridge) ---

    public IntegrationConfig requireConfigByAgentToken(String agentToken) {
        if (agentToken == null || agentToken.isBlank()) {
            throw new SecurityException("Missing X-Agent-Token header.");
        }
        return configRepository.findByAgentToken(agentToken.trim())
                .orElseThrow(() -> new SecurityException("Invalid or revoked Agent Pairing Token."));
    }

    public Map<String, Object> agentHeartbeat(String agentToken,
                                              List<String> companies,
                                              String ledgersXml,
                                              String companyName) {
        return agentHeartbeat(agentToken, companies, ledgersXml, companyName, companyName);
    }

    public Map<String, Object> agentHeartbeat(String agentToken,
                                              List<String> companies,
                                              String ledgersXml,
                                              String companyName,
                                              String ledgersCompanyName) {
        return agentHeartbeat(agentToken, companies, ledgersXml, companyName, ledgersCompanyName, null);
    }

    public Map<String, Object> agentHeartbeat(String agentToken,
                                              List<String> companies,
                                              String ledgersXml,
                                              String companyName,
                                              String ledgersCompanyName,
                                              Map<String, String> companyLedgersXmlMap) {
        IntegrationConfig cfg = requireConfigByAgentToken(agentToken);
        cfg.setAgentLastSeenAt(LocalDateTime.now());
        if (companies != null && !companies.isEmpty()) {
            cfg.setCachedCompanies(companies);
            if (cfg.getCompanyName() == null || cfg.getCompanyName().isBlank()) {
                cfg.setCompanyName(companies.get(0));
            }
        }
        if (companyName != null && !companyName.isBlank() && (cfg.getCompanyName() == null || cfg.getCompanyName().isBlank())) {
            cfg.setCompanyName(companyName.trim());
        }

        // Sync ledgers for ALL open companies sent by Desktop Agent
        if (companyLedgersXmlMap != null && !companyLedgersXmlMap.isEmpty()) {
            for (Map.Entry<String, String> entry : companyLedgersXmlMap.entrySet()) {
                String cName = entry.getKey();
                String xml = entry.getValue();
                if (cName == null || cName.isBlank() || xml == null || xml.isBlank()) continue;
                try {
                    List<TallyLedgerInfo> parsed = responseParser.parseLedgers(xml);
                    if (!parsed.isEmpty()) {
                        cfg.putLedgersForCompany(cName.trim(), parsed);
                    }
                } catch (Exception e) {
                    logger.warn("Agent heartbeat ledger parse failed for '{}': {}", cName, e.getMessage());
                }
            }
            // Keep active snapshot synced with the configured company
            String configured = cfg.getCompanyName() != null ? cfg.getCompanyName().trim() : "";
            if (!configured.isEmpty()) {
                List<TallyLedgerInfo> activeList = cfg.findLedgersForCompany(configured);
                if (activeList != null) {
                    cfg.setCachedLedgers(activeList);
                    cfg.setCachedLedgersCompany(configured);
                }
            }
        } else if (ledgersXml != null && !ledgersXml.isBlank()) {
            String configured = cfg.getCompanyName() != null ? cfg.getCompanyName().trim() : "";
            String sourceCompany = ledgersCompanyName != null ? ledgersCompanyName.trim() : "";
            if (!sourceCompany.isEmpty()) {
                try {
                    List<TallyLedgerInfo> parsed = responseParser.parseLedgers(ledgersXml);
                    if (!parsed.isEmpty()) {
                        cfg.putLedgersForCompany(sourceCompany, parsed);
                        if (configured.isEmpty() || sourceCompany.equalsIgnoreCase(configured)) {
                            cfg.setCachedLedgers(parsed);
                            cfg.setCachedLedgersCompany(sourceCompany);
                        }
                    }
                } catch (Exception e) {
                    logger.warn("Agent heartbeat ledger XML parse failed: {}", e.getMessage());
                }
            }
        }

        cfg.setUpdatedAt(LocalDateTime.now());
        configRepository.save(cfg);

        return Map.of(
                "ok", true,
                "companyName", cfg.getCompanyName() != null ? cfg.getCompanyName() : "",
                "cachedLedgersCount", cfg.getCachedLedgers() != null ? cfg.getCachedLedgers().size() : 0,
                "cachedLedgersCompany", cfg.getCachedLedgersCompany() != null ? cfg.getCachedLedgersCompany() : "",
                "syncedCompaniesCount", cfg.getCompanyLedgersList() != null ? cfg.getCompanyLedgersList().size() : 0
        );
    }

    public Map<String, Object> agentClaimNextJob(String agentToken) {
        IntegrationConfig cfg = requireConfigByAgentToken(agentToken);
        cfg.setAgentLastSeenAt(LocalDateTime.now());
        configRepository.save(cfg);

        Optional<SyncJob> nextOpt = syncJobRepository.findFirstByUserIdAndStatusOrderByCreatedAtAsc(cfg.getUserId(), "QUEUED");
        if (nextOpt.isEmpty()) {
            return Map.of(
                    "hasJob", false,
                    "companyName", cfg.getCompanyName() != null ? cfg.getCompanyName() : ""
            );
        }

        SyncJob job = nextOpt.get();
        job.setStatus("IN_PROGRESS");
        syncJobRepository.save(job);

        return Map.of(
                "hasJob", true,
                "jobId", job.getId(),
                "jobType", job.getJobType(),
                "companyName", cfg.getCompanyName() != null ? cfg.getCompanyName() : "",
                "payloadXml", job.getPayloadXml() != null ? job.getPayloadXml() : ""
        );
    }

    public Map<String, Object> agentCompleteJob(String agentToken,
                                                String jobId,
                                                boolean transportSuccess,
                                                String responseXml,
                                                String errorMessage) {
        IntegrationConfig cfg = requireConfigByAgentToken(agentToken);
        SyncJob job = syncJobRepository.findById(jobId)
                .orElseThrow(() -> new IllegalArgumentException("Sync job not found: " + jobId));
        if (!cfg.getUserId().equals(job.getUserId())) {
            throw new SecurityException("Unauthorized job completion attempt.");
        }

        if (!transportSuccess) {
            job.setStatus("FAILED");
            job.setErrorCount(Math.max(1, job.getTotalCount()));
            job.setMessage(errorMessage != null && !errorMessage.isBlank() ? errorMessage : "Desktop Agent failed to reach TallyPrime.");
            job.getErrors().add(job.getMessage());
        } else {
            TallyResponseParser.ImportResult res = responseParser.parseImportResult(responseXml);
            job.setCreatedCount(res.getCreated());
            job.setAlteredCount(res.getAltered());
            job.setErrorCount(res.getErrors());
            if (res.isSuccess()) {
                job.setStatus("SUCCESS");
                job.setMessage(String.format("Desktop Agent synced: Created %d, Altered %d", res.getCreated(), res.getAltered()));
            } else {
                job.setStatus((res.getCreated() + res.getAltered()) > 0 ? "PARTIAL" : "FAILED");
                String err = res.getLineError() != null ? res.getLineError() : "Tally rejected vouchers.";
                job.setMessage(err);
                job.getErrors().add(err);
            }
        }

        job.setPayloadXml(null); // Free storage once executed
        job.setCompletedAt(LocalDateTime.now());
        syncJobRepository.save(job);

        return Map.of("acknowledged", true, "status", job.getStatus(), "message", job.getMessage());
    }

    public List<LedgerMappingRule> getRules(String userId) {
        return ruleRepository.findByUserIdOrderByCreatedAtDesc(userId);
    }

    public LedgerMappingRule addRule(String userId, LedgerMappingRule incoming) {
        if (incoming.getKeyword() == null || incoming.getKeyword().isBlank()) {
            throw new IllegalArgumentException("Keyword is required.");
        }
        if (incoming.getLedgerName() == null || incoming.getLedgerName().isBlank()) {
            throw new IllegalArgumentException("Ledger name is required.");
        }
        LedgerMappingRule rule = new LedgerMappingRule();
        rule.setUserId(userId);
        rule.setKeyword(incoming.getKeyword().trim());
        rule.setLedgerName(incoming.getLedgerName().trim());
        String vt = incoming.getVoucherType() != null ? incoming.getVoucherType().trim().toUpperCase() : "AUTO";
        if (!List.of("AUTO", "PAYMENT", "RECEIPT", "CONTRA").contains(vt)) {
            vt = "AUTO";
        }
        rule.setVoucherType(vt);
        rule.setCreatedAt(LocalDateTime.now());
        return ruleRepository.save(rule);
    }

    public void deleteRule(String userId, String ruleId) {
        ruleRepository.findById(ruleId).ifPresent(r -> {
            if (userId.equals(r.getUserId())) {
                ruleRepository.deleteById(ruleId);
            }
        });
    }

    public List<SyncJob> getSyncJobs(String userId, String reconciliationId) {
        if (userId == null || userId.isBlank()) {
            throw new SecurityException("Authenticated userId is required.");
        }
        String cleanUserId = userId.trim();
        if (reconciliationId != null && !reconciliationId.isBlank()) {
            Reconciliation recon = requireOwnedReconciliation(cleanUserId, reconciliationId);
            return syncJobRepository.findByReconciliationIdOrderByCreatedAtDesc(recon.getId())
                    .stream()
                    .filter(j -> cleanUserId.equals(j.getUserId()))
                    .toList();
        }
        return syncJobRepository.findTop50ByUserIdOrderByCreatedAtDesc(cleanUserId)
                .stream()
                .filter(j -> cleanUserId.equals(j.getUserId()))
                .toList();
    }

    private Reconciliation requireOwnedReconciliation(String userId, String reconciliationId) {
        Reconciliation recon = reconciliationRepository.findById(reconciliationId)
                .orElseThrow(() -> new IllegalArgumentException("Reconciliation session not found."));
        if (!userId.equals(recon.getUserId())) {
            throw new SecurityException("Access denied: Unauthorized reconciliation session.");
        }
        return recon;
    }

    private String postXml(String url, String xmlBody) throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/xml; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(xmlBody, StandardCharsets.UTF_8))
                .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IllegalStateException("TallyPrime returned HTTP " + response.statusCode() + ": " + response.body());
        }
        return response.body();
    }

    private String toFriendlyConnectionError(String url, Exception e) {
        String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
        if (e instanceof ConnectException || e.getCause() instanceof ConnectException
                || msg.toLowerCase().contains("connection refused")) {
            return "Could not connect to TallyPrime at " + url
                    + ". Open TallyPrime on this PC, open your company, and enable HTTP Server (F1 Help → Settings → Connectivity → Port 9000). You can also use 'Download Tally XML' for offline import.";
        }
        return msg;
    }

    private record MappingMatch(String ledgerName, String voucherType, String ruleLabel) {}

    private MappingMatch resolveLedgerAndVoucherType(Transaction tx,
                                                     List<LedgerMappingRule> rules,
                                                     IntegrationConfig cfg) {
        return resolveLedgerAndVoucherType(tx, rules, cfg, List.of(), "");
    }

    private MappingMatch resolveLedgerAndVoucherType(Transaction tx,
                                                     List<LedgerMappingRule> rules,
                                                     IntegrationConfig cfg,
                                                     List<TallyLedgerInfo> tallyLedgers,
                                                     String bankLedgerName) {
        boolean isDebit = "DEBIT".equalsIgnoreCase(tx.getTransactionType());
        String defaultVoucher = isDebit ? "Payment" : "Receipt";
        String descUpper = tx.getDescription() != null ? tx.getDescription().toUpperCase() : "";

        // 1. User-defined keyword rules
        for (LedgerMappingRule rule : rules) {
            if (rule.getKeyword() != null && !rule.getKeyword().isBlank()
                    && descUpper.contains(rule.getKeyword().trim().toUpperCase())) {
                String vt = ("AUTO".equalsIgnoreCase(rule.getVoucherType()))
                        ? defaultVoucher
                        : formatVoucherType(rule.getVoucherType());
                return new MappingMatch(rule.getLedgerName(), vt, "Rule: " + rule.getKeyword());
            }
        }

        // 2. Smart built-in heuristics
        if (isDebit && containsAny(descUpper, "BANK CHG", "BANK CHARGE", "SERVICE CHG", "SMS CHG", "AMC", "IMPS CHG", "NEFT CHG", "FOLIO", "PENALTY", "COMMISSION", "GST ON")) {
            return new MappingMatch(cfg.getDefaultExpenseLedger(), "Payment", "Auto: Bank Charges");
        }
        if (!isDebit && containsAny(descUpper, "INTEREST", "INT.", "INT CR", "DIVIDEND", "CASHBACK")) {
            return new MappingMatch(cfg.getDefaultIncomeLedger(), "Receipt", "Auto: Interest/Income");
        }

        // 3. Party Auto-Match against existing TallyPrime Ledgers
        if (tallyLedgers != null && !tallyLedgers.isEmpty() && !descUpper.isBlank()) {
            String cleanNarration = cleanForPartyMatch(descUpper);
            String bankLower = bankLedgerName != null ? bankLedgerName.trim().toLowerCase() : "";

            String bestExactLedger = null;
            int bestExactLen = 0;
            String bestFuzzyLedger = null;
            double bestFuzzyScore = 0.0;

            for (TallyLedgerInfo ledger : tallyLedgers) {
                if (ledger.isBankAccount()) continue;
                String lName = ledger.getName();
                if (lName == null || lName.isBlank()) continue;
                if (!bankLower.isEmpty() && lName.trim().equalsIgnoreCase(bankLower)) continue;

                String cleanLedger = cleanForPartyMatch(lName);
                if (cleanLedger.length() < 3) continue;

                if (cleanNarration.contains(cleanLedger)) {
                    if (cleanLedger.length() > bestExactLen) {
                        bestExactLen = cleanLedger.length();
                        bestExactLedger = lName;
                    }
                } else if (bestExactLedger == null) {
                    // Check fuzzy match against sliding window of narration words
                    double sim = bestWindowSimilarity(cleanNarration, cleanLedger);
                    if (sim >= 0.88 && sim > bestFuzzyScore) {
                        bestFuzzyScore = sim;
                        bestFuzzyLedger = lName;
                    }
                }
            }

            if (bestExactLedger != null) {
                return new MappingMatch(bestExactLedger, defaultVoucher, "Auto: Party Match");
            }
            if (bestFuzzyLedger != null) {
                return new MappingMatch(bestFuzzyLedger, defaultVoucher, "Auto: Party (Fuzzy)");
            }
        }

        // 4. Safe fallback to Suspense A/c
        return new MappingMatch(cfg.getDefaultSuspenseLedger(), defaultVoucher, "Default: Suspense");
    }

    private String cleanForPartyMatch(String raw) {
        if (raw == null) return "";
        return raw.toUpperCase()
                .replaceAll("[^A-Z0-9\\s]", " ")
                .replaceAll("\\s+", " ")
                .trim();
    }

    private double bestWindowSimilarity(String narration, String ledger) {
        String[] narWords = narration.split(" ");
        String[] ledWords = ledger.split(" ");
        int winSize = ledWords.length;
        if (narWords.length < winSize || winSize == 0) return 0.0;

        double best = 0.0;
        for (int i = 0; i <= narWords.length - winSize; i++) {
            StringBuilder sb = new StringBuilder();
            for (int j = 0; j < winSize; j++) {
                if (j > 0) sb.append(' ');
                sb.append(narWords[i + j]);
            }
            double score = jaroWinkler.apply(sb.toString(), ledger);
            if (score > best) best = score;
        }
        return best;
    }

    private boolean containsAny(String haystack, String... needles) {
        for (String n : needles) {
            if (haystack.contains(n)) return true;
        }
        return false;
    }

    private String formatVoucherType(String raw) {
        if (raw == null || raw.isBlank()) return "Payment";
        String s = raw.trim().toLowerCase();
        return s.substring(0, 1).toUpperCase() + s.substring(1);
    }

    private String inferPaymentMode(String desc) {
        if (desc == null) return "Others";
        String u = desc.toUpperCase();
        if (u.contains("NEFT") || u.contains("RTGS") || u.contains("IMPS") || u.contains("UPI")) {
            return "e-Fund Transfer";
        }
        if (u.contains("CHQ") || u.contains("CHEQUE")) {
            return "Cheque";
        }
        return "Others";
    }

    private String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) return v.trim();
        }
        return "";
    }
}
