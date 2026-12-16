FROM debian:trixie-slim AS build
RUN apt-get update \
    && apt-get install -y --no-install-recommends openjdk-21-jdk-headless maven \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /build
COPY pom.xml .
COPY src src
# Tests run outside the image build, because they may need a database.
RUN --mount=type=cache,target=/root/.m2 mvn -B -DskipTests package

FROM debian:trixie-slim AS runtime
RUN apt-get update \
    && apt-get install -y --no-install-recommends openjdk-21-jre-headless \
    && rm -rf /var/lib/apt/lists/*
RUN useradd --system app
USER app
COPY --from=build /build/target/devicecase.jar /app/devicecase.jar
EXPOSE 8090
ENTRYPOINT ["java", "-jar", "/app/devicecase.jar"]
