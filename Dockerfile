# --- build ---
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml .
RUN mvn -B -q dependency:go-offline
COPY src src
RUN mvn -B -q package -DskipTests

# --- run ---
FROM eclipse-temurin:21-jre
RUN useradd --system --no-create-home app
USER app
COPY --from=build /src/target/p2p-chat.jar /app/p2p-chat.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/p2p-chat.jar"]
