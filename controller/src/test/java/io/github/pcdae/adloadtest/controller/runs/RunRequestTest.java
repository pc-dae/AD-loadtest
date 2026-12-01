package io.github.pcdae.adloadtest.controller.runs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

/**
 * Validation of the run form and its translation into JMeter properties: defaults, run-wide settings,
 * thread splitting between load generators, and rejection of unsafe or out-of-range input.
 */
class RunRequestTest {

    /** A form from alternating field names and values. */
    private static Map<String, String> form(String... kv) {
        Map<String, String> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put(kv[i], kv[i + 1]);
        }
        return m;
    }

    @Test
    void defaultsGiveFiveThreadsPerProtocol() {
        Map<String, String> p = RunRequest.fromForm(form(), 0).jmeterProperties();
        assertEquals("5", p.get("ldap.threads"));
        assertEquals("5", p.get("computer.threads"));
        assertEquals("1", p.get("generator.count"));
        assertFalse(p.containsKey("ad.host"));
    }

    @Test
    void rateAttemptsAndBadPasswordsBecomeJMeterProperties() {
        Map<String, String> p = RunRequest.fromForm(form("kerberosRate", "33.4", "kerberosAttempts", "10000",
                "badPasswordPct", "5", "targetHosts", "dc1.lab.local, dc2.lab.local"), 0).jmeterProperties();
        assertEquals("33.4", p.get("kerberos.rate"));
        assertEquals("10000", p.get("kerberos.iterations"));
        assertEquals("5", p.get("badPassword.percent"));
        assertEquals("dc1.lab.local,dc2.lab.local", p.get("ad.host"));
    }

    @Test
    void threadsAreSplitBetweenGenerators() {
        Map<String, String> p = RunRequest.fromForm(form("ldapThreads", "8", "kerberosThreads", "4", "ntlmThreads", "0", "computerThreads", "2",
                "generators", "2"), 3).jmeterProperties();
        assertEquals("4", p.get("ldap.threads"));
        assertEquals("2", p.get("kerberos.threads"));
        assertEquals("1", p.get("computer.threads"));
        assertEquals("2", p.get("generator.count"));
    }

    @Test
    void generatorsFieldIsIgnoredWithoutRemoteGenerators() {
        assertEquals(1, RunRequest.fromForm(form("generators", "2"), 0).generatorCount());
    }

    @Test
    void rejectsInvalidInput() {
        assertThrows(IllegalArgumentException.class, () -> RunRequest.fromForm(form("ldapThreads", "3", "computerThreads", "2", "generators", "2"), 2));
        assertThrows(IllegalArgumentException.class, () -> RunRequest.fromForm(form("label", "<script>"), 0));
        assertThrows(IllegalArgumentException.class, () -> RunRequest.fromForm(form("targetHosts", "dc1;rm -rf"), 0));
        assertThrows(IllegalArgumentException.class, () -> RunRequest.fromForm(form("profile", "../etc/passwd"), 0));
        assertThrows(IllegalArgumentException.class, () -> RunRequest.fromForm(form("badPasswordPct", "101"), 0));
        assertThrows(IllegalArgumentException.class, () -> RunRequest.fromForm(
                form("ldapThreads", "0", "kerberosThreads", "0", "ntlmThreads", "0", "computerThreads", "0"), 0));
    }
}
