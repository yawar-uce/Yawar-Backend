# coldchain-simulator image (YAW-242, ADR-049): plain Java, one runnable jar. It depends on nothing else of the
# repository, but the build context is the repository root like every image of this repo:
#   docker build -f coldchain-simulator/Dockerfile -t yawar/coldchain-simulator .
# Pinned by digest, like the services: a re-published tag would silently invalidate the cached Maven layers (YAW-246).
FROM eclipse-temurin:21.0.13_9-jdk-alpine@sha256:82801f9dcdcbad5a05082aba8c86d1da5b72ccb498e71318b1f91b5a477887b3 AS build
WORKDIR /src
ENV MAVEN_ARGS="-Daether.connector.http.retryHandler.count=6"
COPY mvnw ./
COPY .mvn/wrapper .mvn/wrapper
RUN ./mvnw -v || { sleep 30; ./mvnw -v; } || { sleep 60; ./mvnw -v; }
COPY .mvn .mvn
COPY coldchain-simulator/pom.xml coldchain-simulator/pom.xml
# Everything the real build needs is fetched with an empty application, so the last step runs offline (-o).
RUN mkdir -p coldchain-simulator/src/main/java \
 && echo 'public class Warmup { public static void main(String[] args) {} }' > coldchain-simulator/src/main/java/Warmup.java \
 && ./mvnw -B -ntp -q -f coldchain-simulator/pom.xml package -DskipTests -Djacoco.skip=true \
 && rm -rf coldchain-simulator/src coldchain-simulator/target
COPY coldchain-simulator/src coldchain-simulator/src
RUN ./mvnw -B -ntp -q -o -f coldchain-simulator/pom.xml package -DskipTests -Djacoco.skip=true

FROM eclipse-temurin:21.0.13_9-jre-alpine
# Patched OS packages (Trivy V-03), then a numeric UID so Kubernetes runAsNonRoot can verify it (YAW-232).
ARG SECURITY_UPDATES_DATE=unset
RUN echo "Alpine security updates of $SECURITY_UPDATES_DATE" && apk upgrade --no-cache && addgroup -S -g 10001 yawar && adduser -S -u 10001 -G yawar yawar
WORKDIR /app
COPY --from=build /src/coldchain-simulator/target/coldchain-simulator.jar ./coldchain-simulator.jar
USER 10001:10001
# 64 to 128 MiB in the pod: a small heap is enough for a few hundred fridges.
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=60", "-Xss512k", "-jar", "coldchain-simulator.jar"]
