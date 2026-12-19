FROM maven:3.9.9-eclipse-temurin-17-alpine AS build
WORKDIR /workspace
COPY java-backend/pom.xml ./pom.xml
RUN mvn -q -DskipTests dependency:go-offline
COPY java-backend/src ./src
RUN mvn -q package

FROM eclipse-temurin:17-jre-alpine
RUN apk add --no-cache curl su-exec
WORKDIR /app
COPY --from=build /workspace/target/java-backend-0.1.0-SNAPSHOT.jar ./app.jar
COPY --from=build /workspace/target/dependency ./dependency
COPY java-backend/docker-entrypoint.sh ./docker-entrypoint.sh
RUN chmod +x ./docker-entrypoint.sh \
    && mkdir -p /var/lib/p1/inbound \
    && chown 82:82 /var/lib/p1/inbound
EXPOSE 8080
ENTRYPOINT ["/app/docker-entrypoint.sh"]
