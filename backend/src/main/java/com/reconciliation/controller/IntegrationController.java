package com.reconciliation.controller;

import com.reconciliation.config.JwtTokenProvider;
import com.reconciliation.integration.tally.TallyPrimeService;
import com.reconciliation.integration.tally.TallyVoucherDraft;
import com.reconciliation.model.IntegrationConfig;
import com.reconciliation.model.LedgerMappingRule;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/integrations/tally")
@CrossOrigin(origins = "*")
public class IntegrationController {

    private static final Logger logger = LoggerFactory.getLogger(IntegrationController.class);

    private final TallyPrimeService tallyPrimeService;
    private final JwtTokenProvider jwtTokenProvider;

    public IntegrationController(TallyPrimeService tallyPrimeService, JwtTokenProvider jwtTokenProvider) {
        this.tallyPrimeService = tallyPrimeService;
        this.jwtTokenProvider = jwtTokenProvider;
    }

    private String userIdFromHeader(String token) {
        if (token == null || token.isBlank()) {
            throw new SecurityException("Missing Authorization header.");
        }
        String userId = jwtTokenProvider.getUserIdFromToken(token.replace("Bearer ", "").trim());
        if (userId == null || userId.isBlank()) {
            throw new SecurityException("Invalid session token: user identity missing. Please log out and log in again.");
        }
        return userId.trim();
    }

    private String emailFromHeader(String token) {
        return jwtTokenProvider.getEmailFromToken(token.replace("Bearer ", ""));
    }

    // --- Config ---
    @GetMapping("/config")
    public ResponseEntity<?> getConfig(@RequestHeader("Authorization") String token) {
        IntegrationConfig cfg = tallyPrimeService.getOrCreateConfig(userIdFromHeader(token));
        return ResponseEntity.ok(Map.of(
                "config", cfg,
                "agentOnline", tallyPrimeService.isAgentOnline(cfg)
        ));
    }

    @PutMapping("/config")
    public ResponseEntity<?> saveConfig(@RequestHeader("Authorization") String token,
                                        @RequestBody IntegrationConfig config) {
        return ResponseEntity.ok(tallyPrimeService.saveConfig(userIdFromHeader(token), config));
    }

    @PostMapping("/agent-token/regenerate")
    public ResponseEntity<?> regenerateAgentToken(@RequestHeader("Authorization") String token) {
        IntegrationConfig cfg = tallyPrimeService.regenerateAgentToken(userIdFromHeader(token));
        return ResponseEntity.ok(Map.of("agentToken", cfg.getAgentToken()));
    }

    // --- Connection & Masters ---
    @PostMapping("/test")
    public ResponseEntity<?> testConnection(@RequestHeader("Authorization") String token,
                                            @RequestBody(required = false) Map<String, Object> body) {
        String host = body != null && body.get("tallyHost") != null ? body.get("tallyHost").toString() : null;
        Integer port = null;
        if (body != null && body.get("tallyPort") != null) {
            try {
                port = Integer.parseInt(body.get("tallyPort").toString());
            } catch (Exception ignored) {}
        }
        return ResponseEntity.ok(tallyPrimeService.testConnection(
                userIdFromHeader(token), emailFromHeader(token), host, port));
    }

    @PostMapping("/ledgers")
    public ResponseEntity<?> fetchLedgers(@RequestHeader("Authorization") String token,
                                          @RequestBody(required = false) Map<String, Object> body) {
        try {
            String host = body != null && body.get("tallyHost") != null ? body.get("tallyHost").toString() : null;
            Integer port = null;
            if (body != null && body.get("tallyPort") != null) {
                try {
                    port = Integer.parseInt(body.get("tallyPort").toString());
                } catch (Exception ignored) {}
            }
            String companyName = body != null && body.get("companyName") != null ? body.get("companyName").toString() : null;
            return ResponseEntity.ok(tallyPrimeService.fetchLedgers(userIdFromHeader(token), host, port, companyName));
        } catch (Exception e) {
            logger.warn("Failed to fetch Tally ledgers: {}", e.getMessage());
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        }
    }

    // --- Ledger Mapping Rules ---
    @GetMapping("/rules")
    public ResponseEntity<?> getRules(@RequestHeader("Authorization") String token) {
        return ResponseEntity.ok(tallyPrimeService.getRules(userIdFromHeader(token)));
    }

    @PostMapping("/rules")
    public ResponseEntity<?> addRule(@RequestHeader("Authorization") String token,
                                     @RequestBody LedgerMappingRule rule) {
        try {
            return ResponseEntity.ok(tallyPrimeService.addRule(userIdFromHeader(token), rule));
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        }
    }

    @DeleteMapping("/rules/{ruleId}")
    public ResponseEntity<?> deleteRule(@RequestHeader("Authorization") String token,
                                        @PathVariable String ruleId) {
        tallyPrimeService.deleteRule(userIdFromHeader(token), ruleId);
        return ResponseEntity.ok(Map.of("message", "Rule deleted"));
    }

    // --- Sync History ---
    @GetMapping("/jobs")
    public ResponseEntity<?> getJobs(@RequestHeader("Authorization") String token,
                                     @RequestParam(value = "reconciliationId", required = false) String reconciliationId) {
        try {
            return ResponseEntity.ok(tallyPrimeService.getSyncJobs(userIdFromHeader(token), reconciliationId));
        } catch (SecurityException se) {
            return ResponseEntity.status(403).body(Map.of("message", se.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        }
    }

    // --- Pull Books from TallyPrime into a Reconciliation Session ---
    @PostMapping("/reconciliations/{id}/pull-books")
    public ResponseEntity<?> pullBooks(@RequestHeader("Authorization") String token,
                                       @PathVariable String id,
                                       @RequestBody(required = false) Map<String, String> body) {
        try {
            String company = body != null ? body.get("companyName") : null;
            String bankLedger = body != null ? body.get("bankLedgerName") : null;
            return ResponseEntity.ok(tallyPrimeService.pullBankVouchers(
                    userIdFromHeader(token), emailFromHeader(token), id, company, bankLedger));
        } catch (SecurityException se) {
            return ResponseEntity.status(403).body(Map.of("message", se.getMessage()));
        } catch (Exception e) {
            logger.error("Tally Pull Books error", e);
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        }
    }

    // --- Dry-run Preview for Push / Export ---
    public static class PreviewRequest {
        private String bankLedgerName;
        private List<String> transactionIds;

        public String getBankLedgerName() { return bankLedgerName; }
        public void setBankLedgerName(String bankLedgerName) { this.bankLedgerName = bankLedgerName; }
        public List<String> getTransactionIds() { return transactionIds; }
        public void setTransactionIds(List<String> transactionIds) { this.transactionIds = transactionIds; }
    }

    @PostMapping("/reconciliations/{id}/preview-vouchers")
    public ResponseEntity<?> previewVouchers(@RequestHeader("Authorization") String token,
                                             @PathVariable String id,
                                             @RequestBody(required = false) PreviewRequest req) {
        try {
            String bankLedger = req != null ? req.getBankLedgerName() : null;
            List<String> txIds = req != null ? req.getTransactionIds() : null;
            return ResponseEntity.ok(tallyPrimeService.buildVoucherPreview(
                    userIdFromHeader(token), id, bankLedger, txIds));
        } catch (SecurityException se) {
            return ResponseEntity.status(403).body(Map.of("message", se.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        }
    }

    // --- Push / Export Request DTO ---
    public static class VoucherActionRequest {
        private String companyName;
        private String bankLedgerName;
        private boolean force;
        private List<TallyVoucherDraft> drafts;

        public String getCompanyName() { return companyName; }
        public void setCompanyName(String companyName) { this.companyName = companyName; }
        public String getBankLedgerName() { return bankLedgerName; }
        public void setBankLedgerName(String bankLedgerName) { this.bankLedgerName = bankLedgerName; }
        public boolean isForce() { return force; }
        public void setForce(boolean force) { this.force = force; }
        public List<TallyVoucherDraft> getDrafts() { return drafts; }
        public void setDrafts(List<TallyVoucherDraft> drafts) { this.drafts = drafts; }
    }

    // --- Export Offline TallyPrime XML ---
    @PostMapping("/reconciliations/{id}/export-xml")
    public ResponseEntity<?> exportXml(@RequestHeader("Authorization") String token,
                                       @PathVariable String id,
                                       @RequestBody VoucherActionRequest req) {
        try {
            byte[] xmlBytes = tallyPrimeService.exportTallyXml(
                    userIdFromHeader(token), emailFromHeader(token), id,
                    req.getCompanyName(), req.getBankLedgerName(), req.getDrafts());
            HttpHeaders headers = new HttpHeaders();
            headers.add("Content-Disposition", "attachment; filename=tally-vouchers-" + id + ".xml");
            return ResponseEntity.ok()
                    .headers(headers)
                    .contentType(MediaType.APPLICATION_XML)
                    .body(xmlBytes);
        } catch (SecurityException se) {
            return ResponseEntity.status(403).body(Map.of("message", se.getMessage()));
        } catch (Exception e) {
            logger.error("Tally XML Export error", e);
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        }
    }

    // --- Live Push Vouchers to TallyPrime ---
    @PostMapping("/reconciliations/{id}/push-vouchers")
    public ResponseEntity<?> pushVouchers(@RequestHeader("Authorization") String token,
                                          @PathVariable String id,
                                          @RequestBody VoucherActionRequest req) {
        try {
            return ResponseEntity.ok(tallyPrimeService.pushVouchersToTally(
                    userIdFromHeader(token), emailFromHeader(token), id,
                    req.getCompanyName(), req.getBankLedgerName(), req.getDrafts(), req.isForce()));
        } catch (SecurityException se) {
            return ResponseEntity.status(403).body(Map.of("message", se.getMessage()));
        } catch (Exception e) {
            logger.error("Tally Push Vouchers error", e);
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        }
    }

    // --- Direct Bank Statement -> TallyPrime (NO Reconciliation Required) ---
    @PostMapping("/direct/parse")
    public ResponseEntity<?> parseDirectBankStatement(@RequestHeader("Authorization") String token,
                                                      @RequestParam("file") MultipartFile file,
                                                      @RequestParam(value = "password", required = false) String password,
                                                      @RequestParam(value = "companyName", required = false) String companyName,
                                                      @RequestParam(value = "bankLedgerName", required = false) String bankLedgerName,
                                                      @RequestParam(value = "bankFormat", required = false, defaultValue = "AUTO") String bankFormat) {
        try {
            return ResponseEntity.ok(tallyPrimeService.parseBankStatementToDrafts(
                    userIdFromHeader(token), file, password, companyName, bankLedgerName, bankFormat));
        } catch (Exception e) {
            logger.error("Direct Tally bank statement parse error", e);
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        }
    }

    @PostMapping("/direct/export-xml")
    public ResponseEntity<?> exportDirectXml(@RequestHeader("Authorization") String token,
                                             @RequestBody VoucherActionRequest req) {
        try {
            byte[] xmlBytes = tallyPrimeService.exportDirectXml(
                    userIdFromHeader(token), emailFromHeader(token),
                    req.getCompanyName(), req.getBankLedgerName(), req.getDrafts());
            HttpHeaders headers = new HttpHeaders();
            headers.add("Content-Disposition", "attachment; filename=tally-bank-entries.xml");
            return ResponseEntity.ok()
                    .headers(headers)
                    .contentType(MediaType.APPLICATION_XML)
                    .body(xmlBytes);
        } catch (Exception e) {
            logger.error("Direct Tally XML export error", e);
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        }
    }

    @PostMapping("/direct/push-vouchers")
    public ResponseEntity<?> pushDirectVouchers(@RequestHeader("Authorization") String token,
                                                @RequestBody VoucherActionRequest req) {
        try {
            return ResponseEntity.ok(tallyPrimeService.pushDirectVouchers(
                    userIdFromHeader(token), emailFromHeader(token),
                    req.getCompanyName(), req.getBankLedgerName(), req.getDrafts()));
        } catch (Exception e) {
            logger.error("Direct Tally push error", e);
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        }
    }

    // --- Desktop Sync Agent Endpoints (X-Agent-Token authenticated, no JWT required) ---
    @PostMapping("/agent/heartbeat")
    public ResponseEntity<?> agentHeartbeat(@RequestHeader(value = "X-Agent-Token", required = false) String agentToken,
                                            @RequestBody(required = false) Map<String, Object> body) {
        try {
            @SuppressWarnings("unchecked")
            List<String> companies = body != null && body.get("companies") instanceof List<?> list
                    ? list.stream().map(Object::toString).toList() : List.of();
            String ledgersXml = body != null && body.get("ledgersXml") != null ? body.get("ledgersXml").toString() : null;
            String companyName = body != null && body.get("companyName") != null ? body.get("companyName").toString() : null;
            String ledgersCompanyName = body != null && body.get("ledgersCompanyName") != null ? body.get("ledgersCompanyName").toString() : null;
            Map<String, String> companyLedgersXmlMap = null;
            if (body != null && body.get("companyLedgersXmlMap") instanceof Map<?, ?> rawMap) {
                companyLedgersXmlMap = new java.util.HashMap<>();
                for (Map.Entry<?, ?> e : rawMap.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null) {
                        companyLedgersXmlMap.put(e.getKey().toString(), e.getValue().toString());
                    }
                }
            }
            return ResponseEntity.ok(tallyPrimeService.agentHeartbeat(agentToken, companies, ledgersXml, companyName, ledgersCompanyName, companyLedgersXmlMap));
        } catch (SecurityException se) {
            return ResponseEntity.status(401).body(Map.of("message", se.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        }
    }

    @GetMapping("/agent/next-job")
    public ResponseEntity<?> agentNextJob(@RequestHeader(value = "X-Agent-Token", required = false) String agentToken) {
        try {
            return ResponseEntity.ok(tallyPrimeService.agentClaimNextJob(agentToken));
        } catch (SecurityException se) {
            return ResponseEntity.status(401).body(Map.of("message", se.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        }
    }

    @PostMapping("/agent/jobs/{jobId}/complete")
    public ResponseEntity<?> agentCompleteJob(@RequestHeader(value = "X-Agent-Token", required = false) String agentToken,
                                              @PathVariable String jobId,
                                              @RequestBody Map<String, Object> body) {
        try {
            boolean transportSuccess = Boolean.TRUE.equals(body.get("transportSuccess"));
            String responseXml = body.get("responseXml") != null ? body.get("responseXml").toString() : "";
            String errorMessage = body.get("errorMessage") != null ? body.get("errorMessage").toString() : "";
            return ResponseEntity.ok(tallyPrimeService.agentCompleteJob(agentToken, jobId, transportSuccess, responseXml, errorMessage));
        } catch (SecurityException se) {
            return ResponseEntity.status(401).body(Map.of("message", se.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        }
    }
}
