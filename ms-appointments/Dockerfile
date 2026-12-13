# ms-appointments image. It depends on yawar-platform, so the build context is the repository root:
#   docker build -f ms-appointments/Dockerfile -t yawar/ms-appointments .
# Pinned by digest: a re-published tag would silently invalidate the cached Maven layers (YAW-246).
FROM eclipse-temurin:21.0.13_9-jdk-alpine@sha256:82801f9dcdcbad5a05082aba8c86d1da5b72ccb498e71318b1f91b5a477887b3 AS build
WORKDIR /src
# Maven Central answers 429 to busy runner addresses: 6 retries per download instead of 3, 5 s longer each time.
ENV MAVEN_ARGS="-Daether.connector.http.retryHandler.count=6"
# Built module by module (not through the root aggregator, which lists modules this image does not copy).
COPY mvnw ./
COPY .mvn/wrapper .mvn/wrapper
# The wrapper downloads Maven itself, outside those retries. Only the wrapper files are copied first, so this
# layer comes from the build cache until Maven itself changes.
RUN ./mvnw -v || { sleep 30; ./mvnw -v; } || { sleep 60; ./mvnw -v; }
COPY .mvn .mvn
COPY yawar-platform/pom.xml yawar-platform/pom.xml
COPY ms-appointments/pom.xml ms-appointments/pom.xml
# Both modules are built with an empty application: this layer then holds everything the real build needs
# (dependency:go-offline misses the annotation processors), so the last step runs offline (-o).
RUN for module in yawar-platform ms-appointments; do mkdir -p $module/src/main/java \
 && echo 'public class Warmup { public static void main(String[] args) {} }' > $module/src/main/java/Warmup.java; done \
 && ./mvnw -B -ntp -q -f yawar-platform/pom.xml install -DskipTests -Djacoco.skip=true \
 && ./mvnw -B -ntp -q -f ms-appointments/pom.xml package -DskipTests -Djacoco.skip=true \
 && rm -rf yawar-platform/src yawar-platform/target ms-appointments/src ms-appointments/target
COPY yawar-platform/src yawar-platform/src
COPY ms-appointments/src ms-appointments/src
RUN ./mvnw -B -ntp -q -o -f yawar-platform/pom.xml install -DskipTests -Djacoco.skip=true \
 && ./mvnw -B -ntp -q -o -f ms-appointments/pom.xml package -DskipTests -Djacoco.skip=true \
 && java -Djarmode=tools -jar ms-appointments/target/ms-appointments-*.jar extract --layers --launcher --destination /extracted

FROM eclipse-temurin:21.0.13_9-jre-alpine
# Patched OS packages (Trivy V-03), then a numeric UID so Kubernetes runAsNonRoot can verify it.
# Alpine security fixes: CI passes the date, so a cached copy of this layer is at most one day old (YAW-232).
ARG SECURITY_UPDATES_DATE=unset
RUN echo "Alpine security updates of $SECURITY_UPDATES_DATE" && apk upgrade --no-cache && addgroup -S -g 10001 yawar && adduser -S -u 10001 -G yawar yawar
WORKDIR /app
COPY --from=build /extracted/dependencies/ ./
COPY --from=build /extracted/spring-boot-loader/ ./
COPY --from=build /extracted/snapshot-dependencies/ ./
COPY --from=build /extracted/application/ ./
USER 10001:10001
EXPOSE 8082
ENV LOGGING_STRUCTURED_FORMAT_CONSOLE=ecs
HEALTHCHECK --interval=10s --timeout=3s --start-period=60s --retries=10 \
  CMD wget -qO- http://127.0.0.1:8082/health/ready >/dev/null || exit 1
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "org.springframework.boot.loader.launch.JarLauncher"]
