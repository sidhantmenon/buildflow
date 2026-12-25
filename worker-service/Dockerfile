# ---------- Stage 1: build the jar ----------
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /app

COPY pom.xml .
COPY api-service/pom.xml api-service/
COPY worker-service/pom.xml worker-service/
RUN mvn -B -pl worker-service dependency:go-offline

COPY worker-service/src worker-service/src
RUN mvn -B -pl worker-service package -DskipTests

# ---------- Stage 2: run it ----------
FROM eclipse-temurin:21-jre
RUN useradd --system --create-home buildflow
USER buildflow
WORKDIR /app
COPY --from=build /app/worker-service/target/*.jar app.jar
ENTRYPOINT ["java", "-jar", "app.jar"]
