package io.github.pcdae.adloadtest.ldap;

import java.security.GeneralSecurityException;

import javax.net.SocketFactory;

import org.apache.jmeter.config.Arguments;
import org.apache.jmeter.protocol.java.sampler.JavaSamplerContext;

import com.unboundid.ldap.sdk.LDAPConnection;
import com.unboundid.ldap.sdk.LDAPConnectionOptions;
import com.unboundid.ldap.sdk.LDAPException;
import com.unboundid.util.ssl.SSLUtil;
import com.unboundid.util.ssl.TrustAllTrustManager;
import com.unboundid.util.ssl.TrustStoreTrustManager;

import io.github.pcdae.adloadtest.common.Generators;
import io.github.pcdae.adloadtest.common.Params;

/**
 * Connection settings shared by the LDAP samplers. Each thread uses one DC from {@code ad.host}.
 *
 * <p>Each {@link LdapBindSampler} and {@link LdapAuthzSampler} instance (one per JMeter thread) builds
 * one of these in {@code setupTest}, so the socket factory, TLS trust and timeouts are worked out once
 * per thread, while every sample still opens its own connection with {@link #connect()}. Also maps
 * UnboundID exceptions to the sample's response code and message.
 */
final class LdapSupport {

    static final String HOST = "ad.host";
    static final String UPN_SUFFIX = "ad.upnSuffix";
    static final String BASE_DN = "ad.baseDn";
    static final String PORT = "ldap.port";
    static final String TLS = "ldap.tls";
    static final String TRUST_ALL = "ldap.trustAll";
    static final String TRUSTSTORE = "ldap.truststore";
    static final String CONNECT_TIMEOUT = "ldap.connectTimeoutMs";
    static final String RESPONSE_TIMEOUT = "ldap.responseTimeoutMs";

    final String host;
    final int port;
    final String upnSuffix;
    final String baseDn;
    private final SocketFactory socketFactory;
    private final LDAPConnectionOptions options;

    LdapSupport(JavaSamplerContext ctx) throws GeneralSecurityException {
        host = Generators.hostForThread(ctx, "dc1.lab.local");
        boolean tls = Params.getBool(ctx, TLS, true);
        port = Params.getInt(ctx, PORT, tls ? 636 : 389);
        upnSuffix = Params.get(ctx, UPN_SUFFIX, "lab.local");
        baseDn = Params.get(ctx, BASE_DN, "DC=lab,DC=local");

        if (tls) {
            // LDAPS (TLS from the first byte, not StartTLS). Trust every certificate unless
            // ldap.trustAll=false and a truststore is given, since the lab DCs use self-signed or
            // private-CA certificates.
            String truststore = Params.get(ctx, TRUSTSTORE, "");
            SSLUtil ssl = Params.getBool(ctx, TRUST_ALL, true) || truststore.isEmpty()
                    ? new SSLUtil(new TrustAllTrustManager())
                    : new SSLUtil(new TrustStoreTrustManager(truststore));
            socketFactory = ssl.createSSLSocketFactory();
        } else {
            socketFactory = SocketFactory.getDefault();
        }

        options = new LDAPConnectionOptions();
        options.setConnectTimeoutMillis(Params.getInt(ctx, CONNECT_TIMEOUT, 5000));
        options.setResponseTimeoutMillis(Params.getInt(ctx, RESPONSE_TIMEOUT, 10000));
        // No background reader thread per connection: cheaper when opening one per sample.
        options.setUseSynchronousMode(true);
    }

    /** The connection parameters a new LDAP sampler shows in the JMeter GUI, each backed by its property. */
    static void addDefaults(Arguments args) {
        Params.addPropertyBacked(args, HOST, "dc1.lab.local");
        Params.addPropertyBacked(args, PORT, "636");
        Params.addPropertyBacked(args, TLS, "true");
        Params.addPropertyBacked(args, TRUST_ALL, "true");
        Params.addPropertyBacked(args, UPN_SUFFIX, "lab.local");
    }

    /** Opens a new connection to this thread's DC: TCP connect plus, with TLS, the handshake. */
    LDAPConnection connect() throws LDAPException {
        return new LDAPConnection(socketFactory, options, host, port);
    }

    /** The LDAP result code as a response code, e.g. "invalid credentials" becomes INVALID_CREDENTIALS. */
    static String code(LDAPException e) {
        return e.getResultCode().getName().toUpperCase().replace(' ', '_');
    }

    /**
     * The server's diagnostic message when there is one. On Windows AD it carries the sub-status, e.g.
     * "data 52e" (wrong password), "data 533" (disabled) or "data 701" (expired).
     */
    static String message(LDAPException e) {
        return e.getDiagnosticMessage() != null ? e.getDiagnosticMessage() : e.getMessage();
    }

    /** Accepts a bare sAMAccountName, a UPN or a DN and returns something AD will bind with. */
    String bindName(String username) {
        if (username.contains("@") || username.contains("=") || username.contains("\\")) {
            return username;
        }
        return username + "@" + upnSuffix;
    }
}
