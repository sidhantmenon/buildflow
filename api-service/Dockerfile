# ---------- Stage 1: build the jar ----------
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /app

# Copy only the pom files first, so Docker can cache the downloaded libraries
COPY pom.xml .
COPY api-service/pom.xml api-service/
COPY worker-service/pom.xml worker-service/
RUN mvn -B -pl api-service dependency:go-offline

# Now copy the code and build
COPY api-service/src api-service/src
RUN mvn -B -pl api-service package -DskipTests

# ---------- Stage 2: run it ----------
FROM eclipse-temurin:21-jre
RUN apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/*
RUN useradd --system --create-home buildflow
USER buildflow
WORKDIR /app
COPY --from=build /app/api-service/target/*.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
