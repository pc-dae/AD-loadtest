# Local lab workflow. Override any load setting on the command line, e.g.
#   make test DURATION=300 LDAP_THREADS=20 KERBEROS_THREADS=20 NTLM_THREADS=10 COMPUTER_THREADS=10
# PROPS is a properties file in jmeter/ (the target profile); DURATION and RAMPUP are seconds; a
# protocol's THREADS=0 disables it. EXTRA passes further JMeter arguments, e.g. EXTRA="-Jldap.rate=50".
# Each run gets its own results/<RUN_ID> directory.
PROPS            ?= lab.properties
DURATION         ?= 120
RAMPUP           ?= 10
LDAP_THREADS     ?= 5
KERBEROS_THREADS ?= 5
NTLM_THREADS     ?= 5
COMPUTER_THREADS ?= 5
RUN_ID           ?= $(shell date +%Y%m%d-%H%M%S)
EXTRA            ?=

COMPOSE := docker compose

.PHONY: build up up-distributed ui test smoke dashboard logs down clean images images-push diagrams

build: ## Build the samplers and controller locally (the Docker image also builds them)
	mvn -B -q package

# Waits for the DC's healthcheck, which passes once the domain is provisioned and users.csv written.
up: ## Start the Samba AD DC, PostgreSQL, Prometheus, Grafana, Telegraf and the web controller
	$(COMPOSE) up -d --build dc1 postgres prometheus grafana telegraf controller
	@echo "Waiting for the domain controller..."
	@until [ "$$(docker inspect -f '{{.State.Health.Status}}' ad-loadtest-dc1-1)" = healthy ]; do sleep 3; done
	@echo "Lab ready. Web UI: http://localhost:8080  Dashboard: http://localhost:3000/d/ad-loadtest"

# REMOTE_HOSTS tells the controller which JMeter servers it may spread runs over.
up-distributed: ## As up, plus two JMeter servers as load generators for the web controller
	$(COMPOSE) --profile distributed build controller
	REMOTE_HOSTS=gen1,gen2 $(COMPOSE) --profile distributed up -d dc1 postgres prometheus grafana telegraf gen1 gen2 controller
	@echo "Web UI: http://localhost:8080 (runs are spread over gen1 and gen2)"

ui: ## Open the web front end
	open http://localhost:8080

# Runs JMeter in a one-off "jmeter" container (compose profile "test"). --use-aliases gives it the
# network alias "jmeter", which Prometheus scrapes for live results. The image is rebuilt first so
# sampler changes are picked up. -q adds the profile, -e -o writes the HTML report.
test: ## Run the JMeter plan headless from the command line; results and HTML report in results/<run id>
	$(COMPOSE) build controller
	$(COMPOSE) run --rm --use-aliases jmeter -n -t /config/ad-auth.jmx -q /config/$(PROPS) \
	  -Jduration=$(DURATION) -Jrampup=$(RAMPUP) \
	  -Jldap.threads=$(LDAP_THREADS) -Jkerberos.threads=$(KERBEROS_THREADS) -Jntlm.threads=$(NTLM_THREADS) -Jcomputer.threads=$(COMPUTER_THREADS) \
	  $(EXTRA) \
	  -l /results/$(RUN_ID)/results.jtl -j /results/$(RUN_ID)/jmeter.log -e -o /results/$(RUN_ID)/report
	@echo "Report: results/$(RUN_ID)/report/index.html"

smoke: ## 30-second sanity run with 1 thread per protocol
	$(MAKE) test DURATION=30 RAMPUP=1 LDAP_THREADS=1 KERBEROS_THREADS=1 NTLM_THREADS=1 COMPUTER_THREADS=1

dashboard: ## Open Grafana
	open http://localhost:3000/d/ad-loadtest

logs: ## Follow the domain controller log
	$(COMPOSE) logs -f dc1

down: ## Stop the lab, keeping the domain and metrics
	$(COMPOSE) --profile distributed down

# Also deletes ./data (the seeded users CSVs), ./results and the Maven target directory.
clean: ## Stop the lab and delete the domain, metrics and results
	$(COMPOSE) --profile distributed down -v
	rm -rf data results target

# ---------------------------------------------------------------------------
# Images for Kubernetes. kind and EKS clusters are created and managed by mac-k8s from the
# pc-dae-gitops/aws-ad-loadtest config repository, which deploys charts/ad-loadtest from here.
# ---------------------------------------------------------------------------

images: ## Build the Samba DC and JMeter/controller images locally (tag :dev)
	$(COMPOSE) build dc1 controller

# Published images: $(REGISTRY)/ad-loadtest-samba-dc:$(TAG) and $(REGISTRY)/ad-loadtest-jmeter:$(TAG),
# for both arm64 (Apple Silicon kind clusters) and amd64 (EKS nodes). TAG defaults to git describe.
REGISTRY  ?= paulcarltondae
TAG       ?= $(shell git describe --tags --always --dirty 2>/dev/null || echo dev)
PLATFORMS ?= linux/arm64,linux/amd64

images-push: ## Build multi-arch images and push to Docker Hub: make images-push TAG=0.1.0
	docker buildx build --platform $(PLATFORMS) -t $(REGISTRY)/ad-loadtest-samba-dc:$(TAG) --push docker/samba-dc
	docker buildx build --platform $(PLATFORMS) -t $(REGISTRY)/ad-loadtest-jmeter:$(TAG) -f docker/jmeter/Dockerfile --push .

# The README diagrams: Mermaid sources in docs/diagrams, rendered to docs/images with mermaid-cli in Docker.
diagrams: ## Render docs/diagrams/*.mmd to PNGs in docs/images
	for f in docs/diagrams/*.mmd; do \
	  docker run --rm -u $$(id -u):$$(id -g) -v "$(CURDIR)/docs":/data minlag/mermaid-cli -q \
	    -i /data/diagrams/$$(basename $$f) -o /data/images/$$(basename $$f .mmd).png \
	    -c /data/diagrams/config.json -b white -s 2; \
	done
