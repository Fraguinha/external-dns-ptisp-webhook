package com.fraguinha.externaldns.ptisp.model;

import java.util.List;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

class ExternalDnsDTOTest {

    @Test
    void constructorNormalizesDnsName() {
        final ExternalDnsDTO dto = new ExternalDnsDTO("example.com.", null, null, null, null, null);
        Assertions.assertEquals("example.com", dto.dnsName());
    }

    @Test
    void constructorNormalizesCnameTargets() {
        final ExternalDnsDTO dto = new ExternalDnsDTO("example.com", List.of("target.com."), "CNAME", null, null, null);
        Assertions.assertEquals(List.of("target.com"), dto.targets());
    }

    @Test
    void constructorDoesNotNormalizeOtherTargets() {
        final ExternalDnsDTO dto = new ExternalDnsDTO("example.com", List.of("1.1.1.1"), "A", null, null, null);
        Assertions.assertEquals(List.of("1.1.1.1"), dto.targets());
    }

    @Test
    void constructorSetsDefaults() {
        final ExternalDnsDTO dto = new ExternalDnsDTO(null, null, null, null, null, null);
        Assertions.assertEquals("", dto.dnsName());
        Assertions.assertEquals("", dto.recordType());
        Assertions.assertTrue(dto.targets().isEmpty());
        Assertions.assertEquals(WebhookConstants.DEFAULT_TTL, dto.ttl());
        Assertions.assertTrue(dto.labels().isEmpty());
        Assertions.assertTrue(dto.providerSpecific().isEmpty());
    }

    @Test
    void changedUpdatesCountsOnlyUpdatesThatChangeTargetsOrTtl() {
        final ExternalDnsDTO txt = ExternalDnsDTO.of("_edns.a.example.com", List.of("\"owner=old\""), "TXT", 300L);
        final ExternalDnsDTO migrated = ExternalDnsDTO.of("_edns.a.example.com", List.of("\"owner=new\""), "TXT",
                300L);
        final ExternalDnsDTO a = ExternalDnsDTO.of("a.example.com", List.of("1.1.1.1", "2.2.2.2"), "A", 300L);
        final ExternalDnsDTO reordered = ExternalDnsDTO.of("a.example.com", List.of("2.2.2.2", "1.1.1.1"), "A", 300L);
        final ExternalDnsDTO longerTtl = ExternalDnsDTO.of("a.example.com", List.of("1.1.1.1", "2.2.2.2"), "A", 600L);

        final ExternalDnsDTO.Changes changes = new ExternalDnsDTO.Changes(null, List.of(txt, a, a, a),
                List.of(migrated, a, reordered, longerTtl), null);

        Assertions.assertEquals(2, changes.changedUpdates());
    }

    @Test
    void staticOfCreatesWithDefaults() {
        final ExternalDnsDTO dto = ExternalDnsDTO.of("test.com", List.of("1.1.1.1"), "A");
        Assertions.assertEquals(WebhookConstants.DEFAULT_TTL, dto.ttl());
        Assertions.assertTrue(dto.labels().isEmpty());
    }

    @Test
    void targetsMissingFromReturnsEveryTargetWhenTtlChanges() {
        final ExternalDnsDTO old = ExternalDnsDTO.of("a.example.com", List.of("1.1.1.1", "2.2.2.2"), "A", 300L);
        final ExternalDnsDTO next = ExternalDnsDTO.of("a.example.com", List.of("1.1.1.1", "3.3.3.3"), "A", 300L);
        final ExternalDnsDTO slower = ExternalDnsDTO.of("a.example.com", List.of("1.1.1.1"), "A", 600L);

        Assertions.assertEquals(List.of("2.2.2.2"), old.targetsMissingFrom(next));
        Assertions.assertEquals(List.of("3.3.3.3"), next.targetsMissingFrom(old));
        Assertions.assertEquals(List.of("1.1.1.1", "2.2.2.2"), old.targetsMissingFrom(slower));
    }
}
