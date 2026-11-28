package com.fraguinha.externaldns.ptisp.service;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;

import com.fraguinha.externaldns.ptisp.client.PtispClient;
import com.fraguinha.externaldns.ptisp.exception.PtispApiException;
import com.fraguinha.externaldns.ptisp.exception.UnsupportedRecordTypeException;
import com.fraguinha.externaldns.ptisp.model.ExternalDnsDTO;
import com.fraguinha.externaldns.ptisp.model.ManagedAccount;
import com.fraguinha.externaldns.ptisp.model.PtispDTO;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

@ExtendWith(MockitoExtension.class)
class DnsServiceTest {

    @Mock
    private PtispClient client;

    private DnsService dnsService;

    @BeforeEach
    void setUp() {
        final ManagedAccount account = new ManagedAccount(List.of("example.com"), this.client);
        this.dnsService = new DnsService(List.of(account), new SimpleMeterRegistry());
    }

    @Test
    void getAllRecordsMergesTargets() {
        final PtispDTO r1 = new PtispDTO("1", "test.example.com.", "A", "IN", 300L, "1.1.1.1", "", "");
        final PtispDTO r2 = new PtispDTO("2", "test.example.com.", "A", "IN", 300L, "2.2.2.2", "", "");
        final PtispDTO owner = new PtispDTO("3", "_edns.a-test.example.com.", "TXT", "IN", 300L, null, null,
                "\"heritage=external-dns\"");
        Mockito.when(this.client.listRecords("example.com"))
                .thenReturn(Optional.of(new PtispDTO.ListResponse("ok", List.of(r1, r2, owner))));

        final List<ExternalDnsDTO> results = this.dnsService.getAllRecords();

        final ExternalDnsDTO ep = results.stream()
                .filter(e -> "A".equals(e.recordType()))
                .findFirst().orElseThrow();
        Assertions.assertEquals("test.example.com", ep.dnsName());
        Assertions.assertEquals(2, ep.targets().size());
        Assertions.assertTrue(ep.targets().contains("1.1.1.1"));
        Assertions.assertTrue(ep.targets().contains("2.2.2.2"));
    }

    @Test
    void getAllRecordsReturnsUnownedAddressRecords() {
        final PtispDTO parking = new PtispDTO("1", "example.com.", "A", "IN", 300L, "109.71.47.21", "", "");
        Mockito.when(this.client.listRecords("example.com"))
                .thenReturn(Optional.of(new PtispDTO.ListResponse("ok", List.of(parking))));

        final List<ExternalDnsDTO> results = this.dnsService.getAllRecords();

        Assertions.assertEquals(List.of(ExternalDnsDTO.of("example.com", List.of("109.71.47.21"), "A", 300L)),
                results);
    }

    @Test
    void getAllRecordsKeepsAccountAndDomainOrder() {
        final PtispClient other = Mockito.mock(PtispClient.class);
        Mockito.when(this.client.listRecords("b.com")).thenReturn(Optional.of(new PtispDTO.ListResponse("ok",
                List.of(new PtispDTO("1", "b.com.", "A", "IN", 300L, "2.2.2.2", "", "")))));
        Mockito.when(this.client.listRecords("a.com")).thenReturn(Optional.of(new PtispDTO.ListResponse("ok",
                List.of(new PtispDTO("1", "a.com.", "A", "IN", 300L, "1.1.1.1", "", "")))));
        Mockito.when(other.listRecords("c.com")).thenReturn(Optional.of(new PtispDTO.ListResponse("ok",
                List.of(new PtispDTO("1", "c.com.", "A", "IN", 300L, "3.3.3.3", "", "")))));
        final DnsService service = new DnsService(List.of(
                new ManagedAccount(List.of("b.com", "a.com"), this.client),
                new ManagedAccount(List.of("c.com"), other)), new SimpleMeterRegistry());

        Assertions.assertEquals(List.of("b.com", "a.com", "c.com"),
                service.getAllRecords().stream().map(ExternalDnsDTO::dnsName).toList());
    }

    @Test
    void getAllRecordsKeepsOwnedApexAddressRecord() {
        final PtispDTO a = new PtispDTO("1", "example.com.", "A", "IN", 300L, "1.1.1.1", "", "");
        final PtispDTO owner = new PtispDTO("2", "_edns.a.example.com.", "TXT", "IN", 300L, null, null,
                "\"heritage=external-dns,external-dns/owner=k8s-cluster\"");
        Mockito.when(this.client.listRecords("example.com"))
                .thenReturn(Optional.of(new PtispDTO.ListResponse("ok", List.of(a, owner))));

        final List<ExternalDnsDTO> results = this.dnsService.getAllRecords();

        Assertions.assertTrue(results.stream()
                .anyMatch(e -> "A".equals(e.recordType()) && e.targets().contains("1.1.1.1")));
    }

    @Test
    void getAllRecordsHandlesTxtWithQuotes() {
        final PtispDTO r1 = new PtispDTO("1", "test.example.com.", "TXT", "IN", 300L, null, null, "\"v=spf1\"");
        Mockito.when(this.client.listRecords("example.com"))
                .thenReturn(Optional.of(new PtispDTO.ListResponse("ok", List.of(r1))));

        final List<ExternalDnsDTO> results = this.dnsService.getAllRecords();

        Assertions.assertEquals(1, results.size());
        Assertions.assertEquals(List.of("\"v=spf1\""), results.get(0).targets());
    }

    @Test
    void deleteRecordMatchesTxtWithOrWithoutQuotes() {
        final PtispDTO existing = new PtispDTO("line123", "test.example.com.", "TXT", "IN", 300L, null, null, "\"v=spf1\"");
        Mockito.when(this.client.listRecords("example.com"))
                .thenReturn(Optional.of(new PtispDTO.ListResponse("ok", List.of(existing))));

        final ExternalDnsDTO ep = ExternalDnsDTO.of("test.example.com", List.of("v=spf1"), "TXT", 300L);
        this.dnsService.deleteRecord(ep);

        Mockito.verify(this.client).deleteRecord("example.com", "line123");
    }

    @Test
    void createRecordSkipsExisting() {
        final PtispDTO existing = new PtispDTO("1", "test.example.com.", "A", "IN", 300L, "1.1.1.1", "", "");
        Mockito.when(this.client.listRecords("example.com"))
                .thenReturn(Optional.of(new PtispDTO.ListResponse("ok", List.of(existing))));

        final ExternalDnsDTO ep = ExternalDnsDTO.of("test.example.com", List.of("1.1.1.1"), "A", 300L);
        this.dnsService.createRecord(ep);

        Mockito.verify(this.client, Mockito.never()).addRecord(ArgumentMatchers.eq("example.com"), ArgumentMatchers.any());
    }

    @Test
    void createRecordAddsNew() {
        Mockito.when(this.client.listRecords("example.com")).thenReturn(Optional.of(new PtispDTO.ListResponse("ok", List.of())));

        final ExternalDnsDTO ep = ExternalDnsDTO.of("new.example.com", List.of("1.1.1.1"), "A", 300L);
        this.dnsService.createRecord(ep);

        Mockito.verify(this.client).addRecord(ArgumentMatchers.eq("example.com"), ArgumentMatchers.any());
    }

    @Test
    void deleteRecordFindsCorrectLine() {
        final PtispDTO existing = new PtispDTO("line123", "test.example.com.", "A", "IN", 300L, "1.1.1.1", "", "");
        Mockito.when(this.client.listRecords("example.com"))
                .thenReturn(Optional.of(new PtispDTO.ListResponse("ok", List.of(existing))));

        final ExternalDnsDTO ep = ExternalDnsDTO.of("test.example.com", List.of("1.1.1.1"), "A", 300L);
        this.dnsService.deleteRecord(ep);

        Mockito.verify(this.client).deleteRecord("example.com", "line123");
    }

    @Test
    void deleteRecordResolvesLineAgainBeforeEachDelete() {
        final PtispDTO first = new PtispDTO("5", "test.example.com.", "A", "IN", 300L, "1.1.1.1", "", "");
        final PtispDTO second = new PtispDTO("6", "test.example.com.", "A", "IN", 300L, "2.2.2.2", "", "");
        final PtispDTO shifted = new PtispDTO("5", "test.example.com.", "A", "IN", 300L, "2.2.2.2", "", "");
        Mockito.when(this.client.listRecords("example.com"))
                .thenReturn(Optional.of(new PtispDTO.ListResponse("ok", List.of(first, second))))
                .thenReturn(Optional.of(new PtispDTO.ListResponse("ok", List.of(shifted))));

        this.dnsService.deleteRecord(
                ExternalDnsDTO.of("test.example.com", List.of("1.1.1.1", "2.2.2.2"), "A", 300L));

        Mockito.verify(this.client, Mockito.times(2)).deleteRecord("example.com", "5");
        Mockito.verify(this.client, Mockito.never()).deleteRecord("example.com", "6");
    }

    @Test
    void deleteRecordRemovesDuplicateTargetsUsingFreshLines() {
        final PtispDTO first = new PtispDTO("5", "test.example.com.", "A", "IN", 300L, "1.1.1.1", "", "");
        final PtispDTO duplicate = new PtispDTO("6", "test.example.com.", "A", "IN", 300L, "1.1.1.1", "", "");
        final PtispDTO shifted = new PtispDTO("5", "test.example.com.", "A", "IN", 300L, "1.1.1.1", "", "");
        Mockito.when(this.client.listRecords("example.com"))
                .thenReturn(Optional.of(new PtispDTO.ListResponse("ok", List.of(first, duplicate))))
                .thenReturn(Optional.of(new PtispDTO.ListResponse("ok", List.of(shifted))));

        this.dnsService.deleteRecord(ExternalDnsDTO.of("test.example.com", List.of("1.1.1.1"), "A", 300L));

        Mockito.verify(this.client, Mockito.times(2)).deleteRecord("example.com", "5");
        Mockito.verify(this.client, Mockito.times(2)).listRecords("example.com");
    }

    @Test
    void deleteRecordStopsWhenPtispKeepsReportingTheRecord() {
        final PtispDTO existing = new PtispDTO("5", "test.example.com.", "A", "IN", 300L, "1.1.1.1", "", "");
        Mockito.when(this.client.listRecords("example.com"))
                .thenReturn(Optional.of(new PtispDTO.ListResponse("ok", List.of(existing))));

        this.dnsService.deleteRecord(ExternalDnsDTO.of("test.example.com", List.of("1.1.1.1"), "A", 300L));

        Mockito.verify(this.client, Mockito.times(1)).deleteRecord("example.com", "5");
    }

    @Test
    void deleteRecordIgnoresCachedListing() {
        final PtispDTO stale = new PtispDTO("5", "test.example.com.", "A", "IN", 300L, "1.1.1.1", "", "");
        final PtispDTO current = new PtispDTO("9", "test.example.com.", "A", "IN", 300L, "1.1.1.1", "", "");
        Mockito.when(this.client.listRecords("example.com"))
                .thenReturn(Optional.of(new PtispDTO.ListResponse("ok", List.of(stale))))
                .thenReturn(Optional.of(new PtispDTO.ListResponse("ok", List.of(current))));
        this.dnsService.getAllRecords();

        this.dnsService.deleteRecord(ExternalDnsDTO.of("test.example.com", List.of("1.1.1.1"), "A", 300L));

        Mockito.verify(this.client).deleteRecord("example.com", "9");
        Mockito.verify(this.client, Mockito.never()).deleteRecord("example.com", "5");
    }

    @Test
    void updateRecordDeletesAndCreates() {
        final PtispDTO existing = new PtispDTO("line123", "test.example.com.", "A", "IN", 300L, "1.1.1.1", "", "");
        Mockito.when(this.client.listRecords("example.com"))
                .thenReturn(Optional.of(new PtispDTO.ListResponse("ok", List.of(existing))));

        final ExternalDnsDTO oldEp = ExternalDnsDTO.of("test.example.com", List.of("1.1.1.1"), "A", 300L);
        final ExternalDnsDTO newEp = ExternalDnsDTO.of("test.example.com", List.of("2.2.2.2"), "A", 300L);

        this.dnsService.updateRecord(oldEp, newEp);

        Mockito.verify(this.client).deleteRecord("example.com", "line123");
        Mockito.verify(this.client).addRecord(ArgumentMatchers.eq("example.com"), ArgumentMatchers.any());
    }

    @Test
    void updateRecordEditsProtectedApexRecordWithNewTarget() {
        final PtispDTO protectedMain = new PtispDTO("28", "example.com.", "A", "IN", 300L, "1.1.1.1", "", "", true);
        final PtispDTO extraOld = new PtispDTO("30", "example.com.", "A", "IN", 300L, "2.2.2.2", "", "");
        final PtispDTO kept = new PtispDTO("31", "example.com.", "A", "IN", 300L, "3.3.3.3", "", "");
        Mockito.when(this.client.listRecords("example.com"))
                .thenReturn(Optional.of(new PtispDTO.ListResponse("ok", List.of(protectedMain, extraOld, kept))));

        final ExternalDnsDTO oldEp = ExternalDnsDTO.of("example.com", List.of("1.1.1.1", "2.2.2.2", "3.3.3.3"), "A",
                300L);
        final ExternalDnsDTO newEp = ExternalDnsDTO.of("example.com", List.of("3.3.3.3", "4.4.4.4"), "A", 300L);

        this.dnsService.updateRecord(oldEp, newEp);

        Mockito.verify(this.client).editRecord(
                ArgumentMatchers.eq("example.com"),
                ArgumentMatchers.eq("28"),
                ArgumentMatchers.argThat(dto -> "4.4.4.4".equals(dto.address()) && "example.com.".equals(dto.name())));
        Mockito.verify(this.client).deleteRecord("example.com", "30");
        Mockito.verify(this.client, Mockito.never()).deleteRecord("example.com", "28");
        Mockito.verify(this.client, Mockito.never()).addRecord(ArgumentMatchers.any(), ArgumentMatchers.any());
    }

    @Test
    void updateRecordEditsProtectedRecordToSurvivingTargetAndRemovesDuplicate() {
        final PtispDTO protectedMain = new PtispDTO("28", "example.com.", "A", "IN", 300L, "1.1.1.1", "", "", true);
        final PtispDTO kept = new PtispDTO("31", "example.com.", "A", "IN", 300L, "3.3.3.3", "", "");
        final PtispDTO updatedMain = new PtispDTO("28", "example.com.", "A", "IN", 300L, "3.3.3.3", "", "", true);
        Mockito.when(this.client.listRecords("example.com"))
                .thenReturn(Optional.of(new PtispDTO.ListResponse("ok", List.of(protectedMain, kept))))
                .thenReturn(Optional.of(new PtispDTO.ListResponse("ok", List.of(updatedMain, kept))));

        final ExternalDnsDTO oldEp = ExternalDnsDTO.of("example.com", List.of("1.1.1.1", "3.3.3.3"), "A", 300L);
        final ExternalDnsDTO newEp = ExternalDnsDTO.of("example.com", List.of("3.3.3.3"), "A", 300L);

        this.dnsService.updateRecord(oldEp, newEp);

        Mockito.verify(this.client).editRecord(
                ArgumentMatchers.eq("example.com"),
                ArgumentMatchers.eq("28"),
                ArgumentMatchers.argThat(dto -> "3.3.3.3".equals(dto.address())));
        Mockito.verify(this.client).deleteRecord("example.com", "31");
        Mockito.verify(this.client, Mockito.never()).deleteRecord("example.com", "28");
    }

    @Test
    void updateRecordEditsProtectedRecordInPlaceWhenOnlyTtlChanges() {
        final PtispDTO protectedMain = new PtispDTO("28", "example.com.", "A", "IN", 300L, "1.1.1.1", "", "", true);
        Mockito.when(this.client.listRecords("example.com"))
                .thenReturn(Optional.of(new PtispDTO.ListResponse("ok", List.of(protectedMain))));

        this.dnsService.updateRecord(
                ExternalDnsDTO.of("example.com", List.of("1.1.1.1"), "A", 300L),
                ExternalDnsDTO.of("example.com", List.of("1.1.1.1"), "A", 60L));

        Mockito.verify(this.client).editRecord(
                ArgumentMatchers.eq("example.com"),
                ArgumentMatchers.eq("28"),
                ArgumentMatchers.argThat(dto -> "1.1.1.1".equals(dto.address()) && dto.ttl() == 60L));
        Mockito.verify(this.client, Mockito.never()).deleteRecord(ArgumentMatchers.any(), ArgumentMatchers.any());
        Mockito.verify(this.client, Mockito.never()).addRecord(ArgumentMatchers.any(), ArgumentMatchers.any());
    }

    @Test
    void updateRecordIsNoOpWhenTargetsUnchanged() {
        final ExternalDnsDTO ep = ExternalDnsDTO.of("test.example.com", List.of("1.1.1.1"), "A", 300L);
        this.dnsService.updateRecord(ep, ep);

        Mockito.verify(this.client, Mockito.never()).deleteRecord(ArgumentMatchers.any(), ArgumentMatchers.any());
        Mockito.verify(this.client, Mockito.never()).addRecord(ArgumentMatchers.any(), ArgumentMatchers.any());
    }

    @Test
    void getAllRecordsFiltersMxRecords() {
        final PtispDTO mx = new PtispDTO("1", "test.example.com.", "MX", "IN", 300L, "mail.example.com", "", "");
        final PtispDTO a = new PtispDTO("2", "test.example.com.", "A", "IN", 300L, "1.1.1.1", "", "");
        final PtispDTO owner = new PtispDTO("3", "_edns.a-test.example.com.", "TXT", "IN", 300L, null, null,
                "\"heritage=external-dns\"");
        Mockito.when(this.client.listRecords("example.com"))
                .thenReturn(Optional.of(new PtispDTO.ListResponse("ok", List.of(mx, a, owner))));

        final List<ExternalDnsDTO> results = this.dnsService.getAllRecords();

        Assertions.assertTrue(results.stream().anyMatch(e -> "A".equals(e.recordType())));
        Assertions.assertTrue(results.stream().noneMatch(e -> "MX".equals(e.recordType())));
    }

    @Test
    void getAllRecordsFailsLoudlyOnApiFailure() {
        Mockito.when(this.client.listRecords("example.com")).thenThrow(new RuntimeException("connection refused"));

        Assertions.assertThrows(PtispApiException.class, () -> this.dnsService.getAllRecords());
    }

    @Test
    void getAllRecordsFailsLoudlyWhenResultNotOk() {
        Mockito.when(this.client.listRecords("example.com"))
                .thenReturn(Optional.of(new PtispDTO.ListResponse("error", List.of(
                        new PtispDTO("1", "test.example.com.", "A", "IN", 300L, "1.1.1.1", "", "")))));

        Assertions.assertThrows(PtispApiException.class, () -> this.dnsService.getAllRecords());
    }

    @Test
    void getAllRecordsFailsLoudlyWhenBodyMissing() {
        Mockito.when(this.client.listRecords("example.com")).thenReturn(Optional.empty());

        Assertions.assertThrows(PtispApiException.class, () -> this.dnsService.getAllRecords());
    }

    @Test
    void getAllRecordsSkipsFailingDomainAndSkipsWritesForIt() {
        final PtispClient healthy = Mockito.mock(PtispClient.class);
        Mockito.when(healthy.listRecords("healthy.com"))
                .thenReturn(Optional.of(new PtispDTO.ListResponse("ok", List.of(
                        new PtispDTO("1", "a.healthy.com.", "A", "IN", 300L, "1.1.1.1", "", "")))));
        Mockito.when(this.client.listRecords("example.com")).thenThrow(new RuntimeException("boom"));

        final DnsService service = new DnsService(List.of(
                new ManagedAccount(List.of("healthy.com"), healthy),
                new ManagedAccount(List.of("example.com"), this.client)), new SimpleMeterRegistry());

        final List<ExternalDnsDTO> records = service.getAllRecords();
        Assertions.assertEquals(1, records.size());
        Assertions.assertEquals("a.healthy.com", records.get(0).dnsName());

        final ExternalDnsDTO failingCreate = ExternalDnsDTO.of("b.example.com", List.of("2.2.2.2"), "A", 300L);
        Assertions.assertDoesNotThrow(() -> service.createRecord(failingCreate));
        Mockito.verify(this.client, Mockito.never()).addRecord(ArgumentMatchers.any(), ArgumentMatchers.any());
        Mockito.verify(this.client, Mockito.times(1)).listRecords("example.com");

        final ExternalDnsDTO healthyCreate = ExternalDnsDTO.of("b.healthy.com", List.of("2.2.2.2"), "A", 300L);
        Assertions.assertDoesNotThrow(() -> service.createRecord(healthyCreate));
        Mockito.verify(healthy, Mockito.times(1)).addRecord(ArgumentMatchers.eq("healthy.com"), ArgumentMatchers.any());
    }

    @Test
    void getManagedDomainsListsEveryConfiguredDomain() {
        final PtispClient other = Mockito.mock(PtispClient.class);
        final DnsService service = new DnsService(List.of(
                new ManagedAccount(List.of("b.com", "a.com"), this.client),
                new ManagedAccount(List.of("a.com", "c.com"), other)), new SimpleMeterRegistry());

        Assertions.assertEquals(List.of("a.com", "b.com", "c.com"), service.getManagedDomains());
    }

    @Test
    void updateRecordRecreatesTargetWhenOnlyTtlChanges() {
            final PtispDTO existing = new PtispDTO("7", "test.example.com.", "A", "IN", 300L, "1.1.1.1", "", "");
            final PtispDTO owner = new PtispDTO("8", "_edns.a-test.example.com.", "TXT", "IN", 300L, null, null,
                            "\"heritage=external-dns\"");
            Mockito.when(this.client.listRecords("example.com"))
                            .thenReturn(Optional.of(new PtispDTO.ListResponse("ok", List.of(existing, owner))))
                            .thenReturn(Optional.of(new PtispDTO.ListResponse("ok", List.of(owner))));

            this.dnsService.updateRecord(
                            ExternalDnsDTO.of("test.example.com", List.of("1.1.1.1"), "A", 300L),
                            ExternalDnsDTO.of("test.example.com", List.of("1.1.1.1"), "A", 60L));

            Mockito.verify(this.client).deleteRecord("example.com", "7");
            Mockito.verify(this.client).addRecord(ArgumentMatchers.eq("example.com"),
                            ArgumentMatchers.argThat(r -> r.ttl() == 60L));
    }

    @Test
    void updateRecordDoesNothingWhenTargetsAndTtlUnchanged() {
            this.dnsService.updateRecord(
                            ExternalDnsDTO.of("test.example.com", List.of("1.1.1.1"), "A", 300L),
                            ExternalDnsDTO.of("test.example.com", List.of("1.1.1.1"), "A", 300L));

            Mockito.verifyNoInteractions(this.client);
    }

    @Test
    void createRecordSkipsWhenNoAccountConfigured() {
        final ExternalDnsDTO ep = ExternalDnsDTO.of("unknown.net", List.of("1.1.1.1"), "A", 300L);
        this.dnsService.createRecord(ep);

        Mockito.verify(this.client, Mockito.never()).addRecord(ArgumentMatchers.any(), ArgumentMatchers.any());
    }

    @Test
    void deleteRecordSkipsWhenNoAccountConfigured() {
        final ExternalDnsDTO ep = ExternalDnsDTO.of("unknown.net", List.of("1.1.1.1"), "A", 300L);
        this.dnsService.deleteRecord(ep);

        Mockito.verify(this.client, Mockito.never()).deleteRecord(ArgumentMatchers.any(), ArgumentMatchers.any());
    }

    @Test
    void deleteRecordSkipsWhenNotFound() {
        Mockito.when(this.client.listRecords("example.com"))
                .thenReturn(Optional.of(new PtispDTO.ListResponse("ok", List.of())));

        final ExternalDnsDTO ep = ExternalDnsDTO.of("missing.example.com", List.of("1.1.1.1"), "A", 300L);
        this.dnsService.deleteRecord(ep);

        Mockito.verify(this.client, Mockito.never()).deleteRecord(ArgumentMatchers.any(), ArgumentMatchers.any());
    }

    @Test
    void createRecordTranslatesApexRegistryTxtName() {
        Mockito.when(this.client.listRecords("example.com"))
                .thenReturn(Optional.of(new PtispDTO.ListResponse("ok", List.of())));

        final ExternalDnsDTO ep = ExternalDnsDTO.of("_edns.a-example.com", List.of("heritage=external-dns"), "TXT",
                300L);
        this.dnsService.createRecord(ep);

        Mockito.verify(this.client).addRecord(
                ArgumentMatchers.eq("example.com"),
                ArgumentMatchers.argThat(dto -> "_edns.a.example.com.".equals(dto.name())));
    }

    @Test
    void deleteRecordFindsPtispEncodedApexTxt() {
        final PtispDTO existing = new PtispDTO("line99", "_edns.a.example.com.", "TXT", "IN", 300L, null, null,
                "\"heritage=external-dns\"");
        Mockito.when(this.client.listRecords("example.com"))
                .thenReturn(Optional.of(new PtispDTO.ListResponse("ok", List.of(existing))));

        final ExternalDnsDTO ep = ExternalDnsDTO.of("_edns.a-example.com", List.of("heritage=external-dns"), "TXT",
                300L);
        this.dnsService.deleteRecord(ep);

        Mockito.verify(this.client).deleteRecord("example.com", "line99");
    }

    @Test
    void deleteRecordFindsPtispEncodedSubdomainTxt() {
        final PtispDTO existing = new PtispDTO("line88", "_edns.a-www.example.com.", "TXT", "IN", 300L, null, null,
                "\"heritage=external-dns\"");
        Mockito.when(this.client.listRecords("example.com"))
                .thenReturn(Optional.of(new PtispDTO.ListResponse("ok", List.of(existing))));

        final ExternalDnsDTO ep = ExternalDnsDTO.of("_edns.a-www.example.com",
                List.of("heritage=external-dns"), "TXT", 300L);
        this.dnsService.deleteRecord(ep);

        Mockito.verify(this.client).deleteRecord("example.com", "line88");
    }

    @Test
    void createRecordSkipsPtispEncodedApexTxtDuplicate() {
        final PtispDTO existing = new PtispDTO("line77", "_edns.a.example.com.", "TXT", "IN", 300L, null, null,
                "\"same-value\"");
        Mockito.when(this.client.listRecords("example.com"))
                .thenReturn(Optional.of(new PtispDTO.ListResponse("ok", List.of(existing))));

        final ExternalDnsDTO ep = ExternalDnsDTO.of("_edns.a-example.com", List.of("same-value"), "TXT", 300L);
        this.dnsService.createRecord(ep);

        Mockito.verify(this.client, Mockito.never()).addRecord(ArgumentMatchers.any(), ArgumentMatchers.any());
    }

    @Test
    void getAllRecordsMergesCnameTargets() {
        final PtispDTO cname = new PtispDTO("1", "alias.example.com.", "CNAME", "IN", 300L, "", "target.example.com.", "");
        final PtispDTO owner = new PtispDTO("2", "_edns.cname-alias.example.com.", "TXT", "IN", 300L, null, null,
                "\"heritage=external-dns\"");
        Mockito.when(this.client.listRecords("example.com"))
                .thenReturn(Optional.of(new PtispDTO.ListResponse("ok", List.of(cname, owner))));

        final List<ExternalDnsDTO> results = this.dnsService.getAllRecords();

        final ExternalDnsDTO ep = results.stream()
                .filter(e -> "CNAME".equals(e.recordType()))
                .findFirst().orElseThrow();
        Assertions.assertEquals(List.of("target.example.com"), ep.targets());
    }

    @Test
    void getAllRecordsTranslatesApexRegistryTxtName() {
        final PtispDTO txt = new PtispDTO("1", "_edns.cname.example.com.", "TXT", "IN", 300L, "", "",
                "\"heritage=external-dns\"");
        Mockito.when(this.client.listRecords("example.com"))
                .thenReturn(Optional.of(new PtispDTO.ListResponse("ok", List.of(txt))));

        final List<ExternalDnsDTO> results = this.dnsService.getAllRecords();

        Assertions.assertEquals(1, results.size());
        Assertions.assertEquals("_edns.cname-example.com", results.get(0).dnsName());
    }

    @Test
    void getAllRecordsLeavesAcmeChallengeTxtName() {
        final PtispDTO txt = new PtispDTO("1", "_acme-challenge.www.example.com.", "TXT", "IN", 300L, "", "",
                "\"token\"");
        Mockito.when(this.client.listRecords("example.com"))
                .thenReturn(Optional.of(new PtispDTO.ListResponse("ok", List.of(txt))));

        final List<ExternalDnsDTO> results = this.dnsService.getAllRecords();

        Assertions.assertEquals(List.of("_acme-challenge.www.example.com"),
                results.stream().map(ExternalDnsDTO::dnsName).toList());
    }

    @Test
    void createRecordPropagatesFailureAndInvalidatesCache() {
        Mockito.when(this.client.listRecords("example.com"))
                .thenReturn(Optional.of(new PtispDTO.ListResponse("ok", List.of())));
        Mockito.doThrow(new PtispApiException("refused")).when(this.client)
                .addRecord(ArgumentMatchers.eq("example.com"), ArgumentMatchers.any());

        final ExternalDnsDTO ep = ExternalDnsDTO.of("new.example.com", List.of("1.1.1.1"), "A", 300L);

        Assertions.assertThrows(PtispApiException.class, () -> this.dnsService.createRecord(ep));
        Assertions.assertThrows(PtispApiException.class, () -> this.dnsService.createRecord(ep));

        Mockito.verify(this.client, Mockito.times(2)).listRecords("example.com");
    }

    @Test
    void deleteRecordPropagatesFailureAndInvalidatesCache() {
        final PtispDTO existing = new PtispDTO("line123", "test.example.com.", "A", "IN", 300L, "1.1.1.1", "", "");
        Mockito.when(this.client.listRecords("example.com"))
                .thenReturn(Optional.of(new PtispDTO.ListResponse("ok", List.of(existing))));
        Mockito.doThrow(new PtispApiException("refused")).when(this.client).deleteRecord("example.com", "line123");

        final ExternalDnsDTO ep = ExternalDnsDTO.of("test.example.com", List.of("1.1.1.1"), "A", 300L);

        Assertions.assertThrows(PtispApiException.class, () -> this.dnsService.deleteRecord(ep));
        Assertions.assertThrows(PtispApiException.class, () -> this.dnsService.deleteRecord(ep));

        Mockito.verify(this.client, Mockito.times(2)).listRecords("example.com");
    }

    @Test
    void createRecordRejectsUnsupportedType() {
        Mockito.when(this.client.listRecords("example.com"))
                .thenReturn(Optional.of(new PtispDTO.ListResponse("ok", List.of())));

        final ExternalDnsDTO ep = ExternalDnsDTO.of("test.example.com", List.of("::1"), "AAAA", 300L);

        Assertions.assertThrows(UnsupportedRecordTypeException.class, () -> this.dnsService.createRecord(ep));
        Mockito.verify(this.client, Mockito.never()).addRecord(ArgumentMatchers.any(), ArgumentMatchers.any());
    }

    @Test
    void countUnreachableAccountsCountsOnlyFailingAccounts() {
        final PtispClient healthy = Mockito.mock(PtispClient.class);
        Mockito.when(healthy.listRecords("healthy.com"))
                .thenReturn(Optional.of(new PtispDTO.ListResponse("ok", List.of())));
        Mockito.when(this.client.listRecords("example.com")).thenThrow(new RuntimeException("boom"));

        final DnsService service = new DnsService(List.of(
                new ManagedAccount(List.of("healthy.com"), healthy),
                new ManagedAccount(List.of("example.com"), this.client)), new SimpleMeterRegistry());

        Assertions.assertEquals(1, service.countUnreachableAccounts());
    }

    @Test
    void countUnreachableAccountsIsZeroWhenAllReachable() {
        Mockito.when(this.client.listRecords("example.com"))
                .thenReturn(Optional.of(new PtispDTO.ListResponse("ok", List.of())));

        Assertions.assertEquals(0, this.dnsService.countUnreachableAccounts());
    }
}
