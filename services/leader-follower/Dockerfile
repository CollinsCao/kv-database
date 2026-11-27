FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /build
COPY pom.xml ./
COPY shared ./shared
COPY services ./services
COPY clients ./clients
COPY tests ./tests
RUN mvn -B -pl services/leader-follower -am package -DskipTests
FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --from=build /build/services/leader-follower/target/app.jar /app/app.jar
USER 10001:10001
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=60.0"
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
