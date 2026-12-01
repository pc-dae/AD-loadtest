package io.github.pcdae.adloadtest.kerberos;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import javax.security.auth.callback.Callback;
import javax.security.auth.callback.CallbackHandler;
import javax.security.auth.callback.NameCallback;
import javax.security.auth.callback.PasswordCallback;
import javax.security.auth.callback.UnsupportedCallbackException;
import javax.security.auth.login.AppConfigurationEntry;
import javax.security.auth.login.Configuration;
import javax.security.auth.login.LoginContext;
import javax.security.auth.login.LoginException;

import org.apache.jmeter.protocol.java.sampler.JavaSamplerContext;
import org.apache.jmeter.threads.JMeterContextService;

import io.github.pcdae.adloadtest.common.Generators;
import io.github.pcdae.adloadtest.common.Params;

/**
 * JAAS plumbing for the Kerberos samplers.
 *
 * <p>The KDCs are the domain controllers in {@code ad.host}: a krb5.conf listing them is generated and
 * made the JVM's Kerberos configuration. Java always asks the first KDC in the list and only moves on
 * when it fails, so each load generator starts the list at a different DC (see {@link Generators}).
 * Set {@code kerberos.config=file} to use the krb5.conf named by {@code java.security.krb5.conf} as is.
 *
 * <p>It also hands the TGT from {@link KerberosTgtSampler} to {@link KerberosServiceTicketSampler}: the
 * logged-in {@link LoginContext} is kept in a JMeter thread variable, so it is private to the thread
 * (virtual user) and replaced on every iteration.
 *
 * <p>Thread-safety: the krb5.conf state is JVM-wide (the JDK reads one Kerberos configuration per
 * process), so {@link #configure} and the refresh flag are guarded by the class lock. The rest is
 * per-thread.
 */
final class KerberosSupport {

    /** Thread variable holding the current iteration's logged-in {@link LoginContext}. */
    static final String LOGIN_CONTEXT_VAR = "adloadtest.kerberos.loginContext";

    /** JAAS application name; only used as the key for the in-code configuration below. */
    private static final String ENTRY = "ad-loadtest";

    private static final Configuration JAAS = jaas(false);
    /** Used once after the generated krb5.conf changes, to make the JVM re-read it. */
    private static final Configuration JAAS_REFRESH = jaas(true);

    /** Content of the krb5.conf the JVM currently points at, to avoid rewriting an identical file. */
    private static String activeKrb5Conf;
    private static boolean refreshPending;

    /**
     * An in-code JAAS configuration for Krb5LoginModule, so no jaas.conf file is needed. The options make
     * every login a real AS exchange with the KDC: no ticket cache is read, the password comes from the
     * callback handler, and no long-term key is kept.
     */
    private static Configuration jaas(boolean refresh) {
        return new Configuration() {
            @Override
            public AppConfigurationEntry[] getAppConfigurationEntry(String name) {
                return new AppConfigurationEntry[] {
                    new AppConfigurationEntry("com.sun.security.auth.module.Krb5LoginModule",
                            AppConfigurationEntry.LoginModuleControlFlag.REQUIRED,
                            Map.of("useTicketCache", "false",
                                    "doNotPrompt", "false",
                                    "storeKey", "false",
                                    "refreshKrb5Config", Boolean.toString(refresh),
                                    "isInitiator", "true"))
                };
            }
        };
    }

    private KerberosSupport() {
    }

    /**
     * Points the JVM at a krb5.conf for the realm and the DCs in {@code ad.host}. Called from every
     * Kerberos TGT sampler thread's set-up; only the first call in a run (or one with different settings)
     * writes a file.
     */
    static synchronized void configure(JavaSamplerContext ctx, String realm) {
        if ("file".equalsIgnoreCase(Params.get(ctx, "kerberos.config", "generate"))) {
            return;
        }
        List<String> kdcs = Generators.rotated(Generators.hosts(ctx, "dc1.lab.local"));
        int port = Params.getInt(ctx, "kerberos.port", 88);
        String domain = Params.get(ctx, "ad.upnSuffix", realm.toLowerCase()).toLowerCase();
        StringBuilder conf = new StringBuilder()
                .append("[libdefaults]\n")
                .append("  default_realm = ").append(realm).append('\n')
                // KDCs come from ad.host, not DNS SRV records, and host names are used as given, so the
                // test reaches exactly the DCs it was asked to.
                .append("  dns_lookup_kdc = false\n  dns_lookup_realm = false\n")
                .append("  dns_canonicalize_hostname = false\n  rdns = false\n")
                // AD tickets carry a PAC and often exceed a UDP datagram: always use TCP.
                .append("  udp_preference_limit = 1\n")
                .append("  kdc_timeout = ").append(Params.getInt(ctx, "kerberos.timeoutMs", 5000)).append('\n')
                // One retry only, so a slow KDC shows up as a timeout instead of being hidden by retries.
                .append("  max_retries = 1\n")
                // AES only, as on a current AD domain (no RC4 or DES).
                .append("  default_tkt_enctypes = aes256-cts-hmac-sha1-96 aes128-cts-hmac-sha1-96\n")
                .append("  default_tgs_enctypes = aes256-cts-hmac-sha1-96 aes128-cts-hmac-sha1-96\n")
                .append("  permitted_enctypes = aes256-cts-hmac-sha1-96 aes128-cts-hmac-sha1-96\n")
                .append("[realms]\n  ").append(realm).append(" = {\n");
        kdcs.forEach(kdc -> conf.append("    kdc = ").append(kdc).append(':').append(port).append('\n'));
        // Map the DNS domain to the realm, so the service ticket's host (from kerberos.spn) is in the realm.
        conf.append("  }\n[domain_realm]\n")
                .append("  .").append(domain).append(" = ").append(realm).append('\n')
                .append("  ").append(domain).append(" = ").append(realm).append('\n');
        String content = conf.toString();
        if (content.equals(activeKrb5Conf)) {
            return;
        }
        try {
            Path file = Files.createTempFile("ad-loadtest-krb5-", ".conf");
            file.toFile().deleteOnExit();
            Files.writeString(file, content);
            System.setProperty("java.security.krb5.conf", file.toString());
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to write krb5.conf", e);
        }
        activeKrb5Conf = content;
        // The JDK caches its Kerberos configuration; the next login must ask it to reload.
        refreshPending = true;
    }

    /** The JAAS configuration for the next login: the refreshing one once after a krb5.conf change. */
    private static synchronized Configuration jaasForLogin() {
        if (refreshPending) {
            refreshPending = false;
            return JAAS_REFRESH;
        }
        return JAAS;
    }

    /** Performs an AS exchange (with pre-authentication) and returns the logged-in context. */
    static LoginContext login(String principal, char[] password) throws LoginException {
        // Krb5LoginModule asks for the principal and password through callbacks; answer them directly.
        CallbackHandler handler = callbacks -> {
            for (Callback cb : callbacks) {
                if (cb instanceof NameCallback nc) {
                    nc.setName(principal);
                } else if (cb instanceof PasswordCallback pc) {
                    pc.setPassword(password);
                } else {
                    throw new UnsupportedCallbackException(cb);
                }
            }
        };
        // A new LoginContext (and so a new Subject) every time: nothing is reused between samples.
        LoginContext lc = new LoginContext(ENTRY, null, handler, jaasForLogin());
        lc.login();
        return lc;
    }

    /** This thread's logged-in context from the latest TGT sample, or null if that sample failed. */
    static LoginContext current() {
        Object lc = JMeterContextService.getContext().getVariables().getObject(LOGIN_CONTEXT_VAR);
        return lc instanceof LoginContext ? (LoginContext) lc : null;
    }

    /**
     * Logs out the thread's previous context (discarding its tickets) and stores {@code next}, which may be
     * null so a following service ticket sample sees there is no TGT.
     */
    static void replaceCurrent(LoginContext next) {
        LoginContext previous = current();
        if (previous != null) {
            try {
                previous.logout();
            } catch (LoginException ignored) {
                // Nothing useful to do; the tickets are discarded either way.
            }
        }
        JMeterContextService.getContext().getVariables().putObject(LOGIN_CONTEXT_VAR, next);
    }
}
