# Multi-stage build: build with Maven, run with JRE
FROM maven:3.9-eclipse-temurin-21 AS builder
WORKDIR /build

# Copy pom first to cache dependency downloads
COPY pom.xml .
RUN mvn dependency:go-offline -q

# Copy source and build (skip tests — run separately)
COPY src ./src
RUN mvn package -DskipTests -q

# Runtime image
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app

RUN addgroup -S parkpulse && adduser -S parkpulse -G parkpulse
USER parkpulse

COPY --from=builder /build/target/parkpulse-*.jar app.jar

EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=10s --start-period=60s --retries=3 \
  CMD wget -q --spider http://localhost:8080/actuator/health || exit 1

ENTRYPOINT ["java", "-jar", "app.jar"]
