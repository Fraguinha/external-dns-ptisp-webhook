package com.fraguinha.externaldns.ptisp.controller;

import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.fraguinha.externaldns.ptisp.exception.UnsupportedRecordTypeException;
import com.fraguinha.externaldns.ptisp.model.ExternalDnsDTO;
import com.fraguinha.externaldns.ptisp.model.WebhookConstants;
import com.fraguinha.externaldns.ptisp.service.DnsService;

@RestController
public class WebhookController {
    private static final Logger log = LoggerFactory.getLogger(WebhookController.class);

    private final DnsService dnsService;

    public WebhookController(final DnsService dnsService) {
        this.dnsService = dnsService;
    }

    @GetMapping(value = "/", produces = WebhookConstants.CONTENT_TYPE)
    public ResponseEntity<Map<String, List<String>>> negotiate() {
        final List<String> domains = this.dnsService.getManagedDomains();
        WebhookController.log.debug("ExternalDNS negotiation, advertising {} managed domains", domains.size());
        return ResponseEntity.ok()
                .header(WebhookConstants.PROVIDER_NAME_HEADER, WebhookConstants.PROVIDER_NAME)
                .body(Map.of("include", domains));
    }

    @GetMapping(value = "/records", produces = WebhookConstants.CONTENT_TYPE)
    public ResponseEntity<List<ExternalDnsDTO>> getRecords() {
        WebhookController.log.debug("ExternalDNS fetching records");
        return ResponseEntity.ok()
                .header(WebhookConstants.PROVIDER_NAME_HEADER, WebhookConstants.PROVIDER_NAME)
                .body(this.dnsService.getAllRecords());
    }

    @PostMapping(value = "/records", consumes = WebhookConstants.CONTENT_TYPE, produces = WebhookConstants.CONTENT_TYPE)
    public ResponseEntity<Void> applyChanges(@RequestBody final ExternalDnsDTO.Changes changes) {
        WebhookController.requireSupported(changes.create());
        WebhookController.requireSupported(changes.updateOld());
        WebhookController.requireSupported(changes.updateNew());
        WebhookController.requireSupported(changes.delete());

        final int creates = changes.create().stream().mapToInt(e -> e.targets().size()).sum();
        final long updates = changes.changedUpdates();
        final int deletes = changes.delete().stream().mapToInt(e -> e.targets().size()).sum();

        if (creates > 0 || updates > 0 || deletes > 0) {
            WebhookController.log.info("Applying DNS changes: create={}, update={}, delete={}", creates, updates, deletes);
        } else {
            WebhookController.log.debug("Ignoring {} unchanged DNS updates", changes.updateOld().size());
        }

        changes.delete().forEach(this.dnsService::deleteRecord);

        for (int i = 0; i < changes.updateOld().size(); i++) {
            this.dnsService.updateRecord(changes.updateOld().get(i), changes.updateNew().get(i));
        }

        changes.create().forEach(this.dnsService::createRecord);

        return ResponseEntity.noContent()
                .header(WebhookConstants.PROVIDER_NAME_HEADER, WebhookConstants.PROVIDER_NAME)
                .build();
    }

    @PostMapping(value = "/adjustendpoints", consumes = WebhookConstants.CONTENT_TYPE, produces = WebhookConstants.CONTENT_TYPE)
    public ResponseEntity<List<ExternalDnsDTO>> adjustEndpoints(@RequestBody final List<ExternalDnsDTO> endpoints) {
        final List<ExternalDnsDTO> supported = endpoints.stream()
                .filter(e -> WebhookConstants.SUPPORTED_RECORD_TYPES.contains(e.recordType()))
                .toList();
        WebhookController.log.debug("ExternalDNS adjusting endpoints, keeping {} of {}", supported.size(),
                endpoints.size());
        return ResponseEntity.ok()
                .header(WebhookConstants.PROVIDER_NAME_HEADER, WebhookConstants.PROVIDER_NAME)
                .body(supported);
    }

    private static void requireSupported(final List<ExternalDnsDTO> endpoints) {
        endpoints.stream()
                .map(ExternalDnsDTO::recordType)
                .filter(type -> !WebhookConstants.SUPPORTED_RECORD_TYPES.contains(type))
                .findFirst()
                .ifPresent(type -> {
                    throw new UnsupportedRecordTypeException(type);
                });
    }
}
