# Generates charts/ad-loadtest/dashboards/ad-loadtest.json (also used by docker-compose Grafana):
#   python3 scripts/gen_dashboard.py charts/ad-loadtest/dashboards/ad-loadtest.json
# All panels query Prometheus (datasource uid "prometheus").
# The JSON is generated, not edited by hand, so panel ids, layout and colours stay consistent. Re-run
# this after changing it and commit both; the chart's Grafana pod restarts on a dashboard change
# (checksum annotation) and Compose's Grafana reloads the mounted file.
# Metrics: adlt_* from the PrometheusListener (job jmeter), JVM metrics from the load generators
# (job workers), Docker or cAdvisor container metrics for the Samba DC, win_* from Telegraf on the
# Windows DCs (job dc).
import json
import re
import sys

out = sys.argv[1]
P = {"type": "prometheus", "uid": "prometheus"}
# Every results query is filtered by the dashboard's "transaction" variable.
TX = 'transaction=~"$transaction"'

# Sample labels (JMeter sampler names in jmeter/ad-auth.jmx) -> fixed colours. A new sampler needs an entry.
# Colour follows the transaction, never its rank (reference palette, dark steps, fixed order).
SERIES = {
    "LDAP bind": "#3987e5",
    "LDAP authz (group in chain)": "#d95926",
    "Kerberos TGT (AS)": "#199e70",
    "Kerberos service ticket (TGS)": "#c98500",
    "NTLM SMB session": "#d55181",
    "Computer Kerberos TGT (AS)": "#008300",
    "Computer Kerberos service ticket (TGS)": "#9085e9",
}
CRITICAL = "#d03b3b"
# User-profile variants ("LDAP bind [heavy]") keep their transaction's colour; the profile is the line style.
PROFILE_DASH = {"heavy": [10, 6], "deep": [2, 4], "disabled": [1, 3], "expired": [1, 3], "bad-password": [6, 3, 1, 3]}


def overrides():
    """Grafana field overrides: colour by transaction name (with or without a "[profile]" suffix),
    then a dash pattern for each labelled profile."""
    def escape(name):
        return re.sub(r"([()\[\]])", r"\\\1", name)
    colours = [{"matcher": {"id": "byRegexp", "options": f"^{escape(name)}( \\[.*\\])?$"},
                "properties": [{"id": "color", "value": {"mode": "fixed", "fixedColor": c}}]}
               for name, c in SERIES.items()]
    dashes = [{"matcher": {"id": "byRegexp", "options": f".* \\[{profile}\\]$"},
               "properties": [{"id": "custom.lineStyle", "value": {"fill": "dash", "dash": dash}}]}
              for profile, dash in PROFILE_DASH.items()]
    return colours + dashes


# Panel ids must be unique within the dashboard; panel() and row() number them in order.
pid = 0


def panel(title, kind, gridPos, targets, unit=None, desc="", extra=None, by_transaction=False):
    """One panel. targets are dicts with "expr" and optionally "legend", "instant" and "format".
    by_transaction labels series by transaction and applies the fixed colours; extra is merged into
    the panel last (dicts one level deep) for anything panel-specific."""
    global pid
    pid += 1
    p = {"id": pid, "title": title, "type": kind, "gridPos": gridPos, "datasource": P, "description": desc,
         "targets": [{"refId": chr(65 + i), "datasource": P, "expr": t["expr"],
                      "legendFormat": t.get("legend", "{{transaction}}" if by_transaction else "__auto"),
                      "instant": t.get("instant", False), "range": not t.get("instant", False),
                      "format": t.get("format", "time_series")}
                     for i, t in enumerate(targets)],
         "fieldConfig": {"defaults": {}, "overrides": []}, "options": {}}
    if unit:
        p["fieldConfig"]["defaults"]["unit"] = unit
    if kind == "timeseries":
        p["fieldConfig"]["defaults"]["custom"] = {"lineWidth": 2, "fillOpacity": 0, "showPoints": "never",
                                                  "spanNulls": True, "axisSoftMin": 0}
        p["fieldConfig"]["defaults"]["color"] = {"mode": "palette-classic"}
        if by_transaction:
            p["fieldConfig"]["overrides"] = overrides()
        p["options"] = {"legend": {"displayMode": "table", "placement": "right", "calcs": ["mean", "max"]},
                        "tooltip": {"mode": "multi", "sort": "desc"}}
    if kind == "stat":
        p["fieldConfig"]["defaults"]["color"] = {"mode": "fixed", "fixedColor": "text"}
        p["options"] = {"reduceOptions": {"calcs": ["lastNotNull"]}, "colorMode": "value",
                        "graphMode": "none", "textMode": "value"}
    if extra:
        for k, v in extra.items():
            if isinstance(v, dict) and isinstance(p.get(k), dict):
                p[k].update(v)
            else:
                p[k] = v
    return p


def row(title, y):
    global pid
    pid += 1
    return {"id": pid, "type": "row", "title": title, "collapsed": False,
            "gridPos": {"h": 1, "w": 24, "x": 0, "y": y}, "panels": []}


def single(p):
    """One series: the title names it, so no legend box."""
    p["fieldConfig"]["defaults"]["color"] = {"mode": "fixed", "fixedColor": "#3987e5"}
    p["options"]["legend"] = {"displayMode": "list", "placement": "bottom", "showLegend": False}
    return p


# Layout: gridPos is Grafana's 24-column grid; "y" values are set by hand so rows stack in order.
RATE = "$__rate_interval"
SAMPLES = f"adlt_samples_total{{{TX}}}"
BUCKETS = f"adlt_response_time_seconds_bucket{{{TX}}}"
instant = {"instant": True}

panels = [
    row("Overview", 0),
    panel("Requests", "stat", {"h": 4, "w": 4, "x": 0, "y": 1},
          [{"expr": f"sum(increase({SAMPLES}[$__range]))", **instant}],
          unit="short", desc="Samples in the selected time range, all protocols."),
    panel("Throughput", "stat", {"h": 4, "w": 4, "x": 4, "y": 1},
          [{"expr": f"sum(rate({SAMPLES}[{RATE}]))"}],
          unit="reqps", desc="Authentications + authorisations per second; mean over the range.",
          extra={"options": {"reduceOptions": {"calcs": ["mean"]}, "colorMode": "value", "graphMode": "area", "textMode": "value"}}),
    panel("Mean response", "stat", {"h": 4, "w": 4, "x": 8, "y": 1},
          [{"expr": f"sum(increase(adlt_response_time_seconds_sum{{{TX}}}[$__range])) / sum(increase(adlt_response_time_seconds_count{{{TX}}}[$__range]))", **instant}],
          unit="s", desc="Mean sample time over the range."),
    panel("p95 response", "stat", {"h": 4, "w": 4, "x": 12, "y": 1},
          [{"expr": f"histogram_quantile(0.95, sum by (le) (increase({BUCKETS}[$__range])))", **instant}],
          unit="s", desc="95th percentile over the range, estimated from histogram buckets (the JMeter report has exact figures)."),
    panel("Errors", "stat", {"h": 4, "w": 4, "x": 16, "y": 1},
          [{"expr": f"sum(increase(adlt_samples_total{{{TX},result=\"ko\"}}[$__range])) or vector(0)", **instant}],
          desc="Failed samples: auth failures, timeouts and unexpected outcomes. Expected rejections count as passes.",
          extra={"fieldConfig": {"defaults": {"unit": "short", "decimals": 0, "color": {"mode": "thresholds"},
                 "thresholds": {"mode": "absolute", "steps": [{"color": "text", "value": None}, {"color": CRITICAL, "value": 1}]}},
                 "overrides": []}}),
    panel("Active threads", "stat", {"h": 4, "w": 4, "x": 20, "y": 1},
          [{"expr": "sum(adlt_threads_active)"}],
          unit="short", desc="Virtual users running, across all load generators."),

    row("Per transaction", 5),
    panel("Throughput by transaction", "timeseries", {"h": 9, "w": 12, "x": 0, "y": 6},
          [{"expr": f"sum by (transaction) (rate({SAMPLES}[{RATE}]))"}],
          unit="reqps", desc="Samples per second for each LDAP, Kerberos and NTLM operation.", by_transaction=True),
    panel("p95 response time by transaction", "timeseries", {"h": 9, "w": 12, "x": 12, "y": 6},
          [{"expr": f"histogram_quantile(0.95, sum by (le, transaction) (rate({BUCKETS}[{RATE}])))"}],
          unit="s", desc="95th percentile from histogram buckets.", by_transaction=True),
    panel("Mean response time by transaction", "timeseries", {"h": 9, "w": 12, "x": 0, "y": 15},
          [{"expr": f"sum by (transaction) (rate(adlt_response_time_seconds_sum{{{TX}}}[{RATE}])) / sum by (transaction) (rate(adlt_response_time_seconds_count{{{TX}}}[{RATE}]))"}],
          unit="s", by_transaction=True),
    panel("Errors by transaction", "timeseries", {"h": 9, "w": 12, "x": 12, "y": 15},
          [{"expr": f"sum by (transaction) (rate(adlt_samples_total{{{TX},result=\"ko\"}}[{RATE}]))"}],
          unit="reqps", desc="Failed samples per second.", by_transaction=True),
    panel("Summary", "table", {"h": 8, "w": 24, "x": 0, "y": 24},
          [{"expr": f"sum by (transaction) (increase({SAMPLES}[$__range]))", "format": "table", **instant},
           # Errors, with 0 rather than a blank for transactions that had none.
           {"expr": f"sum by (transaction) (increase(adlt_samples_total{{{TX},result=\"ko\"}}[$__range])) or 0 * sum by (transaction) (increase({SAMPLES}[$__range]))", "format": "table", **instant},
           {"expr": f"1000 * sum by (transaction) (increase(adlt_response_time_seconds_sum{{{TX}}}[$__range])) / sum by (transaction) (increase(adlt_response_time_seconds_count{{{TX}}}[$__range]))", "format": "table", **instant},
           {"expr": f"1000 * histogram_quantile(0.95, sum by (le, transaction) (increase({BUCKETS}[$__range])))", "format": "table", **instant},
           {"expr": f"1000 * histogram_quantile(0.99, sum by (le, transaction) (increase({BUCKETS}[$__range])))", "format": "table", **instant}],
          desc="Totals for the selected range. Percentiles are estimated from histogram buckets.",
          extra={"transformations": [
              {"id": "merge", "options": {}},
              {"id": "organize", "options": {"excludeByName": {"Time": True},
                                             "indexByName": {"transaction": 0, "Value #A": 1, "Value #B": 2, "Value #C": 3, "Value #D": 4, "Value #E": 5},
                                             "renameByName": {"transaction": "Transaction", "Value #A": "Samples", "Value #B": "Errors",
                                                              "Value #C": "Mean ms", "Value #D": "p95 ms", "Value #E": "p99 ms"}}}],
                 "fieldConfig": {"defaults": {"decimals": 1}, "overrides": []}}),
    panel("Errors by response code", "table", {"h": 7, "w": 24, "x": 0, "y": 32},
          [{"expr": f"sum by (transaction, code) (increase(adlt_errors_total{{{TX}}}[$__range])) > 0", "format": "table", **instant}],
          desc="What went wrong: LDAP result codes, Kerberos/GSS errors and NT_STATUS codes.",
          extra={"transformations": [{"id": "organize", "options": {"excludeByName": {"Time": True},
                                                                    "renameByName": {"transaction": "Transaction", "code": "Code", "Value": "Count"}}}],
                 "fieldConfig": {"defaults": {"decimals": 0}, "overrides": []}}),

    row("Load generators (workers)", 39),
    panel("Worker CPU", "timeseries", {"h": 8, "w": 12, "x": 0, "y": 40},
          [{"expr": f"sum by (instance) (rate(process_cpu_seconds_total{{job=\"workers\"}}[{RATE}]))", "legend": "{{instance}}"}],
          unit="short", desc="CPU cores used by each load generator's JVM. Close to its core count means the generator, not the DC, is the limit."),
    panel("Worker heap", "timeseries", {"h": 8, "w": 12, "x": 12, "y": 40},
          [{"expr": "sum by (instance) (jvm_memory_used_bytes{job=\"workers\",area=\"heap\"})", "legend": "{{instance}}"}],
          unit="bytes", desc="JVM heap in use on each load generator."),

    # Telegraf's Docker input in the Docker lab, cAdvisor in Kubernetes.
    row("Domain controller (Samba container)", 48),
    single(panel("DC CPU", "timeseries", {"h": 8, "w": 12, "x": 0, "y": 49},
                 [{"expr": "sum(docker_container_cpu_usage_percent{container_name=~\".*-dc[0-9].*\",cpu=\"cpu-total\"})"
                           f" or sum(rate(container_cpu_usage_seconds_total{{job=\"cadvisor\",container=\"samba\"}}[{RATE}])) * 100",
                   "legend": "Samba DC"}],
                 unit="percent", desc="CPU of the Samba DC container (100% = one core).")),
    single(panel("DC memory", "timeseries", {"h": 8, "w": 12, "x": 12, "y": 49},
                 [{"expr": "sum(docker_container_mem_usage{container_name=~\".*-dc[0-9].*\"})"
                           " or sum(container_memory_working_set_bytes{job=\"cadvisor\",container=\"samba\"})",
                   "legend": "Samba DC"}],
                 unit="bytes", desc="Memory of the Samba DC container (working set in Kubernetes).")),
]


def dc_panel(title, series, unit, y, x, desc, agg="avg"):
    """A Windows DC counter per DC (Telegraf's host label). The series are <measurement>_<counter>,
    with the measurement names set in infra/aws/ad/telegraf.ps1.tftpl; keep the two in step."""
    return panel(title, "timeseries", {"h": 8, "w": 8, "x": x, "y": y},
                 [{"expr": f"{agg} by (host) ({series}{{job=\"dc\"}})", "legend": "{{host}}"}], unit=unit, desc=desc)


panels += [
    row("Domain controllers (Windows performance counters)", 57),
    dc_panel("DC CPU", "win_cpu_Percent_Processor_Time", "percent", 58, 0, "Total processor time on each DC."),
    dc_panel("LSASS CPU", "win_proc_Percent_Processor_Time", "percent", 58, 8,
             "CPU of lsass.exe, where authentication happens (100% = one core). Security agents usually hook in here."),
    dc_panel("LSASS working set", "win_proc_Working_Set", "bytes", 58, 16, "Memory used by lsass.exe.", agg="max"),
    dc_panel("Kerberos authentications", "win_auth_Kerberos_Authentications", "reqps", 66, 0,
             "Security System-Wide Statistics: Kerberos ticket use per second."),
    dc_panel("NTLM authentications", "win_auth_NTLM_Authentications", "reqps", 66, 8,
             "Security System-Wide Statistics: NTLM authentications per second."),
    dc_panel("LDAP binds", "win_ntds_LDAP_Successful_Binds_persec", "reqps", 66, 16, "NTDS: successful LDAP binds per second."),
    dc_panel("LDAP searches", "win_ntds_LDAP_Searches_persec", "reqps", 74, 0, "NTDS: LDAP searches per second."),
    dc_panel("ATQ request latency", "win_ntds_ATQ_Request_Latency", "ms", 74, 8,
             "NTDS: time LDAP requests wait in the ATQ thread pool; rises when the DC is saturated."),
    dc_panel("Netlogon semaphore waiters", "win_netlogon_Semaphore_Waiters", "short", 74, 16,
             "NTLM pass-through requests waiting for a MaxConcurrentApi slot; above 0 means NTLM is queueing.", agg="max"),
]

# The run annotation uses adlt_run_info, which is 1 only while a run is in progress.
dashboard = {
    "uid": "ad-loadtest",
    "title": "AD authentication load test",
    "tags": ["jmeter", "active-directory"],
    "timezone": "browser",
    "refresh": "5s",
    "time": {"from": "now-15m", "to": "now"},
    "schemaVersion": 39,
    "templating": {"list": [
        {"name": "transaction", "label": "Transaction", "type": "query", "datasource": P,
         "query": {"query": "label_values(adlt_samples_total, transaction)", "refId": "transactions"},
         "definition": "label_values(adlt_samples_total, transaction)",
         "refresh": 2, "multi": True, "includeAll": True, "allValue": ".*",
         "current": {"text": "All", "value": "$__all"}},
    ]},
    "annotations": {"list": [
        {"name": "Test runs", "datasource": P, "enable": True, "iconColor": "#c3c2b7",
         "expr": "adlt_run_info == 1", "step": "5s", "titleFormat": "Run {{run}} {{label}}", "tagKeys": "label"}]},
    "panels": panels,
}
with open(out, "w") as f:
    json.dump(dashboard, f, indent=2)
print("panels:", len(panels))
