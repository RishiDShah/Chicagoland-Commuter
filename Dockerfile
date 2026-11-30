# Production image: builds the app (including Vaadin's optimized frontend), then runs it on a slim Java runtime.

FROM eclipse-temurin:25-jdk AS build
WORKDIR /src
COPY .mvn .mvn
COPY mvnw pom.xml ./
RUN ./mvnw -B -q dependency:go-offline || true
COPY src src
RUN ./mvnw -B -Pproduction -DskipTests package \
    && cp target/commuter-*.jar /src/app.jar

FROM eclipse-temurin:25-jre AS runtime
RUN useradd --create-home --home-dir /data --uid 1001 app
COPY --from=build /src/app.jar /app/app.jar
USER app
# Schedules, the street map and its graph are kept under /data (a volume), so restarts are fast
ENV HOME=/data \
    JAVA_OPTS="-Xmx6g -XX:+UseG1GC" \
    SPRING_DOCKER_COMPOSE_ENABLED=false
EXPOSE 8080
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
