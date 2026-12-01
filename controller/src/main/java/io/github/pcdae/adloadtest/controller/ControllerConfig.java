package io.github.pcdae.adloadtest.controller;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import io.micronaut.context.annotation.ConfigurationProperties;

/**
 * Where things are and what to talk to; see application.yml for the environment variables.
 *
 * <p>Bound by Micronaut from the {@code adloadtest.*} keys in application.yml, each of which can be set
 * with an environment variable ({@code CONFIG_DIR}, {@code RESULTS_DIR}, {@code JMETER_HOME}, {@code PLAN},
 * {@code KRB5_CONF}, {@code REMOTE_HOSTS}, {@code RMI_HOSTNAME}, {@code GRAFANA_URL}, {@code PROMETHEUS_URL}).
 * {@code RunManager} uses it to build the JMeter command line, {@code RunStore} to find result folders,
 * {@code ResourceMetrics} to reach Prometheus and the API to tell the UI where Grafana is.
 */
@ConfigurationProperties("adloadtest")
public class ControllerConfig {

    private String configDir = "/config";
    private String resultsDir = "/results";
    private String jmeterHome = "/opt/apache-jmeter";
    private String plan = "ad-auth.jmx";
    private String krb5Conf = "";
    private String remoteHosts = "";
    private String rmiHostname = "";
    private String grafanaUrl = "http://localhost:3000";
    private String prometheusUrl = "";

    /** Folder with the test plan, the target profiles ({@code *.properties}) and krb5.conf. */
    public Path configPath() {
        return Path.of(configDir);
    }

    /** Root of the per-run result folders, as an absolute, normalised path. */
    public Path resultsPath() {
        return Path.of(resultsDir).toAbsolutePath().normalize();
    }

    /** JMeter installation, for {@code bin/jmeter} and {@code bin/shutdown.sh}. */
    public Path jmeterHomePath() {
        return Path.of(jmeterHome);
    }

    /** The krb5.conf JMeter's JVM uses: {@code KRB5_CONF} if set, otherwise the one in the config folder. */
    public String krb5ConfOrDefault() {
        return krb5Conf.isBlank() ? configPath().resolve("krb5.conf").toString() : krb5Conf;
    }

    /** JMeter servers used as load generators; empty = JMeter runs the load itself. */
    public List<String> remoteHostList() {
        return Arrays.stream(remoteHosts.split(",")).map(String::trim).filter(h -> !h.isEmpty()).toList();
    }

    // Getters and setters for Micronaut's configuration binding.
    public String getConfigDir() { return configDir; }
    public void setConfigDir(String configDir) { this.configDir = configDir; }
    public String getResultsDir() { return resultsDir; }
    public void setResultsDir(String resultsDir) { this.resultsDir = resultsDir; }
    public String getJmeterHome() { return jmeterHome; }
    public void setJmeterHome(String jmeterHome) { this.jmeterHome = jmeterHome; }
    public String getPlan() { return plan; }
    public void setPlan(String plan) { this.plan = plan; }
    public String getKrb5Conf() { return krb5Conf; }
    public void setKrb5Conf(String krb5Conf) { this.krb5Conf = krb5Conf; }
    public String getRemoteHosts() { return remoteHosts; }
    public void setRemoteHosts(String remoteHosts) { this.remoteHosts = remoteHosts; }
    public String getRmiHostname() { return rmiHostname; }
    public void setRmiHostname(String rmiHostname) { this.rmiHostname = rmiHostname; }
    public String getGrafanaUrl() { return grafanaUrl; }
    public void setGrafanaUrl(String grafanaUrl) { this.grafanaUrl = grafanaUrl; }
    public String getPrometheusUrl() { return prometheusUrl; }
    public void setPrometheusUrl(String prometheusUrl) { this.prometheusUrl = prometheusUrl; }
}
