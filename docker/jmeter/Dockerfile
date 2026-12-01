# Build context is the repository root. One image serves both the CLI runner and the web controller.
# It is also the image of the JMeter servers used as extra load generators, and of the chart's
# prepare init container. Three stages: build (Maven: samplers and controller, including the React
# UI), jmeter (download and verify Apache JMeter) and the runtime image.
# The jar is platform-independent: always build it natively, even for cross-platform images.
FROM --platform=$BUILDPLATFORM maven:3-eclipse-temurin-21 AS build
# The Node.js that Maven installs to build the React UI needs libatomic.
RUN apt-get update && apt-get install -y --no-install-recommends libatomic1 && rm -rf /var/lib/apt/lists/*
WORKDIR /src
COPY pom.xml .
COPY samplers/pom.xml samplers/
COPY controller/pom.xml controller/
RUN --mount=type=cache,target=/root/.m2 mvn -B -q dependency:go-offline
COPY samplers/src samplers/src
COPY controller/src controller/src
# React UI: Maven installs Node and builds it into the controller jar.
COPY controller/frontend/package.json controller/frontend/package-lock.json controller/frontend/
COPY controller/frontend/index.html controller/frontend/vite.config.ts controller/frontend/tsconfig.json controller/frontend/
COPY controller/frontend/src controller/frontend/src
RUN --mount=type=cache,target=/root/.m2 --mount=type=cache,target=/root/.npm mvn -B -q package -DskipTests

# JMeter itself is platform-independent too: download and verify it natively. Extracting under
# QEMU emulation fails on Apple Silicon ("Cannot open: Function not implemented").
FROM --platform=$BUILDPLATFORM eclipse-temurin:21-jre AS jmeter
ARG JMETER_VERSION=5.6.3
RUN apt-get update && apt-get install -y --no-install-recommends curl ca-certificates \
 && base="https://archive.apache.org/dist/jmeter/binaries/apache-jmeter-${JMETER_VERSION}.tgz" \
 && curl -fsSL "$base" -o /tmp/jmeter.tgz \
 && curl -fsSL "$base.sha512" | awk '{print $1"  /tmp/jmeter.tgz"}' | sha512sum -c - \
 && tar -xzf /tmp/jmeter.tgz -C /opt \
 && mv /opt/apache-jmeter-${JMETER_VERSION} /opt/apache-jmeter

FROM eclipse-temurin:21-jre
ENV JMETER_HOME=/opt/apache-jmeter
COPY --from=jmeter /opt/apache-jmeter ${JMETER_HOME}
COPY --from=build /src/samplers/target/ad-loadtest.jar ${JMETER_HOME}/lib/ext/
# Controller (Micronaut API + React UI): same image, started with the entrypoint override in compose
# and the Helm chart.
COPY --from=build /src/controller/target/ad-loadtest-controller.jar /opt/ad-loadtest/controller.jar
# Baked-in test plan so Kubernetes deployments only need to supply properties and krb5.conf.
COPY jmeter/ad-auth.jmx /opt/ad-loadtest/plan/ad-auth.jmx
# KRB5_CONF defaults to the mounted /config/krb5.conf. HEAP is read by JMeter's start script.
ENV PATH="${JMETER_HOME}/bin:${PATH}" \
    KRB5_CONF=/config/krb5.conf \
    HEAP="-Xms512m -Xmx2g"
WORKDIR /work
# Default entrypoint is JMeter itself, with the Kerberos settings the samplers need passed through
# JVM_ARGS (JVM_EXTRA appends more), so `docker compose run jmeter -n -t ...` takes JMeter arguments.
# The "jmeter" after the script is $0, so "$@" holds only the arguments given to the container.
ENTRYPOINT ["/bin/sh", "-c", "export JVM_ARGS=\"-Djava.security.krb5.conf=${KRB5_CONF} -Djavax.security.auth.useSubjectCredsOnly=true ${JVM_EXTRA:-}\"; exec jmeter \"$@\"", "jmeter"]
