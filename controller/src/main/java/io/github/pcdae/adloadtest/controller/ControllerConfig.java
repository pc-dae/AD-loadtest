package io.github.pcdae.adloadtest.controller;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import io.micronaut.context.annotation.ConfigurationProperties;

/** Where things are and what to talk to; see application.yml for the environment variables. */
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

    public Path configPath() {
        return Path.of(configDir);
    }

    public Path resultsPath() {
        return Path.of(resultsDir).toAbsolutePath().normalize();
    }

    public Path jmeterHomePath() {
        return Path.of(jmeterHome);
    }

    public String krb5ConfOrDefault() {
        return krb5Conf.isBlank() ? configPath().resolve("krb5.conf").toString() : krb5Conf;
    }

    /** JMeter servers used as load generators; empty = JMeter runs the load itself. */
    public List<String> remoteHostList() {
        return Arrays.stream(remoteHosts.split(",")).map(String::trim).filter(h -> !h.isEmpty()).toList();
    }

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
