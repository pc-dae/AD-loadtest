package io.github.pcdae.adloadtest.controller.api;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.github.pcdae.adloadtest.controller.ControllerConfig;
import io.github.pcdae.adloadtest.controller.runs.RunManager;
import io.github.pcdae.adloadtest.controller.runs.RunRequest;
import io.github.pcdae.adloadtest.controller.runs.RunStore;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Consumes;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Error;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.PathVariable;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.QueryValue;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;

/**
 * JSON API behind the React UI, also handy for scripting.
 *
 * <pre>
 * GET  /api/config              Grafana location and the load generators available
 * GET  /api/profiles            target property files in the config directory
 * GET  /api/status              current or last run, with live JMeter summary and console tail
 * GET  /api/runs                run history from the database
 * GET  /api/runs/{id}           one run with its per-transaction results and resource use
 * POST /api/runs                start a run (JSON or form-encoded RunRequest fields)
 * POST /api/runs/stop           stop the current run gracefully
 * GET  /api/compare?a=..&amp;b=..   two runs side by side
 * </pre>
 *
 * There is no authentication: publish it on loopback only, or put it behind an authenticating proxy.
 */
@Controller("/api")
@ExecuteOn(TaskExecutors.BLOCKING)
public class ApiController {

    private final ControllerConfig config;
    private final RunManager runs;
    private final RunStore store;
    private final RunViews views;

    public ApiController(ControllerConfig config, RunManager runs, RunStore store, RunViews views) {
        this.config = config;
        this.runs = runs;
        this.store = store;
        this.views = views;
    }

    @Get("/config")
    Map<String, Object> config() {
        return Map.of("grafanaUrl", config.getGrafanaUrl(), "dashboardUid", "ad-loadtest",
                "generators", runs.remoteHosts());
    }

    @Get("/profiles")
    List<String> profiles() throws IOException {
        return runs.profiles();
    }

    @Get("/status")
    Map<String, Object> status() {
        RunManager.Run run = runs.current();
        Map<String, Object> m = new LinkedHashMap<>();
        if (run == null) {
            m.put("state", "idle");
            return m;
        }
        m.put("state", !run.running() ? "idle" : run.stopRequested() ? "stopping" : "running");
        m.put("run", run.toMap());
        m.put("log", run.tail(40));
        return m;
    }

    @Get("/runs")
    List<Map<String, Object>> history() {
        store.importResultFolders();
        RunManager.Run live = runs.current();
        return views.history().stream()
                .map(r -> live != null && live.running() && live.id.equals(r.get("id")) ? live.toMap() : r)
                .toList();
    }

    @Get("/runs/{id}")
    Map<String, Object> run(@PathVariable String id) {
        return views.detail(id);
    }

    @Post("/runs")
    @Consumes({MediaType.APPLICATION_JSON, MediaType.APPLICATION_FORM_URLENCODED})
    HttpResponse<Map<String, Object>> start(@Body Map<String, Object> body) throws IOException {
        Map<String, String> form = new LinkedHashMap<>();
        body.forEach((k, v) -> form.put(k, v == null ? "" : String.valueOf(v)));
        RunRequest request = RunRequest.fromForm(form, runs.remoteHosts().size());
        return HttpResponse.created(runs.start(request).toMap());
    }

    @Post("/runs/stop")
    HttpResponse<Map<String, Object>> stop() {
        return runs.stop()
                ? HttpResponse.accepted().body(Map.of("stopping", true))
                : HttpResponse.<Map<String, Object>>status(HttpStatus.CONFLICT).body(Map.of("error", "No run in progress"));
    }

    @Get("/compare")
    Map<String, Object> compare(@QueryValue String a, @QueryValue String b) {
        return views.compare(a, b);
    }

    @Error
    HttpResponse<Map<String, Object>> badRequest(HttpRequest<?> request, IllegalArgumentException e) {
        return HttpResponse.badRequest(Map.of("error", e.getMessage()));
    }

    @Error
    HttpResponse<Map<String, Object>> conflict(HttpRequest<?> request, IllegalStateException e) {
        return HttpResponse.<Map<String, Object>>status(HttpStatus.CONFLICT).body(Map.of("error", e.getMessage()));
    }
}
