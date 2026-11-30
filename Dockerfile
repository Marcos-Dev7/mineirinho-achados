# =============================================================================
# Stage 1: Build com Maven + Eclipse Temurin 25
# =============================================================================
FROM maven:3.9-eclipse-temurin-25 AS builder

WORKDIR /workspace

# Cache de dependências
COPY pom.xml .
RUN mvn -B -q dependency:go-offline

# Compilação e empacotamento do fat JAR
COPY src ./src
RUN mvn -B clean package -DskipTests

# =============================================================================
# Stage 2: Runtime enxuto com Eclipse Temurin 25 JRE
# =============================================================================
FROM eclipse-temurin:25-jre

WORKDIR /app

# Instala curl para healthcheck do container e cria usuário não-root
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --system appgroup \
    && useradd --system --gid appgroup appuser

COPY --from=builder /workspace/target/mineirinho-achados-*.jar /app/app.jar
RUN chown -R appuser:appgroup /app

USER appuser

EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=5s --start-period=45s --retries=3 \
    CMD curl -fsS http://localhost:8080/actuator/health || exit 1

ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75.0", "-jar", "/app/app.jar"]
