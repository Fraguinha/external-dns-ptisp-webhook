package com.fraguinha.externaldns.ptisp.util;

import java.util.List;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

class DnsUtilsTest {

    @Test
    void removeTrailingDotRemovesDot() {
        Assertions.assertEquals("example.com", DnsUtils.removeTrailingDot("example.com."));
    }

    @Test
    void removeTrailingDotIgnoredIfMissing() {
        Assertions.assertEquals("example.com", DnsUtils.removeTrailingDot("example.com"));
    }

    @Test
    void removeTrailingDotHandlesNullAndEmpty() {
        Assertions.assertEquals("", DnsUtils.removeTrailingDot(null));
        Assertions.assertEquals("", DnsUtils.removeTrailingDot(""));
    }

    @Test
    void removeQuotesRemovesQuotes() {
        Assertions.assertEquals("text", DnsUtils.removeQuotes("\"text\""));
    }

    @Test
    void removeQuotesIgnoredIfMissing() {
        Assertions.assertEquals("text", DnsUtils.removeQuotes("text"));
        Assertions.assertEquals("\"text", DnsUtils.removeQuotes("\"text"));
        Assertions.assertEquals("text\"", DnsUtils.removeQuotes("text\""));
    }

    @Test
    void removeQuotesHandlesNullAndEmpty() {
        Assertions.assertEquals("", DnsUtils.removeQuotes(null));
        Assertions.assertEquals("", DnsUtils.removeQuotes(""));
    }

    @Test
    void ensureTrailingDotAddsDot() {
        Assertions.assertEquals("example.com.", DnsUtils.ensureTrailingDot("example.com"));
    }

    @Test
    void ensureTrailingDotIgnoredIfPresent() {
        Assertions.assertEquals("example.com.", DnsUtils.ensureTrailingDot("example.com."));
    }

    @Test
    void ensureTrailingDotHandlesNullAndEmpty() {
        Assertions.assertEquals("", DnsUtils.ensureTrailingDot(null));
        Assertions.assertEquals("", DnsUtils.ensureTrailingDot(""));
    }

    @Test
    void ensureQuotesAddsQuotes() {
        Assertions.assertEquals("\"text\"", DnsUtils.ensureQuotes("text"));
    }

    @Test
    void ensureQuotesIgnoredIfPresent() {
        Assertions.assertEquals("\"text\"", DnsUtils.ensureQuotes("\"text\""));
    }

    @Test
    void ensureQuotesHandlesNullAndEmpty() {
        Assertions.assertEquals("\"\"", DnsUtils.ensureQuotes(null));
        Assertions.assertEquals("\"\"", DnsUtils.ensureQuotes(""));
    }

    @Test
    void toPtispTxtNameLeavesNormalSubdomainUnchanged() {
        Assertions.assertEquals("sub.example.com", DnsUtils.toPtispTxtName("sub.example.com", "example.com"));
    }

    @Test
    void toPtispTxtNameLeavesApexDomainUnchanged() {
        Assertions.assertEquals("example.com", DnsUtils.toPtispTxtName("example.com", "example.com"));
    }

    @Test
    void toPtispTxtNameEncodesApexRegistryName() {
        Assertions.assertEquals("_edns.a.example.com",
                DnsUtils.toPtispTxtName("_edns.a-example.com", "example.com"));
        Assertions.assertEquals("_edns.cname.example.com",
                DnsUtils.toPtispTxtName("_edns.cname-example.com", "example.com"));
    }

    @Test
    void toPtispTxtNameLeavesSubdomainRegistryNameUnchanged() {
        Assertions.assertEquals("_edns.a-www.example.com",
                DnsUtils.toPtispTxtName("_edns.a-www.example.com", "example.com"));
    }

    @Test
    void toPtispTxtNameLeavesNonRegistryDashNameUnchanged() {
        Assertions.assertEquals("_dkim.mail-example.com",
                DnsUtils.toPtispTxtName("_dkim.mail-example.com", "example.com"));
    }

    @Test
    void toPtispTxtNameLeavesUnrelatedNameUnchanged() {
        Assertions.assertEquals("other.net", DnsUtils.toPtispTxtName("other.net", "example.com"));
    }

    @Test
    void fromPtispTxtNameLeavesNonRegistryUnderscoreNameUnchanged() {
        Assertions.assertEquals("_dkim.mail.example.com",
                DnsUtils.fromPtispTxtName("_dkim.mail.example.com", "example.com"));
        Assertions.assertEquals("_dmarc.example.com",
                DnsUtils.fromPtispTxtName("_dmarc.example.com", "example.com"));
    }

    @Test
    void fromPtispTxtNameLeavesSubdomainAcmeChallengeUnchanged() {
        Assertions.assertEquals("_acme-challenge.www.example.com",
                DnsUtils.fromPtispTxtName("_acme-challenge.www.example.com", "example.com"));
    }

    @Test
    void fromPtispTxtNameLeavesNormalSubdomainUnchanged() {
        Assertions.assertEquals("sub.example.com", DnsUtils.fromPtispTxtName("sub.example.com", "example.com"));
    }

    @Test
    void fromPtispTxtNameLeavesAcmeChallengeUnchanged() {
        Assertions.assertEquals("_acme-challenge.example.com",
                DnsUtils.fromPtispTxtName("_acme-challenge.example.com", "example.com"));
    }

    @Test
    void fromPtispTxtNameLeavesNameWithoutDomainSuffixUnchanged() {
        Assertions.assertEquals("other.net", DnsUtils.fromPtispTxtName("other.net", "example.com"));
    }

    @Test
    void fromPtispTxtNameDecodesApexEdnsEncoding() {
        Assertions.assertEquals("_edns.a-example.com",
                DnsUtils.fromPtispTxtName("_edns.a.example.com", "example.com"));
    }

    @Test
    void fromPtispTxtNameDecodesSubdomainEdnsEncoding() {
        Assertions.assertEquals("_edns.a-www.example.com",
                DnsUtils.fromPtispTxtName("_edns.a-www.example.com", "example.com"));
    }

    @Test
    void fromPtispTxtNameDecodesHyphenatedSubdomainEdnsEncoding() {
        Assertions.assertEquals("_edns.a-my-site.example.com",
                DnsUtils.fromPtispTxtName("_edns.a-my-site.example.com", "example.com"));
    }

    @Test
    void fromPtispTxtNameDecodesApexCnameEdnsEncoding() {
        Assertions.assertEquals("_edns.cname-example.com",
                DnsUtils.fromPtispTxtName("_edns.cname.example.com", "example.com"));
    }

    @Test
    void fromPtispTxtNameLeavesLegacyEdnsNamesUnchanged() {
        Assertions.assertEquals("_edns.example.com", DnsUtils.fromPtispTxtName("_edns.example.com", "example.com"));
        Assertions.assertEquals("_edns.www.example.com",
                DnsUtils.fromPtispTxtName("_edns.www.example.com", "example.com"));
    }

    @Test
    void txtNameTranslationRoundTrips() {
        List.of("_edns.a-example.com", "_edns.cname-example.com", "_edns.a-www.example.com",
                "_acme-challenge.www.example.com", "_dmarc.example.com", "www.example.com")
                .forEach(name -> Assertions.assertEquals(name,
                        DnsUtils.fromPtispTxtName(DnsUtils.toPtispTxtName(name, "example.com"), "example.com")));
    }
}
