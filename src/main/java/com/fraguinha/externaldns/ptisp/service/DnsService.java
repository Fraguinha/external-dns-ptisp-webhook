package com.fraguinha.externaldns.ptisp.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.fraguinha.externaldns.ptisp.client.PtispClient;
import com.fraguinha.externaldns.ptisp.exception.PtispApiException;
import com.fraguinha.externaldns.ptisp.model.ExternalDnsDTO;
import com.fraguinha.externaldns.ptisp.model.ManagedAccount;
import com.fraguinha.externaldns.ptisp.model.PtispDTO;
import com.fraguinha.externaldns.ptisp.model.WebhookConstants;
import com.fraguinha.externaldns.ptisp.util.DnsUtils;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

@Service
public class DnsService {

    private static final Logger log = LoggerFactory.getLogger(DnsService.class);
    private static final long CACHE_TTL_MS = 60_000;

    private final List<ManagedAccount> accounts;
    private final Map<String, CacheEntry> recordsCache = new ConcurrentHashMap<>();
    private final Set<String> unreachableDomains = ConcurrentHashMap.newKeySet();
    private final Counter fetchFailures;
    private final Counter recordsCreated;
    private final Counter recordsDeleted;

    private record CacheEntry(List<PtispDTO> records, long timestamp) {
    }

    public DnsService(final List<ManagedAccount> accounts, final MeterRegistry registry) {
        this.accounts = accounts;
        this.fetchFailures = Counter.builder("ptisp.fetch.failures")
                .description("PTISP record fetches that failed after retries").register(registry);
        this.recordsCreated = Counter.builder("ptisp.records.added")
                .description("DNS records created in PTISP").register(registry);
        this.recordsDeleted = Counter.builder("ptisp.records.removed")
                .description("DNS records deleted in PTISP").register(registry);
    }

    public List<String> getManagedDomains() {
        return this.accounts.stream().flatMap(acc -> acc.domains().stream()).distinct().sorted().toList();
    }

    private record FetchResult(String domain, List<ExternalDnsDTO> endpoints, PtispApiException error) {
    }

    public List<ExternalDnsDTO> getAllRecords() {
        DnsService.log.debug("Fetching all records across all configured accounts");
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            final List<Future<FetchResult>> fetches = this.accounts.stream()
                    .flatMap(acc -> acc.domains().stream()
                            .map(domain -> executor.submit(() -> {
                                try {
                                    return new FetchResult(domain, this.fetchEndpoints(acc.client(), domain), null);
                                } catch (final PtispApiException e) {
                                    return new FetchResult(domain, List.of(), e);
                                }
                            })))
                    .toList();
            final List<FetchResult> results = fetches.stream()
                    .map(DnsService::await)
                    .toList();
            int succeeded = 0;
            PtispApiException firstError = null;
            final List<ExternalDnsDTO> endpoints = new ArrayList<>();
            for (final FetchResult result : results) {
                if (result.error() != null) {
                    this.unreachableDomains.add(result.domain());
                    if (firstError == null) {
                        firstError = result.error();
                    }
                    DnsService.log.warn("Skipping unreachable domain {} while keeping healthy domains active: {}",
                            result.domain(), result.error().getMessage());
                } else {
                    this.unreachableDomains.remove(result.domain());
                    succeeded++;
                    endpoints.addAll(result.endpoints());
                }
            }
            if (succeeded == 0 && firstError != null) {
                throw firstError;
            }
            return List.copyOf(endpoints);
        }
    }

    public void createRecord(final ExternalDnsDTO endpoint) {
        this.findAccount(endpoint.dnsName()).ifPresentOrElse(acc -> {
            final String domain = acc.findBaseDomain(endpoint.dnsName()).orElseThrow();
            if (this.unreachableDomains.contains(domain)) {
                DnsService.log.warn("Skipping create for {} because {} is currently unreachable",
                        endpoint.dnsName(), domain);
                return;
            }
            final ExternalDnsDTO ptispEndpoint = this.toPtispEndpoint(endpoint, domain);
            final List<PtispDTO> existingRecords = this.fetchPtispRecords(acc.client(), domain);

            try {
                ptispEndpoint.targets().forEach(target -> {
                    if (!this.findRecords(existingRecords, ptispEndpoint.dnsName(), ptispEndpoint.recordType(),
                            target, domain).isEmpty()) {
                        DnsService.log.debug("Skipped creating {} record: {} -> {} (already exists)",
                                ptispEndpoint.recordType(), ptispEndpoint.dnsName(), target);
                        return;
                    }

                    try {
                        acc.client().addRecord(domain, PtispDTO.fromExternalDns(ptispEndpoint, target));
                        this.recordsCreated.increment();
                        DnsService.log.info("Created {} record: {} -> {} (account: {})",
                                ptispEndpoint.recordType(), ptispEndpoint.dnsName(), target,
                                acc.client().getEmail());
                    } catch (final RuntimeException e) {
                        DnsService.log.error("Failed to create {} record: {} -> {} (account: {}): {}",
                                ptispEndpoint.recordType(), ptispEndpoint.dnsName(), target,
                                acc.client().getEmail(), e.getMessage());
                        throw e;
                    }
                });
            } finally {
                this.invalidateCache(acc.client(), domain);
            }
        }, () -> DnsService.log.warn("No account configured for {}, skipping create", endpoint.dnsName()));
    }

    public void updateRecord(final ExternalDnsDTO oldEndpoint, final ExternalDnsDTO newEndpoint) {
        final List<String> toDelete = oldEndpoint.targetsMissingFrom(newEndpoint);
        final List<String> toCreate = new ArrayList<>(newEndpoint.targetsMissingFrom(oldEndpoint));

        if (!toDelete.isEmpty() || !toCreate.isEmpty()) {
            DnsService.log.info("Updating {} record: {} (removing: {}, adding: {})",
                    newEndpoint.recordType(), oldEndpoint.dnsName(), toDelete, toCreate);
        }

        if (!toDelete.isEmpty()) {
            this.removeOrReplaceTargets(oldEndpoint, newEndpoint, toDelete, toCreate);
        }
        if (!toCreate.isEmpty()) {
            this.createRecord(ExternalDnsDTO.of(newEndpoint.dnsName(), toCreate, newEndpoint.recordType(),
                    newEndpoint.ttl()));
        }
    }

    public void deleteRecord(final ExternalDnsDTO endpoint) {
        this.findAccount(endpoint.dnsName()).ifPresentOrElse(acc -> {
            final String domain = acc.findBaseDomain(endpoint.dnsName()).orElseThrow();
            if (this.unreachableDomains.contains(domain)) {
                DnsService.log.warn("Skipping delete for {} because {} is currently unreachable",
                        endpoint.dnsName(), domain);
                return;
            }
            final ExternalDnsDTO ptispEndpoint = this.toPtispEndpoint(endpoint, domain);

            try {
                ptispEndpoint.targets().forEach(target -> this.deleteTarget(acc.client(), domain, ptispEndpoint,
                        target));
            } finally {
                this.invalidateCache(acc.client(), domain);
            }
        }, () -> DnsService.log.warn("No account configured for {}, skipping delete",
                endpoint.dnsName()));
    }

    private void removeOrReplaceTargets(final ExternalDnsDTO oldEndpoint, final ExternalDnsDTO newEndpoint,
            final List<String> toDelete, final List<String> remainingToCreate) {
        this.findAccount(oldEndpoint.dnsName()).ifPresentOrElse(acc -> {
            final String domain = acc.findBaseDomain(oldEndpoint.dnsName()).orElseThrow();
            if (this.unreachableDomains.contains(domain)) {
                DnsService.log.warn("Skipping update for {} because {} is currently unreachable",
                        oldEndpoint.dnsName(), domain);
                remainingToCreate.clear();
                return;
            }
            final ExternalDnsDTO ptispOld = this.toPtispEndpoint(oldEndpoint, domain);
            final ExternalDnsDTO ptispNew = this.toPtispEndpoint(newEndpoint, domain);

            try {
                for (final String target : toDelete) {
                    this.deleteOrEditTarget(acc.client(), domain, ptispOld, ptispNew, newEndpoint, target,
                            remainingToCreate);
                }
            } finally {
                this.invalidateCache(acc.client(), domain);
            }
        }, () -> {
            DnsService.log.warn("No account configured for {}, skipping update", oldEndpoint.dnsName());
            remainingToCreate.clear();
        });
    }

    private void deleteOrEditTarget(final PtispClient client, final String domain, final ExternalDnsDTO ptispOld,
            final ExternalDnsDTO ptispNew, final ExternalDnsDTO newEndpoint, final String target,
            final List<String> remainingToCreate) {
        List<PtispDTO> matches = this.findRecords(this.loadPtispRecords(client, domain), ptispOld.dnsName(),
                ptispOld.recordType(), target, domain);

        if (matches.isEmpty()) {
            DnsService.log.warn("Skipped deleting {} record: {} -> {} (not found in PTISP)",
                    ptispOld.recordType(), ptispOld.dnsName(), target);
            return;
        }

        for (int remaining = matches.size(); remaining > 0 && !matches.isEmpty(); remaining--) {
            final PtispDTO match = matches.get(0);
            if (match.isProtected()) {
                final boolean fromCreate = !remainingToCreate.isEmpty();
                final String replacement = fromCreate
                        ? remainingToCreate.remove(0)
                        : (newEndpoint.targets().isEmpty() ? null : newEndpoint.targets().get(0));
                if (replacement == null) {
                    this.deleteLine(client, domain, ptispOld, target, match.line());
                } else {
                    final PtispDTO payload = PtispDTO.fromExternalDns(ptispNew, replacement);
                    try {
                        client.editRecord(domain, match.line(), payload);
                    } catch (final RuntimeException e) {
                        DnsService.log.error("Failed to edit {} record line {}: {} -> {} (account: {}): {}",
                                ptispNew.recordType(), match.line(), ptispNew.dnsName(), replacement,
                                client.getEmail(), e.getMessage());
                        throw e;
                    }
                    DnsService.log.info("Edited protected {} record line {}: {} -> {} -> {} (account: {})",
                            ptispNew.recordType(), match.line(), ptispNew.dnsName(), target, replacement,
                            client.getEmail());
                    if (!fromCreate) {
                        this.deleteUnprotectedDuplicate(client, domain, ptispNew, replacement);
                    }
                }
            } else {
                this.deleteLine(client, domain, ptispOld, target, match.line());
            }

            if (remaining > 1) {
                matches = this.findRecords(this.loadPtispRecords(client, domain), ptispOld.dnsName(),
                        ptispOld.recordType(), target, domain);
            }
        }
    }

    private void deleteUnprotectedDuplicate(final PtispClient client, final String domain,
            final ExternalDnsDTO endpoint, final String target) {
        this.findRecords(this.loadPtispRecords(client, domain), endpoint.dnsName(), endpoint.recordType(), target,
                domain).stream()
                .filter(r -> !r.isProtected())
                .findFirst()
                .ifPresent(dup -> this.deleteLine(client, domain, endpoint, target, dup.line()));
    }

    private void deleteTarget(final PtispClient client, final String domain, final ExternalDnsDTO endpoint,
            final String target) {
        List<PtispDTO> matches = this.findRecords(this.loadPtispRecords(client, domain), endpoint.dnsName(),
                endpoint.recordType(), target, domain);

        if (matches.isEmpty()) {
            DnsService.log.warn("Skipped deleting {} record: {} -> {} (not found in PTISP)",
                    endpoint.recordType(), endpoint.dnsName(), target);
            return;
        }

        for (int remaining = matches.size(); remaining > 0 && !matches.isEmpty(); remaining--) {
            this.deleteLine(client, domain, endpoint, target, matches.get(0).line());

            if (remaining > 1) {
                matches = this.findRecords(this.loadPtispRecords(client, domain), endpoint.dnsName(),
                        endpoint.recordType(), target, domain);
            }
        }
    }

    private void deleteLine(final PtispClient client, final String domain, final ExternalDnsDTO endpoint,
            final String target, final String lineId) {
        try {
            client.deleteRecord(domain, lineId);
        } catch (final RuntimeException e) {
            DnsService.log.error("Failed to delete {} record: {} -> {} (account: {}): {}",
                    endpoint.recordType(), endpoint.dnsName(), target, client.getEmail(), e.getMessage());
            throw e;
        }
        this.recordsDeleted.increment();
        DnsService.log.info("Deleted {} record: {} -> {} (account: {})",
                endpoint.recordType(), endpoint.dnsName(), target, client.getEmail());
    }

    public int getAccountCount() {
        return this.accounts.size();
    }

    public int countUnreachableAccounts() {
        return (int) this.accounts.stream()
                .filter(acc -> !acc.domains().isEmpty())
                .filter(acc -> {
                    try {
                        this.fetchPtispRecords(acc.client(), acc.domains().get(0));
                        return false;
                    } catch (final PtispApiException e) {
                        return true;
                    }
                })
                .count();
    }

    private ExternalDnsDTO toPtispEndpoint(final ExternalDnsDTO endpoint, final String domain) {
        if (!"TXT".equals(endpoint.recordType())) {
            return endpoint;
        }
        final String ptispName = DnsUtils.toPtispTxtName(endpoint.dnsName(), domain);
        return ptispName.equals(endpoint.dnsName())
                ? endpoint
                : ExternalDnsDTO.of(ptispName, endpoint.targets(), endpoint.recordType(), endpoint.ttl());
    }

    private PtispDTO fromPtispRecord(final PtispDTO record, final String domain) {
        if (!"TXT".equals(record.type())) {
            return record;
        }
        final String name = DnsUtils.removeTrailingDot(record.name());
        final String translated = DnsUtils.fromPtispTxtName(name, domain);
        return translated.equals(name)
                ? record
                : new PtispDTO(record.line(), DnsUtils.ensureTrailingDot(translated), record.type(),
                        record.recordClass(), record.ttl(), record.address(), record.cname(), record.txtdata(),
                        record.cannotDelete());
    }

    private List<ExternalDnsDTO> fetchEndpoints(final PtispClient client, final String domain) {
        DnsService.log.debug("Fetching records for domain: {} (account: {})", domain, client.getEmail());
        final List<PtispDTO> records = this.fetchPtispRecords(client, domain);

        final Map<String, List<PtispDTO>> grouped = records.stream()
                .filter(r -> WebhookConstants.SUPPORTED_RECORD_TYPES.contains(r.type()))
                .map(r -> this.fromPtispRecord(r, domain))
                .collect(Collectors
                        .groupingBy(r -> DnsUtils.removeTrailingDot(r.name()).toLowerCase() + ":" + r.type()));

        final List<ExternalDnsDTO> endpoints = grouped.values().stream()
                .map(this::mergeRecordsToEndpoint)
                .toList();

        if (DnsService.log.isTraceEnabled()) {
            endpoints.forEach(ep -> DnsService.log.trace("Returning endpoint to ExternalDNS: {} [{}] with targets {}",
                    ep.dnsName(), ep.recordType(), ep.targets()));
        }

        return endpoints;
    }

    private static <T> T await(final Future<T> future) {
        try {
            return future.get();
        } catch (final ExecutionException e) {
            if (e.getCause() instanceof final RuntimeException cause) {
                throw cause;
            }
            throw new PtispApiException("Unable to read current DNS state", e.getCause());
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new PtispApiException("Interrupted while reading current DNS state", e);
        }
    }

    private List<PtispDTO> fetchPtispRecords(final PtispClient client, final String domain) {
        final String cacheKey = client.getEmail() + ":" + domain;
        final long now = System.currentTimeMillis();
        final CacheEntry cached = this.recordsCache.get(cacheKey);

        if (cached != null && (now - cached.timestamp()) < DnsService.CACHE_TTL_MS) {
            DnsService.log.debug("Cache hit for domain: {} (account: {})", domain, client.getEmail());
            return cached.records();
        }

        final List<PtispDTO> records = this.loadPtispRecords(client, domain);
        this.recordsCache.put(cacheKey, new CacheEntry(records, now));
        return records;
    }

    private List<PtispDTO> loadPtispRecords(final PtispClient client, final String domain) {
        try {
            final PtispDTO.ListResponse response = client.listRecords(domain)
                    .orElseThrow(() -> new PtispApiException("PTISP returned no body listing " + domain));

            if (!response.isOk()) {
                throw new PtispApiException("PTISP returned '" + response.describe() + "' listing " + domain);
            }

            final List<PtispDTO> records = response.records().stream()
                    .filter(Objects::nonNull)
                    .toList();

            if (DnsService.log.isTraceEnabled()) {
                DnsService.log.trace("PTISP raw records for {}: {}", domain, records.size());
            }

            return records;
        } catch (final Exception e) {
            this.fetchFailures.increment();
            DnsService.log.error("Failed to fetch records for {} (account: {}): {}",
                    domain, client.getEmail(), e.getMessage());
            throw new PtispApiException("Unable to read current DNS state for " + domain
                    + "; refusing to report a partial view to ExternalDNS", e);
        }
    }

    private void invalidateCache(final PtispClient client, final String domain) {
        this.recordsCache.remove(client.getEmail() + ":" + domain);
    }

    private ExternalDnsDTO mergeRecordsToEndpoint(final List<PtispDTO> records) {
        final PtispDTO first = records.get(0);
        final String dnsName = DnsUtils.removeTrailingDot(first.name());

        if (DnsService.log.isTraceEnabled()) {
            DnsService.log.trace("Merging {} records for {}", records.size(), dnsName);
            records.forEach(r -> DnsService.log.trace("  Record: type={}, target={}", r.type(), r.getDnsTarget()));
        }

        final List<String> targets = records.stream()
                .map(PtispDTO::getDnsTarget)
                .distinct()
                .sorted()
                .toList();

        return ExternalDnsDTO.of(
                dnsName,
                targets,
                first.type(),
                first.ttl());
    }

    private Optional<ManagedAccount> findAccount(final String dnsName) {
        return this.accounts.stream().filter(acc -> acc.matches(dnsName)).findFirst();
    }

    private List<PtispDTO> findRecords(final List<PtispDTO> records, final String dnsName, final String type,
            final String target, final String domain) {
        return records.stream()
                .filter(r -> {
                    final boolean typeMatch = type.equals(r.type());
                    final String ptispName = DnsUtils.removeTrailingDot(r.name());
                    final boolean nameMatch = dnsName.equalsIgnoreCase(ptispName)
                            || ("TXT".equals(type) && DnsUtils.fromPtispTxtName(dnsName, domain).equalsIgnoreCase(
                                    DnsUtils.fromPtispTxtName(ptispName, domain)));

                    String normalizedTarget = target;
                    if ("TXT".equals(type)) {
                        normalizedTarget = DnsUtils.removeQuotes(target);
                    }

                    String ptispTarget = r.getDnsTarget();
                    if ("TXT".equals(r.type())) {
                        ptispTarget = DnsUtils.removeQuotes(r.getDnsTarget());
                    }

                    final boolean targetMatch = Objects.equals(normalizedTarget, ptispTarget);

                    if (DnsService.log.isTraceEnabled() && nameMatch && typeMatch) {
                        DnsService.log.trace("Comparing: name({}=={})={}, type({}=={})={}, target({}=={})={}",
                                dnsName, ptispName, nameMatch,
                                type, r.type(), typeMatch,
                                normalizedTarget, ptispTarget, targetMatch);
                    }

                    return typeMatch && nameMatch && targetMatch;
                })
                .toList();
    }
}
