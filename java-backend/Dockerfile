FROM maven:3.9.9-eclipse-temurin-17-alpine AS build
WORKDIR /workspace
COPY java-backend/pom.xml ./pom.xml
RUN mvn -q -DskipTests dependency:go-offline
COPY java-backend/src ./src
RUN mvn -q package

FROM eclipse-temurin:17-jre-alpine
RUN apk add --no-cache curl
WORKDIR /app
COPY --from=build /workspace/target/java-backend-0.1.0-SNAPSHOT.jar ./app.jar
COPY --from=build /workspace/target/dependency ./dependency
EXPOSE 8080
ENTRYPOINT ["java", "-cp", "app.jar:dependency/*", "local.inf513.Application"]
